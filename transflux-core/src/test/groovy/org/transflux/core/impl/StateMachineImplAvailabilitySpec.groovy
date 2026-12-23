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

import org.transflux.core.StateMachine
import org.transflux.core.StateMachineDef
import org.transflux.core.TestContext
import org.transflux.core.Transflux
import org.transflux.core.action.Step
import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateListener
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.TransitionListener
import spock.lang.Specification

import java.util.function.Consumer
import java.util.function.Predicate

class StateMachineImplAvailabilitySpec extends Specification {

    static class Entity {
        String state
        boolean allowed = true

        Entity(String state) {
            this.state = state
        }
    }

    // canTransitionTo

    def 'canTransitionTo answers whether transitionTo would start'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.preCondition('allowed', { Entity e -> e.allowed } as Predicate) })
            .state('s2')
            .state('s3') })

        expect:
        sm.entity(new Entity('s1')).canTransitionTo('s2')
        !sm.entity(new Entity('s1').tap { allowed = false }).canTransitionTo('s2')
        !sm.entity(new Entity('s1')).canTransitionTo('s3')
        !sm.entity(new Entity('s2')).canTransitionTo('s2')
    }

    def 'canTransitionTo is false for a context the transition does not accept'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('typed', 's1', 's2', TestContext, {})
            .transition('none', 's1', 's3', Void, {})
            .state('s2')
            .state('s3') })
        def binding = sm.entity(new Entity('s1'))

        expect:
        binding.canTransitionTo('s2', new TestContext('x'))
        !binding.canTransitionTo('s2')
        !binding.canTransitionTo('s2', 'wrong type')
        binding.canTransitionTo('s3')
        !binding.canTransitionTo('s3', new TestContext('x'))
    }

    def 'canTransitionTo throws for #what'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('a', 's1', 's2', {})
            .transition('b', 's1', 's2', {})
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).canTransitionTo(target)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains(message)

        where:
        what                  | target    || message
        'an unknown state'    | 'nowhere' || "State 'nowhere' does not exist"
        'an ambiguous target' | 's2'      || "Multiple transitions exist from state 's1' to state 's2'"
    }

    // canFire

    def 'canFire weighs the transition pre-conditions, then the trigger ones'() {
        given:
        def evaluated = []
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition('own', { Entity e -> evaluated << 'own'; e.allowed } as Predicate)
                .manualTrigger('go', { mt -> mt
                    .preCondition('trigger', { Entity e -> evaluated << 'trigger'; e.state == 's1' } as Predicate) }) })
            .state('s2') })

        when:
        def allowed = sm.entity(new Entity('s1')).canFire('go')
        def refused = sm.entity(new Entity('s1').tap { it.allowed = false }).canFire('go')

        then:
        allowed
        !refused
        evaluated == ['own', 'trigger', 'own']
    }

    def 'canFire is false when the trigger rejects, leaves another state, or the context does not fit'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t
                .manualTrigger('go', { mt -> mt.preCondition('never', { Entity e -> false } as Predicate) })
                .manualTrigger('plain') })
            .state('s2') })

        expect:
        !sm.entity(new Entity('s1')).canFire('go', new TestContext('x'))
        sm.entity(new Entity('s1')).canFire('plain', new TestContext('x'))
        !sm.entity(new Entity('s1')).canFire('plain')
        !sm.entity(new Entity('s2')).canFire('plain', new TestContext('x'))
    }

    def 'canFire throws for #what'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .eventTrigger('evt', { et -> et.withEventId('happened') })
                .dataTrigger('data', { dt -> dt.condition('gate', { Entity e -> true } as Predicate) }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).canFire(triggerId)

        then:
        thrown(TransfluxValidationException)

        where:
        what               | triggerId
        'an unknown id'    | 'missing'
        'an event trigger' | 'evt'
        'a data trigger'   | 'data'
    }

    // canExecute

    def 'canExecute answers whether execute would start'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .state('s2')
            .state('s3')
            .transition('guarded', 's1', 's2', { t -> t.preCondition('allowed', { Entity e -> e.allowed } as Predicate) })
            .transition('parallel', 's1', 's2', {})
            .transition('either', ['s1', 's3'], 's2', {}) })

        expect: 'two transitions sharing a source and a target are told apart by id'
        sm.entity(new Entity('s1')).canExecute('guarded')
        !sm.entity(new Entity('s1').tap { allowed = false }).canExecute('guarded')
        sm.entity(new Entity('s1').tap { allowed = false }).canExecute('parallel')

        and: 'a transition leaving another state is not startable'
        !sm.entity(new Entity('s2')).canExecute('guarded')

        and: 'a transition listing several sources answers for each'
        sm.entity(new Entity('s1')).canExecute('either')
        sm.entity(new Entity('s3')).canExecute('either')
    }

    def 'canExecute is false for a context the transition does not accept'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('typed', 's1', 's2', TestContext, {})
            .transition('none', 's1', 's3', Void, {})
            .state('s2')
            .state('s3') })
        def binding = sm.entity(new Entity('s1'))

        expect:
        binding.canExecute('typed', new TestContext('x'))
        !binding.canExecute('typed')
        !binding.canExecute('typed', 'wrong type')
        binding.canExecute('none')
        !binding.canExecute('none', new TestContext('x'))
    }

    def 'canExecute throws for #what'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', {})
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).canExecute(transitionId)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains(message)

        where:
        what            | transitionId || message
        'an unknown id' | 'missing'    || "Transition 'missing' does not exist"
        'a blank id'    | ' '          || 'Transition ID'
    }

    // availableTransitions

    def 'availableTransitions lists the startable transitions leaving the current state, in declaration order'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('first', 's1', 's2', {})
            .transition('refused', 's1', 's3', { t -> t.preCondition('never', { Entity e -> false } as Predicate) })
            .transition('typed', 's1', 's3', TestContext, {})
            .transition('second', 's1', 's1', {})
            .transition('elsewhere', 's2', 's3', {})
            .state('s2')
            .state('s3') })

        when:
        def available = sm.entity(new Entity('s1')).availableTransitions()

        then:
        available*.id == ['first', 'second']
        available*.sourceStateId == ['s1', 's1']
        available*.targetStateId == ['s2', 's1']
    }

    def 'availableTransitions passes the context on, and ignores trigger pre-conditions'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('typed', 's1', 's2', TestContext, { t -> t
                .manualTrigger('go', { mt -> mt.preCondition('never', { Entity e -> false } as Predicate) }) })
            .state('s2') })

        expect:
        sm.entity(new Entity('s1')).availableTransitions(new TestContext('x'))*.id == ['typed']
        sm.entity(new Entity('s1')).availableTransitions().isEmpty()
    }

    // every query

    def 'a query executes nothing and notifies nothing, and its conditions see the read-only transition'() {
        given:
        def log = []
        def seen = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1', { st -> st.onExit('leave', { e, c, ch -> log << 'exit' } as StateListener) })
            .transition('t', 's1', 's2', { t -> t
                .preCondition('probe', { e, c, tr -> seen << tr; true } as Condition)
                .onStart('start', { e, c, x -> log << 'start' } as TransitionListener)
                .step('work', { e, c, tr -> log << 'work' } as Step)
                .manualTrigger('go') })
            .state('s2')
            .onAnyStateEntry('enter', { e, c, ch -> log << 'entry' } as StateListener) })

        when:
        def binding = sm.entity(entity)
        binding.canTransitionTo('s2')
        binding.canFire('go')
        binding.canExecute('t')
        binding.availableTransitions()

        then:
        log.isEmpty()
        entity.state == 's1'
        seen.size() == 4
        seen.every { it.id == 't' }
    }

    def 'a pre-condition that throws propagates out of #query'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t ->
                t.preCondition('boom', { Entity e -> throw new IllegalStateException('boom') } as Predicate) })
            .state('s2') })

        when:
        ask(sm.entity(new Entity('s1')))

        then:
        thrown(IllegalStateException)

        where:
        query             | ask
        'canTransitionTo' | { it.canTransitionTo('s2') }
        'canExecute'      | { it.canExecute('t') }
    }

    def 'a refused context is logged as one token naming both types'() {
        given:
        def capture = LogCapture.start('org.transflux.execution.transition')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', TestContext, {})
            .state('s2') })

        when:
        def startable = sm.entity(new Entity('s1')).canTransitionTo('s2', 'not a TestContext')

        then:
        !startable
        capture.messages().contains('Transition queried, transitionId=t, startable=false, reason=context-incompatible('
            + "expects=${TestContext.name};got=java.lang.String)".toString())

        and: 'the reason value carries neither the field separator nor whitespace'
        def reason = capture.messages().find { it.startsWith('Transition queried') }.split('reason=')[1]
        !reason.contains(', ')
        !reason.contains(' ')

        cleanup:
        capture.stop()
    }

    def 'a Void-context transition renders its expected type without a space'() {
        given: 'the reason token would otherwise read "expects=Void (no context)"'
        def capture = LogCapture.start('org.transflux.execution.transition')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', Void, {})
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).canTransitionTo('s2', 'unwanted')

        then:
        capture.messages().contains('Transition queried, transitionId=t, startable=false, '
            + 'reason=context-incompatible(expects=Void;got=java.lang.String)')

        cleanup:
        capture.stop()
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = Transflux.defineStateMachine(Entity)
            .withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(smd)
        smd.build()
    }
}
