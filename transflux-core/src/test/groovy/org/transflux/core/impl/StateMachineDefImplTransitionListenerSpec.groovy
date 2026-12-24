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

import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateChange
import org.transflux.core.state.StateListener
import org.transflux.core.transition.TransitionExecution
import org.transflux.core.transition.TransitionListener
import org.transflux.core.transition.TransitionListenerDef
import org.transflux.core.transition.TransitionPhase
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

import static org.transflux.core.transition.TransitionPhase.COMPLETE
import static org.transflux.core.transition.TransitionPhase.ERROR
import static org.transflux.core.transition.TransitionPhase.REJECTED
import static org.transflux.core.transition.TransitionPhase.START

class StateMachineDefImplTransitionListenerSpec extends Specification {

    static class NoopListener implements TransitionListener<Object, Object> {
        @Override
        void onTransition(Object entity, Object context, TransitionExecution<Object> execution) {
        }
    }

    static class NoopStateListener implements StateListener<Object> {
        @Override
        void onState(Object entity, Object context, StateChange change) {
        }
    }

    @Unroll
    def '#hook in the #form form registers a global listener on that hook'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        declare.call(smd)

        then:
        listeners.call(smd)*.id() == ['l1']
        listeners.call(smd).first().declared().buildBoundListener().listener() != null

        and: 'the other hooks stay empty'
        TransitionPhase.values().collect { smd.globalHooks.transitionSink.forPhase(it).size() }.sum() == 1

        where:
        hook                      | form         | declare                                                  | listeners
        'onAnyTransitionStart'    | 'instance'   | { it.onAnyTransitionStart('l1', new NoopListener()) }    | { it.globalHooks.transitionSink.forPhase(START) }
        'onAnyTransitionStart'    | 'configurer' | { it.onAnyTransitionStart('l1', usingNoop()) }           | { it.globalHooks.transitionSink.forPhase(START) }
        'onAnyTransitionComplete' | 'instance'   | { it.onAnyTransitionComplete('l1', new NoopListener()) } | { it.globalHooks.transitionSink.forPhase(COMPLETE) }
        'onAnyTransitionComplete' | 'configurer' | { it.onAnyTransitionComplete('l1', usingNoop()) }        | { it.globalHooks.transitionSink.forPhase(COMPLETE) }
        'onAnyTransitionError'    | 'instance'   | { it.onAnyTransitionError('l1', new NoopListener()) }    | { it.globalHooks.transitionSink.forPhase(ERROR) }
        'onAnyTransitionError'    | 'configurer' | { it.onAnyTransitionError('l1', usingNoop()) }           | { it.globalHooks.transitionSink.forPhase(ERROR) }
        'onAnyTransitionRejected' | 'instance'   | { it.onAnyTransitionRejected('l1', new NoopListener()) } | { it.globalHooks.transitionSink.forPhase(REJECTED) }
        'onAnyTransitionRejected' | 'configurer' | { it.onAnyTransitionRejected('l1', usingNoop()) }        | { it.globalHooks.transitionSink.forPhase(REJECTED) }
    }

    def 'an async listener declared only at #hook, on a transition or state-machine-wide, asks for a pool'() {
        given:
        def own = new StateMachineDefImpl<Object>(Object)
        own.state('s1').state('s2').transition('t', 's1', 's2', { t -> t."$hook"('l', usingNoopAsync()) })
        def global = new StateMachineDefImpl<Object>(Object)
        global."$globalHook"('l', usingNoopAsync())

        expect:
        own.declaresAsyncListener()
        global.declaresAsyncListener()

        where:
        phase << TransitionPhase.values()
        hook = 'on' + phase.name().toLowerCase().capitalize()
        globalHook = 'onAnyTransition' + phase.name().toLowerCase().capitalize()
    }

    def '#hook by id attaches a reference on that hook alone'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd."$hook"('audit')

        then:
        TransitionPhase.values().collectEntries { [it, smd.globalHooks.transitionSink.forPhase(it)*.id()] } ==
            TransitionPhase.values().collectEntries { [it, it == phase ? ['audit'] : []] }
        smd.globalHooks.transitionSink.forPhase(phase).first().isReference()

        where:
        phase << TransitionPhase.values()
        hook = 'onAnyTransition' + phase.name().toLowerCase().capitalize()
    }

    def 'global listeners are kept in declaration order'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyTransitionStart('first', new NoopListener())
           .onAnyTransitionStart('second', new NoopListener())
           .onAnyTransitionError('third', new NoopListener())

        then:
        smd.globalHooks.transitionSink.forPhase(START)*.id() == ['first', 'second']
        smd.globalHooks.transitionSink.forPhase(ERROR)*.id() == ['third']
    }

    def 'a global transition-listener id reused on one hook is rejected'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)
        smd.onAnyTransitionComplete('dup', new NoopListener())

        when:
        smd.onAnyTransitionComplete('dup', new NoopListener())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "the state machine attaches listener 'dup' more than once at onAnyTransitionComplete; attaching is not additive"
    }

    def 'a configurer that throws leaves the listener id free for a retry'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyTransitionStart('audit', { throw new IllegalStateException('bad configurer') } as Consumer)

        then:
        thrown(IllegalStateException)

        when: 'the caller fixes the configurer and retries under the same id'
        smd.onAnyTransitionStart('audit', usingNoop())

        then:
        noExceptionThrown()
        smd.globalHooks.transitionSink.forPhase(START)*.id() == ['audit']
    }

    def 'an id declared at a global hook claims nothing beyond it'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)
        smd.onAnyStateEntry('dup', new NoopStateListener())

        when:
        smd.onAnyTransitionStart('dup', new NoopListener())
        smd.onAnyTransitionComplete('dup', new NoopListener())
        smd.transitionListener('dup', new NoopListener())

        then:
        noExceptionThrown()
    }

    @Unroll
    def '#hook rejects a blank listener id'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        action.call(smd)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Transition listener ID cannot be null or blank'

        where:
        hook                          | action
        'onAnyTransitionStart'        | { it.onAnyTransitionStart('  ', new NoopListener()) }
        'onAnyTransitionStart-cfg'    | { it.onAnyTransitionStart('  ', usingNoop()) }
        'onAnyTransitionComplete'     | { it.onAnyTransitionComplete('  ', new NoopListener()) }
        'onAnyTransitionComplete-cfg' | { it.onAnyTransitionComplete('  ', usingNoop()) }
        'onAnyTransitionError'        | { it.onAnyTransitionError('  ', new NoopListener()) }
        'onAnyTransitionError-cfg'    | { it.onAnyTransitionError('  ', usingNoop()) }
        'onAnyTransitionRejected'     | { it.onAnyTransitionRejected('  ', new NoopListener()) }
        'onAnyTransitionRejected-cfg' | { it.onAnyTransitionRejected('  ', usingNoop()) }
        'onAnyTransitionRejected-ref' | { it.onAnyTransitionRejected('  ') }
    }

    def 'a null configurer is rejected'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyTransitionStart('l1', (Consumer) null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Transition listener configurer cannot be null'
    }

    private static Consumer<TransitionListenerDef<Object, Object>> usingNoop() {
        return { TransitionListenerDef l -> l.using(new NoopListener()) } as Consumer
    }

    private static Consumer<TransitionListenerDef<Object, Object>> usingNoopAsync() {
        return { TransitionListenerDef l -> l.using(new NoopListener()).withAsync() } as Consumer
    }
}
