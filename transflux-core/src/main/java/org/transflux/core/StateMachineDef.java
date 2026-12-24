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

import org.transflux.core.action.ActionListener;
import org.transflux.core.action.ActionListenerDef;
import org.transflux.core.action.ChoiceDef;
import org.transflux.core.action.OperationDef;
import org.transflux.core.action.Step;
import org.transflux.core.action.StepDef;
import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.logging.ExecutionLogging;
import org.transflux.core.state.StateApplier;
import org.transflux.core.state.StateDef;
import org.transflux.core.state.StateListener;
import org.transflux.core.state.StateListenerDef;
import org.transflux.core.state.StateResolver;
import org.transflux.core.transition.Transition;
import org.transflux.core.transition.TransitionDef;
import org.transflux.core.transition.TransitionListener;
import org.transflux.core.transition.TransitionListenerDef;
import org.transflux.core.transition.TransitionResult;
import org.transflux.core.trigger.DataTriggerDef;
import org.transflux.core.trigger.EventTriggerDef;
import org.transflux.core.trigger.ManualTriggerDef;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Builder interface for defining and constructing state machines.
 * <p>
 * {@code StateMachineDef} provides the main fluent API entry point for creating state machine
 * definitions in Transflux. It manages the configuration of entity types, metadata
 * (id, version), state resolvers, states, and transitions, providing
 * a declarative DSL for building complex state machines in a readable and maintainable way.
 *
 * <p>The state machine is not parameterized by a single context type. Each transition declares
 * its own context type, through {@code transition(id, source, target, Class<C>, configurer)}.
 * SM-level reusable components (steps, conditions, operations) are registered with an optional
 * explicit {@link Class} context tag via the typed overloads below.
 *
 * @param <T> the type of entity managed by the state machine being defined
 */
public interface StateMachineDef<T> {

    /**
     * Sets the optional state machine id. Used for diagnostics only; nothing resolves a state
     * machine by it, and a definition replacement does not compare it.
     *
     * @param id an identifier for this state machine
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> withId(String id);

    /**
     * Sets the optional state machine version. Used for diagnostics only.
     *
     * @param version version string
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> withVersion(String version);

    /**
     * Sets the {@link StateResolver} used to read the current state from an entity.
     *
     * @param stateResolver the resolver; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> withStateResolver(StateResolver<? super T> stateResolver);

    /**
     * Sets the optional {@link StateApplier} used to write the new state to an entity after
     * a successful transition.
     *
     * @param stateApplier the applier, or {@code null} to leave state-write to the host
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> withStateApplier(StateApplier<? super T> stateApplier);

    /**
     * Supplies the executor that async work runs on, in place of the one this state machine
     * would otherwise build for itself.
     * <p>
     * The executor stays the host's: {@link StateMachine#close()} leaves it running, because a
     * pool shared with the rest of an application is not the state machine's to shut down.
     *
     * <p>This and the {@code withAsyncPool} forms configure the same thing, so the later call
     * replaces the earlier one and logs a warning. A definition installed by
     * {@link StateMachine#replaceDefinition} brings its executor with it, unless it is the one in
     * force already.
     *
     * @param executor the executor to submit async work to; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code executor} is {@code null}
     */
    StateMachineDef<T> withAsyncExecutor(ExecutorService executor);

    /**
     * Sizes the pool this state machine builds for its async work - transitions' async actions and
     * async listeners. A definition declaring neither builds no pool, sized or not, and a supplied
     * executor takes the pool's place.
     * <p>
     * Unsized, the pool currently scales with {@link Runtime#availableProcessors()}: twice the
     * processors with a floor of four threads, and ten queue slots per thread. Those numbers are
     * the current choice rather than a contract, and the sizes a pool was actually built with are
     * logged when it is created.
     * <p>
     * Its threads are daemons, and it is shut down by {@link StateMachine#close()} - see the
     * overload below to change the first of those. A definition installed by
     * {@link StateMachine#replaceDefinition} sizing another pool has it built at the swap, and the
     * earlier one shut down; the same sizes keep the pool in force when it was built without a
     * thread factory too.
     *
     * @param threads the number of worker threads; must be positive
     * @param queueCapacity how many submissions may wait for a thread; must be positive
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is not positive
     */
    StateMachineDef<T> withAsyncPool(int threads, int queueCapacity);

