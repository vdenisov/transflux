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

import ch.qos.logback.classic.Level
import org.transflux.core.StateMachine
import org.transflux.core.StateMachineDef
import org.transflux.core.TestContext
import org.transflux.core.action.ContextMapper
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import spock.lang.Specification

import java.util.function.BiPredicate
import java.util.function.Consumer
import java.util.function.Predicate

/**
 * The contract behind the trigger-scan logging: {@code processEvent} / {@code processDataChange} can
 * return {@code fired() == false} for four different reasons, and a host reading the log must be
 * able to tell which one applied without guessing.
 */
class StateMachineImplTriggerDiagnosticsSpec extends Specification {

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    static class Payload {
        String kind

        Payload(String kind) {
            this.kind = kind
        }
    }

    LogCapture capture

    def setup() {
        capture = LogCapture.start('org.transflux.trigger')
    }

    def cleanup() {
        capture.stop()
    }

    // --- processEvent ---

    def 'the scan line reports zero candidates when no event trigger leaves the current state'() {
        given: 'the only event trigger leaves s2, while the entity sits in s1'
        def sm = build({ d -> d
            .state('s1')
            .transition('t1', 's1', 's2', {})
            .state('s2')
            .transition('t2', 's2', 's3', { t -> t.eventTrigger('paid', { it.withEventId('PAYMENT') }) })
            .state('s3') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('PAYMENT', null)

        then: 'wrong-source-state has no per-candidate line to carry it - the count is the explanation'
        !result.fired()
        capture.messages()
            .contains('Event dispatch scan, eventId=PAYMENT, currentState=s1, candidates=0, leaving=0')
        capture.messages().contains('No trigger fired, eventId=PAYMENT, currentState=s1')
        capture.messages().every { !it.startsWith('Trigger skipped') }
    }

    def 'a trigger listening for another event is not a candidate, and the two counts say which'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { it.withEventId('PAYMENT') }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('SHIPPED', null)

        then: 'leaving=1 with candidates=0 says a trigger is here but not for this event id'
        !result.fired()
        capture.messages()
            .contains('Event dispatch scan, eventId=SHIPPED, currentState=s1, candidates=0, leaving=1')

        and: 'and it draws no skip line, so the reasons that do explain a miss are not buried'
        capture.messages().every { !it.startsWith('Trigger skipped') }
    }

    def 'a selected trigger reports the type its mapping produced'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t.eventTrigger('paid', { et -> et
                .withEventId('PAYMENT')
                .mapping({ e, ev -> new TestContext('x') } as ContextMapper) }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('PAYMENT', null)

        then:
        result.fired()
        capture.messages().contains("Trigger context mapped, triggerId=paid, contextType=${TestContext.name}".toString())
    }

    def 'a filter that rejects the payload is skipped as filter-rejected'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { et -> et
                .withEventId('PAYMENT')
                .filter({ e, ev -> ((Payload) ev).kind == 'paid' } as BiPredicate) }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('PAYMENT', new Payload('pending'))

        then:
        !result.fired()
        capture.messages().contains('Trigger skipped, triggerId=paid, reason=filter-rejected')
    }

    def 'a fired event trigger reports the trigger and the transition it drives'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { it.withEventId('PAYMENT') }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('PAYMENT', null)

        then:
        result.fired()
        capture.messages().contains('Trigger fired, triggerId=paid, transitionId=t')
        capture.messages().every { !it.startsWith('No trigger fired') }
    }

    def 'the scan explains every candidate it passed over before firing'() {
        given: 'a non-candidate, a candidate its filter rejects, then one that fires'
        def sm = build({ d -> d
            .state('s1')
            .transition('wrong-event', 's1', 's2', { t -> t.eventTrigger('other-event', { it.withEventId('SHIPPED') }) })
            .transition('filtered', 's1', 's2', { t -> t.eventTrigger('rejects', { et -> et
                .withEventId('PAYMENT')
                .filter({ e, ev -> false } as BiPredicate) }) })
            .transition('accepts', 's1', 's2', { t -> t.eventTrigger('winner', { it.withEventId('PAYMENT') }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('PAYMENT', null)

        then:
        result.firedTriggerId().get() == 'winner'

        and: 'one skip line per passed-over candidate, and nothing unexplained'
        def skips = capture.messages().findAll { it.startsWith('Trigger skipped') }
        skips == ['Trigger skipped, triggerId=rejects, reason=filter-rejected']
        capture.messages().contains('Trigger fired, triggerId=winner, transitionId=accepts')

        and: 'the trigger listening for SHIPPED shows up as the gap between the two counts'
        capture.messages()
            .contains('Event dispatch scan, eventId=PAYMENT, currentState=s1, candidates=2, leaving=3')
    }

    // --- processDataChange ---

    def 'the scan line reports zero candidates when no data trigger leaves the current state'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t1', 's1', 's2', {})
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processDataChange()

        then:
        !result.fired()
        capture.messages().contains('Data change dispatch scan, currentState=s1, candidates=0')
        capture.messages().contains('No trigger fired, currentState=s1')
    }

    def 'a gate that does not hold is skipped as gate-rejected'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.dataTrigger('ready', { dt ->
                dt.condition('never', { Entity e -> false } as Predicate) }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processDataChange()

        then:
        !result.fired()
        capture.messages().contains('Data change dispatch scan, currentState=s1, candidates=1')
        capture.messages().contains('Trigger skipped, triggerId=ready, reason=gate-rejected')
        capture.messages().contains('No trigger fired, currentState=s1')
    }

    def 'a held gate reports the trigger and the transition it drives'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.dataTrigger('ready', { dt ->
                dt.condition('always', { Entity e -> true } as Predicate) }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processDataChange()

        then:
        result.fired()
        capture.messages().contains('Trigger fired, triggerId=ready, transitionId=t')
    }

    // --- fire ---

    def 'a manual fire reports the trigger and the transition it drives'() {
        given: 'the path that has no scan to explain it, and so is the easiest one to leave silent'
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.manualTrigger('go') })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).fire('go')

        then: 'Trigger fired is a complete record of firings, not just of the dispatched ones'
        capture.messages().contains('Trigger fired, triggerId=go, transitionId=t')
    }

    // --- level discipline ---

    def 'the trigger tree stays below INFO across every dispatch path'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('manual', 's1', 's2', { t -> t.manualTrigger('go') })
            .transition('evt', 's1', 's2', { t -> t.eventTrigger('paid', { it.withEventId('PAYMENT') }) })
            .transition('data', 's1', 's2', { t -> t.dataTrigger('ready', { dt ->
                dt.condition('never', { Entity e -> false } as Predicate) }) })
            .state('s2') })

        when: 'a scan that fires nothing, a scan that fires, and a manual fire'
        sm.entity(new Entity('s1')).processDataChange()
        sm.entity(new Entity('s1')).processEvent('PAYMENT', null)
        sm.entity(new Entity('s1')).fire('go')

        then: 'the capture is at TRACE, so anything promoted to INFO would show up here'
        !capture.events().isEmpty()
        capture.messagesAtOrAbove(Level.INFO).isEmpty()
    }

    // --- logger placement ---

    def 'every scan line lands on the trigger logger'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { it.withEventId('PAYMENT') }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).processEvent('SHIPPED', null)

        then:
        !capture.events().isEmpty()
        capture.events().every { it.loggerName == 'org.transflux.trigger' }
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }
}
