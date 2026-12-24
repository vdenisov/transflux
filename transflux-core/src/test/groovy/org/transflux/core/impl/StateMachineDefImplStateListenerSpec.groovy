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
import org.transflux.core.state.StateListenerDef
import org.transflux.core.state.StatePhase
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

import static org.transflux.core.state.StatePhase.ENTRY
import static org.transflux.core.state.StatePhase.EXIT

class StateMachineDefImplStateListenerSpec extends Specification {

    static class NoopListener implements StateListener<Object> {
        @Override
        void onState(Object entity, Object context, StateChange change) {
        }
    }

    @Unroll
    def 'onAnyStateEntry in the #form form registers a global entry listener'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        declare.call(smd)

        then:
        smd.globalHooks.stateSink.forPhase(ENTRY)*.id() == ['l1']
        smd.globalHooks.stateSink.forPhase(EXIT).isEmpty()
        smd.globalHooks.stateSink.forPhase(ENTRY).first().declared().buildBoundListener().listener() != null

        where:
        form         | declare
        'instance'   | { it.onAnyStateEntry('l1', new NoopListener()) }
        'configurer' | { it.onAnyStateEntry('l1', usingNoop()) }
    }

    @Unroll
    def 'onAnyStateExit in the #form form registers a global exit listener'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        declare.call(smd)

        then:
        smd.globalHooks.stateSink.forPhase(EXIT)*.id() == ['l1']
        smd.globalHooks.stateSink.forPhase(ENTRY).isEmpty()
        smd.globalHooks.stateSink.forPhase(EXIT).first().declared().buildBoundListener().listener() != null

        where:
        form         | declare
        'instance'   | { it.onAnyStateExit('l1', new NoopListener()) }
        'configurer' | { it.onAnyStateExit('l1', usingNoop()) }
    }

    def 'global listeners are kept in declaration order'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyStateEntry('first', new NoopListener())
           .onAnyStateEntry('second', new NoopListener())
           .onAnyStateExit('third', new NoopListener())

        then:
        smd.globalHooks.stateSink.forPhase(ENTRY)*.id() == ['first', 'second']
        smd.globalHooks.stateSink.forPhase(EXIT)*.id() == ['third']
    }

    def '#hook by id attaches a reference on that hook alone'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd."$hook"('audit')

        then:
        StatePhase.values().collectEntries { [it, smd.globalHooks.stateSink.forPhase(it)*.id()] } ==
            StatePhase.values().collectEntries { [it, it == phase ? ['audit'] : []] }
        smd.globalHooks.stateSink.forPhase(phase).first().isReference()

        where:
        phase << StatePhase.values()
        hook = 'onAnyState' + phase.name().toLowerCase().capitalize()
    }

    def 'an async listener declared only at #hook, on a state or state-machine-wide, asks for a pool'() {
        given:
        def own = new StateMachineDefImpl<Object>(Object)
        own.state('s1', { st -> st."$ownHook"('l', usingNoopAsync()) })
        def global = new StateMachineDefImpl<Object>(Object)
        global."$hook"('l', usingNoopAsync())

        expect:
        own.declaresAsyncListener()
        global.declaresAsyncListener()

        where:
        phase << StatePhase.values()
        ownHook = 'on' + phase.name().toLowerCase().capitalize()
        hook = 'onAnyState' + phase.name().toLowerCase().capitalize()
    }

    def 'a global listener id reused on one hook is rejected'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)
        smd.onAnyStateExit('dup', new NoopListener())

        when:
        smd.onAnyStateExit('dup')

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "the state machine attaches listener 'dup' more than once at onAnyStateExit; attaching is not additive"
    }

    def 'a global listener id may be declared at both hooks'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyStateEntry('dup', new NoopListener())
        smd.onAnyStateExit('dup', new NoopListener())

        then:
        smd.globalHooks.stateSink.forPhase(ENTRY)*.id() == ['dup']
        smd.globalHooks.stateSink.forPhase(EXIT)*.id() == ['dup']
    }

    def 'a configurer that throws leaves the listener id free for a retry'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyStateEntry('audit', { throw new IllegalStateException('bad configurer') } as Consumer)

        then:
        thrown(IllegalStateException)

        when: 'the caller fixes the configurer and retries under the same id'
        smd.onAnyStateEntry('audit', usingNoop())

        then:
        noExceptionThrown()
        smd.globalHooks.stateSink.forPhase(ENTRY)*.id() == ['audit']
    }

    @Unroll
    def '#hook rejects a blank listener id'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        action.call(smd)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'State listener ID cannot be null or blank'

        where:
        hook                  | action
        'onAnyStateEntry'     | { it.onAnyStateEntry('  ', new NoopListener()) }
        'onAnyStateEntry-cfg' | { it.onAnyStateEntry('  ', usingNoop()) }
        'onAnyStateExit'      | { it.onAnyStateExit('  ', new NoopListener()) }
        'onAnyStateExit-cfg'  | { it.onAnyStateExit('  ', usingNoop()) }
    }

    def 'a null configurer is rejected'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyStateEntry('l1', (Consumer) null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'State listener configurer cannot be null'
    }

    private static Consumer<StateListenerDef<Object>> usingNoop() {
        return { StateListenerDef l -> l.using(new NoopListener()) } as Consumer
    }

    private static Consumer<StateListenerDef<Object>> usingNoopAsync() {
        return { StateListenerDef l -> l.using(new NoopListener()).withAsync() } as Consumer
    }
}
