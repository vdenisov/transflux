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

import ch.qos.logback.classic.Level
import org.transflux.core.action.ContextMapper
import org.transflux.core.action.ForkableContext
import org.transflux.core.action.Step
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.AsyncActionsDef
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

/**
 * Declaring a transition's async actions, and what the build checks about them.
 */
class TransitionDefImplAsyncActionsSpec extends Specification {

    static class Entity {
        String state
    }

    static class PlainCtx {
    }

    static class ChildCtx {
    }

    static class ForkableCtx implements ForkableContext<ForkableCtx> {
        @Override
        ForkableCtx fork() { return new ForkableCtx() }
    }

    static class ToChild implements ContextMapper<Object, Object, ChildCtx> {
        @Override
        ChildCtx mapTo(Object entity, Object parent) { return new ChildCtx() }
    }

    static final Step<Object, Object> NOOP = { e, c, t -> } as Step

    static final Closure DECLARED_IN_BOTH = { t ->
        t.step('local', NOOP).asyncActions({ AsyncActionsDef a -> a.step('local', NOOP) } as Consumer)
    }

    static final Closure RUN_FROM_ASYNC = { t ->
        t.step('local', NOOP).asyncActions({ AsyncActionsDef a -> a.run('local') } as Consumer)
    }

    LogCapture capture

    def cleanup() {
        capture?.stop()
    }

    def 'asyncActions records its members in order, apart from the body'() {
        given:
        def td = transition()
        td.beginConfigurer()

        when:
        def returned = td.step('body-step', NOOP)
            .asyncActions({ AsyncActionsDef tail -> tail.run('first').step('second', NOOP) } as Consumer)

        then:
        returned.is(td)
        td.actionDef.members*.id() == ['body-step']
        td.asyncActionsDef.members*.id() == ['first', 'second']
        td.sequenceDefs == [td.actionDef, td.asyncActionsDef]
    }

    def 'a second asyncActions call appends to the first'() {
        given:
        def td = transition()
        td.beginConfigurer()

        when:
        td.asyncActions({ AsyncActionsDef tail -> tail.run('first') } as Consumer)
        td.asyncActions({ AsyncActionsDef tail -> tail.run('second') } as Consumer)

        then:
        td.asyncActionsDef.members*.id() == ['first', 'second']
    }

    def 'a transition declaring no async actions has none to build'() {
        given:
        def td = transition()

        expect:
        td.asyncActionsDef == null
        td.buildBoundAsyncActions(BuildContext.standalone()) == null
        td.sequenceDefs.isEmpty()
    }

    def 'async actions held past their configurer are inert, naming them'() {
        given:
        def td = transition()
        td.beginConfigurer()
        AsyncActionsDef held = null
        td.asyncActions({ AsyncActionsDef tail -> held = tail } as Consumer)

        when:
        held.run('late')

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Cannot call 'run' on async actions of transition 't' after its configurer has returned." +
            ' The reference is inert; declare children inside the configurer lambda.'
    }

    def 'a write-back function is refused on an async action, where nothing waits to take it'() {
        given:
        def td = transition()
        td.beginConfigurer()

        when:
        td.asyncActions({ AsyncActionsDef tail ->
            tail.run('child', { e, c -> new ChildCtx() }, { c, n -> })
        } as Consumer)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Action 'child' in async actions of transition 't' is given a write-back function," +
            ' which could never run: nothing waits for an async action to take its result'
    }

    def 'a member nested inside an async operation writes back into it'() {
        given:
        def td = transition()
        td.beginConfigurer()

        when:
        td.asyncActions({ AsyncActionsDef tail ->
            tail.operation('group', { op -> op.run('child', { e, c -> new ChildCtx() }, { c, n -> }) } as Consumer)
        } as Consumer)

        then:
        noExceptionThrown()
    }

    def 'asyncActions is refused once the transition\'s configurer has returned'() {
        given:
        def td = transition()

        when:
        td.asyncActions({ AsyncActionsDef tail -> tail.run('late') } as Consumer)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("Cannot call 'asyncActions' on transition 't'")
    }

