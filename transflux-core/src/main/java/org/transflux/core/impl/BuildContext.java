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

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * What one build hands every def it builds - the listener resolver, the expression evaluator and the
 * registered conditions - and the executors its first pass creates for the second to fill, so nothing
 * a build produces is written onto a definition and one definition may be built by several threads.
 *
 * @param <T> the entity type the definition's state machine manages
 */
final class BuildContext<T> {
    private final ListenerRegistrations<T> listeners;
    private final SpelConditionEvaluator evaluator;
    private final Map<String, ? extends BoundCondition<T, ?>> conditions;

    // By identity, as the def objects are what a pass holds; ids declared in place repeat.
    private final Map<ActionDefImpl<?, ?, ?>, Object> executors = new IdentityHashMap<>();

    /**
     * @param listeners the build's listener resolver
     * @param evaluator the build's expression evaluator; {@code null} when no expression is evaluated
     * @param conditions the build's registered conditions, by id
     */
    BuildContext(ListenerRegistrations<T> listeners, SpelConditionEvaluator evaluator,
                 Map<String, ? extends BoundCondition<T, ?>> conditions) {
        this.listeners = listeners;
        this.evaluator = evaluator;
        this.conditions = conditions;
    }

    /**
     * A build outside a state machine, which is what a unit test runs: no registrations to resolve
     * a reference against and no expression evaluator.
     *
     * @param <T> the entity type
     *
     * @return an empty context
     */
    static <T> BuildContext<T> standalone() {
        return new BuildContext<>(ListenerRegistrations.standalone(), null, Map.of());
    }

    /** @return the resolver every listener reference binds through */
    ListenerRegistrations<T> listeners() {
        return listeners;
    }

    /** @return the evaluator every expression binds through, or {@code null} */
    SpelConditionEvaluator evaluator() {
        return evaluator;
    }

    /**
     * @param <C> the context type the caller resolves conditions for
     *
     * @return the registered conditions, by id
     */
    @SuppressWarnings("unchecked")
    <C> Map<String, BoundCondition<T, C>> conditions() {
        return (Map<String, BoundCondition<T, C>>) conditions;
    }

    /**
     * Records the executor the first pass built for a def, for the second pass to install its
     * members on.
     *
     * @param def the operation or choice
     * @param executor its executor for this build
     */
    void putExecutor(ActionDefImpl<?, ?, ?> def, Object executor) {
        executors.put(def, executor);
    }

    /**
     * @param def the operation or choice
     * @param <E> the executor's type
     *
     * @return the executor the first pass built for it, or {@code null} when it built none
     */
    @SuppressWarnings("unchecked")
    <E> E executorOf(ActionDefImpl<?, ?, ?> def) {
        return (E) executors.get(def);
    }
}
