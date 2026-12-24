/*
 *
 *  * Copyright 2025 Victor Denisov
 *  *
 *  * Licensed under the Apache License, Version 2.0 (the "License");
 *  * you may not use this file except in compliance with the License.
 *  * You may obtain a copy of the License at
 *  *
 *  *     http://www.apache.org/licenses/LICENSE-2.0
 *  *
 *  * Unless required by applicable law or agreed to in writing, software
 *  * distributed under the License is distributed on an "AS IS" BASIS,
 *  * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  * See the License for the specific language governing permissions and
 *  * limitations under the License.
 *
 */

package org.transflux.core.impl;

import org.transflux.core.StateMachine;
import org.transflux.core.StateMachineDef;
import org.transflux.core.exception.TransfluxReentrancyException;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Implementation of the {@link StateMachine} interface: the host-facing handle over the
 * {@link StateMachineSnapshot} a definition built into.
 * <p>
 * The handle is what a host holds for the lifetime of the JVM; what is behind it can change. Every
 * entry point captures the current snapshot once and runs against it, so a replacement never splits
 * an execution between two versions. Three things are the handle's rather than a snapshot's, because
 * they outlive any one definition: the executor async actions and async listeners run on - which a
 * replacement may swap for another, as it swaps the snapshot - the reentrancy guard, and the ban on
 * driving this state machine from async work it submitted.
 *
 * @param <T> the type of entity managed by this state machine
 */
class StateMachineImpl<T> implements StateMachine<T> {
    // Thread-confined by construction, and deliberately not carried to async work: that work is not
    // a continuation of the transition that submitted it - it outlives that transition, owns a
    // different rollback stack, and reports to nobody. It is kept out of the machine altogether
    // instead; see ASYNC_WORK below.
    private static final ThreadLocal<Set<EntityKey>> IN_FLIGHT = ThreadLocal.withInitial(HashSet::new);

    /**
     * The state machines whose async work the calling thread is currently running. Consulted to
     * refuse a call back into one of them: async work is fire-and-forget, so a transition it drove
     * would report its outcome to nobody.
     */
    private static final ThreadLocal<Deque<StateMachineImpl<?>>> ASYNC_WORK =
        ThreadLocal.withInitial(ArrayDeque::new);

    // ponytail: fixed 10s drain window on close; make it configurable if a host ever needs longer.
    private static final long ASYNC_SHUTDOWN_TIMEOUT_MS = 10_000L;

    /**
     * The entity class this handle is bound to, and its identity contract: a definition whose
     * entity type differs cannot replace the one in force.
     */
    private final Class<T> entityType;

    private final Object swapLock = new Object();

    /**
     * Written under {@link #swapLock}, read everywhere. Volatile rather than final because that is
     * the whole point of the handle - and it also discharges the safe-publication contract for a
     * snapshot a swap installed.
     */
    private volatile StateMachineSnapshot<T> snapshot;

    private volatile long generation;

    /**
     * Where async work runs, and whether shutting it down is this state machine's business;
     * {@code null} until a definition needs an executor. Written under {@link #swapLock} by the build
     * and by a replacement that declares another.
     *
     * <p>The executor belongs to the handle rather than to a snapshot: every submission reads this
     * field, so work of an earlier generation still in flight moves to the new executor at the swap,
     * and a replaced pool is shut down rather than kept per generation.
     */
    private volatile AsyncExecution async;

    /**
     * Pools this state machine built and a replacement shut down, which {@link #close()} still waits
     * for. Guarded by {@link #swapLock}; a terminated pool is dropped at the next replacement.
     */
    private final List<ExecutorService> retiredPools = new ArrayList<>();

    private final AtomicBoolean closed = new AtomicBoolean();

    /** Guards the one WARN that says this machine started running async work on its callers. */
    private final AtomicBoolean inlineRunReported = new AtomicBoolean();

    StateMachineImpl(Class<T> entityType) {
        this.entityType = entityType;
    }

    /**
     * Installs the first snapshot and the executor its definition asks for. Called once, by the build
     * that created this handle, before the handle is returned to the host.
     *
     * @param initial the snapshot generation 1 runs against; never {@code null}
     * @param def the definition it was built from
     */
    void install(StateMachineSnapshot<T> initial, StateMachineDefImpl<T> def) {
        synchronized (swapLock) {
            this.async = executorFor(def, null);
            this.snapshot = initial;
            this.generation = 1L;
        }
    }

    /**
     * @return the snapshot in force; every entry point captures it exactly once per call
     */
    StateMachineSnapshot<T> snapshot() {
        return snapshot;
    }

    @Override
    public long getGeneration() {
        return generation;
    }