    /**
     * {@link #withAsyncPool(int, int)} with control over how worker threads are created - naming,
     * priority, thread groups, or a context-propagating factory.
     * <p>
     * This is also where a host decides what JVM exit does to work in flight. The default factory
     * makes daemon threads, so a process that ends without {@link StateMachine#close()} takes any
     * running async work down with it; supplying non-daemon threads here makes the process wait for
     * them instead, at the cost of an exit that waits on an idle pool. The third option needs no
     * factory at all - register {@code close()} as a shutdown hook and it drains within its own
     * bounded window.
     * <p>
     * A replacement definition keeps the pool in force only when its sizes match and its factory
     * {@code equals} the one in force - the same instance, unless the factory's class defines
     * equality - so a host reloading definitions passes one factory instance to each of them.
     *
     * @param threads the number of worker threads; must be positive
     * @param queueCapacity how many submissions may wait for a thread; must be positive
     * @param threadFactory the factory to create worker threads with; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either count is not positive, or the factory is
     *         {@code null}
     */
    StateMachineDef<T> withAsyncPool(int threads, int queueCapacity, ThreadFactory threadFactory);

    /**
     * Sets the class loader the definition's expressions resolve type references - {@code T(...)}
     * - through, whichever thread evaluates them. When it is not set, the thread context class
     * loader current at {@code build()} or {@code replaceDefinition(...)} is used, or Transflux's
     * own loader when that is {@code null}.
     *
     * @param classLoader the class loader; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code classLoader} is {@code null}
     */
    StateMachineDef<T> withClassLoader(ClassLoader classLoader);

    /**
     * Sets what a bean reference - {@code @name} - in the definition's expressions resolves
     * through: the function is handed the name and returns the bean. A Spring host passes
     * {@code applicationContext::getBean}, any other a {@code Map::get}. Without one, an expression
     * naming a bean still parses, and fails when it is first evaluated; a name is not checked at
     * build.
     *
     * @param beanResolver the resolver; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code beanResolver} is {@code null}
     */
    StateMachineDef<T> withBeanResolver(Function<? super String, ?> beanResolver);

    /**
     * Sets what each execution's id - {@link Transition#getExecutionId()},
     * {@link TransitionResult#executionId()} - is drawn from. It is called once per execution, on the
     * calling thread, before the pre-conditions run, so a host can return its own request or trace
     * id from there. When it is not set, each execution gets {@link UUID#randomUUID()}. It
     * belongs to this definition: a replacement which sets none uses the random UUIDs.
     *
     * <p>A factory which throws an exception, or returns {@code null} or a blank id, fails the call
     * with a {@link TransfluxValidationException} before anything runs; an {@code Error} propagates.
     *
     * @param executionIdFactory the factory; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code executionIdFactory} is {@code null}
     */
    StateMachineDef<T> withExecutionIdFactory(Supplier<String> executionIdFactory);

    /**
     * Applies a component library: {@code library} registers into this definition through the DSL
     * itself, so it covers every kind a definition takes, and the chain continues. A library is a
     * method - a static {@code register(StateMachineDef<T>)}, or an instance method of an object
     * holding its collaborators. Ids it registers resolve at build, so a definition loaded from YAML
     * may already reference them.
     *
     * @param library the library; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code library} is {@code null}, or whatever the
     *         calls it makes throw
     */
    StateMachineDef<T> include(Consumer<? super StateMachineDef<T>> library);

    /**
     * Registers a step instance against this state machine under the given id, against
     * {@link Object}: it is handed whatever context the referencing site has, {@code null}
     * included. A step written against a context class registers through the typed form.
     *
     * @param id the step id
     * @param step the step instance; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank, {@code step}
     *         is {@code null}, or another step is already registered under {@code id}
     */
    StateMachineDef<T> step(String id, Step<? super T, Object> step);

    /**
     * Registers a step against this state machine via a lambda configurer, against
     * {@link Object}, as the instance form does. Inside the configurer the caller wires the step
     * source with {@code using(...)} and may attach action listeners. The configurer is the only
     * place the {@link StepDef} may be mutated; once it returns the reference is inert.
     *
     * @param id the step id
     * @param configurer the configurer that wires the step def; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null}/blank,
     *         {@code configurer} is {@code null}, or another step is already registered under
     *         {@code id}
     */
    StateMachineDef<T> step(String id, Consumer<StepDef<T, Object>> configurer);

