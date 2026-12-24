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
import org.transflux.core.transition.TransitionListenerDef;
import org.transflux.core.transition.TransitionPhase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Storage and the declaring overloads behind one owner's transition-listener hooks: a transition's
 * {@code on*} family, or the state machine's {@code onAnyTransition*} one. Every owner delegates its
 * twelve overloads here, so validation order, argument labels and the configurer guard are written
 * once.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context the owner's listeners receive; {@code Object} state-machine-wide
 * @param <D> the def interface every overload returns, for fluent chaining
 */
final class TransitionListenerSink<T, C, D> {

    /** The transition whose configurer guards every call, or {@code null} for the state machine, which has none. */
    private final ConfigurableDefImpl owner;
    private final D self;
    private final String hookPrefix;
    private final Map<TransitionPhase, List<ListenerEntry<TransitionListenerDefImpl<T, C>>>> hooks =
        new EnumMap<>(TransitionPhase.class);

    private TransitionListenerSink(ConfigurableDefImpl owner, D self, String hookPrefix) {
        this.owner = owner;
        this.self = self;
        this.hookPrefix = hookPrefix;
        for (TransitionPhase phase : TransitionPhase.values()) {
            hooks.put(phase, new ArrayList<>());
        }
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

    D reference(TransitionPhase phase, String listenerId) {
        requireActive(phase);
        requireNotBlank(listenerId, "Transition listener ID");
        ListenerEntry.attach(hooks.get(phase), ListenerEntry.reference(listenerId), ownerLabel(), hook(phase));
        return self;
    }

    D instanceBased(TransitionPhase phase, String listenerId, TransitionListener<? super T, ? super C> listener) {
        requireActive(phase);
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(listener, "Transition listener");
        return declare(phase, listenerId, l -> l.using(listener));
    }

    D configured(TransitionPhase phase, String listenerId, Consumer<TransitionListenerDef<T, C>> configurer) {
        requireActive(phase);
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(configurer, "Transition listener configurer");
        return declare(phase, listenerId, configurer);
    }

    /**
     * Returns one hook's entries, in declaration order.
     *
     * @param phase the hook to read
     *
     * @return an unmodifiable view of that hook's entries
     */
    List<ListenerEntry<TransitionListenerDefImpl<T, C>>> forPhase(TransitionPhase phase) {
        return Collections.unmodifiableList(hooks.get(phase));
    }

    private D declare(TransitionPhase phase, String listenerId, Consumer<TransitionListenerDef<T, C>> configurer) {
        TransitionListenerDefImpl<T, C> listenerDef = TransitionListenerDefImpl.inPlace(listenerId, owner);
        ConfigurableDefImpl.runConfigurer(listenerDef, configurer);
        ListenerEntry.attach(hooks.get(phase), ListenerEntry.declared(listenerId, listenerDef), ownerLabel(),
                             hook(phase));
        return self;
    }

    private void requireActive(TransitionPhase phase) {
        if (owner != null) {
            owner.requireConfigurerActive(hook(phase));
        }
    }

    private String ownerLabel() {
        return owner == null ? StateMachineDefImpl.GLOBAL_OWNER : owner.positionLabel();
    }

    private String hook(TransitionPhase phase) {
        return hookPrefix + switch (phase) {
            case START -> "Start";
            case COMPLETE -> "Complete";
            case ERROR -> "Error";
            case REJECTED -> "Rejected";
        };
    }
}