    @Override
    public long replaceDefinition(StateMachineDef<T> newDef) {
        requireNotNull(newDef, "Definition");
        if (!(newDef instanceof StateMachineDefImpl<T> def)) {
            throw new TransfluxValidationException(
                "Definition replacement expects a definition built through Transflux, but got "
                    + newDef.getClass().getName());
        }

        synchronized (swapLock) {
            requireNotClosed();
            requireSameEntityType(def);

            long next = generation + 1;
            // Full validation happens here: a throw leaves the snapshot, the generation and the
            // executor exactly as they were.
            StateMachineSnapshot<T> built = def.buildSnapshot(this, next);

            // After the build, so a rejected definition never leaves a pool behind; nothing past it
            // throws. The executor before the snapshot, so the new generation's first submission
            // already reaches it.
            AsyncExecution previous = async;
            this.async = executorFor(def, previous);
            retiredPools.removeIf(ExecutorService::isTerminated);

            // ponytail: the snapshot and the generation are two volatile writes, so a concurrent
            // reader can see the new snapshot's metadata beside the old generation; hold both in one
            // immutable record if a host ever reads them together and cares.
            this.snapshot = built;
            this.generation = next;

            Loggers.BUILD_LIFECYCLE.info(
                "State machine definition replaced, id={}, version={}, generation={}",
                def.getId(), def.getVersion(), next);

            if (async != previous) {
                release(previous);
            }
            return next;
        }
    }

    @Override
    public void close() {
        AsyncExecution current;
        List<ExecutorService> pools;
        // Under the swap lock, so a replacement in progress finishes first: otherwise it could
        // install an executor after this read. The lock is released before the drain, so a swap never
        // waits out the shutdown timeout.
        synchronized (swapLock) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            current = async;
            retiredPools.removeIf(ExecutorService::isTerminated);
            pools = new ArrayList<>(retiredPools);
        }

        if (current != null && current.owned()) {
            current.executor().shutdown();
            pools.add(current.executor());
        } else if (current != null) {
            Loggers.EXECUTION_ASYNC.debug("Async executor in force is host-supplied, left running");
        }
        if (pools.isEmpty()) {
            return;
        }

