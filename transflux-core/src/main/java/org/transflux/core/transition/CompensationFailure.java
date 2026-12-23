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

package org.transflux.core.transition;

import org.transflux.core.exception.TransfluxValidationException;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * A compensation which threw while a failed transition was rolled back: its action stays on
 * {@link TransitionResult#compensatedPath()}, since it was invoked, and its rollback may not have
 * happened.
 *
 * @param path the compensated action's qualified path, as on the compensated path
 * @param error what the compensation threw
 */
public record CompensationFailure(ActionPath path, Throwable error) {

    /**
     * @throws TransfluxValidationException if either component is {@code null}
     */
    public CompensationFailure {
        requireNotNull(path, "Path");
        requireNotNull(error, "Error");
    }

    /**
     * Names the error by type, never by message: a host's exception can carry anything.
     *
     * @return {@code path:errorType}
     */
    @Override
    public String toString() {
        return path + ":" + error.getClass().getName();
    }
}