    /**
     * Registers a step instance against this state machine under the given id, tagged with
     * the supplied context class.
     *
     * @param id the step id
     * @param contextType the step's declared context class
     * @param step the step instance
     * @param <C> the context class
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> step(String id, Class<C> contextType, Step<? super T, ? super C> step);

    /**
     * Registers a step against this state machine via a lambda configurer, tagged with the supplied
     * context class. Inside the configurer the caller wires the step source with {@code using(...)}
     * and may attach action listeners. The configurer is the only place the {@link StepDef} may be
     * mutated; once it returns the reference is inert.
     *
     * @param id the step id
     * @param contextType the step's declared context class
     * @param configurer the configurer that wires the step def
     * @param <C> the context class
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> step(String id, Class<C> contextType, Consumer<StepDef<T, C>> configurer);

    /**
     * Registers a condition instance against this state machine under the given id, against
     * {@link Object}, so any site may reference it. A condition written against a context class
     * registers through the typed form.
     *
     * @param id the condition id
     * @param condition the condition instance; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> condition(String id, Condition<? super T, Object> condition);

    /**
     * Registers an {@code (entity, context)} predicate as a condition under the given id, against
     * {@link Object}.
     *
     * @param id the condition id
     * @param predicate the predicate; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> condition(String id, BiPredicate<? super T, Object> predicate);

    /**
     * Convenience overload of {@link #condition(String, BiPredicate)} accepting an entity-only
     * {@link Predicate}; the context is ignored at evaluation time.
     *
     * @param id the condition id
     * @param predicate the entity predicate; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> condition(String id, Predicate<? super T> predicate);

    /**
     * Registers an expression as a condition under the given id.
     *
     * @param id the condition id
     * @param expression the expression; never {@code null}, and must parse
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> condition(String id, Expression expression);

    /**
     * Registers a condition instance against this state machine under the given id, tagged
     * with the supplied context class.
     *
     * @param id the condition id
     * @param contextType the condition's declared context class; never {@code null}
     * @param condition the condition instance; never {@code null}
     * @param <C> the context class
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> condition(String id, Class<C> contextType, Condition<? super T, ? super C> condition);

    /**
     * Registers an {@code (entity, context)} predicate as a condition under the given id,
     * tagged with the supplied context class.
     *
     * @param id the condition id
     * @param contextType the condition's declared context class; never {@code null}
     * @param predicate the predicate; never {@code null}
     * @param <C> the context class
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> condition(String id, Class<C> contextType, BiPredicate<? super T, ? super C> predicate);

    /**
     * Convenience overload of {@link #condition(String, Class, BiPredicate)}
     * accepting an entity-only {@link Predicate}; the context is ignored at evaluation time.
     *
     * @param id the condition id
     * @param contextType the condition's declared context class; never {@code null}
     * @param predicate the entity predicate; never {@code null}
     * @param <C> the context class
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> condition(String id, Class<C> contextType, Predicate<? super T> predicate);

    /**
     * Registers an expression as a condition under the given id, tagged with the supplied context
     * class.
     *
     * @param id the condition id
     * @param contextType the condition's declared context class; never {@code null}
     * @param expression the expression; never {@code null}, and must parse
     * @param <C> the context class
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> condition(String id, Class<C> contextType, Expression expression);

    /**
     * Registers a state listener under the given id, for any state to attach by id.
     * <p>
     * A registration claims the id and carries everything the listener is, {@code withAsync}
     * included; attaching claims nothing, so one registration serves any number of hooks and
     * everything declared on it holds at each. A state listener takes its context as
     * {@code Object}, so there is no typed form.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> stateListener(String id, StateListener<? super T> listener);

    /**
     * Registers a state listener declared through a configurer, for {@code withAsync}.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param configurer callback that declares the listener; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> stateListener(String id, Consumer<StateListenerDef<T>> configurer);

    /**
     * Registers a transition listener against the {@code Object} context, so it attaches to any
     * transition.
     * <p>
     * The listener is typed to {@code Object} rather than to a wildcard on purpose: a registration
     * carries the context it was written against, and that is what the build checks against every
     * owner attaching it. A listener that wants a narrower context registers through the typed
     * form instead.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> transitionListener(String id, TransitionListener<? super T, Object> listener);

    /**
     * Registers a transition listener written against a context class. The build checks it against
     * every transition it is attached to.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param contextType the context the listener was written against; never {@code null}
     * @param listener the listener instance; never {@code null}
     * @param <C> the listener's context type
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> transitionListener(String id, Class<C> contextType,
                                              TransitionListener<? super T, ? super C> listener);

    /**
     * Registers a transition listener declared through a configurer, against {@code Object}.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param configurer callback that declares the listener; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> transitionListener(String id, Consumer<TransitionListenerDef<T, Object>> configurer);

    /**
     * Registers a transition listener declared through a configurer, against a context class.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param contextType the context the listener was written against; never {@code null}
     * @param configurer callback that declares the listener; never {@code null}
     * @param <C> the listener's context type
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> transitionListener(String id, Class<C> contextType,
                                              Consumer<TransitionListenerDef<T, C>> configurer);

    /**
     * Registers an action listener against the {@code Object} context, so it attaches to any
     * action.
     * <p>
     * The listener is typed to {@code Object} rather than to a wildcard on purpose: a registration
     * carries the context it was written against, and that is what the build checks against every
     * owner attaching it. A listener that wants a narrower context registers through the typed
     * form instead.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> actionListener(String id, ActionListener<? super T, Object> listener);

    /**
     * Registers an action listener written against a context class. The build checks it against
     * every action it is attached to.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param contextType the context the listener was written against; never {@code null}
     * @param listener the listener instance; never {@code null}
     * @param <C> the listener's context type
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> actionListener(String id, Class<C> contextType,
                                          ActionListener<? super T, ? super C> listener);

    /**
     * Registers an action listener declared through a configurer, against {@code Object}.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param configurer callback that declares the listener; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> actionListener(String id, Consumer<ActionListenerDef<T, Object>> configurer);

    /**
     * Registers an action listener declared through a configurer, against a context class.
     *
     * @param id the listener id, unique among this state machine's registered listeners
     * @param contextType the context the listener was written against; never {@code null}
     * @param configurer callback that declares the listener; never {@code null}
     * @param <C> the listener's context type
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> actionListener(String id, Class<C> contextType,
                                          Consumer<ActionListenerDef<T, C>> configurer);

    /**
     * Registers a manual trigger with no pre-conditions against this state machine under the given
     * id, against the {@code Object} context so it attaches to any transition.
     *
     * @param id the trigger id; never {@code null} or blank, and unique among this state machine's triggers
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code id} is {@code null} or blank, or another trigger
     *         already claimed it
     */
    StateMachineDef<T> manualTrigger(String id);

