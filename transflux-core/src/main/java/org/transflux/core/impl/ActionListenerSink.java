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
import org.transflux.core.action.ActionDef;
import org.transflux.core.action.ActionListener;
import org.transflux.core.action.ActionPhase;

/**
 * The hooks of an action def's {@code on*} family, or of the state machine's {@code onAnyAction*}
 * one.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context the owner's listeners receive; {@code Object} state-machine-wide
 * @param <D> the def interface every overload returns, for fluent chaining
 */
final class ActionListenerSink<T, C, D> extends ListenerSink<ActionPhase, ActionListenerDefImpl<T, C>, D> {

    private ActionListenerSink(ConfigurableDefImpl owner, D self, String hookPrefix) {
        super(owner, self, hookPrefix, ActionPhase.class, "Action listener");
    }

    /**
     * Creates the sink behind one action def's hooks.
     *
     * @param action the def, which guards every call and is returned by every overload
     * @param <T> the entity type
     * @param <C> the action's context type
     * @param <D> the def interface every overload returns
     *
     * @return the sink
     */
    static <T, C, D extends ActionDef<T, C, D>> ActionListenerSink<T, C, D> of(ActionDefImpl<T, C, D> action) {
        return new ActionListenerSink<>(action, action.self(), "on");
    }

    /**
     * Creates the sink behind the state machine's hooks, which no configurer guards.
     *
     * @param stateMachine the definition every overload returns
     * @param <T> the entity type
     *
     * @return the sink
     */
    static <T> ActionListenerSink<T, Object, StateMachineDef<T>> global(StateMachineDef<T> stateMachine) {
        return new ActionListenerSink<>(null, stateMachine, "onAnyAction");
    }

    /**
     * Resolves every collected def into its bound form.
     *
     * @param binder the build's resolver, which the references bind through
     *
     * @return the three hook lists, in declaration order
     */
    BoundActionListeners<T, C> buildBound(ListenerRegistrations<T> binder) {
        return new BoundActionListeners<>(binder.bindActions(forPhase(ActionPhase.START)),
                                          binder.bindActions(forPhase(ActionPhase.COMPLETE)),
                                          binder.bindActions(forPhase(ActionPhase.ERROR)));
    }

    D instanceBased(ActionPhase phase, String listenerId, ActionListener<? super T, ? super C> listener) {
        return instanceBased(phase, listenerId, listener, l -> l.using(listener));
    }

    @Override
    ActionListenerDefImpl<T, C> inPlace(String listenerId, ConfigurableDefImpl owner) {
        return ActionListenerDefImpl.inPlace(listenerId, owner);
    }

    @Override
    String hookSuffix(ActionPhase phase) {
        return switch (phase) {
            case START -> "Start";
            case COMPLETE -> "Complete";
            case ERROR -> "Error";
        };
    }
}
