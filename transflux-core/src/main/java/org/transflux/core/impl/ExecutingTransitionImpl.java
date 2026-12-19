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

import org.transflux.core.action.AsyncRejectionPolicy;
import org.transflux.core.exception.TransfluxContextException;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.action.ActionPhase;
import org.transflux.core.action.Compensation;
import org.transflux.core.action.ContextMapper;
import org.transflux.core.action.ForkableContext;
import org.transflux.core.transition.ActionPath;
import org.transflux.core.transition.Transition;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * The state of one transition execution - entity, context, executed path, nesting and
 * compensation stacks - and {@link #runAction}, the one path every action runs through. Built fresh
 * per execution; a host's step and every observer are handed {@link #asReadOnly()} instead.
 *
 * @param <T> the entity type the enclosing state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
// shortcut: the name outlived the public ExecutingTransition it implemented; renamed when the
// engine is split out of StateMachineSnapshot.
class ExecutingTransitionImpl<T, C> {
    private final StateMachineSnapshot<T> stateMachine;
    private final BoundTransition<T, C> boundTransition;

    private final T entity;
    private final C context;

    // An ArrayDeque refuses null, and null is a legitimate mapped context for an Object-typed callee.
    private static final Object NULL_CONTEXT = new Object();

    private final Deque<Object> contextOverrideStack = new ArrayDeque<>();

    private final List<ActionPath> executedPath = new ArrayList<>();

    private final Deque<BoundCompensation<T, C>> compensationStack = new ArrayDeque<>();

    private final Deque<String> operationStack = new ArrayDeque<>();

    private final Transition readOnly;

    ExecutingTransitionImpl(StateMachineSnapshot<T> stateMachine, BoundTransition<T, C> boundTransition,
                            T entity, C context) {
        this(stateMachine, boundTransition, entity, context, List.of());
    }

    /**
     * Builds a view whose nesting is inherited rather than empty - the constructor a forked
     * member's branch uses.
     * <p>
     * The inherited stack is <em>copied</em> at construction and never shared: the thread that
     * spawned the branch keeps pushing and popping its own as it walks on, and a branch reading it
     * would see its qualified paths change underneath it. Everything else starts empty, which is
     * what makes the branch's rollback its own.
     *
     * @param nesting the enclosing action-nesting stack, outermost last, as
     *                {@link Deque#iterator()} yields it
     */
    ExecutingTransitionImpl(StateMachineSnapshot<T> stateMachine, BoundTransition<T, C> boundTransition,
                            T entity, C context, Collection<String> nesting) {
        requireNotNull(stateMachine, "State machine");
        requireNotNull(boundTransition, "Bound transition");

        this.stateMachine = stateMachine;
        this.boundTransition = boundTransition;
        this.entity = entity;
        this.context = context;
        this.readOnly = TransitionImpl.of(boundTransition);

        // addLast preserves head-to-tail order, so a copy of a push-built stack keeps its head.
        this.operationStack.addAll(nesting);
    }

    /**
     * Returns the read-only view of this transition, for handing to host code - a step, a
     * condition, a listener. Built once per execution.
     *
     * @return the read-only view; never {@code null}
     */
    Transition asReadOnly() {
        return readOnly;
    }

    String getId() {
        return boundTransition.id();
    }

    T getEntity() {
        return entity;
    }

    @SuppressWarnings("unchecked")
    C getContext() {
        if (contextOverrideStack.isEmpty()) {
            return context;
        }
        Object active = contextOverrideStack.peek();
        return active == NULL_CONTEXT ? null : (C) active;
    }

    /**
     * Records an already-qualified path on the executed path. {@link #runAction} qualifies once and
     * reuses the result for the listener payload, so the qualification happens at the call site
     * rather than here.
     *
     * @param path the qualified path to record
     */
    void recordExecutedPath(ActionPath path) {
        executedPath.add(path);
    }

    List<ActionPath> getExecutedPath() {
        return Collections.unmodifiableList(executedPath);
    }

    /**
     * Pushes the supplied nested-operation id onto this view's operation-nesting stack. While
     * the stack is non-empty {@link #qualifyActionPath(String)} qualifies an action's id as
     * {@code parent-op-id/.../child-step-id}. Each push must be paired with a matching
     * {@link #exitOperation()} call.
     *
     * @param operationId the nested-operation id to push; must be non-blank
     */
    void enterOperation(String operationId) {
        requireNotBlank(operationId, "Operation ID");
        operationStack.push(operationId);
    }

    /**
     * Pops the most recently pushed nested-operation id from this view's operation-nesting
     * stack.
     *
     * @throws TransfluxValidationException if the nesting stack is empty
     */
    void exitOperation() {
        if (operationStack.isEmpty()) {
            throw new TransfluxValidationException(
                "exitOperation() called with no matching enterOperation()");
        }
        operationStack.pop();
    }

    /**
     * Runs a bound action. This is the single execution path: every action reaches the runtime
     * through here, whether it was authored imperatively or declaratively, and whether it is a
     * member of a container, a branch or a transition's body.
     * <p>
     * The order is fixed and uniform:
     * <ol>
     *   <li>capture the action's compensation and push it onto the rollback stack, against the same
     *       context {@code execute} will see;</li>
     *   <li>record the action's id on the executed path;</li>
     *   <li>push the id onto the operation-nesting stack;</li>
     *   <li>execute;</li>
     *   <li>pop the nesting stack.</li>
     * </ol>
     * Capturing and recording <em>before</em> the nesting push puts both at the action's own
     * qualified path rather than one level beneath it. Recording before {@code execute} means an
     * action that throws still appears on the executed path - it did run - which keeps the
     * executed and compensated paths consistent with each other. Pushing the nesting stack for
     * every action means its members are qualified underneath it, so the reported tree matches the
     * tree that actually ran at every level.
     *
     * <p>What gets pushed is the action's whole compensation table rather than one callback, because
     * which rollback applies depends on a failure that has not happened yet - see
     * {@link BoundCompensationRouter}. Which entries the table carries is decided by
     * {@link #resolveRouter}.
     *
     * <p>With a mapper, {@code mapTo} produces the child context before the action starts and
     * {@link ContextMapper#mapFrom(Object, Object) mapFrom} folds child-side changes back into
     * the parent on successful return only.
     *
     * <p>Action listeners are notified from inside the nesting scope, so the payload's path is the
     * action's own. {@code mapFrom} runs only once this action's notifications are closed: a
     * failing {@code mapFrom} is the parent's failure, and the child did complete, so it must not
     * turn the child's completion into an error as well. A failure notifies this level and then
     * propagates, so every enclosing action reports the same throwable on its way out - the
     * exception is rethrown unchanged so the transition still reports what actually failed.
     *
     * @param bound the bound action to run; never {@code null}
     * @param mapper the mapper to apply at the boundary, or {@code null} for pass-through
     */
    void runAction(BoundAction<T, Object> bound, ContextMapper<Object, Object> mapper) {
        runAction(bound, mapper, null);
    }

    /**
     * Runs an action, checking that a supplied mapper produced a context the callee can accept.
     * <p>
     * The type is a parameter rather than something {@link BoundAction} carries because it belongs
     * to the registration, not to the action: a declared member resolves it at bind time. A branch
     * passes {@code null}, having been checked at submission.
     *
     * @param bound the bound action to run; never {@code null}
     * @param mapper the mapper to apply at the boundary, or {@code null} for pass-through
     * @param calleeContext the context the callee was registered against, or {@code null} to skip
     *                      the check
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    void runAction(BoundAction<T, Object> bound, ContextMapper<Object, Object> mapper,
                   Class<?> calleeContext) {
        Object active = getContext();
        Object child = mapper == null ? null : mapper.mapTo(active);
        // Before anything is recorded or captured, so a rejection is attributed the way a throwing
        // mapTo already is: the child never started.
        if (mapper != null) {
            requireMappedContextAccepted(bound.id(), calleeContext, child);
        }
        Object effective = mapper == null ? active : child;

        ActionPath path = qualifyActionPath(bound.id());
        pushCompensation(path, (BoundCompensationRouter) resolveRouter(bound, effective),
                         (C) effective);
        recordExecutedPath(path);
        enterOperation(bound.id());
        long startedNanos = System.nanoTime();
        try {
            // The mapping decision, not the mapped value: the child context is the host's and may
            // carry anything. Its type is what a reader needs to see the boundary was crossed.
            if (Loggers.EXECUTION_ACTION.isTraceEnabled()) {
                Loggers.EXECUTION_ACTION.trace("Action entered, path={}, context={}", path,
                                               mapper == null
                                                   ? "pass-through"
                                                   : "mapped:" + describeType(child));
            }
            stateMachine.notifyActionListeners(bound, ActionPhase.START, entity, effective, path,
                                               readOnly, null, null);
            // Restarted after START so the duration is the body's, not its listeners'.
            startedNanos = System.nanoTime();
            if (mapper == null) {
                ((Executable) bound.action()).execute(entity, active, this);
            } else {
                contextOverrideStack.push(child == null ? NULL_CONTEXT : child);
                try {
                    ((Executable) bound.action()).execute(entity, child, this);
                } finally {
                    contextOverrideStack.pop();
                }
            }
            stateMachine.notifyActionListeners(bound, ActionPhase.COMPLETE, entity, effective, path,
                                               readOnly, null, elapsedSince(startedNanos));
            Loggers.EXECUTION_ACTION.trace("Action completed, path={}", path);
        } catch (Exception | Error e) {
            // Every start is closed by a terminal notification - unless the JVM itself is suspect,
            // when nothing more is run on the failure's way out.
            if (ThrowingUtils.isFatal(e)) {
                throw e;
            }
            stateMachine.notifyActionListeners(bound, ActionPhase.ERROR, entity, effective, path,
                                               readOnly, e, elapsedSince(startedNanos));
            if (Loggers.EXECUTION_ACTION.isTraceEnabled()) {
                Loggers.EXECUTION_ACTION.trace("Action failed, path={}, errorType={}", path,
                                               e.getClass().getName());
            }
            throw e;
        } finally {
            exitOperation();
        }
        if (mapper != null) {
            mapper.mapFrom(active, child);
        }
    }

    /**
     * Picks the compensation table to push for one invocation, which is the single place the
     * precedence between the authoring channels is decided. The rule is one chain, not a switch
     * between channels: the rollback is the first of a matching route, the declared fallback, and
     * the action's own {@link Executable#compensation(Object, Object)} that answers for the
     * failure.
     *
     * <p>So the hook is consulted whenever nothing else answers <em>every</em> failure. A def that
     * declared a fallback suppresses it, since that fallback always answers; a def that declared
     * only routes does not, because a route that misses has said nothing about this failure and
     * must not veto on its behalf. The hook has to run here rather than at the drain: it is
     * documented to see the same references {@code execute} will, which is only true before
     * {@code execute} runs, and that also keeps rollback registration immune to an action that
     * fails partway through.
     *
     * @param bound the action about to run
     * @param effective the context it will run against - what the dynamic hook is handed
     *
     * @return the table to push, or {@code null} when nothing rolls this action back
     */
    private BoundCompensationRouter<T, Object> resolveRouter(BoundAction<T, Object> bound,
                                                             Object effective) {
        BoundCompensationRouter<T, Object> declared = bound.compensationRouter();
        if (declared != null && declared.fallback() != null) {
            return declared;
        }

        Compensation<? super T, Object> dynamic = bound.action().compensation(entity, effective);
        if (declared == null) {
            return dynamic == null ? null : BoundCompensationRouter.always(dynamic);
        }

        return declared.withFallback(dynamic);
    }

    /**
     * Hands one forked member to the executor and returns without waiting for it.
     * <p>
     * Everything the branch needs is produced here, on this thread, before the submission: the
     * context it will run against, and a view of its own carrying a copy of the nesting stack that
     * describes where it sits. That ordering is what the memory model rests on - every write this
     * method performs happens-before the branch starts, and nothing is shared afterwards.
     *
     * <p>Producing the context can fail, and when it does the failure is this transition's: the
     * host's {@code mapTo} or {@code fork} threw at a position this transition was executing, and
     * no branch exists yet to attribute it to. A refused <em>submission</em> is a different thing
     * and answers to the state machine's async-rejection policy instead.
     *
     * <p>What a mapper produced is checked here, against the context type the callee declared.
     * Unchecked, a mapper that produces the wrong type surfaces as a {@code ClassCastException} on
     * a worker thread, where it is swallowed into a branch warning and never reaches the caller.
     *
     * @param action the member to run on the branch
     * @param mapping the call site's context mapping
     * @param policy what a refused submission does, or {@code null} for the machine's default
     * @param calleeContext the context type the callee was declared for, or {@code null} to skip
     *                      the check
     */
    void submitBranch(BoundAction<T, Object> action, ResolvedContextMapping mapping,
                      AsyncRejectionPolicy policy, Class<?> calleeContext) {
        ActionPath path = qualifyActionPath(action.id());
        // Before the context is produced: host mapping or copying is wasted on a fork that is refused anyway.
        stateMachine.requireAsyncAccepted(stateMachine.policyFor(policy), path);

        Object active = getContext();
        Object branchContext = acquireBranchContext(active, mapping, action.id());
        if (calleeContext != null && !mapping.isPassThrough()) {
            requireMappedContextAccepted(action.id(), calleeContext, branchContext);
        }

        ExecutingTransitionImpl<T, Object> branch = branchView(branchContext);

        stateMachine.submitBranch(new AsyncBranchTask<>(stateMachine, branch, action, path), path,
                                  policy);

        // After the submit, not before: a refused branch reports itself, and a line claiming it was
        // submitted would then be followed by one saying it never started.
        if (Loggers.EXECUTION_ASYNC.isTraceEnabled()) {
            Loggers.EXECUTION_ASYNC.trace("Async branch submitted, path={}, context={}",
                                          path, describeAcquisition(active, branchContext, mapping));
        }
    }

    /**
     * Prepares one member of the transition's async actions to run detached: the context it runs
     * against, and a view of its own whose rollback stack starts empty. Called on the submitting
     * thread once the transition has committed, so every write here happens-before the member
     * starts and nothing is shared afterwards.
     *
     * @param member a top-level member of the async actions
     *
     * @return the prepared unit
     *
     * @throws TransfluxContextException if host code produced no context where one is needed, or
     *         one the callee cannot accept
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    AsyncActionsTask.Unit<T> asyncActionUnit(CompositeMember<T, ?> member) {
        String id = member.action().id();
        Object active = getContext();
        Object memberContext = acquireBranchContext(active, member.mapping(), id);
        if (member.calleeContext() != null && !member.mapping().isPassThrough()) {
            requireMappedContextAccepted(id, member.calleeContext(), memberContext);
        }

        ExecutingTransitionImpl<T, Object> view = branchView(memberContext);
        ActionPath path = view.qualifyActionPath(id);
        if (Loggers.EXECUTION_ASYNC.isTraceEnabled()) {
            Loggers.EXECUTION_ASYNC.trace("Async action prepared, path={}, context={}",
                                          path, describeAcquisition(active, memberContext, member.mapping()));
        }
        return new AsyncActionsTask.Unit<>(view, (BoundAction<T, Object>) (BoundAction) member.action(), path);
    }

    /**
     * Produces the context one branch runs against: the call site's mapper first, then the
     * context's own {@link ForkableContext#fork() fork}, then the enclosing reference.
     *
     * @param parent the context active at the fork site
     * @param mapping the call site's context mapping
     * @param actionId the forked member's id, for the failure message
     *
     * @return the branch's context
     *
     * @throws TransfluxContextException if {@code fork()} returns {@code null}
     */
    private Object acquireBranchContext(Object parent, ResolvedContextMapping mapping,
                                        String actionId) {
        if (!mapping.isPassThrough()) {
            return mapping.mapper().mapTo(parent);
        }

        if (parent instanceof ForkableContext<?> forkable) {
            Object forked = forkable.fork();
            if (forked == null) {
                throw new TransfluxContextException(actionId,
                    "ForkableContext returned null while forking action '" + actionId
                        + "' in transition '" + getId() + "'; fork() must produce a context");
            }
            return forked;
        }

        return parent;
    }

    /**
     * Builds the branch's own view, inheriting this one's nesting by copy.
     *
     * @param branchContext the context the branch runs against
     *
     * @return the branch's view
     */
    @SuppressWarnings("unchecked")
    private ExecutingTransitionImpl<T, Object> branchView(Object branchContext) {
        return new ExecutingTransitionImpl<>(stateMachine,
                                             (BoundTransition<T, Object>) boundTransition,
                                             entity, branchContext,
                                             new ArrayList<>(operationStack));
    }

    /**
     * Names how a branch got its context, for the submission trace - the decision, never the
     * value, since the context is the host's and may carry anything.
     *
     * @param parent the context active at the fork site
     * @param branchContext what the branch will run against
     * @param mapping the call site's context mapping
     *
     * @return {@code "mapped:<type>"}, {@code "forked"} or {@code "shared"}
     */
    private static String describeAcquisition(Object parent, Object branchContext,
                                              ResolvedContextMapping mapping) {
        if (!mapping.isPassThrough()) {
            return "mapped:" + describeType(branchContext);
        }
        return branchContext == parent ? "shared" : "forked";
    }

    /**
     * Refuses a mapped dispatch whose mapper produced something the callee cannot run against.
     * <p>
     * The mapper's own child type cannot be checked at build time - it is erased on an inline
     * lambda - so this is the first moment the two are comparable. Without it the mismatch
     * surfaces as a bare {@code ClassCastException} thrown from the callee's bridge method, naming
     * neither the action nor the boundary it crossed.
     * <p>
     * A {@code null} child is refused here, where the pass-through check lets a {@code null} caller
     * context through. The two nulls are not the same thing: there, the caller genuinely has no
     * context and the callee is the sort that does not need one; here, host code at this very call
     * site was asked to produce a context for a callee that declared it needs one, and returned
     * nothing. That is the same broken-host-code case {@code ForkableContext.fork()} already
     * refuses, and letting it past turns a nameable boundary failure into a
     * {@code NullPointerException} somewhere inside the callee.
     */
    private void requireMappedContextAccepted(String id, Class<?> calleeContext, Object child) {
        if (calleeContext == null || calleeContext == Object.class) {
            return;
        }
        if (child == null) {
            throw new TransfluxContextException(id,
                "Context type mismatch: action '" + id + "' is declared for context "
                    + calleeContext.getName() + ", but the mapper supplied at this call site"
                    + " produced null; a component that declares a context cannot be run without"
                    + " one");
        }
        if (calleeContext.isInstance(child)) {
            return;
        }
        throw new TransfluxContextException(id,
            "Context type mismatch: action '" + id + "' is declared for context "
                + calleeContext.getName() + ", but the mapper supplied at this call site produced a "
                + child.getClass().getName());
    }

    private static Duration elapsedSince(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos);
    }

    /**
     * Names a context by type for a trace line or message. {@code null} is a legitimate context - an
     * {@code Object.class} component dispatched from a {@code Void.class} caller receives one.
     */
    static String describeType(Object value) {
        return value == null ? "null" : value.getClass().getName();
    }

    private ActionPath qualifyActionPath(String localStepId) {
        requireNotBlank(localStepId, "Step ID");

        if (operationStack.isEmpty()) {
            return ActionPath.of(localStepId);
        }

        List<String> segments = new ArrayList<>(operationStack.size() + 1);
        Iterator<String> descending = operationStack.descendingIterator();
        while (descending.hasNext()) {
            segments.add(descending.next());
        }
        segments.add(localStepId);

        return new ActionPath(segments);
    }

    /**
     * Pushes an action's compensation table onto this view's LIFO rollback stack at the supplied
     * qualified path. A {@code null} router is a no-op; this lets callers forward the result of
     * resolving an action's compensation channels unconditionally without first checking it for
     * {@code null}.
     *
     * <p>The context is captured alongside the table and handed back at rollback time, so a
     * compensation registered behind a call-site mapper is compensated against the child context
     * its action ran on rather than the enclosing one.
     *
     * @param path the qualified path of the action the compensation rolls back; never {@code null}
     * @param router the action's compensation table; ignored when {@code null}
     * @param context the context the compensated action runs against; may be {@code null}
     */
    void pushCompensation(ActionPath path, BoundCompensationRouter<T, C> router, C context) {
        requireNotNull(path, "Action path");
        if (router == null) {
            return;
        }
        compensationStack.push(new BoundCompensation<>(path, router, context));
    }

    /**
     * Drains the rollback stack and returns its contents in pop order, i.e. reverse order of
     * registration (LIFO). The stack is empty when this method returns.
     *
     * @return an unmodifiable list of the popped compensations in LIFO order
     */
    List<BoundCompensation<T, C>> drainCompensationsLifo() {
        if (compensationStack.isEmpty()) {
            return Collections.emptyList();
        }

        List<BoundCompensation<T, C>> drained = new ArrayList<>(compensationStack.size());
        while (!compensationStack.isEmpty()) {
            drained.add(compensationStack.pop());
        }

        return Collections.unmodifiableList(drained);
    }
}
