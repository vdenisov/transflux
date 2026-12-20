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

package org.transflux.core.action;

/**
 * The mapping a call site writes when the caller's context does not fit the action it runs:
 * {@link #mapTo(Object, Object) mapTo} builds the callee's object from the entity and the
 * caller's context before the callee starts, and {@link #mapFrom(Object, Object) mapFrom} writes
 * results back into the caller's context once it returned successfully.
 * <p>
 * A lambda is one, supplying {@code mapTo} and leaving {@code mapFrom} the default no-op; a class
 * is shared between call sites by instantiating it at each.
 *
 * <p>Both failures are the caller's, since the boundary is: a {@code mapTo} failure fails the
 * caller at the callee's position and the callee never starts, while a {@code mapFrom} failure
 * fails it after the callee completed - the callee's own completion stands.
 *
 * @param <T> the entity type
 * @param <P> the caller's context type
 * @param <N> the callee's context type
 */
public interface ContextMapper<T, P, N> {

    /**
     * Builds the callee's context. Invoked once per call, before the callee starts.
     *
     * @param entity the entity the transition runs on
     * @param context the caller's context; {@code null} when the caller has none
     *
     * @return the callee's context; {@code null} is refused for a callee that declared a context
     */
    N mapTo(T entity, P context);

    /**
     * Writes the callee's results back into the caller's context. Invoked once per call, after
     * the callee returned successfully, and never for a transition's async actions. The default
     * writes nothing.
     *
     * @param context the caller's context; {@code null} when the caller has none
     * @param result the callee's context, as {@link #mapTo(Object, Object) mapTo} produced it
     */
    default void mapFrom(P context, N result) {
        // nothing is written back by default
    }
}
