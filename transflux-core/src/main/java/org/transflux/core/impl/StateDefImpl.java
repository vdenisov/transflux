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

import org.transflux.core.state.StateDef;
import org.transflux.core.state.StateListener;
import org.transflux.core.state.StateListenerDef;
import org.transflux.core.state.StatePhase;

import java.util.List;
import java.util.function.Consumer;

/**
 * Builder implementation class for defining states within a state machine definition.
 *
 * @param <T> the type of entity managed by the state machine
 */
class StateDefImpl<T> extends IdentifiedDefImpl implements StateDef<T> {

    private final StateListenerSink<T, StateDefImpl<T>> listeners = StateListenerSink.of(this);

    StateDefImpl(String id) {
        super(id, "state", "State ID");
    }

    @Override
    public StateDefImpl<T> onEntry(String listenerId) {
        return listeners.reference(StatePhase.ENTRY, listenerId);
    }

    @Override
    public StateDefImpl<T> onEntry(String listenerId, StateListener<? super T> listener) {
        return listeners.instanceBased(StatePhase.ENTRY, listenerId, listener);
    }

    @Override
    public StateDefImpl<T> onEntry(String listenerId, Consumer<StateListenerDef<T>> configurer) {
        return listeners.configured(StatePhase.ENTRY, listenerId, configurer);
    }

    @Override
    public StateDefImpl<T> onExit(String listenerId) {
        return listeners.reference(StatePhase.EXIT, listenerId);
    }

    @Override
    public StateDefImpl<T> onExit(String listenerId, StateListener<? super T> listener) {
        return listeners.instanceBased(StatePhase.EXIT, listenerId, listener);
    }

    @Override
    public StateDefImpl<T> onExit(String listenerId, Consumer<StateListenerDef<T>> configurer) {
        return listeners.configured(StatePhase.EXIT, listenerId, configurer);
    }

    /**
     * Returns this state's listeners at one hook, in declaration order.
     *
     * @param phase the hook
     *
     * @return an unmodifiable view of that hook's entries
     */
    List<ListenerEntry<StateListenerDefImpl<T>>> getListeners(StatePhase phase) {
        return listeners.forPhase(phase);
    }
}
