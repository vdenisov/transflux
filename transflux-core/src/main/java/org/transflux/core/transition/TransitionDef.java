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

package org.transflux.core.transition;

import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxConditionException;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.action.ActionSequence;
import org.transflux.core.trigger.DataTriggerDef;
import org.transflux.core.trigger.EventTriggerDef;
import org.transflux.core.trigger.ManualTriggerDef;

import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Definition interface for transitions between states in a state machine.
 * <p>
 * TransitionDef configures one transition: its id, its source and target states, and the actions
 * it runs.
 *
 * <p>TransitionDef instances are created internally by the framework when transitions are
 * registered through the fluent API and should not be instantiated directly by client code.
 *
 * <p><b>The body.</b> A transition holds an ordered list of actions and runs them in order - the
 * same member grammar a declarative container and a choice's branch carry, declared once on
 * {@link ActionSequence} and inherited here. Declaration order is execution order, and a member
 * may be a reference or an action declared in place:
 *
 * <pre>{@code
 * .transition("activate", "pending", "active", ActivationCtx.class, t -> t
 *     .run("validate-payment-method")
 *     .step("activate", new ActivateSubscription())
 *     .operation("bill", op -> op
 *         .run("compute-total")
 *         .step("charge", new ChargeCustomer()))
 *     .asyncActions(tail -> tail
 *         .run("send-receipt")))
 * }</pre>
 *
 * <p>The body is synchronous. Work nothing waits for is the transition's async actions, a second
 * member list which starts once the transition has committed - see
 * {@link #asyncActions(Consumer)}. What a transition carries beyond the two lists is everything
 * <em>around</em> them - source and target states, pre- and post-conditions, triggers, the state
 * commit, and its own listeners.
 *
 * <p>The transition is not itself an action. It has no id in the action namespace, no compensation
 * of its own and no action listeners; a member's qualified path starts at the member. Rolling back
 * the body as a unit is a matter of declaring it as one - wrap the members in
 * {@code operation(...)} and put the compensation there.
 *
 * <p>Each method returns {@code TransitionDef<T, C>} so chained calls stay scoped to the
 * transition. The configurer forms grant temporary write access to the underlying def; it is not
 * exposed to the caller after the lambda returns, which keeps the member immutable from the moment
 * it is declared.
 *
 * <p><b>Attaching conditions.</b> Pre- and post-conditions are attached through the
 * {@code preCondition(...)} / {@code postCondition(...)} overloads. The single-argument
 * {@code preCondition(String registeredConditionId)} / {@code postCondition(...)} forms reference
 * a condition registered on the enclosing state machine through
 * {@link org.transflux.core.StateMachineDef#condition StateMachineDef.condition(...)}; the
 * remaining overloads declare a {@link Condition} instance, {@link Predicate} or {@link Expression}
 * in place, under an id; an expression may omit its id and is then named by its text.
 * Multiple calls accumulate; conditions are evaluated in declaration order, and the first
 * failure aborts the remainder of the corresponding list.
 *
 * <p><b>Attaching listeners.</b> {@code onStart(...)} / {@code onComplete(...)} /
 * {@code onError(...)} / {@code onRejected(...)} attach observers of this transition's execution,
 * each accepting a {@link TransitionListener} instance or a configurer, which may also declare it
 * async. Complete and error partition the outcomes: exactly one of them follows every start
 * notification, and neither occurs without one; a rejection by a pre-condition notifies the
 * rejected hook alone. Listeners observe only — an exception thrown by one is logged and
 * swallowed, and never affects the {@link TransitionResult}.
 *
 * @param <T> the entity type managed by the enclosing state machine
 * @param <C> the host-supplied context type carried through transition execution
 */
public interface TransitionDef<T, C>
    extends ActionSequence<T, C, TransitionDef<T, C>> {

    /**
     * Declares members which run after this transition has committed, on the state machine's
     * executor: after the post-conditions, the state commit and the synchronous listeners, and
     * only when the transition succeeded. They run on one worker in declaration order, each its
     * own unit of failure, and the transition's result reports none of them; see
     * {@link AsyncActionsDef}. When the executor refuses them by throwing, they run on the calling
     * thread before this transition returns; a host-supplied executor whose own rejection handler
     * discards work discards them silently. Calling this again appends.
     *
     * @param configurer declares the members; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code configurer} is {@code null}, or this def is
     *         used after its own configurer returned
     */
    TransitionDef<T, C> asyncActions(Consumer<AsyncActionsDef<T, C>> configurer);

    /**
     * Appends a pre-condition that references a condition already registered on the enclosing
     * state machine through {@link org.transflux.core.StateMachineDef#condition StateMachineDef.condition(...)}.
     *
     * @param registeredConditionId the registered condition id; never {@code null} or blank
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code registeredConditionId} is {@code null} or
     *         blank
     */
    TransitionDef<T, C> preCondition(String registeredConditionId);

    /**
     * Appends a pre-condition built from an expression, named by its text.
     *
     * @param expression the expression; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code expression} is {@code null} or cannot be parsed
     */
    TransitionDef<T, C> preCondition(Expression expression);

    /**
     * Appends a pre-condition built from a {@link Condition} instance under the given id.
     *
     * @param id the condition id; never {@code null} or blank
     * @param condition the condition instance; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code condition} is {@code null}
     */
    TransitionDef<T, C> preCondition(String id, Condition<? super T, ? super C> condition);

    /**
     * Appends a pre-condition built from a {@link BiPredicate} over {@code (entity, context)}
     * under the given id. The predicate is adapted into a {@link Condition} that ignores the
     * transition view.
     *
     * @param id the condition id; never {@code null} or blank
     * @param predicate the predicate; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code predicate} is {@code null}
     */
    TransitionDef<T, C> preCondition(String id, BiPredicate<? super T, ? super C> predicate);

    /**
     * Convenience overload of {@link #preCondition(String, BiPredicate)} accepting an
     * entity-only {@link Predicate}; the context is ignored at evaluation time.
     *
     * @param id the condition id; never {@code null} or blank
     * @param predicate the entity predicate; never {@code null}
     *
     * @return this transition def for chaining
     */
    TransitionDef<T, C> preCondition(String id, Predicate<? super T> predicate);

    /**
     * Appends a pre-condition built from an expression under the given id.
     *
     * @param id the condition id; never {@code null} or blank
     * @param expression the expression; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null} or blank, or
     *         {@code expression} is {@code null} or cannot be parsed
     */
    TransitionDef<T, C> preCondition(String id, Expression expression);

    /**
     * Appends a post-condition that references a condition already registered on the enclosing
     * state machine through {@link org.transflux.core.StateMachineDef#condition StateMachineDef.condition(...)}.
     *
     * @param registeredConditionId the registered condition id; never {@code null} or blank
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code registeredConditionId} is {@code null} or
     *         blank
     */
    TransitionDef<T, C> postCondition(String registeredConditionId);

    /**
     * Appends a post-condition built from an expression, named by its text.
     *
     * @param expression the expression; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code expression} is {@code null} or cannot be parsed
     */
    TransitionDef<T, C> postCondition(Expression expression);

    /**
     * Appends a post-condition built from a {@link Condition} instance under the given id.
     *
     * @param id the condition id; never {@code null} or blank
     * @param condition the condition instance; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code condition} is {@code null}
     */
    TransitionDef<T, C> postCondition(String id, Condition<? super T, ? super C> condition);

    /**
     * Appends a post-condition built from a {@link BiPredicate} over {@code (entity, context)}
     * under the given id. The predicate is adapted into a {@link Condition} that ignores the
     * transition view.
     *
     * @param id the condition id; never {@code null} or blank
     * @param predicate the predicate; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code predicate} is {@code null}
     */
    TransitionDef<T, C> postCondition(String id, BiPredicate<? super T, ? super C> predicate);

    /**
     * Convenience overload of {@link #postCondition(String, BiPredicate)} accepting an
     * entity-only {@link Predicate}; the context is ignored at evaluation time.
     *
     * @param id the condition id; never {@code null} or blank
     * @param predicate the entity predicate; never {@code null}
     *
     * @return this transition def for chaining
     */
    TransitionDef<T, C> postCondition(String id, Predicate<? super T> predicate);

    /**
     * Appends a post-condition built from an expression under the given id.
     *
     * @param id the condition id; never {@code null} or blank
     * @param expression the expression; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null} or blank, or
     *         {@code expression} is {@code null} or cannot be parsed
     */
    TransitionDef<T, C> postCondition(String id, Expression expression);

    /**
     * Attaches a trigger registered on the state machine to this transition.
     * <p>
     * Attaching claims no id, so the same registration may be attached to any number of
     * transitions and stays one trigger. The id must name a registration: a trigger declared in
     * place on another transition is visible to that transition alone, and naming one here is a
     * build error that says so. The build also checks the registration's context type against this
     * transition's, and rejects one trigger, whatever its kind, attached to two transitions leaving
     * the same state, which would leave nothing to choose between them.
     *
     * @param triggerId the id of a trigger registered on the state machine; never {@code null} or
     *                  blank
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code triggerId} is {@code null} or blank
     */
    TransitionDef<T, C> trigger(String triggerId);

    /**
     * Attaches a manual trigger to this transition under the given id, with no pre-conditions.
     * The trigger is invokable through {@code entity(e).fire(id)}.
     *
     * @param id the trigger id; never {@code null} or blank
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null} or blank
     */
    TransitionDef<T, C> manualTrigger(String id);

    /**
     * Attaches a manual trigger built through a fluent configurer. Use this form to set the
     * trigger's own pre-conditions.
     * <p>
     * The configurer is invoked synchronously against a freshly-constructed
     * {@link ManualTriggerDef} carrying the supplied {@code id}. The def is not exposed to the
     * caller after the lambda returns. When the trigger is invoked through
     * {@code entity(e).fire(id)}, the transition's own pre-conditions are evaluated first, then the
     * trigger's, in declaration order.
     *
     * @param id the trigger id; never {@code null} or blank
     * @param configurer the fluent configurer; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code configurer} is {@code null}
     */
    TransitionDef<T, C> manualTrigger(String id, Consumer<ManualTriggerDef<T, C>> configurer);

    /**
     * Attaches an event trigger built through a fluent configurer. Use this form to declare the
     * event id, an optional payload filter, and the mapping that builds this transition's context -
     * required when the transition declares one other than {@code Object} or {@code Void}.
     * <p>
     * The configurer is invoked synchronously against a freshly-constructed {@link EventTriggerDef}
     * carrying the supplied {@code id}; the def is not exposed to the caller after the lambda
     * returns. The event id is mandatory — declare it with {@code withEventId(...)} inside the
     * configurer.
     *
     * @param id the trigger id; never {@code null} or blank
     * @param configurer the fluent configurer; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code configurer} is {@code null}
     */
    TransitionDef<T, C> eventTrigger(String id, Consumer<EventTriggerDef<T, C>> configurer);

    /**
     * Attaches a data trigger built through a fluent configurer. The configurer must declare the
     * trigger's gate condition through {@code condition(...)}, and the mapping that builds this
     * transition's context where it declares one other than {@code Object} or {@code Void}.
     * <p>
     * The configurer is invoked synchronously against a freshly-constructed {@link DataTriggerDef}
     * carrying the supplied {@code id}; the def is not exposed to the caller after the lambda
     * returns. When the host calls {@code entity(e).processDataChange()}, the framework evaluates
     * each eligible data trigger's gate and fires the first whose condition holds.
     *
     * @param id the trigger id; never {@code null} or blank
     * @param configurer the fluent configurer; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank or
     *         {@code configurer} is {@code null}
     */
    TransitionDef<T, C> dataTrigger(String id, Consumer<DataTriggerDef<T, C>> configurer);

    /**
     * Attaches a registered listener to this transition's onStart hook.
     * <p>
     * The id names a listener registered on the state machine. A listener declared in place is
     * referenced by nothing, so one serving several hooks is registered, or declared at each.
     *
     * @param listenerId the id of a registered transition listener
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    TransitionDef<T, C> onStart(String listenerId);

    /**
     * Attaches a listener notified once this transition's pre-conditions have passed, before its
     * operation runs.
     *
     * <p>Listeners run in declaration order, ahead of any registered through
     * {@link org.transflux.core.StateMachineDef#onAnyTransitionStart(String, TransitionListener)}.
     * Every start notification is followed by exactly one of {@link #onComplete} or
     * {@link #onError}.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    TransitionDef<T, C> onStart(String listenerId, TransitionListener<? super T, ? super C> listener);

    /**
     * Attaches a start listener declared through a configurer, for the cases where the listener
     * runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    TransitionDef<T, C> onStart(String listenerId, Consumer<TransitionListenerDef<T, C>> configurer);

    /**
     * Attaches a registered listener to this transition's onComplete hook.
     * <p>
     * The id names a listener registered on the state machine. A listener declared in place is
     * referenced by nothing, so one serving several hooks is registered, or declared at each.
     *
     * @param listenerId the id of a registered transition listener
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    TransitionDef<T, C> onComplete(String listenerId);

    /**
     * Attaches a listener notified after this transition succeeds and its new state has been
     * committed.
     *
     * <p>Complete and error partition the outcomes, so a completion listener never has to check
     * whether the transition worked — a failed transition reaches {@link #onError} instead.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    TransitionDef<T, C> onComplete(String listenerId, TransitionListener<? super T, ? super C> listener);

    /**
     * Attaches a completion listener declared through a configurer, for the cases where the
     * listener runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    TransitionDef<T, C> onComplete(String listenerId, Consumer<TransitionListenerDef<T, C>> configurer);

    /**
     * Attaches a registered listener to this transition's onError hook.
     * <p>
     * The id names a listener registered on the state machine. A listener declared in place is
     * referenced by nothing, so one serving several hooks is registered, or declared at each.
     *
     * @param listenerId the id of a registered transition listener
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    TransitionDef<T, C> onError(String listenerId);

    /**
     * Attaches a listener notified after this transition fails, once any compensations it
     * registered have run.
     *
     * <p>The hook fires only for transitions that started: a rejection by a pre-condition reaches
     * {@link #onRejected} instead, because the transition never reached {@link #onStart}.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    TransitionDef<T, C> onError(String listenerId, TransitionListener<? super T, ? super C> listener);

    /**
     * Attaches an error listener declared through a configurer, for the cases where the listener
     * runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    TransitionDef<T, C> onError(String listenerId, Consumer<TransitionListenerDef<T, C>> configurer);

    /**
     * Attaches a registered listener to this transition's onRejected hook.
     * <p>
     * The id names a listener registered on the state machine. A listener declared in place is
     * referenced by nothing, so one serving several hooks is registered, or declared at each.
     *
     * @param listenerId the id of a registered transition listener
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    TransitionDef<T, C> onRejected(String listenerId);

    /**
     * Attaches a listener notified when a pre-condition - this transition's, or the firing
     * trigger's - rejects it or throws. Nothing ran, so the payload's result carries no executed
     * path, and its error is the {@link TransfluxConditionException} naming the condition, with
     * what the condition threw as its cause when it threw.
     *
     * <p>A rejection stands alone: neither {@link #onStart} nor {@link #onError} is notified for
     * it. A query such as {@code canExecute} notifies nothing.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    TransitionDef<T, C> onRejected(String listenerId, TransitionListener<? super T, ? super C> listener);

    /**
     * Attaches a rejection listener declared through a configurer, for the cases where the
     * listener runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this transition def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    TransitionDef<T, C> onRejected(String listenerId, Consumer<TransitionListenerDef<T, C>> configurer);

}
