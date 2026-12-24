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
import org.transflux.core.action.ActionListener
import org.transflux.core.action.ActionPhase
import org.transflux.core.action.Step
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateListener
import org.transflux.core.state.StatePhase
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.TransitionListener
import org.transflux.core.transition.TransitionPhase
import spock.lang.Specification

import java.util.function.Consumer
import java.util.function.Predicate

/**
 * A listener registered once and attached by id: what a reference resolves against, what the build
 * rejects, and that one registration stays one listener however many hooks attach it.
 */
class StateMachineDefImplListenerRegistrationSpec extends Specification {

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    static class Ctx {}

    static class OtherCtx {}

    // One listener attached twice at one hook, per kind of owner.
    static final Closure TRANSITION_TWICE = { d -> d.transition('t', 's1', 's2', { t -> t.onStart('audit').onStart('audit') }) }
    static final Closure TRANSITION_OWN_TWICE = { d ->
        d.transition('t', 's1', 's2', { t -> t.onStart('own', { en, c, x -> } as TransitionListener).onStart('own') })
    }
    static final Closure STATE_TWICE = { d -> d.state('s3', { s -> s.onEntry('seen').onEntry('seen') }) }
    static final Closure ACTION_TWICE = { d ->
        d.transition('t', 's1', 's2', { t ->
            t.step('a', { a -> a.using({ en, c, x -> } as Step).onError('act').onError('act') }) })
    }
    static final Closure GLOBAL_TWICE = { d ->
        d.onAnyTransitionStart('g', { en, c, x -> } as TransitionListener).onAnyTransitionStart('g')
    }

    // A reference naming a listener declared in place, per kind of owner.
    static final Closure TRANSITION_OWN = { d -> d
        .transition('t', 's1', 's2', { t -> t.onStart('own', { en, c, x -> } as TransitionListener).onComplete('own') })
    }
    static final Closure STATE_OWN = { d -> d.state('s3', { s -> s.onExit('seen').onEntry('seen', { en, c, ch -> } as StateListener) }) }
    static final Closure ANOTHER_OWNER = { d -> d
        .state('s3', { s -> s.onEntry('local', { en, c, ch -> } as StateListener) })
        .state('s4', { s -> s.onEntry('local') })
    }
    static final Closure ACTION_OWN = { d -> d
        .transition('t', 's1', 's2', { t ->
            t.step('a', { a -> a.using({ en, c, x -> } as Step).onStart('z', { en, c, x -> } as ActionListener).onError('z') }) })
    }
    static final Closure GLOBAL_OWN = { d -> d.onAnyStateEntry('g', { en, c, ch -> } as StateListener).onAnyStateExit('g') }

    // A listener declared in place whose configurer supplies none, per kind of owner.
    static final Closure STATE_EMPTY = { d -> d.state('s3', { s -> s.onEntry('l', { l -> } as Consumer) }) }
    static final Closure TRANSITION_EMPTY = { d -> d.transition('t', 's1', 's2', { t -> t.onError('l', { l -> } as Consumer) }) }
    static final Closure ACTION_EMPTY = { d ->
        d.transition('t', 's1', 's2', { t -> t.operation('op', { op ->
            op.step('a', { a -> a.using({ en, c, x -> } as Step).onStart('l', { l -> } as Consumer) }) }) })
    }
    static final Closure GLOBAL_EMPTY = { d -> d.onAnyActionComplete('l', { l -> } as Consumer) }

    def 'one registered listener serves several hooks and stays one listener'() {
        given:
        def seen = []
        def sm = build({ d -> d
            .transitionListener('audit', { l -> l.using({ e, c, x -> seen << x.phase().toString() } as TransitionListener) })
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .onStart('audit')
                .onComplete('audit') })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')

        then: 'attaching claims nothing, so one id covers both hooks'
        seen == ['START', 'COMPLETE']
    }

    def 'one registered listener at both rejected hooks is delivered at each'() {
        given:
        def seen = []
        def sm = build({ d -> d
            .transitionListener('audit', { l -> l.using({ e, c, x -> seen << x.phase().toString() } as TransitionListener) })
            .onAnyTransitionRejected('audit')
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition('never', { e -> false } as Predicate)
                .onRejected('audit') })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        seen == ['REJECTED', 'REJECTED']
    }

