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

import org.transflux.core.action.ActionListener;
import org.transflux.core.action.ActionListenerDef;
import org.transflux.core.exception.TransfluxValidationException;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Default {@link ActionListenerDef} implementation.
 * <p>
 * Holds the {@link ActionListener} instance, last-write-wins. {@link #buildBoundListener()}
 * produces a {@link BoundActionListener} paired with this def's id.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the observed action runs against
 */
final class ActionListenerDefImpl<T, C> extends ListenerDefImpl<ActionListenerDefImpl<T, C>>
        implements ActionListenerDef<T, C> {

    private final InstanceSource<ActionListener<? super T, ? super C>> source;

    ActionListenerDefImpl(String id) {
        this(id, Object.class, null);
    }

    ActionListenerDefImpl(String id, Class<?> contextType) {
        this(id, contextType, null);
    }

    private ActionListenerDefImpl(String id, Class<?> contextType, ConfigurableDefImpl parent) {
        super(id, "action listener", "Action listener ID", contextType, parent);
        this.source = new InstanceSource<>(Loggers.BUILD_VALIDATION, "Action listener source", positionLabel());
    }

    /**
     * Declares a listener in place on an owner, which names it by the owner's position, or at a
     * state-machine-wide hook when there is no owner.
     *
     * @param id the listener id
     * @param owner the def whose hook declares it, or {@code null} for a state-machine-wide hook
     * @param <T> the entity type
     * @param <C> the owner's context type, {@code Object} state-machine-wide
     *
     * @return the def
     */
    static <T, C> ActionListenerDefImpl<T, C> inPlace(String id, ConfigurableDefImpl owner) {
        return new ActionListenerDefImpl<>(id, Object.class, owner);
    }

    @Override
    String category() {
        return "action";
    }

    @Override
    boolean hasListener() {
        return source.isSet();
    }

    @Override
    public ActionListenerDefImpl<T, C> using(ActionListener<? super T, ? super C> listener) {
        requireConfigurerActive("using");
        requireNotNull(listener, "Action listener");
        source.setInstance(listener);
        return this;
    }

    /**
     * Resolves this def into a {@link BoundActionListener} pairing the listener executable with
     * this def's id.
     *
     * @return the bound listener
     *
     * @throws TransfluxValidationException if no listener source has been set
     */
    BoundActionListener<T, C> buildBoundListener() {
        return new BoundActionListener<>(getId(), isAsync(),
                                         source.resolve("Action listener"));
    }
}
