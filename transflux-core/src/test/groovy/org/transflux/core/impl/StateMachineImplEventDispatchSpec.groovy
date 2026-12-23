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
import org.transflux.core.exception.TransfluxContextException
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.Step
import org.transflux.core.transition.TransitionListener
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import spock.lang.Specification

import java.util.function.BiPredicate
import java.util.function.Consumer
import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

class StateMachineImplEventDispatchSpec extends Specification {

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


    def 'processEvent fires the trigger whose event id matches'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid-trigger', { it.withEventId('PAYMENT') }) })
            .state('s2') })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).processEvent('PAYMENT', null)

        then:
        result.fired()
        result.firedTriggerId().get() == 'paid-trigger'
        result.result().get().success
        entity.state == 's2'
    }

    def 'processEvent with no matching event id fires nothing'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid-trigger', { it.withEventId('PAYMENT') }) })
            .state('s2') })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).processEvent('SHIPPED', null)

        then:
        !result.fired()
        result.result().isEmpty()
        result.firedTriggerId().isEmpty()
        entity.state == 's1'
    }

    def 'a filter that rejects the payload skips the trigger'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { et -> et
                .withEventId('PAYMENT')
                .filter({ e, ev -> ((Payload) ev).kind == 'paid' } as BiPredicate) }) })
            .state('s2') })

        expect:
        !sm.entity(new Entity('s1')).processEvent('PAYMENT', new Payload('pending')).fired()
        sm.entity(new Entity('s1')).processEvent('PAYMENT', new Payload('paid')).fired()
    }

    def 'an expression filter binds the entity as root and the payload as #event, and no context'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('paid', { et -> et
                .withEventId('PAYMENT')
                .filter(spel("state == 's1' && #event.kind == 'paid' && #context == null")) }) })
            .state('s2') })

        expect:
        sm.entity(new Entity('s1')).processEvent('PAYMENT', new Payload('paid')).fired()
        !sm.entity(new Entity('s1')).processEvent('PAYMENT', new Payload('pending')).fired()
    }

    def 'among triggers on different transitions, the first declared whose filter passes fires'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t1', 's1', 's2', { t -> t.eventTrigger('first', { et -> et
                .withEventId('GO').filter({ e, ev -> false } as BiPredicate) }) })
            .transition('t2', 's1', 's3', { t -> t.eventTrigger('second', { et -> et
                .withEventId('GO') }) })
            .state('s2')
            .state('s3') })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).processEvent('GO', null)

        then:
        result.fired()
        result.firedTriggerId().get() == 'second'
        entity.state == 's3'
    }

    def 'a filter passing but a transition pre-condition failing reports a fired failure without trying the next trigger'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t1', 's1', 's2', { t -> t
                .preCondition('blocked', { e -> false } as Predicate)
                .eventTrigger('first', { it.withEventId('GO') }) })
            .transition('t2', 's1', 's3', { t -> t.eventTrigger('second', { it.withEventId('GO') }) })
            .state('s2')
            .state('s3') })
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).processEvent('GO', null)

        then:
        result.fired()
        result.firedTriggerId().get() == 'first'
        result.result().get().failure()
        entity.state == 's1'
    }

    def 'the mapping builds the firing context from the entity and the payload'() {
        given:
        def seen = []
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t
                .step('op', { e, c, tr -> seen.add(c.tag) } as Step)
                .eventTrigger('go', { et -> et
                    .withEventId('GO')
                    .mapping({ e, ev -> new TestContext(e.state + ':' + ((Payload) ev).kind) } as ContextMapper) }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('GO', new Payload('paid'))

        then:
        result.fired()
        seen == ['s1:paid']
    }

    def 'on an Object transition the mapping result is passed as produced: #produced'() {
        given:
        def seen = []
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t
                .step('op', { e, c, tr -> seen.add(c) } as Step)
                .eventTrigger('go', { et -> et.withEventId('GO').mapping({ e, ev -> produced } as ContextMapper) }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('GO', null)

        then:
        result.result().get().success
        seen == [produced]

        where:
        produced << ['anything', null]
    }

    def 'without a mapping the transition runs with no context: #context'() {
        given:
        def seen = []
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', context, { t -> t
                .step('op', { e, c, tr -> seen.add(c) } as Step)
                .eventTrigger('go', { it.withEventId('GO') }) })
            .state('s2') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('GO', 'payload')

        then:
        result.result().get().success
        seen == [null]

        where:
        context << [Object, Void]
    }

    def 'only the trigger whose filter passed is mapped'() {
        given:
        def mapped = []
        def sm = build({ d -> d.state('s1')
            .transition('t1', 's1', 's2', TestContext, { t -> t.eventTrigger('first', { et -> et
                .withEventId('GO')
                .filter({ ev -> false } as Predicate)
                .mapping({ e, ev -> mapped << 'first'; new TestContext('first') } as ContextMapper) }) })
            .transition('t2', 's1', 's3', TestContext, { t -> t.eventTrigger('second', { et -> et
                .withEventId('GO')
                .mapping({ e, ev -> mapped << 'second'; new TestContext('second') } as ContextMapper) }) })
            .state('s2')
            .state('s3') })

        when:
        def result = sm.entity(new Entity('s1')).processEvent('GO', null)

        then:
        result.firedTriggerId().get() == 'second'
        mapped == ['second']
    }

    def 'a mapping that produces #desc for a typed transition is refused, naming the trigger, with nothing started'() {
        given:
        def starts = []
        def entity = new Entity('s1')
        def sm = build({ d -> d.state('s1')
            .onAnyTransitionStart('audit', { e, c, x -> starts << x } as TransitionListener)
            .transition('t', 's1', 's2', TestContext, { t -> t.eventTrigger('go', { et -> et
                .withEventId('GO')
                .mapping({ e, ev -> produced } as ContextMapper) }) })
            .state('s2') })

        when:
        sm.entity(entity).processEvent('GO', null)

        then:
        def e = thrown(TransfluxContextException)
        e.subjectId == 'go'
        e.message == "Event trigger 'go' fires transition 't', declared for context ${TestContext.name}, but its mapping produced ${desc}".toString()
        entity.state == 's1'
        starts.isEmpty()

        where:
        produced        || desc
        null            || 'null'
        'not-a-context' || 'a java.lang.String'
    }

    def 'a selected trigger whose mapping fails does not hand the event to a later trigger'() {
        given:
        def entity = new Entity('s1')
        def sm = build({ d -> d.state('s1')
            .transition('typed', 's1', 's2', TestContext, { t -> t.eventTrigger('first', { et -> et
                .withEventId('GO')
                .mapping({ e, ev -> null } as ContextMapper) }) })
            .transition('untyped', 's1', 's3', { t -> t.eventTrigger('second', { it.withEventId('GO') }) })
            .state('s2')
            .state('s3') })

        when:
        sm.entity(entity).processEvent('GO', null)

        then:
        thrown(TransfluxContextException)
        entity.state == 's1'
    }

    def 'a mapping that throws is attributed to its trigger and keeps the original cause'() {
        given:
        def boom = new IllegalStateException('no settlement id')
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t.eventTrigger('go', { et -> et
                .withEventId('GO')
                .mapping({ e, ev -> throw boom } as ContextMapper) }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).processEvent('GO', 'payload')

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Event trigger 'go' mapping failed: ${boom.class.name}".toString()
        e.cause === boom
    }

    def 'a Transflux exception a mapping throws propagates as it is'() {
        given:
        def refusal = new TransfluxContextException('go', 'no settlement for this offer')
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t.eventTrigger('go', { et -> et
                .withEventId('GO')
                .mapping({ e, ev -> throw refusal } as ContextMapper) }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).processEvent('GO', 'payload')

        then:
        def e = thrown(TransfluxContextException)
        e.is(refusal)
    }

    def 'a mapping is never asked to write back'() {
        given:
        def calls = []
        def mapping = new ContextMapper<Entity, Object, TestContext>() {
            @Override
            TestContext mapTo(Entity e, Object payload) {
                calls << 'mapTo'
                return new TestContext('x')
            }

            @Override
            void mapFrom(Object payload, TestContext result) {
                calls << 'mapFrom'
            }
        }
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t.eventTrigger('go', { et -> et
                .withEventId('GO')
                .mapping(mapping) }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).processEvent('GO', null)

        then:
        calls == ['mapTo']
    }

    def 'a typed transition whose event trigger declares no mapping fails the build'() {
        when:
        build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t.eventTrigger('go', { it.withEventId('GO') }) })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Transition 't' (context ${TestContext.name}) fires event trigger 'go', which declares no mapping;".toString() +
            ' the trigger builds the context of the transition it fires'
    }

    def 'a Void transition whose event trigger declares a mapping fails the build'() {
        when:
        build({ d -> d.state('s1')
            .transition('t', 's1', 's2', Void, { t -> t.eventTrigger('go', { et -> et
                .withEventId('GO')
                .mapping({ e, ev -> null } as ContextMapper) }) })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Transition 't' (context Void) fires event trigger 'go', which declares a mapping;" +
            ' a Void transition runs with no context'
    }

    def 'a targeted fire() rejects a missing or mismatched context: #context'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', TestContext, { t -> t.manualTrigger('go') })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).fire('go', context)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('Context type mismatch')

        where:
        context << ['not-a-context', null]
    }

    def 'a filter that throws is attributed to its trigger and keeps the original cause'() {
        given:
        def boom = new IllegalStateException('payload was not a PaymentEvent')
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('go', { et -> et
                .withEventId('GO')
                .filter({ payload -> throw boom } as Predicate) }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).processEvent('GO', 'payload')

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("Event trigger 'go' filter failed")
        e.message.contains(boom.class.name)
        !e.message.contains('payload was not a PaymentEvent')
        e.cause === boom
    }

    def 'a blank event id is rejected'() {
        given:
        def sm = build({ d -> d.state('s1')
            .transition('t', 's1', 's2', { t -> t.eventTrigger('go', { it.withEventId('GO') }) })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).processEvent('  ', null)

        then:
        thrown(TransfluxValidationException)
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }
}
