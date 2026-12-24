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
import org.transflux.core.state.StateListenerDef;
import org.transflux.core.state.StatePhase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Storage and the declaring overloads behind one owner's state-listener hooks: a state's
 * {@code onEntry} / {@code onExit} family, or the state machine's {@code onAnyState*} one. Every
 * owner delegates its six overloads here, so validation order, argument labels and the configurer
 * guard are written once.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <D> the def interface every overload returns, for fluent chaining
 */
final class StateListenerSink<T, D> {

    /** The state whose configurer guards every call, or {@code null} for the state machine, which has none. */
    private final ConfigurableDefImpl owner;
    private final D self;
    private final String hookPrefix;
    private final Map<StatePhase, List<ListenerEntry<StateListenerDefImpl<T>>>> hooks =
        new EnumMap<>(StatePhase.class);

    private StateListenerSink(ConfigurableDefImpl owner, D self, String hookPrefix) {
        this.owner = owner;
        this.self = self;
        this.hookPrefix = hookPrefix;
        for (StatePhase phase : StatePhase.values()) {
            hooks.put(phase, new ArrayList<>());
        }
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

    D reference(StatePhase phase, String listenerId) {
        requireActive(phase);
        requireNotBlank(listenerId, "State listener ID");
        ListenerEntry.attach(hooks.get(phase), ListenerEntry.reference(listenerId), ownerLabel(), hook(phase));
        return self;
    }

    D instanceBased(StatePhase phase, String listenerId, StateListener<? super T> listener) {
        requireActive(phase);
        requireNotBlank(listenerId, "State listener ID");
        requireNotNull(listener, "State listener");
        return declare(phase, listenerId, l -> l.using(listener));
    }

    D configured(StatePhase phase, String listenerId, Consumer<StateListenerDef<T>> configurer) {
        requireActive(phase);
        requireNotBlank(listenerId, "State listener ID");
        requireNotNull(configurer, "State listener configurer");
        return declare(phase, listenerId, configurer);
    }

    /**
     * Returns one hook's entries, in declaration order.
     *
     * @param phase the hook to read
     *
     * @return an unmodifiable view of that hook's entries
     */
    List<ListenerEntry<StateListenerDefImpl<T>>> forPhase(StatePhase phase) {
        return Collections.unmodifiableList(hooks.get(phase));
    }

    private D declare(StatePhase phase, String listenerId, Consumer<StateListenerDef<T>> configurer) {
        StateListenerDefImpl<T> listenerDef = StateListenerDefImpl.inPlace(listenerId, owner);
        ConfigurableDefImpl.runConfigurer(listenerDef, configurer);
        ListenerEntry.attach(hooks.get(phase), ListenerEntry.declared(listenerId, listenerDef), ownerLabel(),
                             hook(phase));
        return self;
    }

    private void requireActive(StatePhase phase) {
        if (owner != null) {
            owner.requireConfigurerActive(hook(phase));
        }
    }

    private String ownerLabel() {
        return owner == null ? StateMachineDefImpl.GLOBAL_OWNER : owner.positionLabel();
    }

    private String hook(StatePhase phase) {
        return hookPrefix + switch (phase) {
            case ENTRY -> "Entry";
            case EXIT -> "Exit";
        };
    }
}
