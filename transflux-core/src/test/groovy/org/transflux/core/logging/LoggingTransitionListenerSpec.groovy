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

package org.transflux.core.logging

import org.slf4j.event.Level
import org.transflux.core.action.Compensation
import org.transflux.core.action.Step
import org.transflux.core.action.StepDef
import org.transflux.core.impl.LogCapture
import spock.lang.Specification

import java.util.function.Consumer
import java.util.function.Predicate

import static org.transflux.core.logging.TraceFixture.Order
import static org.transflux.core.logging.TraceFixture.machine

class LoggingTransitionListenerSpec extends Specification {

    LogCapture capture

    def cleanup() {
        capture?.stop()
    }

    def 'a completed transition writes its start and its executed path'() {
        given:
        def listener = ExecutionLogging.atLevel(Level.INFO).transitionListener()
        def sm = machine({ smd ->
            smd.step('work', { o, c, t -> } as Step)
               .onAnyTransitionStart('start', listener)
               .onAnyTransitionComplete('done', listener)
        }, { t -> t.run('work') })
        capture = LogCapture.start('org.transflux.trace.transition')

        when:
        sm.entity(new Order('o-1', 's1')).transitionTo('s2')

        then:
        capture.messages() == [
            'Transition started, transitionId=t, source=s1, target=s2, firedBy=null, executionId=x',
            'Transition completed, transitionId=t, executedPath=[work], executionId=x'
        ]
    }

    def 'a failed transition writes the error type, never its message, and the compensated path'() {
        given:
        def listener = ExecutionLogging.atLevel(Level.INFO).withTimings().transitionListener()
        def sm = machine({ smd ->
            smd.step('work', { o, c, t -> throw new IllegalStateException('SECRET-MESSAGE') } as Step)
               .onAnyTransitionError('failed', listener)
        }, { t -> t.run('work') })
        capture = LogCapture.start('org.transflux.trace.transition')

        when:
        sm.entity(new Order('o-1', 's1')).transitionTo('s2')

        then:
        def line = capture.messages().first()
        line =~ /^Transition failed, transitionId=t, errorType=java\.lang\.IllegalStateException, compensatedPath=\[\], compensationFailures=\[\], executionId=x, durationMs=\d+$/
        !line.contains('SECRET-MESSAGE')
    }

    def 'a failed transition writes the compensations which threw, by path and error type'() {
        given:
        def listener = ExecutionLogging.atLevel(Level.INFO).transitionListener()
        def sm = machine({ smd ->
            smd.step('undo-fails', { StepDef s -> s
                   .using({ o, c, t -> } as Step)
                   .withCompensation({ o, c, f -> throw new IllegalStateException('SECRET-UNDO') } as Compensation) } as Consumer)
               .step('work', { o, c, t -> throw new IllegalArgumentException('boom') } as Step)
               .onAnyTransitionError('failed', listener)
        }, { t -> t.run('undo-fails').run('work') })
        capture = LogCapture.start('org.transflux.trace.transition')

        when:
        sm.entity(new Order('o-1', 's1')).transitionTo('s2')

        then:
        capture.messages() == ['Transition failed, transitionId=t, errorType=java.lang.IllegalArgumentException, '
                                   + 'compensatedPath=[undo-fails], '
                                   + 'compensationFailures=[undo-fails:java.lang.IllegalStateException], executionId=x']
    }

    def 'a rejected transition writes where it was headed and the condition which rejected it'() {
        given:
        def listener = ExecutionLogging.atLevel(Level.INFO).transitionListener()
        def sm = machine({ smd ->
            smd.onAnyTransitionRejected('rejected', listener)
        }, { t -> t.preCondition('never', { o -> false } as Predicate) })
        capture = LogCapture.start('org.transflux.trace.transition')

        when:
        sm.entity(new Order('o-1', 's1')).transitionTo('s2')

        then:
        capture.messages() == ['Transition rejected, transitionId=t, source=s1, target=s2, firedBy=null, '
                                   + 'conditionId=never, errorType=org.transflux.core.exception.TransfluxConditionException, '
                                   + 'executionId=x']
    }

    def 'a pre-condition which throws is written by its error type, with no condition id'() {
        given:
        def listener = ExecutionLogging.atLevel(Level.INFO).transitionListener()
        def sm = machine({ smd ->
            smd.onAnyTransitionRejected('rejected', listener)
        }, { t -> t.preCondition('gate', { o -> throw new IllegalStateException('SECRET-MESSAGE') } as Predicate) })
        capture = LogCapture.start('org.transflux.trace.transition')

        when:
        sm.entity(new Order('o-1', 's1')).transitionTo('s2')

        then:
        capture.messages() == ['Transition rejected, transitionId=t, source=s1, target=s2, firedBy=null, '
                                   + 'conditionId=null, errorType=java.lang.IllegalStateException, executionId=x']
    }
}
