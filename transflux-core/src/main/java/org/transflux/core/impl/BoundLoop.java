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

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * An action's loop, as bound: the condition checked before each iteration and the guard on their
 * number.
 *
 * @param condition the loop condition; never {@code null}
 * @param maxIterations the most iterations the loop may run, or {@code 0} for no limit
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the action runs against
 */
record BoundLoop<T, C>(BoundCondition<T, C> condition, int maxIterations) {

    BoundLoop {
        requireNotNull(condition, "Loop condition");
    }
}
