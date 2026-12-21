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

package org.transflux.core.action;

import org.transflux.core.condition.Condition;

import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Def-side anchor for an action in any authoring form, carrying what a {@link Step} instance does
 * not: the framework-owned identity, the listeners, a declared compensation and a loop.
 * <p>
 * Two concrete sub-types exist, one per authoring form: {@link StepDef} declares an imperative
 * action (a Java body, supplied as an instance), and {@link OperationDef} declares a
 * declarative one (an ordered list of members, whose executable the framework synthesizes).
 * {@link ChoiceDef} is a declarative variant whose ordering rule is "first matching
 * branch" rather than "all, in order".
 *
 * <p>The {@code id} is mandatory. A registered action's is unique across the state machine; one
 * declared in place is a segment of its qualified path, unique among the actions under its parent.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 * @param <SELF> the concrete def type, returned from every setter
 */
public interface ActionDef<T, C, SELF extends ActionDef<T, C, SELF>> {

    /**
     * Returns the identifier of this action def.
     *
     * @return the action id; never {@code null} or blank
     */
    String getId();

    /**
     * Returns the context class this action requires.
     * <p>
     * The default implementation returns {@link Object} as a permissive sentinel meaning
     * "any context is acceptable"; concrete defs override this to expose the actual class
     * supplied at registration so call-site mappers and pass-through compatibility checks
     * can validate the parent-to-child boundary at build time.
     *
     * @return the action's context class; never {@code null}
     */
    @SuppressWarnings("unchecked")
    default Class<C> getContextType() {
        return (Class<C>) Object.class;
    }

    /**
     * Declares the {@link Compensation} that rolls this action's effects back, whatever the failure.
     * <p>
     * This is the second of the three authoring channels for a compensation. An imperative action can
     * return one per invocation from {@link Step#getCompensation(Object, Object)}; a declarative
     * container has no Java object to hang that on and declares one here instead. This one takes
     * precedence: a def that declares it here suppresses {@code getCompensation}, which is then not
     * consulted at all, since this answers every failure anyway.
     *
     * <p>Where {@link #forException(Class, Compensation)} routes are also declared, this is the
     * <em>fallback</em>:
     * the routes are tried first, in declaration order, and this runs only when none of them answers
     * for the failure. Its position on the chain does not matter, which is what the {@code with}
     * prefix promises everywhere else in this DSL - it sets a property rather than registering an
     * ordered hook.
     *
     * <p>The compensation is registered before the action runs, so an action that throws partway
     * through producing side effects still has its rollback on the stack. For a container that means
     * its compensation is registered before it dispatches anything, which has two consequences worth
     * expecting: the container's compensation is <em>additive</em> - its own and its members' all run,
     * members first - and it runs even when the first member fails immediately, before the container
     * itself did anything of its own.
     *
     * <p>At rollback the compensation receives the entity, the context the action ran against -
     * the mapped child context where the call site maps - and the failure being rolled back.
     *
     * <p>Calling this a second time replaces the prior declaration and logs a warning.
     *
     * @param compensation the compensation; never {@code null}
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if {@code compensation} is
     *         {@code null}, a route for {@code Throwable} - which leaves it nothing to answer - is
     *         declared, or if the configurer has already returned
     */
    SELF withCompensation(Compensation<? super T, ? super C> compensation);

    /**
     * Declares a compensation route: a rollback that applies to one kind of failure rather than to
     * every one.
     *
     * <pre>{@code
     * .withCompensation(new RefundCompensation())
     * .forException(GatewayTimeoutException.class, new ReconcileLaterCompensation())
     * }</pre>
     *
     * <p>Routes are tried in the order they are declared and the first whose exception type matches
     * wins - the same "first match" rule a Java {@code catch} chain obeys. A route matches
     * subclasses of its declared type, so a route declared after one for the same type or a
     * supertype could never match, and is rejected; so is a route for {@code Throwable} beside a
     * fallback, which it leaves nothing to answer. A compensation that has to tell failures of one
     * type apart receives the failure and branches on it.
     *
     * <p>Only one compensation ever runs for one action. The rollback is the first of these that
     * answers for the failure: a matching route, then the fallback declared by
     * {@link #withCompensation(Compensation)}, then whatever the action's own
     * {@link Step#getCompensation(Object, Object)} returned. So a matching route replaces the
     * fallback rather than running alongside it, and declaring routes does <em>not</em> suppress an
     * imperative action's own rollback - a route that misses has said nothing about this failure and
     * does not veto on its behalf. When nothing at all answers, this action is not rolled back and
     * does not appear on
     * {@link org.transflux.core.transition.TransitionResult#compensatedPath() the compensated
     * path}.
     *
     * <p>The failure a route is matched against is the one that ended the transition, which is the
     * same throwable every action on the rollback stack is matched against - not necessarily one
     * this action threw.
     *
     * <p>A {@link java.lang.Error} is a failure like any other here - it rolls the transition back
     * and is then rethrown to the caller - with one exception: after a
     * {@link java.lang.VirtualMachineError} nothing is rolled back at all, so a route declared for
     * one could never match and is rejected.
     *
     * @param exceptionType the failure type this route answers for; never {@code null}, and not a
     *                      {@code VirtualMachineError}
     * @param compensation the compensation this route runs; never {@code null}
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if an argument is
     *         {@code null}, {@code exceptionType} is a {@code VirtualMachineError}, a route for it
     *         or a supertype is already declared, it is {@code Throwable} and a fallback is
     *         declared, or if the configurer has already returned
     */
    SELF forException(Class<? extends Throwable> exceptionType,
                      Compensation<? super T, ? super C> compensation);

