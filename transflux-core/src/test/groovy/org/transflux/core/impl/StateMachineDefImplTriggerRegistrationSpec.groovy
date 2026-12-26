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
import org.transflux.core.action.ContextMapper
import org.transflux.core.action.Step
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.TransitionListener
import spock.lang.Specification

import java.util.function.Consumer
import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

/**
 * A trigger registered once and attached to several transitions: what the registration claims, what
 * an attachment checks, and how firing picks between attachments.
 */
class StateMachineDefImplTriggerRegistrationSpec extends Specification {

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    static class Ctx {}

    static class SubCtx extends Ctx {}

    static class OtherCtx {}

    def 'one registered manual trigger serves two transitions and stays one trigger'() {
        given:
        def firedBy = []
        def sm = build({ d -> d
            .manualTrigger('cancel')
            .onAnyTransitionComplete('capture', { e, c, x -> firedBy << x.firedBy() } as TransitionListener)
            .state('active')
            .transition('cancel-active', 'active', 'cancelled', { t -> t.trigger('cancel') })
            .state('suspended')
            .transition('cancel-suspended', 'suspended', 'cancelled', { t -> t.trigger('cancel') })
            .state('cancelled') })

        when:
        sm.entity(new Entity('active')).fire('cancel')
        sm.entity(new Entity('suspended')).fire('cancel')

        then: 'both attachments report the one trigger'
        firedBy*.id == ['cancel', 'cancel']
        firedBy[0].is(firedBy[1])
    }

    def 'firing a shared manual trigger picks the attachment leaving the current state'() {
        given:
        def sm = build({ d -> d
            .manualTrigger('cancel')
            .state('active')
            .transition('cancel-active', 'active', 'cancelled', { t -> t.trigger('cancel') })
            .state('suspended')
            .transition('cancel-suspended', 'suspended', 'cancelled', { t -> t.trigger('cancel') })
            .state('cancelled') })

        when: 'the same id is fired from either state'
        def fromActive = sm.entity(new Entity('active')).fire('cancel')
        def fromSuspended = sm.entity(new Entity('suspended')).fire('cancel')

        then: 'the host never had to know which state the entity was in'
        fromActive.transitionId == 'cancel-active'
        fromSuspended.transitionId == 'cancel-suspended'
    }

    def 'firing from a state the trigger does not leave names the states it does'() {
        given:
        def sm = build({ d -> d
            .manualTrigger('cancel')
            .state('active')
            .transition('cancel-active', 'active', 'cancelled', { t -> t.trigger('cancel') })
            .state('cancelled') })

        when:
        sm.entity(new Entity('cancelled')).fire('cancel')

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("state 'cancelled'")
        e.message.contains('only [active]')
    }

