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
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.TransitionListener
import org.transflux.core.trigger.DataTrigger
import org.transflux.core.trigger.EventTrigger
import org.transflux.core.trigger.ManualTrigger
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer
import java.util.function.Predicate

class StateMachineImplTriggerKindSpec extends Specification {

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    def 'a listener tells the trigger kinds apart by subtype'() {
        given:
        def firedBy = []
        def sm = mixedMachine({ d -> d.onAnyTransitionComplete('capture',
            { e, c, x -> firedBy << x.firedBy() } as TransitionListener) })

        when:
        sm.entity(new Entity('s1')).fire('m')
        sm.entity(new Entity('s1')).processEvent('EVT', null)
        sm.entity(new Entity('s1')).processDataChange()

        then:
        firedBy[0] instanceof ManualTrigger
        firedBy[1] instanceof EventTrigger
        (firedBy[1] as EventTrigger).eventId == 'EVT'
        firedBy[2] instanceof DataTrigger
    }

    def 'one event declared in place on two transitions under one id is advised to register the trigger once'() {
        when:
        build({ d -> d.state('s1')
            .transition('t1', 's1', 's2', { t -> t.eventTrigger('paid', { it.withEventId('paid') }) })
            .transition('t2', 's1', 's3', { t -> t.eventTrigger('paid', { it.withEventId('paid') }) })
            .state('s2')
            .state('s3') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Trigger id 'paid' is declared on transition 't1' and on transition 't2'; ids are unique" +
            " across this state machine's triggers; to fire several transitions on one event, register the trigger" +
            " once with eventTrigger(...) and attach it to each with trigger(id)"
    }

    def 'two event triggers clashing on id but not on event get no such advice'() {
        when:
        build({ d -> d.state('s1')
            .transition('t1', 's1', 's2', { t -> t.eventTrigger('dup', { it.withEventId('A') }) })
            .transition('t2', 's1', 's3', { t -> t.eventTrigger('dup', { it.withEventId('B') }) })
            .state('s2')
            .state('s3') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.endsWith("ids are unique across this state machine's triggers")
    }

    def 'a trigger id reused across two kinds is rejected at build'() {
        when:
        build({ d -> d.state('s1')
            .transition('t1', 's1', 's2', { t -> t.manualTrigger('dup') })
            .transition('t2', 's1', 's3', { t -> t.eventTrigger('dup', { it.withEventId('EVT') }) })
            .state('s2')
            .state('s3') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("Trigger id 'dup' is declared on transition 't1' and on transition 't2'")
    }

    @Unroll
    def 'fire() rejects #kind trigger id "#triggerId", pointing at #entryPoint'() {
        given:
        def sm = mixedMachine()

        when:
        sm.entity(new Entity('s1')).fire(triggerId)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("'${triggerId}'")
        e.message.contains(kind)
        e.message.contains('cannot be fired directly')
        e.message.contains(entryPoint)

        where:
        triggerId | kind              || entryPoint
        'e'       | 'an event trigger' || 'processEvent'
        'd'       | 'a data trigger'   || 'processDataChange'
    }

    def 'fire() still accepts a manual trigger id'() {
        given:
        def sm = mixedMachine()
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).fire('m')

        then:
        result.success
        entity.state == 's2'
    }

    def 'firing an event trigger id does not bypass its filter by executing the transition'() {
        given:
        def entity = new Entity('s1')
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('gated', { et -> et
                .withEventId('EVT')
                .filter({ payload -> false } as Predicate) }) })
            .state('s2') })

        when:
        sm.entity(entity).fire('gated')

        then:
        thrown(TransfluxValidationException)
        entity.state == 's1'
    }

    private static StateMachine<Entity> mixedMachine(Consumer<StateMachineDef<Entity>> extra = { d -> }) {
        return build({ d -> extra.accept(d); d.state('s1')
            .transition('t1', 's1', 's2', { t -> t.manualTrigger('m') })
            .transition('t2', 's1', 's3', { t -> t.eventTrigger('e', { it.withEventId('EVT') }) })
            .transition('t3', 's1', 's4', { t -> t.dataTrigger('d', { dt -> dt.condition('any', { e -> true } as Predicate) }) })
            .state('s2')
            .state('s3')
            .state('s4') })
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }
}