    /**
     * Makes this action a loop over a registered condition: the action runs again for as long as
     * the condition holds.
     * <p>
     * The condition is checked before each iteration, so the action may run zero times; a loop that
     * never runs still records its path on the executed path, once, with no listener notified and no
     * compensation captured. It reads what the action receives - the enclosing context for an action
     * declared in place, the action's own for a registered one - and that context is produced once
     * for the whole loop: a call-site mapping builds it before the first check and writes it back
     * after the loop ends, so a counter or a cursor in it advances from one iteration to the next.
     *
     * <p>Each iteration is a full invocation: its compensation is captured, its listeners notified
     * and its path recorded every time, so a path repeats on the executed and the compensated path
     * once per iteration. A failing iteration fails the transition at once; the loop does not retry.
     * The condition is the loop's own, so a condition that throws, or a loop stopped by
     * {@link #maxIterations(int)}, fails the action enclosing it rather than this one.
     *
     * <p>Calling any {@code repeatWhile} form a second time replaces the prior condition and logs a
     * warning.
     *
     * @param registeredConditionId the registered condition id
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if the id is {@code null} or
     *         blank, or if the configurer has already returned
     */
    SELF repeatWhile(String registeredConditionId);

    /**
     * Makes this action a loop over a SpEL expression, whose id is derived from the expression and
     * the action's position. See {@link #repeatWhile(String)} for how the loop runs.
     *
     * @param expression the SpEL expression
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if the expression is
     *         {@code null}, blank or cannot be parsed, or if the configurer has already returned
     */
    SELF repeatWhileExpression(String expression);

    /**
     * Makes this action a loop over a {@link Condition} declared in place. See
     * {@link #repeatWhile(String)} for how the loop runs.
     *
     * @param id the condition id
     * @param condition the condition
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if an argument is
     *         {@code null} or the id is blank, or if the configurer has already returned
     */
    SELF repeatWhile(String id, Condition<? super T, C> condition);

    /**
     * Makes this action a loop over a {@link BiPredicate} on {@code (entity, context)}. See
     * {@link #repeatWhile(String)} for how the loop runs.
     *
     * @param id the condition id
     * @param predicate the predicate
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if an argument is
     *         {@code null} or the id is blank, or if the configurer has already returned
     */
    SELF repeatWhile(String id, BiPredicate<? super T, C> predicate);

    /**
     * Makes this action a loop over a {@link Predicate} on the entity alone. See
     * {@link #repeatWhile(String)} for how the loop runs.
     *
     * @param id the condition id
     * @param predicate the entity predicate
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if an argument is
     *         {@code null} or the id is blank, or if the configurer has already returned
     */
    SELF repeatWhile(String id, Predicate<? super T> predicate);

    /**
     * Makes this action a loop over a SpEL expression under an explicit id. See
     * {@link #repeatWhile(String)} for how the loop runs.
     *
     * @param id the condition id
     * @param expression the SpEL expression
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if an argument is
     *         {@code null} or blank, the expression cannot be parsed, or if the configurer has
     *         already returned
     */
    SELF repeatWhile(String id, String expression);

    /**
     * Caps this action's loop at {@code limit} iterations. This is a guard, not a count: when the
     * loop condition still holds after the last permitted iteration, the transition fails with
     * {@link org.transflux.core.exception.TransfluxIterationLimitException}, so a loop that never
     * ends stops with its work reported as unfinished rather than silently.
     * <p>
     * It needs a loop: a limit on an action with no {@code repeatWhile} condition fails the build.
     * Calling this a second time replaces the prior limit and logs a warning.
     *
     * @param limit the most iterations the loop may run; at least 1
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if {@code limit} is below 1,
     *         or if the configurer has already returned
     */
    SELF maxIterations(int limit);

