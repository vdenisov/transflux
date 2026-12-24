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

import org.transflux.core.transition.TransitionPhase;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The state-machine-wide listener hooks, each in declaration order, behind which the
 * per-owner listeners of whichever state, transition or action is involved run first. A pass over
 * every hook iterates {@link #all()} rather than naming lists, so none is missed.
 * Transition and action hooks span owners of differing contexts and so are typed against
 * {@link Object}.
 *
 * @param <T> the entity type the surrounding state machine manages
 */
final class GlobalListenerHooks<T> {

    final List<ListenerEntry<StateListenerDefImpl<T>>> stateEntry = new ArrayList<>();
    final List<ListenerEntry<StateListenerDefImpl<T>>> stateExit = new ArrayList<>();
    private final Map<TransitionPhase, List<ListenerEntry<TransitionListenerDefImpl<T, Object>>>> transition =
        new EnumMap<>(TransitionPhase.class);
    final List<ListenerEntry<ActionListenerDefImpl<T, Object>>> actionStart = new ArrayList<>();
    final List<ListenerEntry<ActionListenerDefImpl<T, Object>>> actionComplete = new ArrayList<>();
    final List<ListenerEntry<ActionListenerDefImpl<T, Object>>> actionError = new ArrayList<>();

    private final List<List<? extends ListenerEntry<? extends ListenerDefImpl<?>>>> all;

    GlobalListenerHooks() {
        List<List<? extends ListenerEntry<? extends ListenerDefImpl<?>>>> hooks = new ArrayList<>();
        hooks.add(stateEntry);
        hooks.add(stateExit);
        for (TransitionPhase phase : TransitionPhase.values()) {
            List<ListenerEntry<TransitionListenerDefImpl<T, Object>>> hook = new ArrayList<>();
            transition.put(phase, hook);
            hooks.add(hook);
        }
        hooks.add(actionStart);
        hooks.add(actionComplete);
        hooks.add(actionError);
        this.all = List.copyOf(hooks);
    }

    /**
     * Returns the state-machine-wide transition hook for one phase.
     *
     * @param phase the hook
     *
     * @return the live list of that hook's entries
     */
    List<ListenerEntry<TransitionListenerDefImpl<T, Object>>> transition(TransitionPhase phase) {
        return transition.get(phase);
    }

    /**
     * Returns every hook, for a pass that treats every category alike.
     *
     * @return the hook lists, state hooks first, then transition, then action
     */
    List<List<? extends ListenerEntry<? extends ListenerDefImpl<?>>>> all() {
        return all;
    }
}