    static final Closure REJECTED_UNREGISTERED = { d -> d.transition('t', 's1', 's2', { t -> t.onRejected('ghost') }) }
    static final Closure REJECTED_OTHER_CATEGORY = { d -> d
        .actionListener('audit', { l -> l.using({ e, c, x -> } as ActionListener) })
        .transition('t', 's1', 's2', { t -> t.onRejected('audit') }) }
    static final Closure REJECTED_OTHER_CONTEXT = { d -> d
        .transitionListener('audit', Ctx, { l -> l.using({ e, c, x -> } as TransitionListener) })
        .transition('t', 's1', 's2', OtherCtx, { t -> t.onRejected('audit') }) }
    static final Closure REJECTED_GLOBAL_TYPED = { d -> d
        .transitionListener('audit', Ctx, { l -> l.using({ e, c, x -> } as TransitionListener) })
        .onAnyTransitionRejected('audit') }

    def 'a rejected hook refuses #refusal'() {
        when:
        build({ d -> declare.call(d.state('s1').state('s2')) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith(message)

        where:
        refusal                          | declare                 || message
        'an unregistered id'             | REJECTED_UNREGISTERED   || "transition 't' attaches listener 'ghost', which is not a registered transition listener"
        'another category'               | REJECTED_OTHER_CATEGORY || "transition 't' attaches listener 'audit', which is registered as an action listener"
        'a context the owner lacks'      | REJECTED_OTHER_CONTEXT  || "Context type mismatch: transition 't'"
        'a typed registration, globally' | REJECTED_GLOBAL_TYPED   || 'Context type mismatch: the state machine'
    }

    def 'an unregistered id is refused at #hook, on a transition and state-machine-wide'() {
        when:
        build({ d -> d.state('s1').state('s2').transition('t', 's1', 's2', { t -> t."$hook"('ghost') }) })

        then:
        def own = thrown(TransfluxValidationException)
        own.message == "transition 't' attaches listener 'ghost', which is not a registered transition listener"

        when:
        build({ d -> d.state('s1').state('s2')."$globalHook"('ghost') })

        then:
        def global = thrown(TransfluxValidationException)
        global.message == "the state machine attaches listener 'ghost', which is not a registered transition listener"

        where:
        phase << TransitionPhase.values()
        hook = 'on' + phase.name().toLowerCase().capitalize()
        globalHook = 'onAnyTransition' + phase.name().toLowerCase().capitalize()
    }

    def 'an unregistered id is refused at #hook, on an action and state-machine-wide'() {
        when:
        build({ d -> d.state('s1').state('s2').transition('t', 's1', 's2', { t ->
            t.step('a', { a -> a.using({ en, c, x -> } as Step)."$hook"('ghost') }) }) })

        then:
        def own = thrown(TransfluxValidationException)
        own.message == "transition 't' > step 'a' attaches listener 'ghost', which is not a registered action listener"

        when:
        build({ d -> d.state('s1').state('s2')."$globalHook"('ghost') })

        then:
        def global = thrown(TransfluxValidationException)
        global.message == "the state machine attaches listener 'ghost', which is not a registered action listener"

        where:
        phase << ActionPhase.values()
        hook = 'on' + phase.name().toLowerCase().capitalize()
        globalHook = 'onAnyAction' + phase.name().toLowerCase().capitalize()
    }

    def 'an unregistered id is refused at #hook, on a state and state-machine-wide'() {
        when:
        build({ d -> d.state('s1').state('s2').state('s3', { st -> st."$hook"('ghost') }) })

        then:
        def own = thrown(TransfluxValidationException)
        own.message == "state 's3' attaches listener 'ghost', which is not a registered state listener"

        when:
        build({ d -> d.state('s1').state('s2')."$globalHook"('ghost') })

        then:
        def global = thrown(TransfluxValidationException)
        global.message == "the state machine attaches listener 'ghost', which is not a registered state listener"

        where:
        phase << StatePhase.values()
        hook = 'on' + phase.name().toLowerCase().capitalize()
        globalHook = 'onAnyState' + phase.name().toLowerCase().capitalize()
    }

    def 'a reference to a listener declared in place is not registered, whichever owner declared it: #owner'() {
        when:
        build({ d -> declare.call(d.state('s1').state('s2')) })

        then: 'a listener declared in place is referenced by nothing'
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        owner                          | declare        || message
        'a transition'                 | TRANSITION_OWN || "transition 't' attaches listener 'own', which is not a registered transition listener"
        'a state, declared later'      | STATE_OWN      || "state 's3' attaches listener 'seen', which is not a registered state listener"
        'another state'                | ANOTHER_OWNER  || "state 's4' attaches listener 'local', which is not a registered state listener"
        'an action'                    | ACTION_OWN     || "transition 't' > step 'a' attaches listener 'z', which is not a registered action listener"
        'the state-machine-wide hooks' | GLOBAL_OWN     || "the state machine attaches listener 'g', which is not a registered state listener"
    }

    def 'attaching an unregistered id fails the build'() {
        when:
        build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.onStart('ghost') })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("attaches listener 'ghost'")
        e.message.contains('not a registered transition listener')
    }

