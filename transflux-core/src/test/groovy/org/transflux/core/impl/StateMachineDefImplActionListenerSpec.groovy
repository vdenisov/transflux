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

import org.transflux.core.action.ActionExecution
import org.transflux.core.action.ActionListener
import org.transflux.core.action.ActionListenerDef
import org.transflux.core.action.ActionPhase
import org.transflux.core.action.Step
import org.transflux.core.exception.TransfluxValidationException
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

import static org.transflux.core.action.ActionPhase.COMPLETE
import static org.transflux.core.action.ActionPhase.ERROR
import static org.transflux.core.action.ActionPhase.START

class StateMachineDefImplActionListenerSpec extends Specification {

    static class NoopListener implements ActionListener<Object, Object> {
        @Override
        void onAction(Object entity, Object context, ActionExecution execution) {
        }
    }

    @Unroll
    def 'onAnyActionStart in the #form form registers a global start listener'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        declare.call(smd)

        then:
        smd.globalHooks.actionSink.forPhase(START)*.id() == ['l1']
        smd.globalHooks.actionSink.forPhase(COMPLETE).isEmpty()
        smd.globalHooks.actionSink.forPhase(ERROR).isEmpty()
        smd.globalHooks.actionSink.forPhase(START).first().declared().buildBoundListener().listener() != null

        where:
        form         | declare
        'instance'   | { it.onAnyActionStart('l1', new NoopListener()) }
        'configurer' | { it.onAnyActionStart('l1', usingNoop()) }
    }

    @Unroll
    def 'onAnyActionComplete in the #form form registers a global complete listener'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        declare.call(smd)

        then:
        smd.globalHooks.actionSink.forPhase(COMPLETE)*.id() == ['l1']
        smd.globalHooks.actionSink.forPhase(START).isEmpty()
        smd.globalHooks.actionSink.forPhase(ERROR).isEmpty()

        where:
        form         | declare
        'instance'   | { it.onAnyActionComplete('l1', new NoopListener()) }
        'configurer' | { it.onAnyActionComplete('l1', usingNoop()) }
    }

    @Unroll
    def 'onAnyActionError in the #form form registers a global error listener'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        declare.call(smd)

        then:
        smd.globalHooks.actionSink.forPhase(ERROR)*.id() == ['l1']
        smd.globalHooks.actionSink.forPhase(START).isEmpty()
        smd.globalHooks.actionSink.forPhase(COMPLETE).isEmpty()

        where:
        form         | declare
        'instance'   | { it.onAnyActionError('l1', new NoopListener()) }
        'configurer' | { it.onAnyActionError('l1', usingNoop()) }
    }

    def '#hook by id attaches a reference on that hook alone'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd."$hook"('audit')

        then:
        ActionPhase.values().collectEntries { [it, smd.globalHooks.actionSink.forPhase(it)*.id()] } ==
            ActionPhase.values().collectEntries { [it, it == phase ? ['audit'] : []] }
        smd.globalHooks.actionSink.forPhase(phase).first().isReference()

        where:
        phase << ActionPhase.values()
        hook = 'onAnyAction' + phase.name().toLowerCase().capitalize()
    }

    def 'an async listener declared only at #hook, on an action or state-machine-wide, asks for a pool'() {
        given:
        def own = new StateMachineDefImpl<Object>(Object)
        own.state('s1').state('s2').transition('t', 's1', 's2', { t ->
            t.step('a', { a -> a.using({ e, c, x -> } as Step)."$ownHook"('l', usingNoopAsync()) }) })
        def global = new StateMachineDefImpl<Object>(Object)
        global."$hook"('l', usingNoopAsync())

        expect:
        own.declaresAsyncListener()
        global.declaresAsyncListener()

        where:
        phase << ActionPhase.values()
        ownHook = 'on' + phase.name().toLowerCase().capitalize()
        hook = 'onAnyAction' + phase.name().toLowerCase().capitalize()
    }

    def 'global action listeners are kept in declaration order'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyActionStart('first', new NoopListener())
           .onAnyActionStart('second', new NoopListener())
           .onAnyActionError('third', new NoopListener())

        then:
        smd.globalHooks.actionSink.forPhase(START)*.id() == ['first', 'second']
        smd.globalHooks.actionSink.forPhase(ERROR)*.id() == ['third']
    }

    def 'an action listener id reused on one hook is rejected'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)
        smd.onAnyActionStart('dup', new NoopListener())

        when:
        smd.onAnyActionStart('dup', new NoopListener())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "the state machine attaches listener 'dup' more than once at onAnyActionStart; attaching is not additive"
    }

    def 'an action listener id declared at a global hook claims nothing beyond it'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)
        smd.onAnyStateEntry('dup', { e, ctx, change -> } as org.transflux.core.state.StateListener)

        when:
        smd.onAnyActionStart('dup', new NoopListener())
        smd.onAnyActionError('dup', new NoopListener())
        smd.actionListener('dup', new NoopListener())

        then:
        noExceptionThrown()
        smd.globalHooks.actionSink.forPhase(START)*.id() == ['dup']
        smd.globalHooks.actionSink.forPhase(ERROR)*.id() == ['dup']
    }

    def 'a configurer that throws leaves the listener id free for a retry'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyActionStart('audit', { throw new IllegalStateException('bad configurer') } as Consumer)

        then:
        thrown(IllegalStateException)

        when: 'the caller fixes the configurer and retries under the same id'
        smd.onAnyActionStart('audit', usingNoop())

        then:
        noExceptionThrown()
        smd.globalHooks.actionSink.forPhase(START)*.id() == ['audit']
    }

    @Unroll
    def '#hook rejects a blank listener id'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        action.call(smd)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Action listener ID cannot be null or blank'

        where:
        hook                      | action
        'onAnyActionStart'        | { it.onAnyActionStart('  ', new NoopListener()) }
        'onAnyActionStart-cfg'    | { it.onAnyActionStart('  ', usingNoop()) }
        'onAnyActionComplete'     | { it.onAnyActionComplete('  ', new NoopListener()) }
        'onAnyActionComplete-cfg' | { it.onAnyActionComplete('  ', usingNoop()) }
        'onAnyActionError'        | { it.onAnyActionError('  ', new NoopListener()) }
        'onAnyActionError-cfg'    | { it.onAnyActionError('  ', usingNoop()) }
    }

    def 'a null configurer is rejected'() {
        given:
        def smd = new StateMachineDefImpl<Object>(Object)

        when:
        smd.onAnyActionStart('l1', (Consumer) null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Action listener configurer cannot be null'
    }

    private static Consumer<ActionListenerDef<Object, Object>> usingNoop() {
        return { ActionListenerDef l -> l.using(new NoopListener()) } as Consumer
    }

    private static Consumer<ActionListenerDef<Object, Object>> usingNoopAsync() {
        return { ActionListenerDef l -> l.using(new NoopListener()).withAsync() } as Consumer
    }
}
