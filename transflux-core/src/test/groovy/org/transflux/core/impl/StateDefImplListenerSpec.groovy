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
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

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
        s.getEntryListeners()*.id() == ['l1']
        s.getExitListeners().isEmpty()
        s.getEntryListeners().first().declared().buildBoundListener().listener() != null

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
        s.getExitListeners()*.id() == ['l1']
        s.getEntryListeners().isEmpty()
        s.getExitListeners().first().declared().buildBoundListener().listener() != null

        where:
        form         | declare
        'instance'   | { it.onExit('l1', new NoopListener()) }
        'configurer' | { it.onExit('l1', usingNoop()) }
    }

    def 'listeners are kept in declaration order'() {
        given:
        def s = activeState()

        when:
        s.onEntry('first', new NoopListener())
         .onEntry('second', new NoopListener())
         .onEntry('third', new NoopListener())

        then:
        s.getEntryListeners()*.id() == ['first', 'second', 'third']
    }

    def 'the configurer form carries metadata through to the bound listener'() {
        given:
        def s = activeState()

        when:
        s.onEntry('l1', { StateListenerDef l ->
            l.withName('Audit').withDescription('records entries').using(new NoopListener())
        } as Consumer)

        then:
        def bound = s.getEntryListeners().first().declared().buildBoundListener()
        bound.name() == 'Audit'
        bound.description() == 'records entries'
    }

    def 'a listener id reused on the same hook is rejected'() {
        given:
        def s = activeState()
        s.onEntry('dup', new NoopListener())

        when:
        s.onEntry('dup', new NoopListener())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Listener ID 'dup' is declared on state 'active' via onEntry and on state 'active' via onEntry; listener ids are unique across the state machine"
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
        s.getEntryListeners()*.id() == ['audit']
    }

    def 'a listener id reused across the two hooks is rejected'() {
        given:
        def s = activeState()
        s.onEntry('dup', new NoopListener())

        when:
        s.onExit('dup', new NoopListener())

        then:
        thrown(TransfluxValidationException)
    }

    def 'a listener id reused across two states is rejected where the second declares it'() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl
        smd.state('active', { s -> s.onEntry('dup', new NoopListener()) })

        when:
        smd.state('expired', { s -> s.onExit('dup', new NoopListener()) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Listener ID 'dup' is declared on state 'active' via onEntry and on state 'expired' via onExit;" +
            " listener ids are unique across the state machine"
    }

    def 'a state-machine-wide listener colliding with a registered state listener names the state'() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl
        smd.state('active', { s -> s.onEntry('dup', new NoopListener()) })

        when:
        smd.onAnyStateEntry('dup', new NoopListener())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Listener ID 'dup' is already declared on state 'active' via onEntry"
    }

    def 'several colliding ids are reported in the order the state declared them'() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl

        when:
        smd.state('active', { s ->
            s.onExit('first', new NoopListener())
            s.onEntry('second', new NoopListener())
            smd.onAnyStateEntry('second', new NoopListener())
            smd.onAnyStateExit('first', new NoopListener())
        })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Listener ID 'first', declared on state 'active' via onExit, is already registered"
    }

    def 'a state declares no listener id until it registers, so a configurer that throws leaves both ids free'() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl

        when:
        smd.state('active', { s ->
            s.onEntry('audit', new NoopListener())
            throw new IllegalStateException('bad configurer')
        })

        then:
        thrown(IllegalStateException)

        when: 'the caller fixes the configurer and retries under the same ids'
        smd.state('active', { s -> s.onEntry('audit', new NoopListener()) })

        then:
        noExceptionThrown()
        smd.getStates().keySet() == ['active'] as Set
    }

    def 'a listener id claimed state-machine-wide from inside the configurer fails the state, claiming none of its ids'() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl

        when:
        smd.state('active', { s ->
            s.onEntry('first', new NoopListener())
            s.onExit('second', new NoopListener())
            smd.onAnyStateEntry('second', new NoopListener())
        })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Listener ID 'second', declared on state 'active' via onExit, is already registered"
        smd.getStates().isEmpty()

        when: "the state's other id stayed free"
        smd.onAnyStateExit('first', new NoopListener())

        then:
        noExceptionThrown()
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
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl
        def s = new StateDefImpl<Object>(smd, 'active')
        s.beginConfigurer()
        return s
    }

    private static Consumer<StateListenerDef<Object>> usingNoop() {
        return { StateListenerDef l -> l.using(new NoopListener()) } as Consumer
    }
}
