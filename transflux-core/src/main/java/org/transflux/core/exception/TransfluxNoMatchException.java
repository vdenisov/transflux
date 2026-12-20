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

import org.transflux.core.transition.ActionPath;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * A choice declared to fail on no match found no branch whose condition held, and
 * has no default branch.
 */
public class TransfluxNoMatchException extends TransfluxExecutionException {

    private final ActionPath choicePath;

    /**
     * @param choicePath the qualified path of the choice that matched nothing
     */
    public TransfluxNoMatchException(ActionPath choicePath) {
        super("Choice '" + requireNotNull(choicePath, "Choice path") + "' had no matching branch and no default");
        this.choicePath = choicePath;
    }

    /**
     * @return the id of the choice that matched nothing, the leaf of its path
     */
    public String getChoiceId() {
        return choicePath.leaf();
    }

    /**
     * Returns where the choice sits in the executed tree, which names it where its id alone may not:
     * a registered choice runs at every call site that reaches it, and an id declared in place is
     * unique only beneath its parent.
     *
     * @return the choice's qualified path, as it appears on the executed path
     */
    public ActionPath getChoicePath() {
        return choicePath;
    }
}