    def 'an attachment may precede the registration it names'() {
        given: 'attachment is checked at build, so declaration order is free'
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.trigger('later') })
            .state('s2')
            .manualTrigger('later') })

        expect:
        sm.entity(new Entity('s1')).fire('later').transitionId == 't'
    }

    def 'a registration nothing attaches is still a trigger, attached to nothing'() {
        given: 'a library may register triggers a definition does not use'
        def sm = build({ d -> d
            .manualTrigger('unused')
            .state('s1')
            .transition('t', 's1', 's2', { t -> })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).fire('unused')

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Entity is in state 's1' but trigger 'unused' leaves no state"
    }

    def 'attaching an unregistered id fails the build'() {
        when:
        build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.trigger('ghost') })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("attaches trigger 'ghost'")
        e.message.contains('not registered')
    }

    def "attaching another transition's inline trigger says so rather than calling it unknown"() {
        when:
        build({ d -> d
            .state('s1')
            .transition('first', 's1', 's2', { t -> t.manualTrigger('local') })
            .state('s2')
            .transition('second', 's2', 's3', { t -> t.trigger('local') })
            .state('s3') })

        then: 'it exists - it is just visible to the transition that declared it'
        def e = thrown(TransfluxValidationException)
        e.message.contains("declared in place on transition 'first'")
        e.message.contains('register it')
    }

    def 'one manual trigger on two transitions leaving one state is ambiguous and fails the build'() {
        when:
        build({ d -> d
            .manualTrigger('go')
            .state('s1')
            .transition('a', 's1', 's2', { t -> t.trigger('go') })
            .transition('b', 's1', 's3', { t -> t.trigger('go') })
            .state('s2')
            .state('s3') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("Manual trigger 'go'")
        e.message.contains("leave state 's1'")
        e.message.contains('dispatch could not choose')
    }

    def '#kind attached to two transitions leaving one state is ambiguous whatever its kind'() {
        when:
        build({ d -> d
            .state('s1')
            .transition('a', 's1', 's2', { t -> t.trigger('go') })
            .transition('b', 's1', 's3', { t -> t.trigger('go') })
            .state('s2')
            .state('s3')
            .with(register) })

        then: 'the filter or gate is one object, so the second attachment could never fire'
        def e = thrown(TransfluxValidationException)
        e.message.contains("transitions 'a' and 'b'")
        e.message.contains("leave state 's1'")

        where:
        kind     | register
        'manual' | { d -> d.manualTrigger('go') }
        'event'  | { d -> d.eventTrigger('go', { t -> t.withEventId('E') }) }
        'data'   | { d -> d.dataTrigger('go', { t -> t.condition(spel('state != null')) }) }
    }

    def 'a registration typed to a context is checked against every transition attaching it'() {
        when:
        build({ d -> d
            .manualTrigger('typed', Ctx, { t -> })
            .state('s1')
            .transition('t', 's1', 's2', OtherCtx, { t -> t.trigger('typed') })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('Context type mismatch')
        e.message.contains("transition 't'")
        e.message.contains('manual trigger')
    }

    def 'an untyped registration attaches to a transition carrying any context'() {
        given: 'registering without a context class means Object, which accepts anything'
        def sm = build({ d -> d
            .manualTrigger('anywhere')
            .state('s1')
            .transition('t', 's1', 's2', Ctx, { t -> t.trigger('anywhere') })
            .state('s2') })

        expect:
        sm.entity(new Entity('s1')).fire('anywhere', new Ctx()).transitionId == 't'
    }

    def 'the bare manual registration refuses a #desc id'() {
        when:
        new StateMachineDefImpl<Entity>(Entity).manualTrigger(id)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Trigger ID cannot be null or blank'

        where:
        desc    | id
        'null'  | null
        'blank' | ' '
    }

    def 'a registration cannot reuse an id another trigger already claimed'() {
        when:
        build({ d -> d
            .manualTrigger('dup')
            .eventTrigger('dup', { t -> t.withEventId('E') })
            .state('s1') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("Trigger id 'dup' is already registered")
    }

    def 'a registration cannot reuse an id its own configurer registered meanwhile'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.manualTrigger('dup', { t -> smd.manualTrigger('dup', { inner -> }) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Trigger id 'dup' is already registered as a manual trigger 'dup'; ids are unique across" +
            " this state machine's triggers"
    }

    def 'an inline trigger cannot reuse a registered id'() {
        when:
        build({ d -> d
            .manualTrigger('clash')
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.manualTrigger('clash') })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("Trigger id 'clash' is registered on the state machine and declared on transition 't'")
    }

    def 'a shared event trigger fires from whichever state the entity is in'() {
        given:
        def sm = build({ d -> d
            .eventTrigger('paid', { t -> t.withEventId('PAID') })
            .state('draft')
            .transition('from-draft', 'draft', 'done', { t -> t.trigger('paid') })
            .state('held')
            .transition('from-held', 'held', 'done', { t -> t.trigger('paid') })
            .state('done') })

        when:
        def fromDraft = sm.entity(new Entity('draft')).processEvent('PAID', null)
        def fromHeld = sm.entity(new Entity('held')).processEvent('PAID', null)

        then:
        fromDraft.result().get().transitionId == 'from-draft'
        fromHeld.result().get().transitionId == 'from-held'
    }

    def 'a registered event trigger builds the context at every transition attaching it'() {
        given:
        def seen = []
        def sm = build({ d -> d
            .eventTrigger('paid', SubCtx, { t -> t
                .withEventId('PAID')
                .mapping({ e, ev -> new SubCtx() } as ContextMapper) })
            .state('draft')
            .transition('from-draft', 'draft', 'done', Ctx, { t -> t
                .step('record', { e, c, tr -> seen << c.class } as Step)
                .trigger('paid') })
            .state('held')
            .transition('from-held', 'held', 'done', SubCtx, { t -> t
                .step('record', { e, c, tr -> seen << c.class } as Step)
                .trigger('paid') })
            .state('done') })

        when: 'one transition declares the context the registration does, the other a supertype of it'
        sm.entity(new Entity('draft')).processEvent('PAID', null)
        sm.entity(new Entity('held')).processEvent('PAID', null)

        then:
        seen == [SubCtx, SubCtx]
    }

    def 'an event registration declared for #registeredFor is refused on a transition declaring Ctx'() {
        when:
        build({ d -> d
            .eventTrigger('paid', registeredFor, { t -> t
                .withEventId('PAID')
                .mapping({ e, ev -> null } as ContextMapper) })
            .state('s1')
            .transition('t', 's1', 's2', Ctx, { t -> t.trigger('paid') })
            .state('s2') })

        then: 'the trigger builds the context, so what it is declared for has to fit the transition'
        def e = thrown(TransfluxValidationException)
        e.message == "Context type mismatch: transition 't' (context ${Ctx.name}) attaches event trigger 'paid'".toString() +
            " declared for context ${registeredFor.name}; the trigger builds the context of the transition it fires," +
            ' so it is registered for that context or a subtype of it'

        where:
        registeredFor << [Object, OtherCtx]
    }

    def 'a registered data trigger builds the context at a transition declaring a supertype of it'() {
        given:
        def seen = []
        def sm = build({ d -> d
            .dataTrigger('swept', SubCtx, { t -> t
                .condition(spel("state == 's1'"))
                .mapping({ e, none -> new SubCtx() } as ContextMapper) })
            .state('s1')
            .transition('t', 's1', 's2', Ctx, { t -> t
                .step('record', { e, c, tr -> seen << c.class } as Step)
                .trigger('swept') })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).processDataChange()

        then:
        seen == [SubCtx]
    }

    def 'an untyped data registration with a mapping is refused on a typed transition'() {
        when:
        build({ d -> d
            .dataTrigger('swept', { t -> t
                .condition(spel("state == 's1'"))
                .mapping({ e, none -> new Ctx() } as ContextMapper) })
            .state('s1')
            .transition('t', 's1', 's2', Ctx, { t -> t.trigger('swept') })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("Context type mismatch: transition 't' (context ${Ctx.name}) attaches data trigger 'swept'".toString())
    }

    def 'an event registration declaring no mapping is refused on a typed transition'() {
        when:
        build({ d -> d
            .eventTrigger('paid', Ctx, { t -> t.withEventId('PAID') })
            .state('s1')
            .transition('t', 's1', 's2', Ctx, { t -> t.trigger('paid') })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Transition 't' (context ${Ctx.name}) fires event trigger 'paid', which declares no mapping;".toString() +
            ' the trigger builds the context of the transition it fires'
    }

    def "a transition's own declarations are scanned before the triggers it attaches"() {
        given:
        def sm = build({ d -> d
            .eventTrigger('attached', { t -> t.withEventId('E') })
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .trigger('attached')
                .eventTrigger('inline', { et -> et.withEventId('E') }) })
            .state('s2') })

        when: 'both match the same event on the same transition'
        def fired = sm.entity(new Entity('s1')).processEvent('E', null)

        then: 'the inline one wins, whichever order the two were written in'
        fired.firedTriggerId().get() == 'inline'
    }

    def "a registration's own condition references are checked against its declared context"() {
        when: 'the condition is typed to one context, the trigger to another'
        build({ d -> d
            .condition('vip', Ctx, { e, c -> true })
            .manualTrigger('cancel', OtherCtx, { t -> t.preCondition('vip') })
            .state('s1')
            .transition('t', 's1', 's2', OtherCtx, { t -> t.trigger('cancel') })
            .state('s2') })

        then: 'no transition walk reaches a registration, so it needs a check of its own'
        def e = thrown(TransfluxValidationException)
        e.message.contains('Context type mismatch')
        e.message.contains("manual trigger 'cancel'")
    }

    def "a registration's condition declared in place claims nothing, so it may share a registered condition's id"() {
        when:
        build({ d -> d
            .condition('gate', { e -> true })
            .dataTrigger('swept', { t -> t.condition('gate', { e -> false } as Predicate) })
            .state('s1') })

        then:
        noExceptionThrown()
    }

    def 'attaching the same trigger twice to one transition is rejected'() {
        when:
        build({ d -> d
            .eventTrigger('paid', { t -> t.withEventId('PAID') })
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.trigger('paid').trigger('paid') })
            .state('s2') })

        then: 'it would double-bind the trigger and report its transition twice'
        def e = thrown(TransfluxValidationException)
        e.message.contains("attaches trigger 'paid' more than once")
    }

    def 'scan order stays per transition when a registration is attached from two states'() {
        given: 'an earlier transition attaches the registration, a later one declares its own too'
        def sm = build({ d -> d
            .eventTrigger('shared', { t -> t.withEventId('E') })
            .state('s1')
            .transition('first', 's1', 's2', { t -> t.trigger('shared') })
            .state('s2')
            .transition('second', 's2', 's3', { t -> t
                .eventTrigger('own', { et -> et.withEventId('E') })
                .trigger('shared') })
            .state('s3') })

        when: 'the entity is in the state the later transition leaves'
        def fired = sm.entity(new Entity('s2')).processEvent('E', null)

        then: 'its own declaration is scanned first, not the registration an earlier one attached'
        fired.firedTriggerId().get() == 'own'
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }
}
