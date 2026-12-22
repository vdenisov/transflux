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

/**
 * Something that needs a context could not be handed one it accepts: a call-site mapper or a
 * trigger's mapping that produced {@code null} or the wrong type, or a {@code ForkableContext} that
 * forked to {@code null}.
 * <p>
 * Only the crossings the definition cannot prove are reported this way. One it can prove wrong
 * fails the build with a {@link TransfluxValidationException}.
 *
 * <p>The subject is usually an action, and then this reaches the caller on the transition's result
 * like any other execution failure. A trigger's mapping runs before its transition starts, so
 * {@code processEvent} or {@code processDataChange} throws it. The other exceptions are async
 * work, which runs after the transition has committed: an async action whose context could not be
 * produced is not started, and an async listener whose context would not fork loses that
 * notification, each with a warning.
 */
public class TransfluxContextException extends TransfluxExecutionException {

    private final String subjectId;

    /**
     * @param subjectId the id of the action, the trigger whose mapping failed, or - for a notification
     *                  that could not be forked - the listener, that could not be given a context
     * @param message the detail message
     */
    public TransfluxContextException(String subjectId, String message) {
        super(message);
        this.subjectId = subjectId;
    }

    /**
     * Returns what could not be given a context: an action id, a trigger id when its mapping
     * failed, or a listener id when an async listener's context would not fork.
     *
     * @return the subject's id
     */
    public String getSubjectId() {
        return subjectId;
    }
}
