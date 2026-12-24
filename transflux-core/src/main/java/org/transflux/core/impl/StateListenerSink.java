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

import org.transflux.core.StateMachineDef;
import org.transflux.core.state.StateListener;
import org.transflux.core.state.StatePhase;

/**
 * The hooks of a state's {@code onEntry} / {@code onExit} family, or of the state machine's
 * {@code onAnyState*} one.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <D> the def interface every overload returns, for fluent chaining
 */
final class StateListenerSink<T, D> extends ListenerSink<StatePhase, StateListenerDefImpl<T>, D> {

    private StateListenerSink(ConfigurableDefImpl owner, D self, String hookPrefix) {
        super(owner, self, hookPrefix, StatePhase.class, "State listener");
    }

    /**
     * Creates the sink behind one state's hooks.
     *
     * @param state the state, which guards every call and is returned by every overload
     * @param <T> the entity type
     *
     * @return the sink
     */
    static <T> StateListenerSink<T, StateDefImpl<T>> of(StateDefImpl<T> state) {
        return new StateListenerSink<>(state, state, "on");
    }

    /**
     * Creates the sink behind the state machine's hooks, which no configurer guards.
     *
     * @param stateMachine the definition every overload returns
     * @param <T> the entity type
     *
     * @return the sink
     */
    static <T> StateListenerSink<T, StateMachineDef<T>> global(StateMachineDef<T> stateMachine) {
        return new StateListenerSink<>(null, stateMachine, "onAnyState");
    }

    D instanceBased(StatePhase phase, String listenerId, StateListener<? super T> listener) {
        return instanceBased(phase, listenerId, listener, l -> l.using(listener));
    }

    @Override
    StateListenerDefImpl<T> inPlace(String listenerId, ConfigurableDefImpl owner) {
        return StateListenerDefImpl.inPlace(listenerId, owner);
    }

    @Override
    String hookSuffix(StatePhase phase) {
        return switch (phase) {
            case ENTRY -> "Entry";
            case EXIT -> "Exit";
        };
    }
}
