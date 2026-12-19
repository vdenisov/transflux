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

import org.transflux.core.transition.AsyncActionsDef;

/**
 * Implementation of {@link AsyncActionsDef}: the member grammar over the member list a transition
 * holds for its async actions, which owns the sink and the configurer guard both.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the transition's context type
 */
final class AsyncActionsDefImpl<T, C> implements AsyncActionsDef<T, C>,
    ActionSequenceDelegate<T, C, AsyncActionsDef<T, C>> {

    private final OperationDefImpl<T, C> members;

    AsyncActionsDefImpl(OperationDefImpl<T, C> members) {
        this.members = members;
    }

    @Override
    public ActionSequenceSink<T, C> sequenceSink() {
        return members.sequenceSink();
    }

    @Override
    public AsyncActionsDef<T, C> sequenceSelf() {
        return this;
    }
}