    /**
     * Registers a manual trigger against this state machine under the given id, against the
     * {@code Object} context so it attaches to any transition.
     * <p>
     * A registration claims the id and carries everything the trigger is; a transition attaches it
     * by id through {@link TransitionDef#trigger(String)}, any number of times, and stays one
     * trigger. Registering one nothing attaches is not an error.
     *
     * @param id the trigger id; unique among this state machine's triggers
     * @param configurer callback that declares the trigger; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> manualTrigger(String id, Consumer<ManualTriggerDef<T, Object>> configurer);

    /**
     * Registers a manual trigger against this state machine under the given id, tagged with the
     * supplied context class. The build checks that context against every transition it is
     * attached to.
     *
     * @param id the trigger id; unique among this state machine's triggers
     * @param contextType the context class the trigger was written against; never {@code null}
     * @param configurer callback that declares the trigger; never {@code null}
     * @param <C> the trigger's context type
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> manualTrigger(String id, Class<C> contextType, Consumer<ManualTriggerDef<T, C>> configurer);

    /**
     * Registers an event trigger against this state machine under the given id, against the
     * {@code Object} context. The trigger builds the context of the transition it fires, so this
     * form attaches to a transition declaring {@code Object} or {@code Void}; one declaring another
     * context attaches a registration typed to it through
     * {@link #eventTrigger(String, Class, Consumer)}.
     * <p>
     * A registration claims the id and carries everything the trigger is; a transition attaches it
     * by id through {@link TransitionDef#trigger(String)}, any number of times, and stays one
     * trigger. Registering one nothing attaches is not an error.
     *
     * @param id the trigger id; unique among this state machine's triggers
     * @param configurer callback that declares the trigger; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> eventTrigger(String id, Consumer<EventTriggerDef<T, Object>> configurer);

    /**
     * Registers an event trigger against this state machine under the given id, tagged with the
     * supplied context class, which its mapping builds. The build checks that every transition
     * attaching it declares that context, a supertype of it, or {@code Object}.
     *
     * @param id the trigger id; unique among this state machine's triggers
     * @param contextType the context class the trigger was written against; never {@code null}
     * @param configurer callback that declares the trigger; never {@code null}
     * @param <C> the trigger's context type
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> eventTrigger(String id, Class<C> contextType, Consumer<EventTriggerDef<T, C>> configurer);

    /**
     * Registers a data trigger against this state machine under the given id, against the
     * {@code Object} context. The trigger builds the context of the transition it fires, so this
     * form attaches to a transition declaring {@code Object} or {@code Void}; one declaring another
     * context attaches a registration typed to it through
     * {@link #dataTrigger(String, Class, Consumer)}.
     * <p>
     * A registration claims the id and carries everything the trigger is; a transition attaches it
     * by id through {@link TransitionDef#trigger(String)}, any number of times, and stays one
     * trigger. Registering one nothing attaches is not an error.
     *
     * @param id the trigger id; unique among this state machine's triggers
     * @param configurer callback that declares the trigger; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> dataTrigger(String id, Consumer<DataTriggerDef<T, Object>> configurer);

    /**
     * Registers a data trigger against this state machine under the given id, tagged with the
     * supplied context class, which its mapping builds. The build checks that every transition
     * attaching it declares that context, a supertype of it, or {@code Object}.
     *
     * @param id the trigger id; unique among this state machine's triggers
     * @param contextType the context class the trigger was written against; never {@code null}
     * @param configurer callback that declares the trigger; never {@code null}
     * @param <C> the trigger's context type
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> dataTrigger(String id, Class<C> contextType, Consumer<DataTriggerDef<T, C>> configurer);

    /**
     * Registers an operation against this state machine under the given id, without a declared
     * context type. The def is typed against {@link Object}, which accepts any context.
     *
     * @param id the operation id
     * @param configurer callback that declares the operation's members; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> operation(String id, Consumer<OperationDef<T, Object>> configurer);

    /**
     * Registers an operation against this state machine under the given id, tagged with the
     * supplied context class. The configurer is invoked synchronously against a fresh def.
     *
     * @param id the operation id
     * @param contextType the operation's declared context class; never {@code null}
     * @param configurer callback that declares the operation's members; never {@code null}
     * @param <C> the operation's context type
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> operation(String id, Class<C> contextType, Consumer<OperationDef<T, C>> configurer);

    /**
     * Registers a choice against this state machine under the given id, without a declared
     * context type. The def is typed against {@link Object}, which accepts any context.
     *
     * @param id the choice's id
     * @param configurer callback that declares the branches; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> choice(String id, Consumer<ChoiceDef<T, Object>> configurer);

    /**
     * Registers a choice against this state machine under the given id, tagged with
     * the supplied context class. It shares one namespace with steps, operations and conditions,
     * and is referenced the same way any of them is - {@code run(id)} from a member position -
     * because which form an action was authored in is a property of its declaration rather than of
     * the call.
     *
     * @param id the choice's id
     * @param contextType the choice's declared context class; never {@code null}
     * @param configurer callback that declares the branches; never {@code null}
     * @param <C> the choice's context type
     *
     * @return this state machine def for chaining
     */
    <C> StateMachineDef<T> choice(String id, Class<C> contextType, Consumer<ChoiceDef<T, C>> configurer);

