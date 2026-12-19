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

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * One resolved entry of an action's compensation routing table: the failure this compensation
 * answers for, and the compensation itself.
 * <p>
 * A route matches when the failure is an instance of {@code exceptionType}.
 * {@link BoundCompensationRouter} tries routes in declaration order and takes the first match.
 *
 * @param exceptionType the failure type this route answers for; never {@code null}
 * @param compensation the rollback to run for a matching failure; never {@code null}
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
record BoundCompensationRoute<T, C>(Class<? extends Throwable> exceptionType,
                                    Compensation<? super T, ? super C> compensation) {

    BoundCompensationRoute {
        requireNotNull(exceptionType, "Compensation route exception type");
        requireNotNull(compensation, "Compensation route compensation");
    }
}
