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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Builder implementation class for defining states within a state machine definition.
 *
 * @param <T> the type of entity managed by the state machine
 */
class StateDefImpl<T> extends IdentifiedDefImpl implements StateDef<T> {

    private final StateMachineDefImpl<T> stateMachineDef;

    private final List<ListenerEntry<StateListenerDefImpl<T>>> entryListeners = new ArrayList<>();
    private final List<ListenerEntry<StateListenerDefImpl<T>>> exitListeners = new ArrayList<>();

    StateDefImpl(StateMachineDefImpl<T> smd, String id) {
        super(id, "state", "State ID");
        requireNotNull(smd, "State machine definition");

        this.stateMachineDef = smd;
    }

    @Override
    public StateDefImpl<T> onEntry(String listenerId, StateListener<? super T> listener) {
        requireConfigurerActive("onEntry");
        requireNotBlank(listenerId, "State listener ID");
        requireNotNull(listener, "State listener");
        declare(entryListeners, listenerId, "onEntry", l -> l.using(listener));
        return this;
    }

    @Override
    public StateDefImpl<T> onEntry(String listenerId, Consumer<StateListenerDef<T>> configurer) {
        requireConfigurerActive("onEntry");
        requireNotBlank(listenerId, "State listener ID");
        requireNotNull(configurer, "State listener configurer");
        declare(entryListeners, listenerId, "onEntry", configurer);
        return this;
    }

    @Override
    public StateDefImpl<T> onEntry(String listenerId) {
        requireConfigurerActive("onEntry");
        requireNotBlank(listenerId, "State listener ID");
        ListenerEntry.attach(entryListeners, ListenerEntry.reference(listenerId), defLabel(), "onEntry");
        return this;
    }

    @Override
    public StateDefImpl<T> onExit(String listenerId) {
        requireConfigurerActive("onExit");
        requireNotBlank(listenerId, "State listener ID");
        ListenerEntry.attach(exitListeners, ListenerEntry.reference(listenerId), defLabel(), "onExit");
        return this;
    }

    @Override
    public StateDefImpl<T> onExit(String listenerId, StateListener<? super T> listener) {
        requireConfigurerActive("onExit");
        requireNotBlank(listenerId, "State listener ID");
        requireNotNull(listener, "State listener");
        declare(exitListeners, listenerId, "onExit", l -> l.using(listener));
        return this;
    }

    @Override
    public StateDefImpl<T> onExit(String listenerId, Consumer<StateListenerDef<T>> configurer) {
        requireConfigurerActive("onExit");
        requireNotBlank(listenerId, "State listener ID");
        requireNotNull(configurer, "State listener configurer");
        declare(exitListeners, listenerId, "onExit", configurer);
        return this;
    }

    /**
     * Returns this state's entry listeners in declaration order.
     *
     * @return the live entry-listener list
     */
    List<ListenerEntry<StateListenerDefImpl<T>>> getEntryListeners() {
        return entryListeners;
    }

    /**
     * Returns this state's exit listeners in declaration order.
     *
     * @return the live exit-listener list
     */
    List<ListenerEntry<StateListenerDefImpl<T>>> getExitListeners() {
        return exitListeners;
    }

    private void declare(List<ListenerEntry<StateListenerDefImpl<T>>> listeners, String listenerId, String hook,
                         Consumer<StateListenerDef<T>> configurer) {
        StateListenerDefImpl<T> listenerDef = StateListenerDefImpl.inPlace(listenerId, this);
        ConfigurableDefImpl.runConfigurer(listenerDef, configurer);
        ListenerEntry.attach(listeners, ListenerEntry.declared(listenerId, listenerDef), defLabel(), hook);
    }

    @Override
    public String toString() {
        return "StateDef{" +
            "id='" + getId() + '\'' +
            ", stateMachineDef=" + stateMachineDef +
            '}';
    }
}