    /**
     * Declares a state on this state machine. The configurer is invoked synchronously against
     * a freshly-constructed {@link StateDef} carrying {@code stateId}; the def becomes inert
     * once the lambda returns.
     *
     * @param stateId the state ID; never {@code null} or blank
     * @param configurer callback that configures the state; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, {@code stateId}
     *         is blank, or another state with the same id has already been declared
     */
    StateMachineDef<T> state(String stateId, Consumer<StateDef<T>> configurer);

    /**
     * Declares a state that configures nothing beyond its id.
     *
     * @param stateId the state ID; never {@code null} or blank
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code stateId} is {@code null} or blank, or another
     *         state with the same id has already been declared
     */
    StateMachineDef<T> state(String stateId);

    /**
     * Declares a transition with pass-through ({@link Object}) context. The configurer is invoked
     * synchronously against a freshly-constructed {@link TransitionDef}; the def becomes inert once
     * the lambda returns. Both states must be declared by the time the state machine is built.
     *
     * @param transitionId the transition ID; never {@code null} or blank
     * @param sourceStateId the state the transition leaves
     * @param targetStateId the state the transition enters
     * @param configurer callback that configures the transition; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if any argument is {@code null} or blank, or another
     *         transition with the same id has already been declared
     */
    StateMachineDef<T> transition(String transitionId, String sourceStateId, String targetStateId,
                                  Consumer<TransitionDef<T, Object>> configurer);

