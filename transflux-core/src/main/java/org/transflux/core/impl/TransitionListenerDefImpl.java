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

import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.transition.TransitionListener;
import org.transflux.core.transition.TransitionListenerDef;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Default {@link TransitionListenerDef} implementation.
 * <p>
 * Holds the {@link TransitionListener} instance, last-write-wins. {@link #buildBoundListener()}
 * produces a {@link BoundTransitionListener} paired with this def's id.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
final class TransitionListenerDefImpl<T, C> extends ListenerDefImpl<TransitionListenerDefImpl<T, C>>
        implements TransitionListenerDef<T, C> {

    private final InstanceSource<TransitionListener<? super T, ? super C>> source;

    TransitionListenerDefImpl(String id) {
        this(id, Object.class, null);
    }

    TransitionListenerDefImpl(String id, Class<?> contextType) {
        this(id, contextType, null);
    }

    private TransitionListenerDefImpl(String id, Class<?> contextType, ConfigurableDefImpl parent) {
        super(id, "transition listener", "Transition listener ID", contextType, parent);
        this.source = new InstanceSource<>(Loggers.BUILD_VALIDATION, "Transition listener source",
                                           positionLabel());
    }

    /**
     * Declares a listener in place at a transition's hook, which names it by the transition's
     * position, or at a state-machine-wide hook when there is no owner.
     *
     * @param id the listener id
     * @param owner the transition whose hook declares it, or {@code null} for a state-machine-wide hook
     * @param <T> the entity type
     * @param <C> the transition's context type, {@code Object} state-machine-wide
     *
     * @return the def
     */
    static <T, C> TransitionListenerDefImpl<T, C> inPlace(String id, ConfigurableDefImpl owner) {
        return new TransitionListenerDefImpl<>(id, Object.class, owner);
    }

    @Override
    String category() {
        return "transition";
    }

    @Override
    boolean hasListener() {
        return source.isSet();
    }

    @Override
    public TransitionListenerDefImpl<T, C> using(TransitionListener<? super T, ? super C> listener) {
        requireConfigurerActive("using");
        requireNotNull(listener, "Transition listener");
        source.setInstance(listener);
        return this;
    }

    /**
     * Resolves this def into a {@link BoundTransitionListener} pairing the listener executable
     * with this def's id.
     *
     * @return the bound listener
     *
     * @throws TransfluxValidationException if no listener source has been set
     */
    BoundTransitionListener<T, C> buildBoundListener() {
        return new BoundTransitionListener<>(getId(), isAsync(),
                                             source.resolve("Transition listener"));
    }
}
