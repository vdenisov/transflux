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
import org.transflux.core.Transflux
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.Step
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.Transition
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

import static org.transflux.core.TestStateEnum.ACTIVE
import static org.transflux.core.TestStateEnum.TRIAL
import static org.transflux.core.condition.Expression.spel

class StateMachineDefImplStepRegistrationSpec extends Specification {

    static class TestEntity {
        String state
    }

    static class OtherContext {}

    static final StepA SHARED = new StepA()

    // An action and a transition both called t, one declaring x in place and the other referencing it.
    static final Closure OPERATION_REFERS = { d -> d
        .transition('t', TRIAL.id, ACTIVE.id, TestContext, { t -> t.step('x', new StepA()) })
        .operation('t', Object, { c -> c.run('x') })
    }
    static final Closure CHOICE_REFERS = { d -> d
        .transition('t', TRIAL.id, ACTIVE.id, TestContext, { t -> t.step('x', new StepA()) })
        .choice('t', Object, { cs -> cs.branch('b', { b -> b.condition(spel('true')).run('x') }) })
    }
    static final Closure TRANSITION_REFERS = { d -> d
        .operation('t', TestContext, { c -> c.step('x', new StepA()) })
        .transition('t', TRIAL.id, ACTIVE.id, { t -> t.run('x') })
    }

    static class StepA implements Step<TestEntity, TestContext> {
        @Override
        void execute(TestEntity entity, TestContext context, Transition transition) {
        }
    }

    static class StepB implements Step<TestEntity, TestContext> {
        @Override
        void execute(TestEntity entity, TestContext context, Transition transition) {
        }
    }

