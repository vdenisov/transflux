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
import org.transflux.core.action.Step;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Runs a host's step, handing it the read-only transition rather than the live execution.
 *
 * @param step the host's step; never {@code null}
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the step runs against
 */
record StepExecutable<T, C>(Step<? super T, ? super C> step) implements Executable<T, C> {

    StepExecutable {
        requireNotNull(step, "Step");
    }

    @Override
    public void execute(T entity, C context, LiveExecution<T, C> execution) {
        step.execute(entity, context, execution.asReadOnly());
    }

    @Override
    public Compensation<? super T, ? super C> compensation(T entity, C context) {
        return step.getCompensation(entity, context);
    }
}
