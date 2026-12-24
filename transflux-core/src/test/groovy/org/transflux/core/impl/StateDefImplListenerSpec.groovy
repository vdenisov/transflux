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

import org.transflux.core.Transflux
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateChange
import org.transflux.core.state.StateListener
import org.transflux.core.state.StateListenerDef
import org.transflux.core.state.StatePhase
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

import static org.transflux.core.state.StatePhase.ENTRY
import static org.transflux.core.state.StatePhase.EXIT

class StateDefImplListenerSpec extends Specification {

    static class NoopListener implements StateListener<Object> {
        @Override
        void onState(Object entity, Object context, StateChange change) {
        }
    }

    @Unroll
    def 'onEntry in the #form form registers an entry listener'() {
        given:
        def s = activeState()

        when:
        declare.call(s)

        then:
        s.getListeners(ENTRY)*.id() == ['l1']
        s.getListeners(EXIT).isEmpty()
        s.getListeners(ENTRY).first().declared().buildBoundListener().listener() != null

        where:
        form         | declare
        'instance'   | { it.onEntry('l1', new NoopListener()) }
        'configurer' | { it.onEntry('l1', usingNoop()) }
    }

    @Unroll
    def 'onExit in the #form form registers an exit listener'() {
        given:
        def s = activeState()

        when:
        declare.call(s)

        then:
        s.getListeners(EXIT)*.id() == ['l1']
        s.getListeners(ENTRY).isEmpty()
        s.getListeners(EXIT).first().declared().buildBoundListener().listener() != null

        where:
        form         | declare
        'instance'   | { it.onExit('l1', new NoopListener()) }
        'configurer' | { it.onExit('l1', usingNoop()) }
    }

    def '#hook by id attaches a reference on that hook alone'() {
        given:
        def s = activeState()

        when:
        s."$hook"('audit')

        then:
        StatePhase.values().collectEntries { [it, s.getListeners(it)*.id()] } ==
            StatePhase.values().collectEntries { [it, it == phase ? ['audit'] : []] }
        s.getListeners(phase).first().isReference()

        where:
        phase << StatePhase.values()
        hook = 'on' + phase.name().toLowerCase().capitalize()
    }

    def 'listeners are kept in declaration order'() {
        given:
        def s = activeState()

        when:
        s.onEntry('first', new NoopListener())
         .onEntry('second', new NoopListener())
         .onEntry('third', new NoopListener())

        then:
        s.getListeners(ENTRY)*.id() == ['first', 'second', 'third']
    }

    def 'a listener id reused on the same hook is rejected'() {
        given:
        def s = activeState()
        s.onEntry('dup', new NoopListener())

        when:
        s.onEntry('dup', new NoopListener())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "state 'active' attaches listener 'dup' more than once at onEntry; attaching is not additive"
    }

    def 'a reference beside a declaration of the same id on one hook is rejected'() {
        given:
        def s = activeState()
        s.onExit('dup', new NoopListener())

        when:
        s.onExit('dup')

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "state 'active' attaches listener 'dup' more than once at onExit; attaching is not additive"
    }

    def 'a configurer that throws leaves the listener id free for a retry'() {
        given:
        def s = activeState()

        when:
        s.onEntry('audit', { throw new IllegalStateException('bad configurer') } as Consumer)

        then:
        thrown(IllegalStateException)

        when: 'the caller fixes the configurer and retries under the same id'
        s.onEntry('audit', usingNoop())

        then:
        noExceptionThrown()
        s.getListeners(ENTRY)*.id() == ['audit']
    }

    def 'a listener id declared in place claims nothing beyond its hook: both hooks, two states and a global hook may reuse it'() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl

        when:
        smd.state('active', { s ->
            s.onEntry('dup', new NoopListener())
            s.onExit('dup', new NoopListener())
        })
        smd.state('expired', { s -> s.onExit('dup', new NoopListener()) })
        smd.onAnyStateEntry('dup', new NoopListener())
        smd.stateListener('dup', new NoopListener())

        then:
        noExceptionThrown()
        smd.getStates()['active'].getListeners(ENTRY)*.id() == ['dup']
        smd.getStates()['active'].getListeners(EXIT)*.id() == ['dup']
    }

    @Unroll
    def '#hook rejects a blank listener id'() {
        given:
        def s = activeState()

        when:
        action.call(s)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'State listener ID cannot be null or blank'

        where:
        hook          | action
        'onEntry'     | { it.onEntry('  ', new NoopListener()) }
        'onEntry-cfg' | { it.onEntry('  ', usingNoop()) }
        'onExit'      | { it.onExit('  ', new NoopListener()) }
        'onExit-cfg'  | { it.onExit('  ', usingNoop()) }
    }

    @Unroll
    def 'post-configurer #hook throws naming the state'() {
        given:
        def s = activeState()
        s.endConfigurer()

        when:
        action.call(s)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("state 'active'")
        e.message.contains('after its configurer has returned')

        where:
        hook          | action
        'onEntry'     | { it.onEntry('l1', new NoopListener()) }
        'onEntry-cfg' | { it.onEntry('l1', usingNoop()) }
        'onExit'      | { it.onExit('l1', new NoopListener()) }
        'onExit-cfg'  | { it.onExit('l1', usingNoop()) }
    }

    private static StateDefImpl<Object> activeState() {
        def s = new StateDefImpl<Object>('active')
        s.beginConfigurer()
        return s
    }

    private static Consumer<StateListenerDef<Object>> usingNoop() {
        return { StateListenerDef l -> l.using(new NoopListener()) } as Consumer
    }
}
