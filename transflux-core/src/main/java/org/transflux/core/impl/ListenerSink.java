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

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Storage and the declaring overloads behind one owner's listener hooks of one category, keyed by
 * phase. An owner - a state, a transition, an action, or the state machine for its {@code onAny*}
 * hooks - delegates every hook overload here, so validation order, argument labels and the
 * configurer guard are written once for all three categories.
 *
 * @param <P> the category's phase, one hook per constant
 * @param <L> the category's listener def
 * @param <D> the def interface every overload returns, for fluent chaining
 */
sealed abstract class ListenerSink<P extends Enum<P>, L extends ListenerDefImpl<L>, D>
    permits StateListenerSink, TransitionListenerSink, ActionListenerSink {

    /** The def whose configurer guards every call, or {@code null} for the state machine, which has none. */
    private final ConfigurableDefImpl owner;
    private final D self;
    private final String hookPrefix;
    private final String noun;
    private final Map<P, List<ListenerEntry<L>>> hooks;

    /**
     * @param owner the def whose configurer guards every call, or {@code null} for the state machine
     * @param self the value every overload returns
     * @param hookPrefix the hooks' DSL name before the phase, such as {@code on} or {@code onAnyState}
     * @param phases the category's phase enum
     * @param noun the category's listener, such as {@code State listener}, which labels a rejected argument
     */
    ListenerSink(ConfigurableDefImpl owner, D self, String hookPrefix, Class<P> phases, String noun) {
        this.owner = owner;
        this.self = self;
        this.hookPrefix = hookPrefix;
        this.noun = noun;
        this.hooks = new EnumMap<>(phases);
        for (P phase : phases.getEnumConstants()) {
            hooks.put(phase, new ArrayList<>());
        }
    }

    /**
     * Declares the category's listener def for one id, with its owner's position as its parent.
     *
     * @param listenerId the listener id
     * @param owner the def whose hook declares it, or {@code null} for a state-machine-wide hook
     *
     * @return the def, its configurer not yet run
     */
    abstract L inPlace(String listenerId, ConfigurableDefImpl owner);

    /**
     * Returns the hook's DSL name after the prefix, such as {@code Start} for {@code onStart}.
     *
     * @param phase the hook
     *
     * @return the suffix
     */
    abstract String hookSuffix(P phase);

    final D reference(P phase, String listenerId) {
        requireActive(phase);
        requireNotBlank(listenerId, noun + " ID");
        ListenerEntry.attach(hooks.get(phase), ListenerEntry.reference(listenerId), ownerLabel(), hook(phase));
        return self;
    }

    final D configured(P phase, String listenerId, Consumer<? super L> configurer) {
        requireActive(phase);
        requireNotBlank(listenerId, noun + " ID");
        requireNotNull(configurer, noun + " configurer");
        return declare(phase, listenerId, configurer);
    }

    /**
     * Backs a subclass's instance form, whose listener type is the category's own.
     *
     * @param phase the hook
     * @param listenerId the listener id
     * @param listener the listener, checked for {@code null}
     * @param using hands that listener to the def
     *
     * @return the owner's def
     */
    final D instanceBased(P phase, String listenerId, Object listener, Consumer<? super L> using) {
        requireActive(phase);
        requireNotBlank(listenerId, noun + " ID");
        requireNotNull(listener, noun);
        return declare(phase, listenerId, using);
    }

    /**
     * Returns one hook's entries, in declaration order.
     *
     * @param phase the hook to read
     *
     * @return an unmodifiable view of that hook's entries
     */
    final List<ListenerEntry<L>> forPhase(P phase) {
        return Collections.unmodifiableList(hooks.get(phase));
    }

    private D declare(P phase, String listenerId, Consumer<? super L> configurer) {
        L listenerDef = inPlace(listenerId, owner);
        ConfigurableDefImpl.runConfigurer(listenerDef, configurer);
        ListenerEntry.attach(hooks.get(phase), ListenerEntry.declared(listenerId, listenerDef), ownerLabel(),
                             hook(phase));
        return self;
    }

    private void requireActive(P phase) {
        if (owner != null) {
            owner.requireConfigurerActive(hook(phase));
        }
    }

    private String ownerLabel() {
        return owner == null ? StateMachineDefImpl.GLOBAL_OWNER : owner.positionLabel();
    }

    private String hook(P phase) {
        return hookPrefix + hookSuffix(phase);
    }
}
