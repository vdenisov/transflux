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

package org.transflux.core.exception;

import org.transflux.core.action.ActionDef;
import org.transflux.core.transition.ActionPath;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * A loop ran as many iterations as its {@link ActionDef#withMaxIterations(int) limit} allows and its condition still held.
 */
public class TransfluxIterationLimitException extends TransfluxExecutionException {

    private final ActionPath actionPath;
    private final int limit;

    /**
     * @param actionPath the qualified path of the looping action
     * @param limit the iteration limit it reached
     */
    public TransfluxIterationLimitException(ActionPath actionPath, int limit) {
        super("Action '" + requireNotNull(actionPath, "Action path") + "' ran its limit of " + limit
            + " iterations and its loop condition still holds");
        this.actionPath = actionPath;
        this.limit = limit;
    }

    /**
     * Returns where the looping action sits in the executed tree, as it appears on the executed path.
     *
     * @return the action's qualified path
     */
    public ActionPath getActionPath() {
        return actionPath;
    }

    /**
     * @return the iteration limit the loop reached
     */
    public int getLimit() {
        return limit;
    }
}
