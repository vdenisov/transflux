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
import org.transflux.core.state.StateListener;
import org.transflux.core.state.StateListenerDef;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Default {@link StateListenerDef} implementation.
 * <p>
 * Holds the {@link StateListener} instance, last-write-wins. {@link #buildBoundListener()}
 * produces a {@link BoundStateListener} paired with this def's id.
 *
 * @param <T> the entity type the surrounding state machine manages
 */
final class StateListenerDefImpl<T> extends ListenerDefImpl<StateListenerDefImpl<T>>
        implements StateListenerDef<T> {

    private final InstanceSource<StateListener<? super T>> source;

    StateListenerDefImpl(String id) {
        this(id, null);
    }

    private StateListenerDefImpl(String id, ConfigurableDefImpl parent) {
        super(id, "state listener", "State listener ID", Object.class, parent);
        this.source = new InstanceSource<>(Loggers.BUILD_VALIDATION, "State listener source", positionLabel());
    }

    /**
     * Declares a listener in place on a state, which names it by the state's position, or at a
     * state-machine-wide hook when there is no owner.
     *
     * @param id the listener id
     * @param owner the state whose hook declares it, or {@code null} for a state-machine-wide hook
     * @param <T> the entity type
     *
     * @return the def
     */
    static <T> StateListenerDefImpl<T> inPlace(String id, ConfigurableDefImpl owner) {
        return new StateListenerDefImpl<>(id, owner);
    }

    @Override
    String category() {
        return "state";
    }

    @Override
    boolean hasListener() {
        return source.isSet();
    }

    @Override
    public StateListenerDefImpl<T> using(StateListener<? super T> listener) {
        requireConfigurerActive("using");
        requireNotNull(listener, "State listener");
        source.setInstance(listener);
        return this;
    }

    /**
     * Resolves this def into a {@link BoundStateListener} pairing the listener executable with
     * this def's id.
     *
     * @return the bound listener
     *
     * @throws TransfluxValidationException if no listener source has been set
     */
    BoundStateListener<T> buildBoundListener() {
        return new BoundStateListener<>(getId(), isAsync(),
                                        source.resolve("State listener"));
    }
}
