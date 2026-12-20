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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Default {@link Registry} implementation: an insertion-ordered map of {@link Component}s.
 *
 * @param <T> the entity type the surrounding state machine manages
 */
final class RegistryImpl<T> implements Registry<T> {

    private final Map<String, Component<T>> components = new LinkedHashMap<>();

    /**
     * Registers {@code component} under its id. Re-registering the same component instance under
     * the same id is a no-op; a different component under an already-taken id raises
     * {@link TransfluxValidationException}.
     *
     * <p>{@link Component#validate()} is not called here — it runs once over the whole registry
     * after the build settles, so a component's rules may depend on the rest of the definition.
     *
     * @param component the component to register; never {@code null}
     *
     * @throws TransfluxValidationException if the id is already taken by a different component
     */
    void register(Component<T> component) {
        requireNotNull(component, "Component");
        requireNotBlank(component.id(), "Component id");

        Component<T> existing = components.get(component.id());
        if (existing != null) {
            if (existing == component) {
                return;
            }
            throw new TransfluxValidationException(
                "Component id '" + component.id() + "' is already registered");
        }

        components.put(component.id(), component);
        logBound(component);
    }

    @Override
    public Optional<Component<T>> get(String id) {
        return Optional.ofNullable(components.get(id));
    }

    @Override
    public Set<String> ids() {
        return Collections.unmodifiableSet(components.keySet());
    }

    /**
     * Reports what an id resolved to. The context type is the half a reader cannot infer from the
     * definition: an untyped registration is tagged {@code Object}, which is what a pass-through
     * check will later admit unconditionally.
     */
    private void logBound(Component<T> component) {
        if (Loggers.BUILD_BINDING.isDebugEnabled()) {
            Class<?> contextType = component.contextType();
            Loggers.BUILD_BINDING.debug("Component bound, id={}, kind={}, contextType={}",
                                        component.id(), component.kind(),
                                        contextType == null ? null : contextType.getName());
        }
    }
}