    @Unroll
    def "step(...) should reject null or blank id (instance form, id='#id')"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)

        when:
        smd.step((String) id, new StepA())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Step ID cannot be null or blank'

        where:
        id << [null, '', '  ']
    }

    def "step(...) should reject null instance"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)

        when:
        smd.step('a', (Step<TestEntity, TestContext>) null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Step cannot be null'
    }

    def "registering two different instances under same id should fail"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .step('shared', new StepA())

        when:
        smd.step('shared', new StepA())

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("'shared'")
        e.message.contains('already registered')
    }

    def "registering same instance twice under same id should be a no-op"() {
        given:
        def instance = new StepA()
        def smd = Transflux.defineStateMachine(TestEntity)
            .step('shared', instance)
            .step('shared', instance)

        when:
        def map = ((StateMachineDefImpl) smd).buildBoundActions(BuildContext.standalone())

        then:
        map.keySet() == ['shared'] as Set
        map['shared'].action.step.is(instance)
    }

    @Unroll
    def "a step instance registered again may not re-type the first registration: #scenario"() {
        given:
        def instance = new StepA()
        def smd = new StateMachineDefImpl<TestEntity>(TestEntity)
        first.call(smd, instance)

        when:
        second.call(smd, instance)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        scenario                       | first                                   | second                                   || message
        'untyped, then typed'          | { d, a -> d.step('s', a) }              | { d, a -> d.step('s', TestContext, a) }  || "Step 's' is registered without a context; registering it again against ${TestContext.name} would re-type it"
        'typed, then typed as another' | { d, a -> d.step('s', TestContext, a) } | { d, a -> d.step('s', OtherContext, a) } || "Step 's' is registered against ${TestContext.name}; registering it again against ${OtherContext.name} would re-type it"
        'typed, then untyped'          | { d, a -> d.step('s', TestContext, a) } | { d, a -> d.step('s', a) }               || "Step 's' is registered against ${TestContext.name}; registering it again without one would re-type it"
    }

    def "a step declared in place is in no registry"() {
        given:
        def stepInstance = new StepA()
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
        smd.state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, { t ->
                t.operation('op1', { c -> c.step('inline-a', stepInstance) })
            })
        smd.state(ACTIVE.id)

        when:
        def sm = ((StateMachineImpl) smd.build()).snapshot()

        then:
        sm.getBoundAction('inline-a') == null
    }

    def "a registration and a declaration in place of one instance under one id are two actions"() {
        given:
        def stepInstance = new StepA()
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
            .step('shared', stepInstance)
        smd.state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, { t ->
                t.operation('op1', { c -> c.step('shared', stepInstance) })
            })
        smd.state(ACTIVE.id)

        when:
        def sm = ((StateMachineImpl) smd.build()).snapshot()

        then: 'the registration is what the registry holds'
        sm.getBoundAction('shared').action.step.is(stepInstance)
    }

    def "an id declared in place claims nothing beyond its parent: #parents"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
        registrations.call(smd)
        smd.state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, first)
            .transition('t2', TRIAL.id, ACTIVE.id, second)
        smd.state(ACTIVE.id)

        when:
        smd.build()

        then:
        noExceptionThrown()

        where:
        parents << ['two operations, two instances', 'two transitions', 'a registered step',
                  'a registered operation', 'one instance, two transitions']
        registrations << [
            { d -> },
            { d -> },
            { d -> d.step('clash', new StepA()) },
            { d -> d.step('leaf', new StepA()).operation('a', Object, { c -> c.run('leaf') }) },
            { d -> }]
        first << [
            { t -> t.operation('op1', { c -> c.step('clash', new StepA()) }) },
            { t -> t.step('clash', new StepA()) },
            { t -> t.step('clash', new StepA()) },
            { t -> t.operation('a', { c -> c.run('leaf') }) },
            { t -> t.step('shared', SHARED) }]
        second << [
            { t -> t.operation('op2', { c -> c.step('clash', new StepA()) }) },
            { t -> t.step('clash', new StepA()) },
            { t -> },
            { t -> },
            { t -> t.step('shared', SHARED) }]
    }

    def "a run cannot reach a step another transition declared in place"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
        smd.state(TRIAL.id)
            .transition('t-consumer', TRIAL.id, ACTIVE.id, { t ->
                t.operation('op-consumer', { c -> c.run('via-inline') })
            })
            .transition('t-provider', TRIAL.id, ACTIVE.id, { t ->
                t.operation('op-provider', { c -> c.step('via-inline', new StepA()) })
            })
        smd.state(ACTIVE.id)

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't-consumer' > operation 'op-consumer' references unknown action id 'via-inline': a reference reaches registered actions only, and an action declared in place is referenced by nothing"
    }

    @Unroll
    def "#referrer sharing an id with #holder cannot reach what it declared in place"() {
        given: 'transitions and actions are separate namespaces, so both may be called t'
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
        smd.state(TRIAL.id)
        declare.call(smd)
        smd.state(ACTIVE.id)

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "${position} references unknown action id 'x': a reference reaches registered actions only, and an action declared in place is referenced by nothing".toString()

        where:
        referrer        | holder           | declare            || position
        'an operation'  | "transition 't'" | OPERATION_REFERS   || "operation 't'"
        'a choice'      | "transition 't'" | CHOICE_REFERS      || "choice 't' > branch 'b'"
        'a transition'  | "operation 't'"  | TRANSITION_REFERS  || "transition 't'"
    }

    def "getBoundAction should return null for unknown id"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
        smd.state(TRIAL.id)

        when:
        def sm = ((StateMachineImpl) smd.build()).snapshot()

        then:
        sm.getBoundAction('nothing') == null
    }

    def "step(id, Class, Consumer) captures the context on the def and resolves to a bound step (instance form)"() {
        given:
        def step = new StepA()
        def captured = null
        def smd = Transflux.defineStateMachine(TestEntity)
        smd.step('a', TestContext, { d -> captured = d; d.using(step) })

        when:
        def map = ((StateMachineDefImpl) smd).buildBoundActions(BuildContext.standalone())

        then: 'the bound step resolves to the supplied instance'
        map['a'].action.step.is(step)

        and: 'the id and context type live on the def'
        captured.getId() == 'a'
        captured.getContextType() == TestContext
    }

    def "step(id, Class, Consumer) and the flat step(id, Class, Step) register identically"() {
        given:
        def instance = new StepA()
        def viaLambda = Transflux.defineStateMachine(TestEntity)
        viaLambda.step('a', TestContext, { d -> d.using(instance) })
        def viaFlat = Transflux.defineStateMachine(TestEntity)
        viaFlat.step('a', TestContext, instance)

        expect:
        ((StateMachineDefImpl) viaLambda).buildBoundActions(BuildContext.standalone())['a'].action.step.is(instance)
        ((StateMachineDefImpl) viaFlat).buildBoundActions(BuildContext.standalone())['a'].action.step.is(instance)
    }

    def "step(id, Class, Consumer) rejects post-configurer mutation of the captured def"() {
        given:
        def captured = null
        def smd = Transflux.defineStateMachine(TestEntity)
        smd.step('a', TestContext, { d -> captured = d; d.using(new StepA()) })

        when:
        captured.using(new StepB())

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("step 'a'")
        e.message.contains('after its configurer has returned')
    }

    def "step(id, Class, Consumer) reusing an existing step id is rejected"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .step('a', new StepA())

        when:
        smd.step('a', TestContext, { d -> d.using(new StepB()) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("'a'")
    }

    def "step(id, Consumer) registers a def typed against Object and leaves the context tag unset"() {
        given:
        def step = new StepA()
        def captured = null
        def smd = Transflux.defineStateMachine(TestEntity)
        smd.step('a', { d -> captured = d; d.using(step) } as Consumer)

        when:
        def map = ((StateMachineDefImpl) smd).buildBoundActions(BuildContext.standalone())

        then: 'the bound step resolves to the supplied instance'
        map['a'].action.step.is(step)

        and: 'the def carries the permissive default context type'
        captured.getContextType() == Object

        and: 'the untyped form tags no context, exactly like step(id, Step)'
        ((StateMachineDefImpl) smd).getComponentContextType('a') == null
    }

    @Unroll
    def "step(id, Consumer) rejects null or blank id (id='#id')"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)

        when:
        smd.step((String) id, { d -> d.using(new StepA()) } as Consumer)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Step ID cannot be null or blank'

        where:
        id << [null, '', '  ']
    }

    def "step(id, Consumer) rejects a null configurer"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)

        when:
        smd.step('a', (Consumer) null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Step configurer cannot be null'
    }

    def "step(id, Consumer) rejects post-configurer mutation of the captured def"() {
        given:
        def captured = null
        def smd = Transflux.defineStateMachine(TestEntity)
        smd.step('a', { d -> captured = d; d.using(new StepA()) } as Consumer)

        when:
        captured.using(new StepB())

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("step 'a'")
        e.message.contains('after its configurer has returned')
    }
}