    def 'asyncActions refuses a null configurer'() {
        given:
        def td = transition()
        td.beginConfigurer()

        when:
        td.asyncActions(null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Async actions configurer cannot be null'
    }

    @Unroll
    def 'an async action reached with #shape on a #context.simpleName transition warns #warning'() {
        given:
        capture = LogCapture.start('org.transflux.build.validation', Level.WARN)

        when:
        build(context, { AsyncActionsDef tail -> member.call(tail) })

        then:
        capture.messages() == expected

        where:
        shape          | context     | member                                          || warning                 | expected
        'pass-through' | PlainCtx    | { tail -> tail.run('noop') }                    || 'that it shares'        | ["Async action shares the transition's context; implement ForkableContext, or register the action and map at a run call site, transitionId=t, actionId=noop, contextType=${PlainCtx.name}".toString()]
        'pass-through' | Object      | { tail -> tail.run('noop') }                    || 'that it may share'     | ["Async action may share the transition's context; the transition declares no context type, so forkability cannot be checked - declare one, implement ForkableContext, or register the action and map at a run call site, transitionId=t, actionId=noop"]
        'pass-through' | ForkableCtx | { tail -> tail.run('noop') }                    || 'nothing'               | []
        'pass-through' | Void        | { tail -> tail.run('noop') }                    || 'nothing'               | []
        'a mapper'     | PlainCtx    | { tail -> tail.run('child', new ToChild()) }    || 'nothing'               | []
        'in place'     | PlainCtx    | { tail -> tail.step('own', NOOP) }              || 'that it shares'        | ["Async action shares the transition's context; implement ForkableContext, or register the action and map at a run call site, transitionId=t, actionId=own, contextType=${PlainCtx.name}".toString()]
    }

    def 'a member of the body never warns'() {
        given:
        capture = LogCapture.start('org.transflux.build.validation', Level.WARN)
        def smd = machine()
        smd.state('s1').transition('t', 's1', 's2', PlainCtx, { t -> t.run('noop') } as Consumer).state('s2')

        when:
        smd.build()

        then:
        capture.messages().isEmpty()
    }

    def 'an unknown id in the async actions is reported against them'() {
        when:
        build(Object, { AsyncActionsDef tail -> tail.run('missing') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "async actions of transition 't' references unknown action id 'missing': a reference reaches registered actions only, and an action declared in place is referenced by nothing"
    }

    def 'the body and the async actions share one parent, so an id declared in place in one is refused in the other: #scenario'() {
        when: 'the paths of both start at the root'
        machine().state('s1').transition('t', 's1', 's2', cfg as Consumer)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == expected

        where:
        scenario          | cfg                 || expected
        'declared twice'  | DECLARED_IN_BOTH    || "Step id 'local' is already declared in place in transition 't'; an action declared in place is named by its path, so its id is unique among the actions under its parent - give one of them another id"
        'run from either' | RUN_FROM_ASYNC      || "transition 't' runs 'local' by reference and declares an action 'local' in place; both would report the same path, so give the one declared in place another id"
    }

    def 'an async action is checked against the transition\'s context'() {
        when:
        build(PlainCtx, { AsyncActionsDef tail -> tail.run('child') })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("async actions of transition 't'")
        e.message.contains("'child'")
    }

    def 'an id declared in the async actions may equal a registered one'() {
        given:
        def smd = machine()
        smd.state('s1')
            .transition('t', 's1', 's2', { t ->
                t.asyncActions({ AsyncActionsDef tail -> tail.step('noop', { e, c, tr -> } as Step) } as Consumer)
            } as Consumer)
            .state('s2')

        when: "'noop' is also registered"
        smd.build()

        then:
        noExceptionThrown()
    }

    private static TransitionDefImpl<Object, Object> transition() {
        return new TransitionDefImpl<Object, Object>(new StateMachineDefImpl(Entity), 't', ['s1'], 's2', Object)
    }

    private static StateMachineDefImpl<Entity> machine() {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('noop', NOOP)
            .step('child', ChildCtx, { e, c, t -> } as Step)
        return smd
    }

    private static void build(Class context, Closure asyncActions) {
        def smd = machine()
        smd.state('s1')
            .transition('t', 's1', 's2', context, { t ->
                t.asyncActions({ AsyncActionsDef tail -> asyncActions.call(tail) } as Consumer)
            } as Consumer)
            .state('s2')
        smd.build().close()
    }
}
