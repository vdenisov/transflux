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

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Base for the three listener def impls, carrying what they share beyond identity: whether the
 * listener runs on the executor.
 *
 * @param <SELF> the concrete subclass type, used for covariant fluent returns
 */
abstract class ListenerDefImpl<SELF extends ListenerDefImpl<SELF>> extends IdentifiedDefImpl {

    private final Class<?> contextType;
    private boolean async;

    /**
     * @param id the listener id
     * @param kind the kind named in diagnostics, such as {@code action listener}
     * @param idLabel the label used when rejecting a blank id
     * @param contextType the context the listener is declared against
     * @param parent the owner a listener declared in place sits on, or {@code null} for a
     *               registration or a state-machine-wide declaration
     */
    protected ListenerDefImpl(String id, String kind, String idLabel, Class<?> contextType,
                              ConfigurableDefImpl parent) {
        super(id, kind, idLabel, parent);
        this.contextType = requireNotNull(contextType, "Listener context type");
    }

    /**
     * Reports whether a listener instance has been supplied through {@code using(...)}.
     *
     * @return {@code true} once one has been set
     */
    abstract boolean hasListener();

    /**
     * Names this listener's category, as rejections name it.
     *
     * @return {@code state}, {@code transition} or {@code action}
     */
    abstract String category();

    /**
     * Rejects a def that declared no listener, at the point the def is filed rather than when
     * something eventually binds it.
     *
     * @throws TransfluxValidationException if no listener was supplied
     */
    final void requireListenerDeclared() {
        if (!hasListener()) {
            throw new TransfluxValidationException(
                Character.toUpperCase(defLabel().charAt(0)) + defLabel().substring(1)
                    + " declares no listener; call using(...) in its configurer");
        }
    }

    /**
     * Returns the context class this listener was declared against.
     *
     * @return the context type; never {@code null}
     */
    public Class<?> getContextType() {
        return contextType;
    }

    /**
     * Marks the listener async.
     *
     * @return this def, for chaining
     */
    public SELF withAsync() {
        requireConfigurerActive("withAsync");

        this.async = true;
        return self();
    }

    /**
     * Reports whether the listener was made async.
     *
     * @return {@code true} when it is notified on the executor
     */
    final boolean isAsync() {
        return async;
    }

    @SuppressWarnings("unchecked")
    protected final SELF self() {
        return (SELF) this;
    }
}
