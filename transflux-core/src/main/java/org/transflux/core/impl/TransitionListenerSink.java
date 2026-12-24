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
import org.transflux.core.transition.TransitionDef;
import org.transflux.core.transition.TransitionListener;
import org.transflux.core.transition.TransitionPhase;

/**
 * The hooks of a transition's {@code on*} family, or of the state machine's
 * {@code onAnyTransition*} one.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context the owner's listeners receive; {@code Object} state-machine-wide
 * @param <D> the def interface every overload returns, for fluent chaining
 */
final class TransitionListenerSink<T, C, D> extends ListenerSink<TransitionPhase, TransitionListenerDefImpl<T, C>, D> {

    private TransitionListenerSink(ConfigurableDefImpl owner, D self, String hookPrefix) {
        super(owner, self, hookPrefix, TransitionPhase.class, "Transition listener");
    }

    /**
     * Creates the sink behind one transition's hooks.
     *
     * @param transition the transition, which guards every call and is returned by every overload
     * @param <T> the entity type
     * @param <C> the transition's context type
     *
     * @return the sink
     */
    static <T, C> TransitionListenerSink<T, C, TransitionDef<T, C>> of(TransitionDefImpl<T, C> transition) {
        return new TransitionListenerSink<>(transition, transition, "on");
    }

    /**
     * Creates the sink behind the state machine's hooks, which no configurer guards.
     *
     * @param stateMachine the definition every overload returns
     * @param <T> the entity type
     *
     * @return the sink
     */
    static <T> TransitionListenerSink<T, Object, StateMachineDef<T>> global(StateMachineDef<T> stateMachine) {
        return new TransitionListenerSink<>(null, stateMachine, "onAnyTransition");
    }

    D instanceBased(TransitionPhase phase, String listenerId, TransitionListener<? super T, ? super C> listener) {
        return instanceBased(phase, listenerId, listener, l -> l.using(listener));
    }

    @Override
    TransitionListenerDefImpl<T, C> inPlace(String listenerId, ConfigurableDefImpl owner) {
        return TransitionListenerDefImpl.inPlace(listenerId, owner);
    }

    @Override
    String hookSuffix(TransitionPhase phase) {
        return switch (phase) {
            case START -> "Start";
            case COMPLETE -> "Complete";
            case ERROR -> "Error";
            case REJECTED -> "Rejected";
        };
    }
}
