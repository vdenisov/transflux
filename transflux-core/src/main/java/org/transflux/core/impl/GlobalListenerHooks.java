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
import org.transflux.core.action.ActionPhase;
import org.transflux.core.state.StatePhase;
import org.transflux.core.transition.TransitionPhase;

import java.util.ArrayList;
import java.util.List;

/**
 * The state-machine-wide listener hooks, one sink per category, each hook in declaration order,
 * behind which the per-owner listeners of whichever state, transition or action is involved run
 * first. A pass over every hook iterates {@link #all()} rather than naming lists, so none is missed.
 * Transition and action hooks span owners of differing contexts and so are typed against
 * {@link Object}.
 *
 * @param <T> the entity type the surrounding state machine manages
 */
final class GlobalListenerHooks<T> {

    final StateListenerSink<T, StateMachineDef<T>> stateSink;
    final TransitionListenerSink<T, Object, StateMachineDef<T>> transitionSink;
    final ActionListenerSink<T, Object, StateMachineDef<T>> actionSink;

    private final List<List<? extends ListenerEntry<? extends ListenerDefImpl<?>>>> all;

    /**
     * @param stateMachine the definition the sinks' overloads return
     */
    GlobalListenerHooks(StateMachineDef<T> stateMachine) {
        this.stateSink = StateListenerSink.global(stateMachine);
        this.transitionSink = TransitionListenerSink.global(stateMachine);
        this.actionSink = ActionListenerSink.global(stateMachine);
        List<List<? extends ListenerEntry<? extends ListenerDefImpl<?>>>> hooks = new ArrayList<>();
        for (StatePhase phase : StatePhase.values()) {
            hooks.add(stateSink.forPhase(phase));
        }
        for (TransitionPhase phase : TransitionPhase.values()) {
            hooks.add(transitionSink.forPhase(phase));
        }
        for (ActionPhase phase : ActionPhase.values()) {
            hooks.add(actionSink.forPhase(phase));
        }
        this.all = List.copyOf(hooks);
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