    def 'a reference reaching another category gets its own message'() {
        when:
        build({ d -> d
            .actionListener('audit', { l -> l.using({ e, c, x -> } as ActionListener) })
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.onStart('audit') })
            .state('s2') })

        then: 'it exists, just not in the category this hook reaches'
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' attaches listener 'audit', which is registered as an action listener; a hook only reaches listeners of its own category"
    }

    def "a registration's context is checked against every owner attaching it"() {
        when:
        build({ d -> d
            .transitionListener('audit', Ctx, { l -> l.using({ e, c, x -> } as TransitionListener) })
            .state('s1')
            .transition('t', 's1', 's2', OtherCtx, { t -> t.onStart('audit') })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('Context type mismatch')
        e.message.contains("transition 't'")
    }

    def 'a context mismatch on an action declared in place names its position'() {
        when:
        build({ d -> d
            .actionListener('audit', Ctx, { l -> l.using({ e, c, x -> } as ActionListener) })
            .state('s1')
            .transition('t', 's1', 's2', OtherCtx, { t -> t
                .operation('op', { op -> op.step('a', { a -> a.using({ en, c, x -> } as Step).onStart('audit') }) }) })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Context type mismatch: transition 't' > operation 'op' > step 'a' (context ${OtherCtx.name})" +
            " attaches action listener 'audit' declared for context ${Ctx.name}"
    }

    def 'an untyped registration attaches to an owner carrying any context'() {
        given: 'registering without a context class means Object, which accepts anything'
        def seen = []
        def sm = build({ d -> d
            .transitionListener('audit', { l -> l.using({ e, c, x -> seen << x.phase().toString() } as TransitionListener) })
            .state('s1')
            .transition('t', 's1', 's2', Ctx, { t -> t.onStart('audit') })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2', new Ctx())

        then:
        seen == ['START']
    }

    def 'a typed registration cannot be attached state-machine-wide'() {
        when:
        build({ d -> d
            .transitionListener('audit', Ctx, { l -> l.using({ e, c, x -> } as TransitionListener) })
            .onAnyTransitionStart('audit')
            .state('s1') })

        then: 'a hook spanning every transition cannot promise one context'
        def e = thrown(TransfluxValidationException)
        e.message.contains('Context type mismatch')
        e.message.contains('the state machine')
    }

    def 'a registration claims its id in the one listener namespace'() {
        when:
        build({ d -> d
            .transitionListener('dup', { l -> l.using({ e, c, x -> } as TransitionListener) })
            .actionListener('dup', { l -> l.using({ e, c, x -> } as ActionListener) })
            .state('s1') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("Listener ID 'dup' is already registered")
    }

    def 'a registration nothing attaches is legal'() {
        expect: 'a component library may register listeners a definition does not use'
        build({ d -> d
            .stateListener('unused', { l -> l.using({ e, c, ch -> } as StateListener) })
            .state('s1')
            .transition('t', 's1', 's2', { t -> })
            .state('s2') }) != null
    }

    def 'one listener attached to an owner and globally is delivered twice'() {
        given:
        def seen = []
        def listener = { e, c, x -> seen << x.phase().toString() } as TransitionListener
        def sm = build({ d -> d
            .transitionListener('audit', { l -> l.using(listener) })
            .onAnyTransitionStart('audit')
            .state('s1')
            .transition('both', 's1', 's2', { t -> t.onStart('audit') })
            .state('s2') })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        seen == ['START', 'START']
    }

    def "a typed instance registration is checked against the owner's context"() {
        when:
        build({ d -> d
            .transitionListener('typed', Ctx, { en, c, x -> } as TransitionListener)
            .state('s1')
            .transition('t', 's1', 's2', OtherCtx, { t -> t.onStart('typed') })
            .state('s2') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('Context type mismatch')
    }

    def "an inline action's inherited context is what its listener attachment is checked against"() {
        when: 'the step declares no context, so it runs against the one the transition carries'
        build({ d -> d
            .actionListener('audit', Ctx, { l -> l.using({ e, c, x -> } as ActionListener) })
            .state('s1')
            .transition('t', 's1', 's2', OtherCtx, { t -> t
                .step('tracked', { st -> st
                    .using({ e, c, v -> } as Step)
                    .onStart('audit') }) })
            .state('s2') })

        then: 'the Object sentinel the def reports is not the context it runs against'
        def e = thrown(TransfluxValidationException)
        e.message.contains('Context type mismatch')
        e.message.contains("step 'tracked'")
        e.message.contains(OtherCtx.name)
    }

    def 'a registration whose configurer throws leaves its id free for the retry'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        def builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)

        when: 'the first attempt fails inside the configurer'
        builder.stateListener('audit', { l -> throw new IllegalStateException('typo') })

        then:
        thrown(IllegalStateException)

        when: 'the corrected retry uses the same id'
        builder.stateListener('audit', { l -> l.using({ e, c, ch -> } as StateListener) })

        then: 'nothing was claimed, so it is free'
        noExceptionThrown()
    }

    def 'a registration that declares no listener is rejected where it is registered'() {
        when: 'the configurer never calls using(...)'
        build({ d -> d
            .stateListener('audit', { l -> })
            .state('s1') })

        then: 'reported here rather than when something eventually attaches it - or never'
        def e = thrown(TransfluxValidationException)
        e.message.contains('declares no listener')
        e.message.contains('audit')
    }

    def 'a listener declared in place with no listener is refused at the declaring call, naming #owner'() {
        when:
        build({ d -> declare.call(d.state('s1').state('s2')) })

        then: 'an id declared in place repeats across owners, so the owner and the hook say which one'
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        owner                          | declare          || message
        'a state'                      | STATE_EMPTY      || "state 's3' declares listener 'l' at onEntry without a listener; call using(...) in its configurer"
        'a transition'                 | TRANSITION_EMPTY || "transition 't' declares listener 'l' at onError without a listener; call using(...) in its configurer"
        'an action declared in place'  | ACTION_EMPTY     || "transition 't' > operation 'op' > step 'a' declares listener 'l' at onStart without a listener; call using(...) in its configurer"
        'the state-machine-wide hooks' | GLOBAL_EMPTY     || "the state machine declares listener 'l' at onAnyActionComplete without a listener; call using(...) in its configurer"
    }

    def 'the untyped instance registration takes an Object-context listener, so nothing escapes the check'() {
        given: 'a listener written against a context, registered through the typed form'
        def sm = build({ d -> d
            .transitionListener('audit', Ctx, { l -> l.using({ e, c, x -> } as TransitionListener) })
            .state('s1')
            .transition('t', 's1', 's2', Ctx, { t -> t.onStart('audit') })
            .state('s2') })

        expect: 'the typed form is the only way in, and it is checked against every attachment'
        sm != null

        and: 'the untyped instance form is declared against Object rather than a wildcard'
        StateMachineDef.getMethod('transitionListener', String, TransitionListener)
                       .genericParameterTypes[1].typeName.endsWith('<? super T, java.lang.Object>')
        StateMachineDef.getMethod('actionListener', String, ActionListener)
                       .genericParameterTypes[1].typeName.endsWith('<? super T, java.lang.Object>')
    }

    def 'one listener attached twice at one hook is refused at #owner, since attaching is not additive'() {
        when:
        build({ d -> attach.call(d
            .transitionListener('audit', { l -> l.using({ en, c, x -> } as TransitionListener) })
            .stateListener('seen', { l -> l.using({ en, c, x -> } as StateListener) })
            .actionListener('act', { l -> l.using({ en, c, x -> } as ActionListener) })
            .state('s1')
            .state('s2')) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        owner                         | attach                   || message
        'a transition, by reference'  | TRANSITION_TWICE         || "transition 't' attaches listener 'audit' more than once at onStart; attaching is not additive"
        'a transition, by its own id' | TRANSITION_OWN_TWICE     || "transition 't' attaches listener 'own' more than once at onStart; attaching is not additive"
        'a state'                     | STATE_TWICE              || "state 's3' attaches listener 'seen' more than once at onEntry; attaching is not additive"
        'an action'                   | ACTION_TWICE             || "transition 't' > step 'a' attaches listener 'act' more than once at onError; attaching is not additive"
        'a state-machine-wide hook'   | GLOBAL_TWICE             || "the state machine attaches listener 'g' more than once at onAnyTransitionStart; attaching is not additive"
    }

    def 'one listener at two hooks of one owner is still legal'() {
        when:
        build({ d -> d
            .transitionListener('audit', { l -> l.using({ e, c, x -> } as TransitionListener) })
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.onStart('audit').onComplete('audit').onError('audit') })
            .state('s2') })

        then:
        noExceptionThrown()
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }
}
