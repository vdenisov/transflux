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

package org.transflux.core.impl

import org.slf4j.event.Level
import org.transflux.core.StateMachineDef
import org.transflux.core.action.Step
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.logging.ExecutionLogging
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateListener
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.TransitionListener
import spock.lang.Specification

import java.util.function.Consumer
import java.util.function.Predicate
import java.util.function.Supplier

/**
 * The one-call registration: what it attaches, under which ids, and the trace a transition leaves.
 */
class StateMachineDefImplExecutionLoggingSpec extends Specification {

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    LogCapture capture

    def cleanup() {
        capture?.stop()
    }

    def 'a transition leaves the whole trace, in execution order and under one execution id, on the trace subtree'() {
        given:
        def smd = definition()
        smd.withExecutionLogging(ExecutionLogging.atLevel(Level.INFO))
        def sm = smd.build()
        capture = LogCapture.start('org.transflux.trace')

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        capture.messages() == [
            'Transition started, transitionId=t, source=s1, target=s2, firedBy=null, executionId=x',
            'Action started, path=work, kind=STEP, executionId=x',
            'Action completed, path=work, executionId=x',
            'Transition completed, transitionId=t, executedPath=[work], executionId=x',
            'State exited, stateId=s1, transitionId=t, executionId=x',
            'State entered, stateId=s2, transitionId=t, executionId=x'
        ]
    }

    def 'a rejected transition leaves one line, under its execution id'() {
        given:
        def smd = definition({ t -> t.preCondition('never', { e -> false } as Predicate) })
        smd.withExecutionLogging(ExecutionLogging.atLevel(Level.INFO))
        def sm = smd.build()
        capture = LogCapture.start('org.transflux.trace')

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        capture.messages() == [
            'Transition rejected, transitionId=t, source=s1, target=s2, firedBy=null, conditionId=never, '
                + 'errorType=org.transflux.core.exception.TransfluxConditionException, executionId=x'
        ]
    }

    def 'withExecutionLogging() logs at DEBUG'() {
        given:
        def smd = definition()
        smd.withExecutionLogging()
        def sm = smd.build()
        capture = LogCapture.start('org.transflux.trace')

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        !capture.events().isEmpty()
        capture.events().every { it.level.toString() == 'DEBUG' }
    }

    def 'declaring it twice fails on the listener ids'() {
        given:
        def smd = definition()
        smd.withExecutionLogging()

        when:
        smd.withExecutionLogging()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('transflux-log-state-entry')
    }

    def 'its hooks hold its ids, so a host listener cannot reuse one there'() {
        given:
        def smd = definition()
        smd.withExecutionLogging()

        when:
        smd."$hook"(id, { e, c, change -> } as StateListener)

        then:
        thrown(TransfluxValidationException)

        where:
        hook              | id
        'onAnyStateEntry' | 'transflux-log-state-entry'
        'onAnyStateExit'  | 'transflux-log-state-exit'
    }

    def 'its transition hooks hold its ids too: #hook'() {
        given:
        def smd = definition()
        smd.withExecutionLogging()

        when:
        smd."$hook"(id, { e, c, x -> } as TransitionListener)

        then:
        thrown(TransfluxValidationException)

        where:
        hook                      | id
        'onAnyTransitionStart'    | 'transflux-log-transition-start'
        'onAnyTransitionComplete' | 'transflux-log-transition-complete'
        'onAnyTransitionError'    | 'transflux-log-transition-error'
        'onAnyTransitionRejected' | 'transflux-log-transition-rejected'
    }

    def 'the ids are published as constants'() {
        expect: 'the values are contract - a host may have written them as literals'
        ExecutionLogging.STATE_ENTRY_LISTENER_ID == 'transflux-log-state-entry'
        ExecutionLogging.STATE_EXIT_LISTENER_ID == 'transflux-log-state-exit'
        ExecutionLogging.TRANSITION_START_LISTENER_ID == 'transflux-log-transition-start'
        ExecutionLogging.TRANSITION_COMPLETE_LISTENER_ID == 'transflux-log-transition-complete'
        ExecutionLogging.TRANSITION_ERROR_LISTENER_ID == 'transflux-log-transition-error'
        ExecutionLogging.TRANSITION_REJECTED_LISTENER_ID == 'transflux-log-transition-rejected'
        ExecutionLogging.ACTION_START_LISTENER_ID == 'transflux-log-action-start'
        ExecutionLogging.ACTION_COMPLETE_LISTENER_ID == 'transflux-log-action-complete'
        ExecutionLogging.ACTION_ERROR_LISTENER_ID == 'transflux-log-action-error'
    }

    def 'null options are refused'() {
        when:
        definition().withExecutionLogging(null)

        then:
        thrown(TransfluxValidationException)
    }

    private static StateMachineDefImpl<Entity> definition() {
        return definition({ t -> })
    }

    private static StateMachineDefImpl<Entity> definition(Closure extra) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
            .withExecutionIdFactory({ 'x' } as Supplier<String>)
            .step('work', { e, c, t -> } as Step)
        builder.state('s1')
            .transition('t', 's1', 's2', { t -> extra.call(t); t.run('work') } as Consumer)
        builder.state('s2')
        return smd
    }
}
