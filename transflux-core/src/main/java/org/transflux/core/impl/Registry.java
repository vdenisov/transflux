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

import java.util.Optional;
import java.util.Set;

/**
 * The state machine's registered actions and conditions, held as {@link Component} variants and
 * keyed by id. One per {@link StateMachineSnapshot}; an action declared in place is never in it,
 * since nothing references one.
 *
 * @param <T> the entity type the surrounding state machine manages
 */
interface Registry<T> {

    /**
     * Returns the component registered under {@code id}.
     *
     * @param id the component id
     *
     * @return the component; {@link Optional#empty()} when nothing is registered under the id
     */
    Optional<Component<T>> get(String id);

    /**
     * Returns the registered ids.
     *
     * @return the registered ids; never {@code null}
     */
    Set<String> ids();
}
