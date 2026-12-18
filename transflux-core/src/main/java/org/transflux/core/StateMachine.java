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

package org.transflux.core;

import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.transition.ProcessResult;
import org.transflux.core.transition.Transition;
import org.transflux.core.transition.TransitionResult;
import org.transflux.core.trigger.Trigger;

import java.util.Collection;
import java.util.List;

/**
 * The central orchestrator that manages entity state transitions and coordinates all framework operations.
 * <p>
 * StateMachine is the core component of the Transflux framework that provides a standardized
 * approach to finite-state machine entities and associated transition workflows. It handles
 * the logic and execution of transitions themselves, including dependencies, sequencing,
 * error handling, and compensations during state changes.
 *
 * <p>The state machine itself is not parameterized by a context type. Each transition declares
 * its own context type via {@code transition(id, source, target, Class<C>, configurer)}; the host supplies the
 * firing-time context
 * to {@link EntityBinding#transitionTo(String, Object)} and the framework verifies the type
 * at the dispatch boundary.
 *
 * <p><b>Key Responsibilities:</b>
 * <ul>
 * <li>Maintain the state transition matrix definition</li>
 * <li>Validate transition requests against defined rules</li>
 * <li>Execute transition operations and manage their lifecycle</li>
 * <li>Evaluate pre- and post-conditions guarding a transition</li>
 * </ul>
 *
 * <p><b>Example usage:</b>
 * <pre>{@code
 * StateMachine<Subscription> subscriptionSM = Transflux.defineStateMachine(Subscription.class)
 *     .withStateResolver(subscription -> subscription.getStatus().name())
 *     .state("trial")
 *     .state("active")
 *     .state("expired")
 *     .state("cancelled")
 *     .transition("upgrade-transition", "trial", "active", t -> {})
 *     .transition("expire-transition", "trial", "expired", t -> {})
 *     .transition("cancel-transition", "active", "cancelled", t -> {})
 *     .build();
 * }</pre>
 *
 * @param <T> the type of entity managed by this state machine
 */
public interface StateMachine<T> extends AutoCloseable {

    /**
     * Releases what this state machine owns - which is a thread pool, and only when it built one
     * for itself.
     * <p>
     * A state machine whose definition never forks holds no resources, so closing it does nothing.
     * One that forks against a host-supplied executor leaves that executor running: it was never
     * this state machine's to shut down. Only a pool the framework built is shut down here, and
     * then gracefully - already-submitted branches are given a bounded chance to finish rather
     * than being interrupted mid-flight.
     *
     * <p>Closing more than once is harmless. Forking after a close is refused like any other
     * refused submission, so what happens is the declared
     * {@link org.transflux.core.action.AsyncRejectionPolicy}: the work is lost, or the transition
     * fails, or it runs on the calling thread. Either way the state machine keeps running
     * transitions.
     *
     * <p><b>JVM exit is a different matter, and this method does not govern it.</b> A pool the
     * framework builds uses daemon threads, so a host that never calls this and simply lets the
     * process end can have a branch killed where it stands - mid-compensation, if that is where it
     * was. The default favours the host who forgot: the alternative makes every exit wait on an
     * idle pool. A host that wants the process to wait for its branches supplies non-daemon threads
     * through {@link StateMachineDef#withAsyncPool(int, int, java.util.concurrent.ThreadFactory)},
     * and a host that wants this method called on the way out registers it as a shutdown hook.
     */
    @Override
    void close();

    /**
     * Returns the generation of the definition currently in force.
     * <p>
     * A built state machine starts at {@code 1}; every successful {@link #replaceDefinition} adds
     * exactly one. Generation numbers are monotonic per state machine and mean nothing across two
     * of them - they exist for a host's diagnostics, audit logs and metrics.
     *
     * @return the current generation; always positive
     */
    long generation();

