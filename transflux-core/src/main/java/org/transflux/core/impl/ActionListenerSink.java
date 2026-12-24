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
import org.transflux.core.action.ActionListenerDef;
import org.transflux.core.action.ActionListener;
import org.transflux.core.action.ActionPhase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Storage and the declaring overloads behind one owner's action-listener hooks: an action def's
 * {@code on*} family, or the state machine's {@code onAnyAction*} one. Every owner delegates its
 * nine overloads here, so validation order, argument labels and the configurer guard are written
 * once.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context the owner's listeners receive; {@code Object} state-machine-wide
 * @param <D> the def interface every overload returns, for fluent chaining
 */
final class ActionListenerSink<T, C, D> {

    /** The action whose configurer guards every call, or {@code null} for the state machine, which has none. */
    private final ConfigurableDefImpl owner;
    private final D self;
    private final String hookPrefix;

    private final Map<ActionPhase, List<ListenerEntry<ActionListenerDefImpl<T, C>>>> hooks =
        new EnumMap<>(ActionPhase.class);

    private ActionListenerSink(ConfigurableDefImpl owner, D self, String hookPrefix) {
        this.owner = owner;
        this.self = self;
        this.hookPrefix = hookPrefix;
        for (ActionPhase phase : ActionPhase.values()) {
            hooks.put(phase, new ArrayList<>());
        }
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

    D instanceBased(ActionPhase phase, String listenerId, ActionListener<? super T, ? super C> listener) {
        requireActive(phase);
        requireNotBlank(listenerId, "Action listener ID");
        requireNotNull(listener, "Action listener");
        return store(phase, listenerId, l -> l.using(listener));
    }

    D reference(ActionPhase phase, String listenerId) {
        requireActive(phase);
        requireNotBlank(listenerId, "Action listener ID");
        ListenerEntry.attach(listFor(phase), ListenerEntry.reference(listenerId), ownerLabel(), hook(phase));
        return self;
    }

    D configured(ActionPhase phase, String listenerId, Consumer<ActionListenerDef<T, C>> configurer) {
        requireActive(phase);
        requireNotBlank(listenerId, "Action listener ID");
        requireNotNull(configurer, "Action listener configurer");
        return store(phase, listenerId, configurer);
    }

    /**
     * Returns one hook's entries, in declaration order.
     *
     * @param phase the hook to read
     *
     * @return an unmodifiable view of that hook's entries
     */
    List<ListenerEntry<ActionListenerDefImpl<T, C>>> forPhase(ActionPhase phase) {
        return Collections.unmodifiableList(listFor(phase));
    }

    /**
     * Resolves every collected def into its bound form.
     *
     * @param binder the build's resolver, which the references bind through
     *
     * @return the three hook lists, in declaration order
     */
    BoundActionListeners<T, C> buildBound(ListenerRegistrations<T> binder) {
        return new BoundActionListeners<>(binder.bindActions(listFor(ActionPhase.START)),
                                          binder.bindActions(listFor(ActionPhase.COMPLETE)),
                                          binder.bindActions(listFor(ActionPhase.ERROR)));
    }

    private D store(ActionPhase phase, String listenerId, Consumer<ActionListenerDef<T, C>> configurer) {
        ActionListenerDefImpl<T, C> listenerDef = ActionListenerDefImpl.inPlace(listenerId, owner);
        ConfigurableDefImpl.runConfigurer(listenerDef, configurer);
        ListenerEntry.attach(listFor(phase), ListenerEntry.declared(listenerId, listenerDef), ownerLabel(),
                             hook(phase));
        return self;
    }

    private List<ListenerEntry<ActionListenerDefImpl<T, C>>> listFor(ActionPhase phase) {
        return hooks.get(phase);
    }

    private void requireActive(ActionPhase phase) {
        if (owner != null) {
            owner.requireConfigurerActive(hook(phase));
        }
    }

    private String ownerLabel() {
        return owner == null ? StateMachineDefImpl.GLOBAL_OWNER : owner.positionLabel();
    }

    private String hook(ActionPhase phase) {
        return hookPrefix + switch (phase) {
            case START -> "Start";
            case COMPLETE -> "Complete";
            case ERROR -> "Error";
        };
    }
}