        boolean terminated = awaitTermination(pools);
        if (terminated) {
            Loggers.EXECUTION_ASYNC.info("Async pool shut down, terminated={}, pools={}", true, pools.size());
        } else {
            // Never shutdownNow(): async work interrupted mid-compensation leaves exactly the
            // half-rolled-back state the compensation existed to prevent. That promise is this
            // method's alone - daemon workers still die where they stand at JVM exit, which is why
            // a host that cares registers this as a shutdown hook or supplies its own factory.
            Loggers.EXECUTION_ASYNC.warn(
                "Async pool did not terminate within the shutdown timeout, timeoutMs={}, pools={}",
                ASYNC_SHUTDOWN_TIMEOUT_MS, pools.size());
        }
    }

    @Override
    public String getId() {
        return snapshot.getId();
    }

    @Override
    public String getVersion() {
        return snapshot.getVersion();
    }

    @Override
    public EntityBinding<T> entity(T entity) {
        requireNotNull(entity, "Entity");
        rejectIfInsideAsyncWork();
        return snapshot.entity(entity);
    }

    @Override
    public String resolveCurrentState(T entity) {
        return snapshot.resolveCurrentState(entity);
    }

    /**
     * Decides the executor a definition runs on, given the one in force.
     * <p>
     * The definition alone decides, as {@code build()} would: a host executor it supplies, else for
     * async work it declares the pool it sizes, the default sizing when it names none. What is in
     * force is kept when it is that already - the same host executor, an equal pool, or a pool built
     * at the default sizing for a definition naming none, whatever the processor count is now. A
     * definition without async work keeps the executor in force, a pool size alone building nothing.
     *
     * @param def the definition being built or installed; never {@code null}
     * @param current the executor in force, or {@code null}
     *
     * @return the executor to install: {@code current} when nothing changes, possibly {@code null}
     */
    private AsyncExecution executorFor(StateMachineDefImpl<T> def, AsyncExecution current) {
        ExecutorService supplied = def.getAsyncExecutor();
        if (supplied != null) {
            if (current != null && current.executor() == supplied) {
                return current;
            }
            Loggers.EXECUTION_ASYNC.info("Async executor supplied by host, executorType={}",
                                         supplied.getClass().getName());
            return new AsyncExecution(supplied, null, false);
        }

        if (!def.declaresAsyncWork()) {
            return current;
        }
        boolean defaultSized = !def.declaresAsyncPool();
        AsyncPoolSpec wanted = def.getAsyncPoolSpec();
        if (current != null && current.owned()
            && (defaultSized ? current.defaultSized() : current.poolSpec().equals(wanted))) {
            return current;
        }
        return newPool(wanted, defaultSized);
    }

    private static AsyncExecution newPool(AsyncPoolSpec spec, boolean defaultSized) {
        AsyncExecution created = new AsyncExecution(spec.newPool(), spec, defaultSized);
        Loggers.EXECUTION_ASYNC.info("Async pool created, threads={}, queueCapacity={}",
                                     spec.threads(), spec.queueCapacity());
        return created;
    }

    /**
     * Lets go of an executor a replacement took the place of. A pool this state machine built is
     * shut down without waiting - its queued work still runs, and a submission that reaches it now
     * is refused and runs on the submitting thread - and kept for {@link #close()} to wait for. A
     * host's executor is left running.
     *
     * @param previous the executor that was in force, or {@code null}
     */
    private void release(AsyncExecution previous) {
        if (previous == null) {
            return;
        }
        if (!previous.owned()) {
            Loggers.EXECUTION_ASYNC.debug("Host executor released, left running, executorType={}",
                                          previous.executor().getClass().getName());
            return;
        }

        previous.executor().shutdown();
        retiredPools.add(previous.executor());
        Loggers.EXECUTION_ASYNC.info("Async pool retired, threads={}, queueCapacity={}",
                                     previous.poolSpec().threads(), previous.poolSpec().queueCapacity());
    }

    /**
     * Waits for every pool to terminate, within one shutdown window shared between them.
     *
     * @param pools the pools, each already shut down
     *
     * @return whether all of them terminated in time
     */
    private static boolean awaitTermination(List<ExecutorService> pools) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ASYNC_SHUTDOWN_TIMEOUT_MS);
        boolean terminated = true;
        for (ExecutorService pool : pools) {
            try {
                terminated &= pool.awaitTermination(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return terminated;
    }

    /**
     * Gets one piece of async work running. Work the executor refuses - a full queue, or a closed
     * state machine - runs on the calling thread instead, so nothing is lost and saturation shows as
     * back-pressure on the caller.
     *
     * @param task the work to run
     * @param subject what the work is, for diagnostics - a transition's async actions, or a listener
     *
     * @throws TransfluxValidationException when this state machine has no executor
     */
    void submitAsync(Runnable task, Object subject) {
        AsyncExecution current = async;
        if (current == null) {
            throw new TransfluxValidationException(
                "No async executor is configured, yet async work was reached at '" + subject + "'");
        }

        ExecutorService executor = current.executor();
        try {
            executor.execute(task);
        } catch (RejectedExecutionException e) {
            AsyncExecution installed = async;
            if (installed != null && installed != current && executor.isShutdown()) {
                // A swap retired the pool between the read and the submission; the one installed
                // takes the work rather than the caller. Once: a second refusal runs inline.
                retry(task, subject, installed.executor());
                return;
            }
            runInline(task, subject, executor.isShutdown());
        }
    }

    /**
     * Marks the calling thread as running async work this state machine submitted. Paired with
     * {@link #exitAsyncWork()} in a {@code finally}, and nested rather than boolean so async work
     * that drives another state machine whose own async work runs inline on the same thread stays
     * correct.
     */
    void enterAsyncWork() {
        ASYNC_WORK.get().push(this);
    }

    /**
     * Clears the mark, and drops the thread-local entirely once the last async work on this thread
     * has returned - a pooled thread must not go on holding a reference to a state machine, which is a
     * reference to its whole definition graph and classloader.
     */
    void exitAsyncWork() {
        Deque<StateMachineImpl<?>> stack = ASYNC_WORK.get();
        stack.pop();
        if (stack.isEmpty()) {
            ASYNC_WORK.remove();
        }
    }

    /**
     * Refuses a call into this state machine from inside async work it submitted, for any entity.
     * <p>
     * Async work is fire-and-forget: nothing joins it and its outcome reaches no caller, so a
     * transition driven from there would report success or failure to nobody. Work that has to
     * drive a machine belongs on the synchronous path, or on an executor the host owns and watches.
     * Other state machines are unaffected - only the one that submitted the work is closed to it.
     *
     * @throws TransfluxReentrancyException if the calling thread is running async work of this
     *         state machine
     */
    void rejectIfInsideAsyncWork() {
        // No entity in the message, because the ban is not entity-scoped and there is nothing to
        // name - which also keeps the host's data out of the stack trace.
        if (insideOwnAsyncWork()) {
            throw new TransfluxReentrancyException(
                "Dispatch into this state machine rejected: the calling thread is running async work"
                    + " this state machine submitted - an async action or an async listener - which"
                    + " may not drive it");
        }
    }

    /**
     * Claims the entity for one execution on this thread. Keyed on the handle rather than on the
     * snapshot, so an execution in flight against one generation still rejects a reentrant call
     * that arrives after a replacement.
     *
     * @param entity the entity under transition
     * @param transitionId the transition being attempted, for the message
     * @param targetStateId the state it leads to, for the message
     *
     * @throws TransfluxReentrancyException if this thread already has a transition in flight for
     *         this state machine and this entity
     */
    void enterTransition(Object entity, String transitionId, String targetStateId) {
        EntityKey key = new EntityKey(this, entity);
        Set<EntityKey> inFlight = IN_FLIGHT.get();
        if (inFlight.contains(key)) {
            // The entity's type, never the entity: it belongs to the host and may be full of PII,
            // and this message surfaces wherever the resulting stack trace is printed.
            throw new TransfluxReentrancyException(
                "Reentrant transition '" + transitionId + "' to state '" + targetStateId
                    + "' rejected, entityType=" + entity.getClass().getName()
                    + " (a transition is already in flight for the same state machine and entity)");
        }
        inFlight.add(key);
    }

    /**
     * Releases the claim {@link #enterTransition} took.
     *
     * @param entity the entity whose execution has finished
     */
    void exitTransition(Object entity) {
        // The emptied set stays: it holds nothing of ours, unlike the async-work deque, which names machines.
        IN_FLIGHT.get().remove(new EntityKey(this, entity));
    }

    /**
     * Refuses a replacement on a closed state machine.
     * <p>
     * Installing a definition here would either leave it without an executor it declares it needs,
     * or build a pool that nothing would ever shut down. Closing is the end of a handle's life; a
     * host that needs another definition builds another handle.
     */
    private void requireNotClosed() {
        if (closed.get()) {
            throw new TransfluxValidationException(
                "Definition replacement rejected: this state machine has been closed");
        }
    }

    /**
     * Refuses a replacement whose entity type is not the one this handle was built for - a
     * supertype and a subtype included, since every call site already holding the handle was
     * compiled against exactly one entity class.
     */
    private void requireSameEntityType(StateMachineDefImpl<T> def) {
        if (def.getEntityType() != entityType) {
            throw new TransfluxValidationException(
                "Definition replacement rejected: this state machine manages "
                    + entityType.getName() + ", but the new definition declares "
                    + def.getEntityType().getName()
                    + "; the entity type is the handle's identity contract");
        }
    }

    private void retry(Runnable task, Object subject, ExecutorService executor) {
        try {
            executor.execute(task);
        } catch (RejectedExecutionException e) {
            runInline(task, subject, executor.isShutdown());
        }
    }

    /**
     * Runs the work on the calling thread. Only the thread changes: the task is the one the
     * executor would have run, so async actions keep their own stacks, drains and failure handling,
     * and the caller is held under the ban on driving this state machine while it runs.
     *
     * @param task the work the executor refused
     * @param subject what the work is, for diagnostics
     * @param closed whether the executor had been shut down, which tells a closed machine from a full queue
     */
    private void runInline(Runnable task, Object subject, boolean closed) {
        // Running inline is the designed answer, not an anomaly, so it is DEBUG per occurrence and
        // WARN once - a saturated pool would otherwise emit a line per submission for as long as it
        // stayed saturated, which is exactly when a host least wants its log budget spent.
        if (inlineRunReported.compareAndSet(false, true)) {
            Loggers.EXECUTION_ASYNC.warn(
                "Async work running inline rather than on the executor, subject={}, closed={}", subject, closed);
        } else if (Loggers.EXECUTION_ASYNC.isDebugEnabled()) {
            Loggers.EXECUTION_ASYNC.debug("Async work running inline, subject={}, closed={}", subject, closed);
        }

        task.run();
    }

    /**
     * Reports whether the calling thread is already running async work this state machine submitted.
     */
    private boolean insideOwnAsyncWork() {
        return ASYNC_WORK.get().contains(this);
    }

    private record EntityKey(StateMachineImpl<?> sm, Object entity) {

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }

            if (!(o instanceof EntityKey other)) {
                return false;
            }

            return this.sm == other.sm && this.entity == other.entity;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(sm) * 31 + System.identityHashCode(entity);
        }
    }

    /**
     * The executor in force and how it came to be, written once as a whole so no reader can see
     * part of a configuration.
     *
     * @param executor the executor async actions and async listeners run on
     * @param poolSpec what built it, or {@code null} when the host supplied it
     * @param defaultSized whether it was built at the default sizing, for a definition naming none
     */
    private record AsyncExecution(ExecutorService executor, AsyncPoolSpec poolSpec, boolean defaultSized) {

        /**
         * Reports whether the framework built the executor, and so owns its shutdown.
         *
         * @return {@code true} for a pool the framework built
         */
        boolean owned() {
            return poolSpec != null;
        }
    }
}