    /**
     * Attaches a registered listener to this action's onStart hook.
     * <p>
     * The id names a listener registered on the state machine. A listener declared in place is
     * referenced by nothing, so one serving several hooks is registered, or declared at each.
     * The listener rides on the action, so it fires at every call site that reaches it.
     *
     * @param listenerId the id of a registered action listener
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if the id is blank, or the hook
     *         already holds it
     */
    SELF onStart(String listenerId);

    /**
     * Attaches a listener notified before this action's body runs.
     * <p>
     * The listener belongs to the action, not to any one call site, so it fires at every invocation
     * - whether the action is attached to a transition, declared or referenced as a container
     * member, or reached through a choice branch.
     * Listeners attached here run before the state-machine-wide
     * {@code StateMachineDef.onAnyActionStart(...)} registrations, in declaration order within each
     * group.
     *
     * <p>Listeners observe and never gate: an exception thrown by one is logged and swallowed.
     *
     * @param listenerId the listener id, unique among this hook's listeners; never {@code null} or
     *                   blank
     * @param listener the listener; never {@code null}
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if either argument is
     *         {@code null}, the id is blank or the hook already holds it, or if the configurer has
     *         already returned
     */
    SELF onStart(String listenerId, ActionListener<? super T, C> listener);

    /**
     * Configurer form of {@link #onStart(String, ActionListener)}, for a listener that also runs
     * async.
     *
     * @param listenerId the listener id
     * @param configurer receives the listener def; must call {@code using(...)}
     *
     * @return this def for chaining
     */
    SELF onStart(String listenerId, Consumer<ActionListenerDef<T, C>> configurer);

    /**
     * Attaches a registered listener to this action's onComplete hook.
     * <p>
     * The id names a listener registered on the state machine. A listener declared in place is
     * referenced by nothing, so one serving several hooks is registered, or declared at each.
     * The listener rides on the action, so it fires at every call site that reaches it.
     *
     * @param listenerId the id of a registered action listener
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if the id is blank, or the hook
     *         already holds it
     */
    SELF onComplete(String listenerId);

    /**
     * Attaches a listener notified after this action's body returns normally.
     * <p>
     * This hook and {@link #onError(String, ActionListener)} partition the outcomes: exactly one of
     * them follows every start notification, so a completion listener never has to check whether
     * the action worked. Ordering and the observe-don't-gate rule match
     * {@link #onStart(String, ActionListener)}.
     *
     * @param listenerId the listener id
     * @param listener the listener
     *
     * @return this def for chaining
     */
    SELF onComplete(String listenerId, ActionListener<? super T, C> listener);

    /**
     * Configurer form of {@link #onComplete(String, ActionListener)}.
     *
     * @param listenerId the listener id
     * @param configurer receives the listener def; must call {@code using(...)}
     *
     * @return this def for chaining
     */
    SELF onComplete(String listenerId, Consumer<ActionListenerDef<T, C>> configurer);

    /**
     * Attaches a registered listener to this action's onError hook.
     * <p>
     * The id names a listener registered on the state machine. A listener declared in place is
     * referenced by nothing, so one serving several hooks is registered, or declared at each.
     * The listener rides on the action, so it fires at every call site that reaches it.
     *
     * @param listenerId the id of a registered action listener
     *
     * @return this def for chaining
     *
     * @throws org.transflux.core.exception.TransfluxValidationException if the id is blank, or the hook
     *         already holds it
     */
    SELF onError(String listenerId);

    /**
     * Attaches a listener notified when this action, or a member of it, throws.
     * <p>
     * A failure is reported at every enclosing level as it propagates outwards, so a container
     * whose member failed is notified too, with the same throwable. Ordering and the
     * observe-don't-gate rule match {@link #onStart(String, ActionListener)}.
     *
     * @param listenerId the listener id
     * @param listener the listener
     *
     * @return this def for chaining
     */
    SELF onError(String listenerId, ActionListener<? super T, C> listener);

    /**
     * Configurer form of {@link #onError(String, ActionListener)}.
     *
     * @param listenerId the listener id
     * @param configurer receives the listener def; must call {@code using(...)}
     *
     * @return this def for chaining
     */
    SELF onError(String listenerId, Consumer<ActionListenerDef<T, C>> configurer);

}
