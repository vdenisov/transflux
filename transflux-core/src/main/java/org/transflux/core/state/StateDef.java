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

package org.transflux.core.state;

import org.transflux.core.exception.TransfluxValidationException;

import java.util.function.Consumer;

/**
 * Builder interface for defining states within a state machine definition.
 * <p>
 * {@code StateDef} is configured through a lambda-configurer passed to
 * {@link org.transflux.core.StateMachineDef#state(String, Consumer)}. Inside the configurer body,
 * the user may attach entry and exit listeners ({@link #onEntry(String, StateListener)} /
 * {@link #onExit(String, StateListener)} and overloads). Transitions are declared on the state
 * machine, not on a state.
 *
 * <p>Once the configurer returns, the {@code StateDef} reference becomes inert: any subsequent
 * mutating call throws {@link TransfluxValidationException}. To declare another state or to
 * build the state machine, return from the lambda and continue on the enclosing
 * {@link org.transflux.core.StateMachineDef}.
 *
 * <p><b>Example usage:</b>
 * <pre>{@code
 * StateMachine<Order> orderSM = Transflux.defineStateMachine(Order.class)
 *     .withStateResolver(order -> order.getStatus().name())
 *     .state("pending")
 *     .state("processing")
 *     .state("shipped")
 *     .state("cancelled")
 *     .transition("start-processing", "pending", "processing", OrderContext.class, t -> {})
 *     .transition("cancel-order", "pending", "cancelled", CancelReason.class, t -> {})
 *     .transition("ship-order", "processing", "shipped", t -> {})
 *     .build();
 * }</pre>
 *
 * @param <T> the type of entity managed by the state machine
 */
public interface StateDef<T> {

    /**
     * Returns the state's identifier.
     *
     * @return the state ID
     */
    String getId();

    /**
     * Attaches a registered listener to this state's onEntry hook.
     * <p>
     * The id names a listener registered on the state machine. A listener declared in place is
     * referenced by nothing, so one serving several hooks is registered, or declared at each.
     *
     * @param listenerId the id of a registered state listener
     *
     * @return this state def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateDef<T> onEntry(String listenerId);

    /**
     * Attaches a listener notified when an entity enters this state.
     *
     * <p>Entry listeners fire after the transition has been committed, in declaration order,
     * ahead of any listener registered through
     * {@link org.transflux.core.StateMachineDef#onAnyStateEntry(String, StateListener)}.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this StateDef instance for chaining inside the configurer body
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    StateDef<T> onEntry(String listenerId, StateListener<? super T> listener);

    /**
     * Attaches an entry listener declared through a configurer, for the cases where the listener
     * runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this StateDef instance for chaining inside the configurer body
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    StateDef<T> onEntry(String listenerId, Consumer<StateListenerDef<T>> configurer);

    /**
     * Attaches a registered listener to this state's onExit hook.
     * <p>
     * The id names a listener registered on the state machine. A listener declared in place is
     * referenced by nothing, so one serving several hooks is registered, or declared at each.
     *
     * @param listenerId the id of a registered state listener
     *
     * @return this state def for chaining
     *
     * @throws TransfluxValidationException if the id is blank, or the hook already holds it
     */
    StateDef<T> onExit(String listenerId);

    /**
     * Attaches a listener notified when an entity leaves this state.
     *
     * <p>Exit listeners fire only for a transition that succeeded, once the new state is applied
     * and just before the target state's entry listeners. They run in declaration order, ahead of
     * any listener registered through
     * {@link org.transflux.core.StateMachineDef#onAnyStateExit(String, StateListener)}.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param listener the listener instance; never {@code null}
     *
     * @return this StateDef instance for chaining inside the configurer body
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         or the hook already holds the id
     */
    StateDef<T> onExit(String listenerId, StateListener<? super T> listener);

    /**
     * Attaches an exit listener declared through a configurer, for the cases where the listener
     * runs async.
     *
     * @param listenerId the listener id, unique among this hook's listeners
     * @param configurer callback that configures the listener; never {@code null}
     *
     * @return this StateDef instance for chaining inside the configurer body
     *
     * @throws TransfluxValidationException if either argument is {@code null}, the id is blank,
     *         the hook already holds the id, or the configurer declares no listener
     */
    StateDef<T> onExit(String listenerId, Consumer<StateListenerDef<T>> configurer);

}
