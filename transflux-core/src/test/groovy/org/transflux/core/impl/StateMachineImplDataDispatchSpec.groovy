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
import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxContextException
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.Step
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import spock.lang.Specification

import java.util.function.Consumer
import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

class StateMachineImplDataDispatchSpec extends Specification {

    static class Entity {
        String state
        int priority

        Entity(String state, int priority = 0) {
            this.state = state
            this.priority = priority
        }
    }

    def 'processDataChange fires when the gate holds and skips when it does not'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.dataTrigger('hot', { dt -> dt
                .condition('high', { e -> e.priority > 5 } as Predicate) }) })
            .state('s2') })

        expect:
        !sm.entity(new Entity('s1', 3)).processDataChange().fired()

        when:
        def entity = new Entity('s1', 9)
        def result = sm.entity(entity).processDataChange()

        then:
        result.fired()
        result.firedTriggerId().get() == 'hot'
        result.result().get().success
        entity.state == 's2'
    }

    def 'the gate is evaluated against the entity alone: #form'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t.dataTrigger('hot', { dt -> declare(dt)
                .mapping({ e, none -> new TestContext('go') } as ContextMapper) }) })
            .state('s2') })

        expect:
        sm.entity(new Entity('s1', 9)).processDataChange().fired()
        !sm.entity(new Entity('s1', 1)).processDataChange().fired()

        where:
        form         | declare
        'expression' | { dt -> dt.condition(spel('priority > 5 && #context == null')) }
        'condition'  | { dt -> dt.condition('high', { e, c, tr -> c == null && e.priority > 5 } as Condition) }
    }

    def 'when two gates hold, the first declared fires'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t1', 's1', 's2', { t -> t.dataTrigger('first', { dt -> dt
                .condition('any', { e -> true } as Predicate) }) })
            .transition('t2', 's1', 's3', { t -> t.dataTrigger('second', { dt -> dt
                .condition('alsoAny', { e -> true } as Predicate) }) })
            .state('s2')
            .state('s3') })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).processDataChange()

        then:
        result.fired()
        result.firedTriggerId().get() == 'first'
        entity.state == 's2'
    }

    def 'the mapping builds the firing context from the entity, and is handed no payload'() {
        given:
        def seen = []
        def payloads = []
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t
                .step('op', { e, c, tr -> seen.add(c.tag) } as Step)
                .dataTrigger('hot', { dt -> dt
                    .condition('any', { e -> true } as Predicate)
                    .mapping({ e, none -> payloads << none; new TestContext('p' + e.priority) } as ContextMapper) }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1', 7)).processDataChange()

        then:
        seen == ['p7']
        payloads == [null]
    }

    def 'a data trigger does not fire until processDataChange is called'() {
        given:
        def fired = []
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t
                .step('op', { e, c, tr -> fired.add(e) } as Step)
                .dataTrigger('hot', { dt -> dt.condition('any', { e -> true } as Predicate) }) })
            .state('s2') })
        def entity = new Entity('s1')

        expect: 'building and holding the machine fires nothing on its own'
        fired.isEmpty()
        entity.state == 's1'

        when: 'the host explicitly requests re-evaluation'
        sm.entity(entity).processDataChange()

        then:
        fired == [entity]
        entity.state == 's2'
    }

    def 'only triggers leaving the current state are eligible'() {
        given:
        def sm = build({ d -> d
            .state('s1')
            .transition('t1', 's1', 's2', { t -> t.dataTrigger('from-s1', { dt -> dt
                .condition('any', { e -> true } as Predicate) }) })
            .state('s2')
            .transition('t2', 's2', 's3', { t -> t.dataTrigger('from-s2', { dt -> dt
                .condition('any2', { e -> true } as Predicate) }) })
            .state('s3') })

        when: 'the entity is in s2, the s1 trigger is not eligible'
        def entity = new Entity('s2')
        def result = sm.entity(entity).processDataChange()

        then:
        result.fired()
        result.firedTriggerId().get() == 'from-s2'
        entity.state == 's3'
    }

    def 'a gate that throws is attributed to its trigger and keeps the original cause'() {
        given:
        def boom = new IllegalStateException('entity had no priority')
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.dataTrigger('hot', { dt -> dt
                .condition('explodes', { e -> throw boom } as Predicate) }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).processDataChange()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("Data trigger 'hot' gate condition failed")
        e.message.contains(boom.class.name)
        !e.message.contains('entity had no priority')
        e.cause === boom
    }

    def 'a mapping that produces #desc for a typed transition is refused, naming the trigger, with nothing started'() {
        given:
        def entity = new Entity('s1')
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t.dataTrigger('hot', { dt -> dt
                .condition('any', { e -> true } as Predicate)
                .mapping({ e, none -> produced } as ContextMapper) }) })
            .state('s2') })

        when:
        sm.entity(entity).processDataChange()

        then:
        def e = thrown(TransfluxContextException)
        e.subjectId == 'hot'
        e.message == "Data trigger 'hot' fires transition 't', declared for context ${TestContext.name}, but its mapping produced ${desc}".toString()
        entity.state == 's1'

        where:
        produced        || desc
        null            || 'null'
        'not-a-context' || 'a java.lang.String'
    }

    def 'a selected data trigger whose mapping fails does not hand over to a later trigger'() {
        given:
        def entity = new Entity('s1')
        def sm = build({ d -> d.state('s1')
            .transition('typed', 's1', 's2', TestContext, { t -> t.dataTrigger('first', { dt -> dt
                .condition('always', { e -> true } as Predicate)
                .mapping({ e, none -> throw new IllegalStateException('no period') } as ContextMapper) }) })
            .transition('untyped', 's1', 's3', { t -> t.dataTrigger('second', { dt -> dt
                .condition('always2', { e -> true } as Predicate) }) })
            .state('s2')
            .state('s3') })

        when:
        sm.entity(entity).processDataChange()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Data trigger 'first' mapping failed: java.lang.IllegalStateException"
        entity.state == 's1'
    }

    def 'a typed transition whose data trigger declares no mapping fails the build'() {
        when:
        build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t.dataTrigger('hot', { dt -> dt
                .condition('any', { e -> true } as Predicate) }) })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Transition 't' (context ${TestContext.name}) fires data trigger 'hot', which declares no mapping;".toString() +
            ' the trigger builds the context of the transition it fires'
    }

    def 'a Void transition whose data trigger declares a mapping fails the build'() {
        when:
        build({ d -> d.state('s1')
            .transition('t', 's1', 's2', Void, { t -> t.dataTrigger('hot', { dt -> dt
                .condition('any', { e -> true } as Predicate)
                .mapping({ e, none -> null } as ContextMapper) }) })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Transition 't' (context Void) fires data trigger 'hot', which declares a mapping;" +
            ' a Void transition runs with no context'
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }
}