    /**
     * Declares a transition carrying the supplied context type, as
     * {@link #transition(String, String, String, Consumer)} does.
     *
     * <p>A firing must supply a non-null instance of {@code contextType}. {@code Void.class} is the
     * exception: it declares that the transition takes no context, so a firing with a non-null one
     * is rejected instead.
     *
     * @param transitionId the transition ID; never {@code null} or blank
     * @param sourceStateId the state the transition leaves
     * @param targetStateId the state the transition enters
     * @param contextType the transition's context class
     * @param configurer callback that configures the transition; never {@code null}
     * @param <C> the transition context type
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if any argument is {@code null} or blank, or another
     *         transition with the same id has already been declared
     */
    <C> StateMachineDef<T> transition(String transitionId, String sourceStateId, String targetStateId,
                                      Class<C> contextType, Consumer<TransitionDef<T, C>> configurer);

    /**
     * Declares one transition leaving any of several states, with pass-through ({@link Object})
     * context. It is one transition - one id, one body, one set of conditions, triggers and
     * listeners - and an execution reports the state it actually left as its source.
     *
     * @param transitionId the transition ID; never {@code null} or blank
     * @param sourceStateIds the states the transition may leave; at least one, each once
     * @param targetStateId the state the transition enters
     * @param configurer callback that configures the transition; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if any argument is {@code null} or blank, the list is
     *         empty or names a state twice, or another transition with the same id has already
     *         been declared
     */
    StateMachineDef<T> transition(String transitionId, List<String> sourceStateIds, String targetStateId,
                                  Consumer<TransitionDef<T, Object>> configurer);

    /**
     * Declares one transition leaving any of several states, carrying the supplied context type,
     * as {@link #transition(String, List, String, Consumer)} and
     * {@link #transition(String, String, String, Class, Consumer)} describe.
     *
     * @param transitionId the transition ID; never {@code null} or blank
     * @param sourceStateIds the states the transition may leave; at least one, each once
     * @param targetStateId the state the transition enters
     * @param contextType the transition's context class
     * @param configurer callback that configures the transition; never {@code null}
     * @param <C> the transition context type
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if any argument is {@code null} or blank, the list is
     *         empty or names a state twice, or another transition with the same id has already
     *         been declared
     */
    <C> StateMachineDef<T> transition(String transitionId, List<String> sourceStateIds, String targetStateId,
                                      Class<C> contextType, Consumer<TransitionDef<T, C>> configurer);

    /**
     * {@link #withExecutionLogging(ExecutionLogging)} with {@link ExecutionLogging#defaults()}.
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if a hook already holds one of the listener ids
     */
    StateMachineDef<T> withExecutionLogging();

    /**
     * Writes an execution trace for every state, transition and action of this state machine by
     * attaching the three shipped logging listeners globally and synchronously.
     * <p>
     * They are declared in place under fixed ids, one per hook - the {@code *_LISTENER_ID}
     * constants on {@link ExecutionLogging}. Declaring this twice therefore fails on the ids. A trace of a few
     * owners only is the listeners attached to those owners instead, through
     * {@link ExecutionLogging#stateListener()} and its siblings.
     *
     * @param logging how the trace is written; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if {@code logging} is {@code null}, or a hook already
     *         holds one of the listener ids
     */
    StateMachineDef<T> withExecutionLogging(ExecutionLogging<? super T> logging);

