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
import org.transflux.core.TestContext
import org.transflux.core.Transflux
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.OperationDef
import org.transflux.core.action.ContextMapper
import org.transflux.core.action.Compensation
import org.transflux.core.action.Step
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.Transition
import org.transflux.core.transition.TransitionDef
import spock.lang.Specification

import java.util.function.Consumer

import static org.transflux.core.TestStateEnum.ACTIVE
import static org.transflux.core.TestStateEnum.TRIAL

class OperationDefImplSpec extends Specification {

    def "constructor should reject null/blank id"() {
        when:
        new OperationDefImpl<TestEntity, TestContext>(id, null)

        then:
        thrown(TransfluxValidationException)

        where:
        id << [null, '', '  ']
    }

    def "build should reject composite with no members"() {
        given:
        def sm = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
            .state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, {})
            .state(ACTIVE.id)
            .build()
        def composite = new OperationDefImpl<TestEntity, TestContext>('op1', null)

        when:
        composite.buildBound(BuildContext.standalone())

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('op1')
        e.message.contains('no members')
    }

    def "step(...) overloads should be appendable in any combination and order"() {
        given:
        def composite = new OperationDefImpl<TestEntity, TestContext>('op1', null).tap { beginConfigurer() }
            .step('a-id', new AppendStep('a'))
            .run('b-id')
            .step('c-id', { it.using(new AppendStep('c')) } as Consumer)

        expect:
        composite.members.size() == 3
        composite.members[0] instanceof ActionRef.InlineInstance
        composite.members[1] instanceof ActionRef.ById
        composite.members[2] instanceof ActionRef.InlineDef
    }

    def "build should iterate steps in declaration order"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
            .step('a-id', new AppendStep('a'))
            .step('b-id', new AppendStep('b'))
            .step('c-id', new AppendStep('c'))
            .state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, {})
            .state(ACTIVE.id)
        def sm = smd.build()

        def composite = new OperationDefImpl<TestEntity, TestContext>('op1', null).tap { beginConfigurer() }
            .run('c-id').run('a-id').run('b-id')

        def entity = new TestEntity('TRIAL')
        def execution = new LiveExecution<TestEntity, TestContext>(
            ((StateMachineImpl<TestEntity>) sm).snapshot().notifier,
            ((StateMachineImpl<TestEntity>) sm).snapshot().transitions['t1'],
            entity,
            new TestContext()
        )

        when:
        def build = BuildContext.<TestEntity>standalone()
        def bound = composite.buildBound(build)
        composite.bindMembers(((StateMachineImpl<TestEntity>) sm).snapshot().componentRegistry, build)
        bound.action.execute(entity, execution.context, execution)

        then:
        entity.trail == ['c', 'a', 'b']
        execution.executedPath*.toString() == ['c-id', 'a-id', 'b-id']
    }

    def "declared compensation rides onto the bound container"() {
        given: 'a container has no Java body, so the def is its only channel for a compensation'
        def compensation = { e, c, f -> } as Compensation<TestEntity, TestContext>
        def sm = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
            .step('a-id', new AppendStep('a'))
            .state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, {})
            .state(ACTIVE.id)
            .build()

        def composite = new OperationDefImpl<TestEntity, TestContext>('op1', null).tap { beginConfigurer() }
            .withCompensation(compensation)
            .run('a-id')

        expect:
        composite.buildBound(BuildContext.standalone()).compensationRouter()?.fallback().is(compensation)
    }

    def "build should reject reference to unknown step id"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
            .step('known', new FooStep())
            .state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, {})
            .state(ACTIVE.id)
        def sm = smd.build()

        def composite = new OperationDefImpl<TestEntity, TestContext>('op1', null).tap { beginConfigurer() }
            .run('known').run('missing')

        when:
        def build = BuildContext.<TestEntity>standalone()
        composite.buildBound(build)
        composite.bindMembers(((StateMachineImpl<TestEntity>) sm).snapshot().componentRegistry, build)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('op1')
        e.message.contains("'missing'")
    }

    def "an SM-level container may reference one declared after it"() {
        given: 'members bind once every container is registered, not while each one builds'
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
        smd.operation('first', TestContext, { OperationDef<TestEntity, TestContext> c -> c.run('second') })
        smd.operation('second', TestContext,
                      { OperationDef<TestEntity, TestContext> c -> c.step('inner', new AppendStep('from-second')) })
        smd.state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, TestContext, { t -> t.run('first') })
        smd.state(ACTIVE.id)

        def sm = smd.build()
        def entity = new TestEntity('TRIAL')

        when:
        def result = sm.entity(entity).transitionTo(ACTIVE.id, new TestContext())

        then:
        result.success
        entity.trail == ['from-second']
        result.executedPath*.toString() == ['first', 'first/second', 'first/second/inner']
    }

    def "an action declared in place is reached by no run, wherever the run sits: #position"() {
        given: 'only a registration is referenced, so nesting decides nothing'
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
        smd.state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, TestContext, { t -> t.operation('outer', body) })
        smd.state(ACTIVE.id)

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == referrer + " references unknown action id 'buried': a reference reaches registered" +
            ' actions only, and an action declared in place is referenced by nothing'

        where:
        position << ['inside, naming the outer', 'outside, naming the inner']
        body << [
            { OperationDef<TestEntity, TestContext> c ->
                c.step('buried', new AppendStep('buried'))
                 .operation('inner', { n -> n.run('buried') }) },
            { OperationDef<TestEntity, TestContext> c ->
                c.operation('inner', { n -> n.step('buried', new AppendStep('buried')) })
                 .run('buried') }]
        referrer << ["transition 't1' > operation 'outer' > operation 'inner'", "transition 't1' > operation 'outer'"]
    }

    def 'mapTo failure surfaces as parent member failure — nested op never starts'() {
        given:
        def sm = buildNestedFail(
            { smd -> smd.step('nested', NestedFailChildCtx, new NestedFailChildStep()) },
            { t -> t.operation('outer', { OperationDef<NestedFailEntity, NestedFailParentCtx> c ->
                c.run('nested', new FailingMapToMapper())
            }) })
        def entity = new NestedFailEntity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new NestedFailParentCtx())

        then:
        !result.success
        result.error instanceof RuntimeException
        result.error.message == 'mapTo-boom'
        // mapTo failure surfaces as parent failure; the nested op never starts, so only the
        // outer composite's own entry is recorded. mapTo throws before the child's compensation
        // is captured, so there is nothing to unwind either.
        result.executedPath*.toString() == ['outer']
        result.compensatedPath*.toString() == []
        entity.trail == []
    }

    def 'mapFrom failure surfaces as parent failure — child completed but writeback blew up'() {
        given:
        def sm = buildNestedFail(
            { smd -> smd.step('nested', NestedFailChildCtx, new NestedFailChildStep()) },
            { t -> t.operation('outer', { OperationDef<NestedFailEntity, NestedFailParentCtx> c ->
                c.run('nested', new FailingMapFromMapper())
            }) })
        def entity = new NestedFailEntity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2', new NestedFailParentCtx())

        then:
        !result.success
        result.error instanceof RuntimeException
        result.error.message == 'mapFrom-boom'
        result.executedPath*.toString() == ['outer', 'outer/nested']
        // The child completed, but the failure is still the transition's: compensation is captured
        // before the child executes and the transition drains the whole stack, so the completed
        // child is compensated too.
        result.compensatedPath*.toString() == ['outer/nested']
        entity.trail == ['child-ran', 'child-compensated']
    }


    private static StateMachine<NestedFailEntity> buildNestedFail(Consumer<StateMachineDefImpl<NestedFailEntity>> smdRegistrations,
                                                                  Consumer<TransitionDef<NestedFailEntity, NestedFailParentCtx>> transitionConfigurer) {
        def smd = new StateMachineDefImpl<NestedFailEntity>(NestedFailEntity)
        smd.withStateResolver({ e -> e.state } as StateResolver<NestedFailEntity>)
        smdRegistrations.accept(smd)
        smd.state('s1')
            .transition('t', 's1', 's2', NestedFailParentCtx, transitionConfigurer)
            .state('s2')
        return smd.build()
    }

    static class TestEntity {
        String state
        List<String> trail = []

        TestEntity(String state) {
            this.state = state
        }
    }

    static class AppendStep implements Step<TestEntity, TestContext> {
        final String tag

        AppendStep(String tag) {
            this.tag = tag
        }

        @Override
        void execute(TestEntity entity, TestContext context, Transition transition) {
            entity.trail << tag
        }
    }

    static class FooStep implements Step<TestEntity, TestContext> {
        @Override
        void execute(TestEntity entity, TestContext context, Transition transition) {
            entity.trail << 'foo'
        }
    }




    static class CtxAssertCorrectCtx { }


    static class NestedFailEntity {
        String state
        List<String> trail = []

        NestedFailEntity(String state) { this.state = state }
    }

    static class NestedFailParentCtx { }

    static class NestedFailChildCtx { }

    static class NestedFailChildStep implements Step<NestedFailEntity, NestedFailChildCtx> {
        @Override
        void execute(NestedFailEntity entity, NestedFailChildCtx context, Transition transition) {
            entity.trail << 'child-ran'
        }

        @Override
        Compensation<NestedFailEntity, NestedFailChildCtx> getCompensation(NestedFailEntity entity, NestedFailChildCtx context) {
            return { e, c, f -> e.trail << 'child-compensated' } as Compensation
        }
    }

    static class FailingMapToMapper implements ContextMapper<Object, NestedFailParentCtx, NestedFailChildCtx> {
        @Override
        NestedFailChildCtx mapTo(Object entity, NestedFailParentCtx p) {
            throw new RuntimeException('mapTo-boom')
        }
    }

    static class FailingMapFromMapper implements ContextMapper<Object, NestedFailParentCtx, NestedFailChildCtx> {
        @Override
        NestedFailChildCtx mapTo(Object entity, NestedFailParentCtx p) {
            return new NestedFailChildCtx()
        }

        @Override
        void mapFrom(NestedFailParentCtx p, NestedFailChildCtx n) {
            throw new RuntimeException('mapFrom-boom')
        }
    }
}
