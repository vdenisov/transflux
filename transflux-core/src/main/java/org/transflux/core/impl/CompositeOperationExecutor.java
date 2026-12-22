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

import java.util.List;

/**
 * What an operation runs: its members, in order, each through {@link CompositeMember#dispatch}.
 * The members arrive after construction, since binding them is a later build pass.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the operation runs against
 */
final class CompositeOperationExecutor<T, C> implements Executable<T, C> {
    private List<CompositeMember<T, C>> members;

    void bind(List<CompositeMember<T, C>> members) {
        this.members = members;
    }

    /** @return the bound members, in declaration order */
    List<CompositeMember<T, C>> members() {
        return members;
    }

    @Override
    public void execute(T entity, C context, LiveExecution<T, C> execution) {
        for (CompositeMember<T, C> member : members) {
            member.dispatch(execution, context);
        }
    }
}
