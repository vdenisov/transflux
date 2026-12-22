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

import org.transflux.core.action.Compensation;

/**
 * What a bound action runs: a host's step, adapted by {@link StepExecutable}, or the executor the
 * framework synthesizes for an operation ({@link CompositeOperationExecutor}) or a choice
 * ({@link ChoiceBranchExecutor}), each exposing the children it runs. Only the framework's own executors are handed
 * the live execution, which is what keeps dispatch out of a host's reach.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the action runs against
 */
sealed interface Executable<T, C> permits StepExecutable, CompositeOperationExecutor, ChoiceBranchExecutor {

    /**
     * Runs the action.
     *
     * @param entity the entity under transition
     * @param context the context the action runs against; may be {@code null}
     * @param execution the live execution
     */
    void execute(T entity, C context, LiveExecution<T, C> execution);

    /**
     * Returns the compensation the action itself supplies, read before {@link #execute} runs.
     *
     * @param entity the entity under transition
     * @param context the context the action is about to run against; may be {@code null}
     *
     * @return the compensation, or {@code null} when the action supplies none
     */
    default Compensation<? super T, ? super C> compensation(T entity, C context) {
        return null;
    }
}