    /**
     * Replaces the definition this state machine runs, atomically.
     * <p>
     * The new definition is validated and built in full before anything is swapped, so a rejection
     * leaves the state machine exactly as it was - same behaviour, same {@link #generation()}. Once
     * installed, every call that starts afterwards runs against the new definition; a transition
     * already in flight finishes against the one it started under, as does an
     * {@link EntityBinding} obtained before the swap.
     *
     * <p>The new definition must declare the same entity class - a subtype and a supertype are both
     * refused, since every call site already holding this state machine was compiled against one
     * entity type. Nothing else has to agree: id, version, states and transitions are all free to
     * differ.
     *
     * <p><b>What a replacement does not do.</b> It does not migrate entities sitting in states the
     * new definition removed or renamed - that is a host concern, exactly as it would be without
     * this library. It does not wait for or interrupt anything in flight, and it notifies no
     * listener. It also does not re-configure the executor: the first definition that needed one
     * configured it for this state machine's lifetime, and a later definition's
     * {@link StateMachineDef#withAsyncPool(int, int)} or
     * {@link StateMachineDef#withAsyncExecutor(java.util.concurrent.ExecutorService)} is reported
     * and ignored. A definition that needs an executor where none is running does get one.
     *
     * <p>A state machine that has been {@link #close() closed} refuses a replacement outright:
     * closing ends a handle's life, and a definition installed afterwards would have no executor to
     * run the async work it declares. Build another state machine instead.
     *
     * @param newDef the definition to install; never {@code null}
     *
     * @return the new generation number
     *
     * @throws TransfluxValidationException if the definition is invalid, declares a different
     *         entity type from the one in force, or this state machine has been closed
     */
    long replaceDefinition(StateMachineDef<T> newDef);

    /**
     * Returns the id this state machine's definition declared, if any.
     * <p>
     * The four metadata accessors are diagnostics: nothing resolves a state machine by them, and
     * they report whatever the definition in force declared - so a definition replacement carries
     * its own, and does not have to agree with what it replaced.
     *
     * @return the id, or {@code null} if the definition declared none
     */
    String getId();

    /**
     * Returns the version this state machine's definition declared, if any.
     *
     * @return the version, or {@code null} if the definition declared none
     */
    String getVersion();

    /**
     * Begins a fluent execution scope for the given entity. Preferred usage is
     * {@code stateMachine.entity(e).transitionTo("target", ctx)}.
     *
     * @param entity the entity to operate on
     *
     * @return an entity binding for chaining
     *
     * @throws TransfluxValidationException if {@code entity} is {@code null}
     */
    EntityBinding<T> entity(T entity);

    /**
     * Resolves and returns the current state ID of the given entity.
     * <p>
     * This method uses the configured state resolver to determine the entity's
     * current state identifier.
     *
     * @param entity the entity whose state to resolve
     *
     * @return the current state ID of the entity
     *
     * @throws TransfluxValidationException if the state cannot be resolved or is invalid
     */
    String resolveCurrentState(T entity);

    /**
     * Returns all triggers declared across this state machine's transitions.
     * <p>
     * Only triggers explicitly declared on transitions appear here; a transition with no declared
     * trigger is still directly invocable through {@link EntityBinding#transitionTo(String)} but
     * contributes nothing to the catalog.
     *
     * @return an unmodifiable collection of triggers; empty when none are declared
     */
    Collection<Trigger> getTriggers();

    /**
     * Returns the triggers of the given kind declared across this state machine's transitions.
     * <p>
     * The kind is matched by assignability, so passing a trigger subtype
     * ({@link org.transflux.core.trigger.ManualTrigger}, {@link org.transflux.core.trigger.EventTrigger},
     * {@link org.transflux.core.trigger.DataTrigger}) selects exactly the triggers of that kind, and
     * passing {@link Trigger} returns the whole catalog. The return type is narrowed to the
     * requested kind for type-safe iteration.
     *
     * @param kind the trigger kind to select; never {@code null}
     * @param <X> the requested trigger kind
     *
     * @return an unmodifiable collection of the matching triggers; empty when none are declared
     *
     * @throws TransfluxValidationException if {@code kind} is {@code null}
     */
    <X extends Trigger> Collection<X> getTriggers(Class<X> kind);

    /**
     * Returns the trigger registered under the given id.
     *
     * @param triggerId the trigger id; never {@code null} or blank
     *
     * @return the trigger
     *
     * @throws TransfluxValidationException if {@code triggerId} is {@code null}/blank or no
     *         trigger is registered under it
     */
    Trigger getTrigger(String triggerId);

    /**
     * Fluent execution scope returned by {@link StateMachine#entity(Object)}.
     *
     * @param <T> the entity type
     */
    interface EntityBinding<T> {
        /**
         * Executes the unique transition from the entity's current state to {@code targetStateId}
         * with no firing context, which only an untyped or {@code Void} transition accepts.
         *
         * @param targetStateId the ID of the target state
         *
         * @return the result of the transition execution
         *
         * @throws TransfluxValidationException if the transition declared a context type other than
         *         {@code Object} or {@code Void}
         */
        TransitionResult<T> transitionTo(String targetStateId);

