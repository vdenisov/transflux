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

import org.transflux.core.TestContext
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.BranchDef
import org.transflux.core.action.OperationDef
import org.transflux.core.action.ChoiceDef
import org.transflux.core.action.Step
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.Transition
import org.transflux.core.transition.TransitionDef
import spock.lang.Specification

import java.util.function.Consumer

import static org.transflux.core.condition.Expression.spel

class SiblingIdsSpec extends Specification {

    static class Entity {
        String state
        List<String> trail = []

        Entity(String state) {
            this.state = state
        }
    }

    static class NoOpStep implements Step<Entity, TestContext> {
        @Override
        void execute(Entity entity, TestContext context, Transition transition) {
        }
    }

    static class OtherNoOpStep implements Step<Entity, TestContext> {
        @Override
        void execute(Entity entity, TestContext context, Transition transition) {
        }
    }

    static class TrailStep implements Step<Entity, TestContext> {
        final String tag

        TrailStep(String tag) {
            this.tag = tag
        }

        @Override
        void execute(Entity entity, TestContext context, Transition transition) {
            entity.trail << tag
        }
    }

    static final Closure NOTHING = { t -> }

    static final Closure TWIN_IN_O1 = { t -> t.operation('o1', { c -> c.step('twin', new NoOpStep()) }) }

    static final Closure TWIN_IN_O2 = { t -> t.operation('o2', { c -> c.step('twin', new OtherNoOpStep()) }) }

    static final Closure NESTED_TWIN = { t ->
        t.operation('outer', { OperationDef<Entity, TestContext> c -> c
            .step('twin', new NoOpStep())
            .operation('inner', { n -> n.step('twin', new NoOpStep()) }) })
    }

    static final Closure DEEP_TWIN = { t ->
        t.operation('outer', { OperationDef<Entity, TestContext> c -> c
            .step('twin', new NoOpStep())
            .choice('route', { ChoiceDef<Entity, TestContext> cs ->
                cs.branch('only', { BranchDef<Entity, TestContext> b -> b
                    .condition(spel('true'))
                    .choice('inner', { ics -> ics.branch('deep', { ib ->
                        ib.condition(spel('true')).step('twin', new NoOpStep()) }) }) }) }) })
    }

    static final Closure IN_ONE_SEQUENCE = { t ->
        t.operation('outer', { OperationDef<Entity, TestContext> c -> c
            .step('twin', new NoOpStep())
            .choice('twin', { cs -> cs.branch('only', { b -> b.condition(spel('true')).step('s', new NoOpStep()) }) }) })
    }

    static final Closure IN_BODY_AND_ASYNC = { t ->
        t.step('x', new NoOpStep()).asyncActions({ a -> a.step('x', new OtherNoOpStep()) })
    }

    static final Closure RUN_AFTER_DECLARATION = { t ->
        t.step('x', new NoOpStep()).asyncActions({ a -> a.run('x') })
    }

    static final String DUPLICATE = "Step id 'x' is already declared in place in operation 'op'; an action declared" +
        ' in place is named by its path, so its id is unique among the actions under its parent - give one of them' +
        ' another id'

    static final String BOTH = "operation 'op' runs 'x' by reference and declares an action 'x' in place; both" +
        ' would report the same path, so give the one declared in place another id'

    def 'distinct ids are declared and referenced freely'() {
        given:
        def ids = new SiblingIds("operation 'op'")

        when:
        ids.declare('a', 'Step')
        ids.declare('b', 'Choice')
        ids.reference('c')
        ids.reference('c')

        then:
        noExceptionThrown()
    }

    def 'an id is refused where it would give two actions one path: #scenario'() {
        given:
        def ids = new SiblingIds("operation 'op'")

        when:
        calls.each { it.call(ids) }

        then:
        def e = thrown(TransfluxValidationException)
        e.message == expected

        where:
        scenario                 | calls                                                             || expected
        'declared twice'         | [{ it.declare('x', 'Operation') }, { it.declare('x', 'Step') }]   || DUPLICATE
        'referenced, declared'   | [{ it.reference('x') }, { it.declare('x', 'Step') }]              || BOTH
        'declared, referenced'   | [{ it.declare('x', 'Step') }, { it.reference('x') }]              || BOTH
    }

    def 'an id declared in place may repeat under another parent: #parents'() {
        when:
        def sm = multiTransitionDef(first, second).build()

        then:
        sm != null

        where:
        parents                    | first       | second
        'two transitions'          | TWIN_IN_O1  | TWIN_IN_O2
        'an operation and its own' | NESTED_TWIN | NOTHING
        'a choice inside a choice' | DEEP_TWIN   | NOTHING
    }

    def 'each declaration in place is its own action, named by its path'() {
        given:
        def entity = new Entity('s1')
        def smd = baseDef({ t -> t
            .operation('a', { c -> c.step('validate', new TrailStep('a')) })
            .operation('b', { c -> c.step('validate', new TrailStep('b')) }) })
        smd.withStateApplier({ e, st -> e.state = st } as StateApplier<Entity>)

        when:
        def result = smd.build().entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success
        entity.trail == ['a', 'b']
        result.executedPath*.toString() == ['a', 'a/validate', 'b', 'b/validate']
    }

    def 'an id declared in place may equal a registered one: #registered'() {
        given:
        def entity = new Entity('s1')
        def smd = baseDef({ t -> t.operation('outer', { c -> c.step('shared', new TrailStep('in place')) }) })
        smd.withStateApplier({ e, st -> e.state = st } as StateApplier<Entity>)
        register.call(smd)

        when:
        def result = smd.build().entity(entity).transitionTo('s2', new TestContext())

        then: 'what ran is the declaration, not the registration'
        result.success
        entity.trail == ['in place']

        where:
        registered    | register
        'a step'      | { d -> d.step('shared', new TrailStep('registered')) }
        'a condition' | { d -> d.condition('shared', spel('true')) }
    }

    def 'an id declared in place is refused where it shares a parent path: #scenario'() {
        when:
        baseDef(cfg)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == expected

        where:
        scenario                 | cfg                    || expected
        'one sequence'           | IN_ONE_SEQUENCE        || "Choice id 'twin' is already declared in place in transition 't' > operation 'outer'; an action declared in place is named by its path, so its id is unique among the actions under its parent - give one of them another id"
        'body and async actions' | IN_BODY_AND_ASYNC      || "Step id 'x' is already declared in place in transition 't'; an action declared in place is named by its path, so its id is unique among the actions under its parent - give one of them another id"
        'declared, then run'     | RUN_AFTER_DECLARATION  || "transition 't' runs 'x' by reference and declares an action 'x' in place; both would report the same path, so give the one declared in place another id"
    }

    private static StateMachineDefImpl<Entity> baseDef(Consumer<TransitionDef<Entity, TestContext>> transitionConfigurer) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', TestContext, transitionConfigurer)
            .state('s2')
        return smd
    }

    private static StateMachineDefImpl<Entity> multiTransitionDef(Consumer<TransitionDef<Entity, TestContext>> t1Config,
                                                                  Consumer<TransitionDef<Entity, TestContext>> t2Config) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .state('s1')
            .transition('t1', 's1', 's2', TestContext, t1Config)
            .state('s2')
            .transition('t2', 's2', 's3', TestContext, t2Config)
            .state('s3')
        return smd
    }
}
