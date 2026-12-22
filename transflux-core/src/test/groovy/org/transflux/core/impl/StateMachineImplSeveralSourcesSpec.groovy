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
import org.transflux.core.action.ContextMapper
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

class StateMachineImplSeveralSourcesSpec extends Specification {

    static class Entity {
        String state
        List<String> trail = []

        Entity(String state) {
            this.state = state
        }
    }

    def 'one transition leaves any of its source states, and reports the one it left'() {
        given:
        def seen = []
        def sm = build({ d -> d
            .state('active', { s -> s.onExit('left', { e, c, ch -> seen << "exit:${ch.state().id}" } as StateListener) })
            .state('suspended', { s -> s.onExit('left-too', { e, c, ch -> seen << "exit:${ch.state().id}" } as StateListener) })
            .state('cancelled')
            .transition('cancel', ['active', 'suspended'], 'cancelled', { t -> t
                .preCondition('probe', { e, c, tr -> seen << "pre:${tr.sourceStateId}"; true } as Condition)
                .onComplete('done', { e, c, x -> seen << "complete:${x.transition().sourceStateId}" } as TransitionListener)
                .step('work', { e, c, tr -> e.trail << tr.sourceStateId } as Step) }) })
        def fromActive = new Entity('active')
        def fromSuspended = new Entity('suspended')

        when:
        def first = sm.entity(fromActive).transitionTo('cancelled')
        def second = sm.entity(fromSuspended).transitionTo('cancelled')

        then:
        [first, second]*.success == [true, true]
        [first, second]*.sourceStateId == ['active', 'suspended']
        [first, second]*.transitionId == ['cancel', 'cancel']
        [fromActive, fromSuspended]*.state == ['cancelled', 'cancelled']
        fromActive.trail == ['active']
        fromSuspended.trail == ['suspended']
        seen == ['pre:active', 'complete:active', 'exit:active',
                 'pre:suspended', 'complete:suspended', 'exit:suspended']
    }

    def 'its triggers fire from every source state'() {
        given:
        def sm = build({ d -> d
            .state('active')
            .state('suspended')
            .state('draft')
            .state('cancelled')
            .transition('cancel', ['active', 'suspended'], 'cancelled', TestContext, { t -> t
                .manualTrigger('cancel-now')
                .eventTrigger('on-cancel', { et -> et
                    .withEventId('CANCELLED')
                    .mapping({ e, ev -> new TestContext('x') } as ContextMapper) }) }) })

        expect:
        sm.entity(new Entity('active')).fire('cancel-now', new TestContext('x')).success
        sm.entity(new Entity('suspended')).processEvent('CANCELLED', null).fired()
        sm.entity(new Entity('suspended')).canFire('cancel-now', new TestContext('x'))
        !sm.entity(new Entity('draft')).canFire('cancel-now', new TestContext('x'))
        sm.entity(new Entity('suspended')).availableTransitions(new TestContext('x'))*.sourceStateId == ['suspended']
    }

    def 'naming it from a state it does not leave lists its source states'() {
        given:
        def sm = build({ d -> d
            .state('active')
            .state('suspended')
            .state('draft')
            .state('cancelled')
            .transition('cancel', ['active', 'suspended'], 'cancelled', {}) })

        when:
        sm.entity(new Entity('draft')).execute('cancel')

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Entity is in state 'draft' but transition 'cancel' requires source state one of [active, suspended]"
    }

    def 'a source list is refused when #problem'() {
        when:
        build({ d -> d
            .state('a')
            .state('b')
            .transition('t', sources, 'b', {}) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        problem                  | sources    || message
        'it is empty'            | []         || "Transition 't' leaves no state"
        'it names a state twice' | ['a', 'a'] || "Transition 't' leaves state 'a' twice"
        'a state is undeclared'  | ['a', 'x'] || "Transition 't' leaves state 'x', which is not declared"
    }

    def 'a shared trigger may not sit on two transitions leaving one of its sources'() {
        when:
        build({ d -> d
            .manualTrigger('cancel')
            .state('active')
            .state('suspended')
            .state('cancelled')
            .transition('cancel-any', ['active', 'suspended'], 'cancelled', { t -> t.trigger('cancel') })
            .transition('cancel-suspended', 'suspended', 'active', { t -> t.trigger('cancel') }) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("transitions 'cancel-any' and 'cancel-suspended', which both leave state 'suspended'")
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = Transflux.defineStateMachine(Entity)
            .withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(smd)
        smd.build()
    }
}
