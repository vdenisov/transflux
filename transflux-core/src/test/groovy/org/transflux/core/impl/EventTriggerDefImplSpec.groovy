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
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.Step
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.BiPredicate
import java.util.function.Consumer
import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

class EventTriggerDefImplSpec extends Specification {

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }


    def 'a configured event trigger fires its transition on its event'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { et -> et.withEventId('PAYMENT') }) })
            .state('s2') })

        when:
        def outcome = sm.entity(new Entity('s1')).processEvent('PAYMENT', null)

        then:
        outcome.firedTriggerId().get() == 'paid'
        outcome.result().get().transitionId() == 't'
    }

    def 'an event trigger declaring no event id is rejected at build'() {
        when:
        build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { et -> }) })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("'paid'")
        e.message.contains('no event id')
    }

    @Unroll
    def 'the last filter declared wins, overriding a previously declared #firstForm filter'() {
        given:
        def seen = []
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t
                .step('op', { e, c, tr -> seen << 'fired' } as Step)
                .eventTrigger('paid', { et -> et.withEventId('PAYMENT') })
                .eventTrigger('paid2', { et ->
                    et.withEventId('OTHER')
                    declareFirst.call(et)
                    et.filter({ payload -> payload == 'accept' } as Predicate) }) })
            .state('s2') })

        when: 'the payload only the last-declared filter accepts is published'
        def accepted = sm.entity(new Entity('s1')).processEvent('OTHER', 'accept')

        then:
        accepted.fired()

        when: 'a payload only the overridden filter would have accepted is published'
        def rejected = sm.entity(new Entity('s1')).processEvent('OTHER', 'reject')

        then:
        !rejected.fired()

        where:
        firstForm     | declareFirst
        'BiPredicate' | { et -> et.filter({ entity, payload -> payload == 'reject' } as BiPredicate) }
        'Predicate'   | { et -> et.filter({ payload -> payload == 'reject' } as Predicate) }
        'expression'  | { et -> et.filter(spel("#event == 'reject'")) }
    }

    def 'a trigger declaring no filter fires on every published event of its id'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { et -> et.withEventId('PAYMENT') }) })
            .state('s2') })

        expect:
        sm.entity(new Entity('s1')).processEvent('PAYMENT', 'anything').fired()
    }

    def 'a second mapping replaces the first'() {
        given:
        def seen = []
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t
                .step('op', { e, c, tr -> seen << c.tag } as Step)
                .eventTrigger('paid', { et -> et
                    .withEventId('PAYMENT')
                    .mapping({ e, ev -> new TestContext('first') } as ContextMapper)
                    .mapping({ e, ev -> new TestContext('second') } as ContextMapper) }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).processEvent('PAYMENT', null)

        then:
        seen == ['second']
    }

    def 'mutating the event-trigger def after its configurer returns is rejected: #mutation'() {
        given:
        EventTriggerDefImpl<Entity, Object> escaped = null
        build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { et ->
                escaped = (EventTriggerDefImpl<Entity, Object>) et
                et.withEventId('PAYMENT') }) })
            .state('s2') })

        when:
        mutate(escaped)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('after its configurer has returned')

        where:
        mutation      | mutate
        'withEventId' | { EventTriggerDefImpl et -> et.withEventId('LATE') }
        'mapping'     | { EventTriggerDefImpl et -> et.mapping({ entity, ev -> null } as ContextMapper) }
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }
}