    /**
     * Attaches a registered listener to the state-machine-wide onAnyStateEntry hook.
     * <p>
     * The id names a registered listener. A listener declared in place is referenced by nothing,
     * so one serving several hooks is registered, or declared at each. A registration typed to
     * anything but {@code Object} is refused here: a hook spanning every owner cannot promise one
     * context.
     *
     * @param listenerId the id of a registered listener
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateMachineDef<T> onAnyStateEntry(String listenerId);

    /**
     * Attaches a listener notified whenever an entity enters <b>any</b> state of this machine.
     *
     * <p>Global listeners run after the entered state's own entry listeners, in declaration
     * order.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    StateMachineDef<T> onAnyStateEntry(String listenerId, StateListener<? super T> listener);

    /**
     * Attaches a global entry listener declared through a configurer, for the cases where the
     * listener runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    StateMachineDef<T> onAnyStateEntry(String listenerId, Consumer<StateListenerDef<T>> configurer);

    /**
     * Attaches a registered listener to the state-machine-wide onAnyStateExit hook.
     * <p>
     * The id names a registered listener. A listener declared in place is referenced by nothing,
     * so one serving several hooks is registered, or declared at each. A registration typed to
     * anything but {@code Object} is refused here: a hook spanning every owner cannot promise one
     * context.
     *
     * @param listenerId the id of a registered listener
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateMachineDef<T> onAnyStateExit(String listenerId);

    /**
     * Attaches a listener notified whenever an entity leaves <b>any</b> state of this machine.
     *
     * <p>Global listeners run after the departed state's own exit listeners, in declaration
     * order.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    StateMachineDef<T> onAnyStateExit(String listenerId, StateListener<? super T> listener);

    /**
     * Attaches a global exit listener declared through a configurer, for the cases where the
     * listener runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    StateMachineDef<T> onAnyStateExit(String listenerId, Consumer<StateListenerDef<T>> configurer);

    /**
     * Attaches a registered listener to the state-machine-wide onAnyTransitionStart hook.
     * <p>
     * The id names a registered listener. A listener declared in place is referenced by nothing,
     * so one serving several hooks is registered, or declared at each. A registration typed to
     * anything but {@code Object} is refused here: a hook spanning every owner cannot promise one
     * context.
     *
     * @param listenerId the id of a registered listener
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateMachineDef<T> onAnyTransitionStart(String listenerId);

    /**
     * Attaches a listener notified when <b>any</b> transition of this machine starts.
     *
     * <p>Global listeners run after the starting transition's own start listeners, in declaration
     * order. Because
     * they span transitions carrying different context types, they receive the firing context as
     * {@link Object}.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    StateMachineDef<T> onAnyTransitionStart(String listenerId, TransitionListener<? super T, Object> listener);

    /**
     * Attaches a global start listener declared through a configurer, for the cases where the
     * listener runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    StateMachineDef<T> onAnyTransitionStart(String listenerId,
                                            Consumer<TransitionListenerDef<T, Object>> configurer);

    /**
     * Attaches a registered listener to the state-machine-wide onAnyTransitionComplete hook.
     * <p>
     * The id names a registered listener. A listener declared in place is referenced by nothing,
     * so one serving several hooks is registered, or declared at each. A registration typed to
     * anything but {@code Object} is refused here: a hook spanning every owner cannot promise one
     * context.
     *
     * @param listenerId the id of a registered listener
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateMachineDef<T> onAnyTransitionComplete(String listenerId);

    /**
     * Attaches a listener notified when <b>any</b> transition of this machine completes
     * successfully.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    StateMachineDef<T> onAnyTransitionComplete(String listenerId, TransitionListener<? super T, Object> listener);

    /**
     * Attaches a global completion listener declared through a configurer, for the cases where the
     * listener runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    StateMachineDef<T> onAnyTransitionComplete(String listenerId,
                                               Consumer<TransitionListenerDef<T, Object>> configurer);

    /**
     * Attaches a registered listener to the state-machine-wide onAnyTransitionError hook.
     * <p>
     * The id names a registered listener. A listener declared in place is referenced by nothing,
     * so one serving several hooks is registered, or declared at each. A registration typed to
     * anything but {@code Object} is refused here: a hook spanning every owner cannot promise one
     * context.
     *
     * @param listenerId the id of a registered listener
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateMachineDef<T> onAnyTransitionError(String listenerId);

    /**
     * Attaches a listener notified when <b>any</b> transition of this machine fails, once any
     * compensations it registered have run.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    StateMachineDef<T> onAnyTransitionError(String listenerId, TransitionListener<? super T, Object> listener);

    /**
     * Attaches a global error listener declared through a configurer, for the cases where the
     * listener runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    StateMachineDef<T> onAnyTransitionError(String listenerId,
                                            Consumer<TransitionListenerDef<T, Object>> configurer);

    /**
     * Attaches a registered listener to the state-machine-wide onAnyTransitionRejected hook.
     * <p>
     * The id names a registered listener. A listener declared in place is referenced by nothing,
     * so one serving several hooks is registered, or declared at each. A registration typed to
     * anything but {@code Object} is refused here: a hook spanning every owner cannot promise one
     * context.
     *
     * @param listenerId the id of a registered listener
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateMachineDef<T> onAnyTransitionRejected(String listenerId);

    /**
     * Attaches a listener notified when a pre-condition rejects <b>any</b> transition of this
     * machine, or throws. A rejected transition never started, so it notifies no start or error
     * hook.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    StateMachineDef<T> onAnyTransitionRejected(String listenerId, TransitionListener<? super T, Object> listener);

    /**
     * Attaches a global rejection listener declared through a configurer, for the cases where the
     * listener runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    StateMachineDef<T> onAnyTransitionRejected(String listenerId,
                                               Consumer<TransitionListenerDef<T, Object>> configurer);

    /**
     * Attaches a registered listener to the state-machine-wide onAnyActionStart hook.
     * <p>
     * The id names a registered listener. A listener declared in place is referenced by nothing,
     * so one serving several hooks is registered, or declared at each. A registration typed to
     * anything but {@code Object} is refused here: a hook spanning every owner cannot promise one
     * context.
     *
     * @param listenerId the id of a registered listener
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateMachineDef<T> onAnyActionStart(String listenerId);

    /**
     * Attaches a listener notified before <b>any</b> action of this machine runs — at every nesting
     * depth, and whichever form the action was authored in.
     *
     * <p>Global listeners run after the starting action's own start listeners, in declaration
     * order. Because
     * they span actions declared against different context types, they receive the context as
     * {@link Object}.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    StateMachineDef<T> onAnyActionStart(String listenerId, ActionListener<? super T, Object> listener);

    /**
     * Attaches a global action-start listener declared through a configurer, for the cases where
     * the listener runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    StateMachineDef<T> onAnyActionStart(String listenerId,
                                        Consumer<ActionListenerDef<T, Object>> configurer);

    /**
     * Attaches a registered listener to the state-machine-wide onAnyActionComplete hook.
     * <p>
     * The id names a registered listener. A listener declared in place is referenced by nothing,
     * so one serving several hooks is registered, or declared at each. A registration typed to
     * anything but {@code Object} is refused here: a hook spanning every owner cannot promise one
     * context.
     *
     * @param listenerId the id of a registered listener
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateMachineDef<T> onAnyActionComplete(String listenerId);

    /**
     * Attaches a listener notified when <b>any</b> action of this machine returns normally.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> onAnyActionComplete(String listenerId, ActionListener<? super T, Object> listener);

    /**
     * Attaches a global action-complete listener declared through a configurer.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> onAnyActionComplete(String listenerId,
                                           Consumer<ActionListenerDef<T, Object>> configurer);

    /**
     * Attaches a registered listener to the state-machine-wide onAnyActionError hook.
     * <p>
     * The id names a registered listener. A listener declared in place is referenced by nothing,
     * so one serving several hooks is registered, or declared at each. A registration typed to
     * anything but {@code Object} is refused here: a hook spanning every owner cannot promise one
     * context.
     *
     * @param listenerId the id of a registered listener
     *
     * @return this state machine def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateMachineDef<T> onAnyActionError(String listenerId);

    /**
     * Attaches a listener notified when <b>any</b> action of this machine fails.
     *
     * <p>A failure is reported at every enclosing level as it propagates outwards, so a container
     * whose member threw is notified as well, carrying the same throwable.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> onAnyActionError(String listenerId, ActionListener<? super T, Object> listener);

    /**
     * Attaches a global action-error listener declared through a configurer.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this state machine def for chaining
     */
    StateMachineDef<T> onAnyActionError(String listenerId,
                                        Consumer<ActionListenerDef<T, Object>> configurer);

    /**
     * Finalizes the definition and builds the runtime state machine.
     *
     * @return the built {@link StateMachine}
     *
     * @throws TransfluxValidationException if the definition is incomplete or inconsistent, or if
     *         no entity type was declared
     */
    StateMachine<T> build();
}