        /**
         * Executes the named transition from the entity's current state to {@code targetStateId}
         * with no firing context, which only an untyped or {@code Void} transition accepts.
         *
         * @param targetStateId the ID of the target state
         * @param transitionId the ID of the specific transition to execute
         *
         * @return the result of the transition execution
         *
         * @throws TransfluxValidationException if the transition declared a context type other than
         *         {@code Object} or {@code Void}
         */
        TransitionResult<T> transitionTo(String targetStateId, String transitionId);

        /**
         * Executes the unique transition from the entity's current state to {@code targetStateId},
         * passing {@code context} through to the underlying operation. The transition must accept it:
         * one declared with a context type needs a non-null instance of that type, an untyped one
         * accepts anything, {@code null} included, and a {@code Void} one only {@code null}. A context
         * the transition does not accept throws {@link TransfluxValidationException}.
         *
         * <p><b>A {@code String} context does not reach this overload.</b> An argument whose static
         * type is {@code String} selects {@link #transitionTo(String, String)} and is read as a
         * transition id. Pass it as {@code (Object) context}, or name the transition through
         * {@link #transitionTo(String, String, Object)}.
         *
         * @param targetStateId the ID of the target state
         * @param context the fire-time context; {@code null} only where the transition accepts it
         *
         * @return the result of the transition execution
         */
        TransitionResult<T> transitionTo(String targetStateId, Object context);

        /**
         * Executes the named transition from the entity's current state to {@code targetStateId},
         * passing {@code context} through to the underlying operation. The transition must accept it:
         * one declared with a context type needs a non-null instance of that type, an untyped one
         * accepts anything, {@code null} included, and a {@code Void} one only {@code null}. A context
         * the transition does not accept throws {@link TransfluxValidationException}.
         *
         * @param targetStateId the ID of the target state
         * @param transitionId the ID of the specific transition to execute
         * @param context the fire-time context; {@code null} only where the transition accepts it
         *
         * @return the result of the transition execution
         */
        TransitionResult<T> transitionTo(String targetStateId, String transitionId, Object context);

        /**
         * Fires the manual trigger registered under {@code triggerId} with no firing context, which
         * only an untyped or {@code Void} transition accepts.
         * <p>
         * The trigger determines its own transition, so no target state is supplied. The entity
         * must be in that transition's source state. The transition's own pre-conditions are
         * evaluated first, then the trigger's, in declaration order.
         *
         * @param triggerId the trigger id; never {@code null} or blank
         *
         * @return the result of the transition execution
         *
         * @throws TransfluxValidationException if {@code triggerId} is {@code null}/blank, no
         *         trigger is registered under it, the entity is not in the trigger's source state,
         *         or the trigger's transition declared a context type other than {@code Object} or
         *         {@code Void}
         */
        TransitionResult<T> fire(String triggerId);

        /**
         * Fires the manual trigger registered under {@code triggerId}, passing {@code context}
         * through to the underlying operation. The transition must accept it, as for
         * {@link #transitionTo(String, Object)}.
         *
         * @param triggerId the trigger id; never {@code null} or blank
         * @param context the fire-time context; {@code null} only where the transition accepts it
         *
         * @return the result of the transition execution
         *
         * @throws TransfluxValidationException if {@code triggerId} is {@code null}/blank, no
         *         trigger is registered under it, the entity is not in the trigger's source state,
         *         or the context type does not match
         */
        TransitionResult<T> fire(String triggerId, Object context);

        /**
         * Processes a host-published event against the entity's eligible event triggers, with no
         * firing context.
         * <p>
         * Among the event triggers on transitions leaving the entity's current state, those whose
         * declared event id equals {@code eventId} are evaluated in declaration order; the first
         * whose filter holds fires its transition. {@code eventData} is the event payload — it is
         * exposed to filters (as {@code #event} in SpEL forms) but is <b>not</b> passed to the
         * transition as its context. A trigger whose transition declared a context type other than
         * {@code Object} or {@code Void} is passed over, since no context is supplied.
         *
         * @param eventId the published event id; never {@code null} or blank
         * @param eventData the event payload; may be {@code null}
         *
         * @return the outcome — a fired transition's result, or a not-fired marker when nothing matched
         *
         * @throws TransfluxValidationException if {@code eventId} is {@code null} or blank
         */
        ProcessResult<T> processEvent(String eventId, Object eventData);

