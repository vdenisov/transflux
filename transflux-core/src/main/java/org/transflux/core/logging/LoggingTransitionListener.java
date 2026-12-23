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

package org.transflux.core.logging;

import org.transflux.core.exception.TransfluxConditionException;
import org.transflux.core.transition.Transition;
import org.transflux.core.transition.TransitionExecution;
import org.transflux.core.transition.TransitionListener;
import org.transflux.core.transition.TransitionResult;
import org.transflux.core.trigger.Trigger;

/**
 * Writes a transition's start and outcome, or its rejection, to
 * {@code org.transflux.trace.transition}.
 *
 * @param <T> the entity type
 */
final class LoggingTransitionListener<T> implements TransitionListener<T, Object> {

    private final ExecutionLogging<? super T> options;

    LoggingTransitionListener(ExecutionLogging<? super T> options) {
        this.options = options;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void onTransition(T entity, Object context, TransitionExecution<T> execution) {
        if (!TraceLine.enabled(TraceLine.TRANSITION, options)) {
            return;
        }
        ExecutionLogging<T> typed = (ExecutionLogging<T>) options;
        Transition transition = execution.transition();
        String transitionId = transition.getId();
        TransitionResult<T> result = execution.result();
        switch (execution.phase()) {
            case START -> {
                Trigger firedBy = execution.firedBy();
                TraceLine.write(TraceLine.TRANSITION, typed, "Transition started", entity, transition,
                                null, context,
                                "transitionId", transitionId,
                                "source", transition.getSourceStateId(),
                                "target", transition.getTargetStateId(),
                                "firedBy", firedBy == null ? null : firedBy.getId());
            }
            case COMPLETE -> TraceLine.write(TraceLine.TRANSITION, typed, "Transition completed",
                                             entity, transition, result.duration(), context,
                                             "transitionId", transitionId,
                                             "executedPath", result.executedPath());
            case ERROR -> TraceLine.write(TraceLine.TRANSITION, typed, "Transition failed", entity,
                                          transition, result.duration(), context,
                                          "transitionId", transitionId,
                                          "errorType", result.error().getClass().getName(),
                                          "compensatedPath", result.compensatedPath(),
                                          "compensationFailures", result.compensationFailures());
            // The start's keys too, since no start line precedes a rejection.
            case REJECTED -> {
                Trigger firedBy = execution.firedBy();
                Throwable error = result.error();
                // A pre-condition which threw: what it threw is the cause, and the type worth reading.
                Throwable reported = error.getCause() == null ? error : error.getCause();
                TraceLine.write(TraceLine.TRANSITION, typed, "Transition rejected", entity, transition,
                                result.duration(), context,
                                "transitionId", transitionId,
                                "source", transition.getSourceStateId(),
                                "target", transition.getTargetStateId(),
                                "firedBy", firedBy == null ? null : firedBy.getId(),
                                "conditionId", error instanceof TransfluxConditionException condition
                                    ? condition.getConditionId() : null,
                                "errorType", reported.getClass().getName());
            }
        }
    }
}
