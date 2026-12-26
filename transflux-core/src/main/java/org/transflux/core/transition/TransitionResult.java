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

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.transflux.core.Preconditions.requireNotBlank;

/**
 * The outcome of one transition execution: whether it succeeded, the transition and the state it
 * left, the execution's id, the failure if any, the actions that ran and were rolled back, the
 * compensations that threw, and the timings.
 *
 * <p>Only business outcomes (failed conditions, failed actions, post-condition violations,
 * exceptions thrown by host code) are reported through this type. Configuration and lookup errors
 * throw {@link TransfluxValidationException} synchronously. The firing-time context is not stored;
 * callers that need it already have it.
 *
 * <pre>{@code
 * TransitionResult<Order> result = stateMachine.entity(order).transitionTo("processing");
 * if (result.failure()) {
 *     log.error("Transition failed", result.error());
 * }
 * }</pre>
 *
 * @param success {@code true} if the transition completed successfully
 * @param entity the entity the transition ran against
 * @param sourceStateId the state the entity left, or was in when the transition failed
 * @param targetStateId the transition's declared target, whatever the outcome
 * @param transitionId the id of the transition that ran
 * @param executionId the id of this execution, as {@link Transition#getExecutionId()} reported it
 *                    to everything the execution reached; never {@code null} or blank
 * @param error the failure cause on a failed result, {@code null} on success
 * @param executedPath the actions that ran, in invocation order; never {@code null}, a
 *                     {@code null} argument becoming an empty list
 * @param compensatedPath the actions whose compensation was invoked, in the order they unwound;
 *                        never {@code null}, a {@code null} argument becoming an empty list
 * @param compensationFailures the compensations among those which threw, in the same order; empty
 *                             when every one returned. Never {@code null}, a {@code null} argument
 *                             becoming an empty list
 * @param startedAt when execution began
 * @param completedAt when execution finished
 * @param <T> the type of entity involved in the transition
 */
public record TransitionResult<T>(boolean success,
                                  T entity,
                                  String sourceStateId,
                                  String targetStateId,
                                  String transitionId,
                                  String executionId,
                                  Throwable error,
                                  List<ActionPath> executedPath,
                                  List<ActionPath> compensatedPath,
                                  List<CompensationFailure> compensationFailures,
                                  Instant startedAt,
                                  Instant completedAt) {

    /**
     * Copies both paths and the compensation failures, so a result never changes after it is
     * returned.
     *
     * @throws TransfluxValidationException if a successful result carries an error, or a failed
     *         one carries none, or the execution id is {@code null} or blank
     */
    public TransitionResult {
        requireNotBlank(executionId, "Execution ID");
        if (success == (error != null)) {
            throw new TransfluxValidationException(success
                ? "A successful transition result carries no error"
                : "A failed transition result requires an error");
        }
        executedPath = executedPath == null ? List.of() : List.copyOf(executedPath);
        compensatedPath = compensatedPath == null ? List.of() : List.copyOf(compensatedPath);
        compensationFailures = compensationFailures == null ? List.of() : List.copyOf(compensationFailures);
    }

    /**
     * @return {@code true} if the transition failed
     */
    public boolean failure() {
        return !success;
    }

    /**
     * @return the time between {@link #startedAt()} and {@link #completedAt()}; {@code null} if
     *         either is missing
     */
    public Duration duration() {
        if (startedAt == null || completedAt == null) {
            return null;
        }
        return Duration.between(startedAt, completedAt);
    }

    @Override
    public String toString() {
        if (success) {
            return String.format("TransitionResult{success=true, transition=%s, executionId=%s, %s -> %s, actions=%d, duration=%s}",
                               transitionId, executionId, sourceStateId, targetStateId,
                               executedPath.size(), duration());
        } else {
            return String.format("TransitionResult{success=false, transition=%s, executionId=%s, %s -> %s, actions=%d, compensated=%d, compensationFailures=%d, error=%s}",
                               transitionId, executionId, sourceStateId, targetStateId,
                               executedPath.size(), compensatedPath.size(), compensationFailures.size(),
                               // The type, never the message: a host's exception can carry anything.
                               error != null ? error.getClass().getName() : "unknown");
        }
    }
}
