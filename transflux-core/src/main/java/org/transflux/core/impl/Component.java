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

import java.util.Locale;

/**
 * Unified runtime view of a reusable, id-keyed building block that lives in a {@link Registry}.
 * <p>
 * The two permitted variants each wrap one of the framework's bound payloads -
 * {@link BoundAction} or {@link BoundCondition} - and pair it with the framework-owned id and
 * the declared context type the component runs against.
 *
 * <p>Actions are one variant regardless of the form they were authored in; the form travels on
 * the bound payload as an {@code ActionKind} rather than splitting the registry.
 *
 * @param <T> the entity type the surrounding state machine manages
 */
sealed interface Component<T> permits Component.Action, Component.Condition {

    /**
     * Returns the framework-owned id of this component.
     *
     * @return the component id; never {@code null} or blank
     */
    String id();

    /**
     * Returns the context type this component was declared against, or {@code null} when
     * its registration declared none.
     *
     * @return the declared context class, or {@code null}
     */
    Class<?> contextType();

    /**
     * Returns the label naming this component's form in diagnostics — an action reports the form it
     * was authored in, so the label matches the DSL the host wrote.
     *
     * @return the diagnostic label; never {@code null}
     */
    String kind();

    /**
     * Action variant - wraps a {@link BoundAction} payload, whatever form it was authored in.
     */
    record Action<T, C>(String id, Class<C> contextType, BoundAction<T, C> bound) implements Component<T> {
        @Override
        public String kind() {
            return bound.kind().name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * Condition variant - wraps a {@link BoundCondition} payload.
     */
    record Condition<T, C>(String id, Class<C> contextType, BoundCondition<T, C> bound) implements Component<T> {
        @Override
        public String kind() {
            return "condition";
        }
    }
}
