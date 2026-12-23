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

package org.transflux.core.transition

import org.transflux.core.exception.TransfluxValidationException
import spock.lang.Specification

import java.time.Duration
import java.time.Instant

class TransitionResultSpec extends Specification {

    def "a successful result exposes its components"() {
        given:
        def entity = new Object()
        def start = Instant.parse("2026-01-01T00:00:00Z")
        def end = Instant.parse("2026-01-01T00:00:05Z")

        when:
        def result = new TransitionResult(true, entity, "S", "T", "tx", "ex-1", null,
                [ActionPath.of("step-a"), ActionPath.of("step-b")], null, null, start, end)

        then:
        result.success()
        !result.failure()
        result.entity().is(entity)
        result.sourceStateId() == "S"
        result.targetStateId() == "T"
        result.transitionId() == "tx"
        result.executionId() == "ex-1"
        result.error() == null
        result.executedPath() == [ActionPath.of("step-a"), ActionPath.of("step-b")]
        result.compensatedPath() == []
        result.compensationFailures() == []
        result.startedAt() == start
        result.completedAt() == end
        result.duration() == Duration.ofSeconds(5)
    }

    def "a failed result carries its error, both paths and the compensation failures"() {
        given:
        def error = new RuntimeException("kaboom")
        def undoError = new IllegalStateException("undo")

        when:
        def result = new TransitionResult(false, "entity", "S", "T", "tx", "ex-1", error,
                [ActionPath.of("s1")], [ActionPath.of("s1")], [new CompensationFailure(ActionPath.of("s1"), undoError)],
                Instant.now(), Instant.now())

        then:
        !result.success()
        result.failure()
        result.error().is(error)
        result.executedPath() == [ActionPath.of("s1")]
        result.compensatedPath() == [ActionPath.of("s1")]
        result.compensationFailures()*.path() == [ActionPath.of("s1")]
        result.compensationFailures()[0].error().is(undoError)
    }

    def "a result whose outcome and error disagree is refused: #outcome"() {
        when:
        new TransitionResult(success, "entity", "S", "T", "tx", "ex-1", error, null, null, null, null, null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        outcome                  | success | error                  || message
        'success with an error'  | true    | new RuntimeException() || 'A successful transition result carries no error'
        'failure without one'    | false   | null                   || 'A failed transition result requires an error'
    }

    def "a result without an execution id is refused: #executionId"() {
        when:
        new TransitionResult(true, "entity", "S", "T", "tx", executionId, null, null, null, null, null, null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Execution ID cannot be null or blank'

        where:
        executionId << [null, '', '  ']
    }

    def "both paths and the compensation failures are copied and unmodifiable"() {
        given:
        def steps = [ActionPath.of("s1")] as ArrayList
        def failures = [new CompensationFailure(ActionPath.of("s1"), new RuntimeException())] as ArrayList
        def result = new TransitionResult(false, "entity", "S", "T", "tx", "ex-1", new RuntimeException(),
                steps, steps, failures, Instant.now(), Instant.now())

        when:
        steps.add(ActionPath.of("s2"))
        failures.add(new CompensationFailure(ActionPath.of("s2"), new RuntimeException()))

        then:
        result.executedPath() == [ActionPath.of("s1")]
        result.compensatedPath() == [ActionPath.of("s1")]
        result.compensationFailures().size() == 1

        when:
        result.compensationFailures().clear()

        then:
        thrown(UnsupportedOperationException)

        when:
        result.executedPath().add(ActionPath.of("intruder"))

        then:
        thrown(UnsupportedOperationException)

        when:
        result.compensatedPath().add(ActionPath.of("intruder"))

        then:
        thrown(UnsupportedOperationException)
    }

    def "duration is null when either timestamp is missing"() {
        expect:
        new TransitionResult(true, "entity", "S", "T", "tx", "ex-1", null, null, null, null, null, null).duration() == null
    }

    def "null lists become empty ones"() {
        when:
        def result = new TransitionResult(true, "entity", "S", "T", "tx", "ex-1", null, null, null, null, null, null)

        then:
        result.executedPath() == []
        result.compensatedPath() == []
        result.compensationFailures() == []
    }

    def "toString of a successful result mentions the key fields"() {
        when:
        def s = success().toString()

        then:
        s.contains("success=true")
        s.contains("tx")
        s.contains("executionId=ex-1")
        s.contains("S -> T")
    }

    def "toString of a failed result names the error type, never its message"() {
        when:
        def s = new TransitionResult(false, "entity", "S", "T", "tx", "ex-1", new RuntimeException("boom"),
                null, null, [new CompensationFailure(ActionPath.of("s1"), new IllegalStateException("undo"))],
                Instant.now(), Instant.now()).toString()

        then:
        s.contains("success=false")
        s.contains("compensationFailures=1")
        s.contains(RuntimeException.name)
        !s.contains("boom")
        !s.contains("undo")
    }

    private static TransitionResult<String> success() {
        def now = Instant.now()
        new TransitionResult(true, "entity", "S", "T", "tx", "ex-1", null, null, null, null, now, now)
    }
}