        /**
         * Processes a host-published event against the entity's eligible event triggers, passing
         * {@code context} through to the fired transition's operation. A trigger whose transition
         * would not accept {@code context} - see
         * {@link #transitionTo(String, Object)} - is passed over, and the scan goes on.
         *
         * @param eventId the published event id; never {@code null} or blank
         * @param eventData the event payload; may be {@code null}
         * @param context the fire-time context; {@code null} only where the transition accepts it
         *
         * @return the outcome — a fired transition's result, or a not-fired marker when nothing matched
         *
         * @throws TransfluxValidationException if {@code eventId} is {@code null} or blank
         */
        ProcessResult<T> processEvent(String eventId, Object eventData, Object context);

        /**
         * Re-evaluates the entity's eligible data triggers, with no firing context.
         * <p>
         * Among the data triggers on transitions leaving the entity's current state, each gate is
         * evaluated in declaration order; the first whose gate holds fires its transition. The
         * library does not watch fields or evaluate in the background — re-evaluation happens only
         * on this explicit call. A trigger whose transition declared a context type other than
         * {@code Object} or {@code Void} is passed over, since no context is supplied.
         *
         * @return the outcome — a fired transition's result, or a not-fired marker when nothing matched
         */
        ProcessResult<T> processDataChange();

        /**
         * Re-evaluates the entity's eligible data triggers, passing {@code context} through to both
         * gate evaluation (as {@code #context} in SpEL forms) and the fired transition's operation.
         * A trigger whose transition would not accept {@code context} - see
         * {@link #transitionTo(String, Object)} - is passed over, and the scan goes on.
         *
         * @param context the fire-time context; {@code null} only where the transition accepts it
         *
         * @return the outcome — a fired transition's result, or a not-fired marker when nothing matched
         */
        ProcessResult<T> processDataChange(Object context);

        /**
         * Reports whether {@link #transitionTo(String)} would start, with no firing context.
         *
         * @param targetStateId the ID of the target state
         *
         * @return whether the transition would start
         *
         * @throws TransfluxValidationException if {@code targetStateId} is not a declared state,
         *         or several transitions lead there from the current state
         *
         * @see #canTransitionTo(String, Object)
         */
        boolean canTransitionTo(String targetStateId);

        /**
         * Reports whether {@link #transitionTo(String, Object)} would start: a transition leads
         * from the entity's current state to {@code targetStateId}, it accepts {@code context}, and
         * its pre-conditions hold. Nothing is executed and no listener is notified; the
         * pre-conditions receive the read-only transition, and one that throws propagates.
         *
         * @param targetStateId the ID of the target state
         * @param context the fire-time context; {@code null} only where the transition accepts it
         *
         * @return whether the transition would start
         *
         * @throws TransfluxValidationException if {@code targetStateId} is not a declared state,
         *         or several transitions lead there from the current state
         */
        boolean canTransitionTo(String targetStateId, Object context);

        /**
         * Reports whether {@link #fire(String)} would start a transition, with no firing context.
         *
         * @param triggerId the trigger id; never {@code null} or blank
         *
         * @return whether the trigger's transition would start
         *
         * @throws TransfluxValidationException if {@code triggerId} is {@code null}/blank, no
         *         trigger is registered under it, or it names an event or data trigger
         *
         * @see #canFire(String, Object)
         */
        boolean canFire(String triggerId);

        /**
         * Reports whether {@link #fire(String, Object)} would start a transition: the manual
         * trigger sits on a transition leaving the entity's current state, that transition accepts
         * {@code context}, and its pre-conditions and then the trigger's hold. Nothing is executed
         * and no listener is notified; the pre-conditions receive the read-only transition, and one
         * that throws propagates.
         *
         * @param triggerId the trigger id; never {@code null} or blank
         * @param context the fire-time context; {@code null} only where the transition accepts it
         *
         * @return whether the trigger's transition would start
         *
         * @throws TransfluxValidationException if {@code triggerId} is {@code null}/blank, no
         *         trigger is registered under it, or it names an event or data trigger
         */
        boolean canFire(String triggerId, Object context);

        /**
         * Returns the transitions {@link #transitionTo(String, String)} would start, with no firing
         * context.
         *
         * @return the startable transitions in declaration order; empty when there are none
         *
         * @see #availableTransitions(Object)
         */
        List<Transition> availableTransitions();

        /**
         * Returns the transitions leaving the entity's current state which would start with
         * {@code context}: those which accept it and whose own pre-conditions hold. A trigger's
         * pre-conditions are not consulted, since a transition is directly invocable whatever
         * triggers it carries; ask {@link #canFire(String, Object)} for those. Nothing is executed
         * and no listener is notified.
         *
         * @param context the fire-time context; may be {@code null}
         *
         * @return the startable transitions in declaration order; empty when there are none
         */
        List<Transition> availableTransitions(Object context);
    }
}
