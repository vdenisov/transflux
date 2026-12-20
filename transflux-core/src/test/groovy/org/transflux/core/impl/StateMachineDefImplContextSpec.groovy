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

import org.transflux.core.ContextScope
import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.OperationDef
import org.transflux.core.action.ActionListener
import org.transflux.core.action.ChoiceDef
import org.transflux.core.action.Compensation
import org.transflux.core.action.ContextMapper
import org.transflux.core.action.Step
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.Transition
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer
import java.util.function.BiPredicate
import java.util.function.Predicate

class StateMachineDefImplContextSpec extends Specification {

    // ---- forContext block (grouping scope) ----

    def 'forContext block registers a step tagged with the scope context'() {
        given:
        def smd = baseDef()
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope ->
            scope.step('s-a', new StepA())
        })

        when:
        def sm = smd.build()

        then:
        sm != null
        smd.getComponentContextType('s-a') == CtxA
    }

    def 'forContext block registers a step via a configurer, tagged with the scope context'() {
        given:
        def smd = baseDef()
        def captured = null
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope ->
            scope.step('s-a', { d ->
                captured = d
                d.using(new StepA())
            } as Consumer)
        })

        when:
        smd.build()

        then:
        smd.getComponentContextType('s-a') == CtxA

        and: 'the def carries the scope context'
        captured.getContextType() == CtxA
    }

    def 'the ContextScope step configurer and the flat step(id, Class, Consumer) register identically'() {
        given:
        def instance = new StepA()
        def viaScope = baseDef()
        viaScope.forContext(CtxA, { ContextScope<Entity, CtxA> scope ->
            scope.step('a', { d -> d.using(instance) } as Consumer)
        })
        def viaFlat = baseDef()
        viaFlat.step('a', CtxA, { d -> d.using(instance) } as Consumer)

        expect:
        viaScope.buildBoundActions()['a'].action.step.is(instance)
        viaFlat.buildBoundActions()['a'].action.step.is(instance)
        viaScope.getComponentContextType('a') == viaFlat.getComponentContextType('a')
    }

    def 'multiple forContext blocks with the same context class accumulate registrations'() {
        given:
        def smd = baseDef()
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope -> scope.step('s-a', new StepA()) })
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope -> scope.step('s-a2', new StepA()) })

        when:
        smd.build()

        then:
        smd.getComponentContextType('s-a') == CtxA
        smd.getComponentContextType('s-a2') == CtxA
    }

    def 'two forContext blocks with different context classes coexist'() {
        given:
        def smd = baseDef()
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope -> scope.step('s-a', new StepA()) })
        smd.forContext(CtxB, { ContextScope<Entity, CtxB> scope -> scope.step('s-b', new StepB()) })

        when:
        smd.build()

        then:
        smd.getComponentContextType('s-a') == CtxA
        smd.getComponentContextType('s-b') == CtxB
    }

    def 'forContext registers an SM-level composite operation that can be referenced by id'() {
        given:
        def smd = baseDef()
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope ->
            scope.step('inner-step', new StepA())
                .operation('outer', { OperationDef<Entity, CtxA> c ->
                    c.run('inner-step')
                })
        })

        when:
        smd.build()

        then:
        smd.getComponentContextType('outer') == CtxA
        smd.getSmCompositeOperation('outer') != null
    }

    // ---- Explicit Class<C> overloads on the flat SMD surface ----

    def 'step(id, Class<C>, Step) tags componentContextTypes identically to forContext scope'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('viaExplicit', CtxA, new StepA())
            .forContext(CtxA, { scope -> scope.step('viaScope', new StepA()) })

        expect:
        smd.getComponentContextType('viaExplicit') == CtxA
        smd.getComponentContextType('viaScope') == CtxA
    }

    def 'condition(id, Class<C>, Condition) tags componentContextTypes identically to forContext scope'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .condition('viaExplicit', CtxA, new CondA())
            .forContext(CtxA, { scope -> scope.condition('viaScope', new CondA()) })

        expect:
        smd.getComponentContextType('viaExplicit') == CtxA
        smd.getComponentContextType('viaScope') == CtxA
    }

    def 'operation(id, Class<C>, configurer) tags componentContextTypes'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .operation('comp', CtxA, { c -> c.step('s', new StepA()) })

        expect:
        smd.getComponentContextType('comp') == CtxA
    }

    def 'an untyped operation and choice register against Object and run under any context'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .operation('op', { OperationDef op -> op.step('in-op', { e, c, tr -> e.trail << 'op' } as Step) })
            .choice('pick', { ChoiceDef c -> c.branch('always', { b -> b
                .condition('yes', { e -> true } as Predicate)
                .step('in-choice', { e, c2, tr -> e.trail << 'choice' } as Step) }) })
            .state('s1')
            .transition('t', 's1', 's2', CtxA, { t -> t.run('op').run('pick') })
            .state('s2')
        def entity = new Entity('s1')

        when:
        def result = smd.build().entity(entity).transitionTo('s2', new CtxA())

        then:
        smd.getComponentContextType('op') == Object
        smd.getComponentContextType('pick') == Object
        result.success
        entity.trail == ['op', 'choice']
    }

    def 'the typed predicate and expression conditions tag componentContextTypes'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .condition('predCond', CtxA, { e -> true })
            .condition('exprCond', CtxA, 'true')

        expect:
        smd.getComponentContextType('predCond') == CtxA
        smd.getComponentContextType('exprCond') == CtxA
    }

    def 'untyped step/condition registrations leave componentContextTypes unset'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('plain', new StepA())
            .condition('plainCond', new CondA())

        expect:
        smd.getComponentContextType('plain') == null
        smd.getComponentContextType('plainCond') == null
    }

    def 'mixing explicit Class<C> with mismatched forContext on same id is rejected'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('mixed', CtxA, new StepA())

        when:
        smd.forContext(CtxB, { scope -> scope.step('mixed', new StepA() as Step<Entity, CtxB>) })

        then:
        thrown(TransfluxValidationException)
    }

    // ---- build-time context-compatibility check ----

    def 'SM-level composite referencing a step declared for the same context builds cleanly'() {
        given:
        def smd = baseDef()
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope ->
            scope.step('s', new StepA())
                .operation('outer', { OperationDef<Entity, CtxA> c -> c.run('s') })
        })

        when:
        def sm = smd.build()

        then:
        sm != null
    }

    def 'SM-level composite referencing a step declared for a different context is rejected at build'() {
        given:
        def smd = baseDef()
        smd.forContext(CtxB, { ContextScope<Entity, CtxB> scope -> scope.step('s', new StepB()) })
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope ->
            scope.operation('outer', { OperationDef<Entity, CtxA> c ->
                c.run('s')
            })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('outer')
        e.message.contains('s')
    }

    def 'a by-id reference to an inline member sharing the enclosing context stays legal'() {
        given: 'the common case - neither declares a context, so both take the scope it was opened for'
        def smd = baseDef()
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope ->
            scope.operation('outer', { OperationDef<Entity, CtxA> c -> c
                .step('plain', new StepA())
                .run('plain') })
        })

        when:
        smd.build()

        then:
        noExceptionThrown()
    }

    def 'a by-id reference to an inline id in an unreachable nested scope reports visibility'() {
        given:
        def smd = baseDef()
        smd.forContext(CtxA, { ContextScope<Entity, CtxA> scope ->
            scope.operation('outer', { OperationDef<Entity, CtxA> c -> c
                .operation('inner', { OperationDef<Entity, CtxA> n ->
                    n.step('buried', new StepA())
                })
                .run('buried') })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("unknown action id 'buried'")
        e.message.contains("registered in operation 'inner'")
    }

    def "a branch condition is checked against the choice's own context"() {
        given: 'a registered choice runs against the context it declared, whoever references it'
        def smd = baseDef()
        smd.condition('a-cond', CtxA, { Entity e, CtxA a -> true } as BiPredicate)
        smd.choice('cond', CtxB, { ChoiceDef<Entity, CtxB> cs ->
            cs.branch('b', { b -> b.condition('a-cond').step('s', new StepB()) })
        })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('Context type mismatch')
        e.message.contains("branch condition 'a-cond'")
        e.message.contains(CtxA.name)
    }

    def "a branch condition matching the choice's own context is accepted"() {
        given:
        def smd = baseDef()
        smd.condition('b-cond', CtxB, { Entity e, CtxB b -> true } as BiPredicate)
        smd.choice('cond', CtxB, { ChoiceDef<Entity, CtxB> cs ->
            cs.branch('b', { b -> b.condition('b-cond').step('s', new StepB()) })
        })

        when:
        smd.build()

        then:
        noExceptionThrown()
    }

    def 'an id declared in two scopes is answered from the one the reference resolves through'() {
        given: 'the same step declared in two containers of different contexts, referenced inside one'
        def shared = new StepA()
        def smd = baseDef()
        smd.operation('holder', CtxA, { OperationDef<Entity, CtxA> op -> op
            .step('shared-step', shared)
            .operation('inner', { OperationDef<Entity, CtxA> n -> n.run('shared-step') }) })
        smd.operation('other', CtxB, { OperationDef<Entity, CtxB> op -> op.step('shared-step', shared) })

        when:
        smd.build()

        then: "the entry consulted is holder's, not a flattened one the other declaration muddied"
        noExceptionThrown()
    }

    def 'a duplicate inline id is reported as a duplicate, not as a context mismatch'() {
        given: 'the context pass runs before ids are claimed, so it must say nothing about a clash'
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', {})
            .state('s2')
        smd.operation('a', CtxA, { OperationDef<Entity, CtxA> op -> op.step('dup', new StepA()).run('dup') })
        smd.operation('b', CtxB, { OperationDef<Entity, CtxB> op -> op.step('dup', new StepB()) })

        when:
        smd.build()

        then: "blaming 'a' for the context of 'b' would hide the fault and misname the culprit"
        def e = thrown(TransfluxValidationException)
        e.message.contains("'dup'")
        e.message.contains('already registered')
        !e.message.contains('Context type mismatch')
    }

    def 'legacy (untagged) registrations skip the context-compatibility check'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('legacy-step', new StepA())
            .state('s1')
            .transition('t', 's1', 's2', { t ->
                t.operation('legacy-composite',
                    { OperationDef<Entity, Object> c -> c.run('legacy-step') })
            })
            .state('s2')

        when:
        def sm = smd.build()

        then:
        sm != null
    }

    def "a by-id member on a transition is context-checked like any other sequence member"() {
        given: 'the transition used to run its own attach-time check; now it is an ordinary member'
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('narrow', CtxB, new StepB())
        smd.state('s1')
            .transition('t', 's1', 's2', CtxA, { t -> t.run('narrow') })
        smd.state('s2')

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('Context type mismatch')
        e.message.contains("transition 't'")
        e.message.contains("'narrow'")
        e.message.contains('without a mapper')
    }

    def "a mapper at a transition's call site bridges the boundary the slot could not"() {
        given: 'a transition attachment took no mapper at all, so this shape had no spelling'
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('narrow', CtxB, new StepB())
        smd.state('s1')
            .transition('t', 's1', 's2', CtxA, { t -> t.run('narrow', aToB()) })
        smd.state('s2')

        when:
        smd.build()

        then:
        noExceptionThrown()
    }

    def 'a step and a compensation written against a supertype of the context are handed the enclosing context'() {
        given: 'the instance form and the configurer, in place and registered'
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('registered', CtxA, new WideStep('registered'))
            .state('s1')
            .transition('t', 's1', 's2', CtxA, { t -> t
                .step('instance', new WideStep('instance'))
                .step('configured', { d -> d.using(new WideStep('configured')) } as Consumer)
                .step('declared', { d -> d
                    .using({ e, c, v -> e.trail << 'declared' } as Step)
                    .withCompensation(new WideUndo('declared')) } as Consumer)
                .step('routed', { d -> d
                    .using({ e, c, v -> e.trail << 'routed' } as Step)
                    .forException(IllegalStateException, new WideUndo('routed')) } as Consumer)
                .run('registered')
                .step('boom', { e, c, v -> throw new IllegalStateException('boom') } as Step) })
            .state('s2')
        def entity = new Entity('s1')

        when:
        def result = smd.build().entity(entity).transitionTo('s2', new CtxA())

        then:
        !result.success
        entity.trail == ['instance:CtxA', 'configured:CtxA', 'declared', 'routed', 'registered:CtxA',
                         'undo-registered:CtxA', 'undo-routed:CtxA', 'undo-declared:CtxA',
                         'undo-configured:CtxA', 'undo-instance:CtxA']
    }

    def 'an inline id duplicating a registered one is reported as a duplicate, not as the reference mismatching the registration'() {
        given: 'the reference resolves innermost first, to the inline declaration its context agrees with'
        def smd = baseDef()
        smd.step('s', CtxA, new StepA())
            .operation('op', CtxB, { OperationDef<Entity, CtxB> op -> op
                .step('s', new StepB())
                .run('s') })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("Step id 's' is already registered by another step")
    }

    def "an inline id declared in two scopes is reported as a duplicate, not against the other declaration's context"() {
        given:
        def smd = baseDef()
        smd.actionListener('audit', CtxB, { l -> l.using({ en, c, x -> } as ActionListener) })
            .operation('op1', CtxA, { OperationDef<Entity, CtxA> op -> op.step('s', new StepA()) })
            .operation('op2', CtxB, { OperationDef<Entity, CtxB> op -> op.step('s', { d -> d
                .using(new StepB())
                .onStart('audit') } as Consumer) })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("Step id 's' is already registered by another step")
    }

    private static StateMachineDefImpl<Entity> baseDef() {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', {})
            .state('s2')
        return smd
    }


    static class Entity {
        String state
        List<String> trail = []

        Entity(String state) {
            this.state = state
        }
    }

    private static ContextMapper<Object, CtxA, CtxB> aToB() {
        return { entity, CtxA parent -> new CtxB() } as ContextMapper
    }

    static class CtxA { }

    static class CtxB { }

    static class StepA implements Step<Entity, CtxA> {
        @Override
        void execute(Entity entity, CtxA context, Transition transition) {
            entity.trail << 'step-a'
        }
    }

    static class StepB implements Step<Entity, CtxB> {
        @Override
        void execute(Entity entity, CtxB context, Transition transition) {
            entity.trail << 'step-b'
        }
    }

    static class WideUndo implements Compensation<Entity, Object> {
        private final String label

        WideUndo(String label) {
            this.label = label
        }

        @Override
        void compensate(Entity entity, Object context, Throwable failure) {
            entity.trail << "undo-${label}:${context.class.simpleName}".toString()
        }
    }

    static class WideStep implements Step<Entity, Object> {
        private final String label

        WideStep(String label) {
            this.label = label
        }

        @Override
        void execute(Entity entity, Object context, Transition transition) {
            entity.trail << "${label}:${context.class.simpleName}".toString()
        }

        @Override
        Compensation<Entity, Object> getCompensation(Entity entity, Object context) {
            return { Entity en, Object c, Throwable f -> en.trail << "undo-${label}:${c.class.simpleName}".toString() } as Compensation
        }
    }

    static class CondA implements Condition<Entity, CtxA> {
        @Override
        boolean test(Entity entity, CtxA context, Transition transition) { true }
    }



}
