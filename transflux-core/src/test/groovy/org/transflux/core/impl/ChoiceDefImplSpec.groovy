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
import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.ActionKind
import org.transflux.core.action.BranchDef
import org.transflux.core.action.Compensation
import org.transflux.core.action.DefaultBranchDef
import org.transflux.core.action.NoMatchBehavior
import org.transflux.core.action.Step
import org.transflux.core.transition.Transition
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.BiPredicate
import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

class ChoiceDefImplSpec extends Specification {

    static class Entity {
        String state
        int value
    }


    static class NoopStep implements Step<Entity, TestContext> {
        @Override
        void execute(Entity entity, TestContext context, Transition transition) {
        }
    }

    def 'constructor rejects null/blank id'() {
        when:
        new ChoiceDefImpl<Entity, TestContext>(id, null)

        then:
        thrown(TransfluxValidationException)

        where:
        id   || _
        null || _
        ''   || _
        '  ' || _
    }

    def 'withNoMatchBehavior WARN is the default'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }

        expect:
        cond.noMatchBehavior == NoMatchBehavior.WARN
    }

    @Unroll
    def 'withNoMatchBehavior sets the behavior to #behavior'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }

        when:
        cond.withNoMatchBehavior(behavior)

        then:
        cond.noMatchBehavior == behavior

        where:
        behavior << [NoMatchBehavior.WARN, NoMatchBehavior.SILENT, NoMatchBehavior.ERROR]
    }

    def 'withNoMatchBehavior rejects null behavior'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }

        when:
        cond.withNoMatchBehavior(null)

        then:
        thrown(TransfluxValidationException)
    }

    def 'branch with no condition fails at build time'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
            .branch('b1', { BranchDef<Entity, TestContext> b -> b.step('s1', new NoopStep()) })

        when:
        cond.buildBound(BuildFixtures.standaloneBuild())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "choice 'c1' > branch 'b1' must declare a condition"
    }

    def 'branch with no steps fails at build time'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
            .branch('b1', { BranchDef<Entity, TestContext> b -> b.condition('b1-cond', { e -> true } as Predicate) })

        when:
        cond.buildBound(BuildFixtures.standaloneBuild())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "choice 'c1' > branch 'b1' must declare at least one action"
    }

    def 'default branch with no steps fails at build time'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
            .branch('b1', { BranchDef<Entity, TestContext> b ->
                b.condition('b1-cond', { e -> true } as Predicate).step('s1', new NoopStep())
            })
            .defaultBranch({ DefaultBranchDef<Entity, TestContext> d -> })

        when:
        cond.buildBound(BuildFixtures.standaloneBuild())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "choice 'c1' > default branch must declare at least one action"
    }

    def 'choice with no branches fails at build time even when default is declared'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
            .defaultBranch({ DefaultBranchDef<Entity, TestContext> d -> d.step('s1', new NoopStep()) })

        when:
        cond.buildBound(BuildFixtures.standaloneBuild())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "choice 'c1' must declare at least one branch"
    }

    def 'a choice declared in place names its position in a shape rejection'() {
        given:
        def cond = ChoiceDefImpl.<Entity, TestContext>inPlace('c1', OperationDefImpl.inPlace('op', transitionBody('t')))
            .tap { beginConfigurer() }
            .branch('b1', { BranchDef<Entity, TestContext> b -> b.step('s1', new NoopStep()) })

        when:
        cond.buildBound(BuildFixtures.standaloneBuild())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' > operation 'op' > choice 'c1' > branch 'b1' must declare a condition"
    }

    def 'an id-less branch expression is named by its text'() {
        given:
        def choice = inPlaceChoiceWithExpression('a')

        when:
        def build = new BuildContext<Entity>(BuildFixtures.standaloneListeners(),
                                             new SpelConditionEvaluator(ChoiceDefImplSpec.classLoader, null), [:])
        def id = choice.buildBound(build).action().conditions[0].id()

        then:
        id == 'value > 0'
    }

    def 'bound choice carries the CHOICE kind'() {
        given: 'a choice reports its own kind'
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
            .branch('b1', { BranchDef<Entity, TestContext> b ->
                b.condition('cond1', { e -> true } as Predicate).step('s1', new NoopStep())
            })

        when:
        def bound = cond.buildBound(BuildFixtures.standaloneBuild())

        then:
        bound.kind() == ActionKind.CHOICE
        bound.id() == 'c1'
    }

    def 'declared compensation rides onto the bound choice'() {
        given: 'a choice has no Java body, so the def is its only channel for a compensation'
        def compensation = { e, c, f -> } as Compensation<Entity, TestContext>
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
            .withCompensation(compensation)
            .branch('b1', { BranchDef<Entity, TestContext> b ->
                b.condition('cond1', { e -> true } as Predicate).step('s1', new NoopStep())
            })

        expect:
        cond.buildBound(BuildFixtures.standaloneBuild()).compensationRouter()?.fallback().is(compensation)
    }

    def 'a choice that declares no compensation binds none'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
            .branch('b1', { BranchDef<Entity, TestContext> b ->
                b.condition('cond1', { e -> true } as Predicate).step('s1', new NoopStep())
            })

        expect:
        cond.buildBound(BuildFixtures.standaloneBuild()).compensationRouter() == null
    }

    def 'duplicate branch id is rejected at configurer time'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
            .branch('b1', { BranchDef<Entity, TestContext> b ->
                b.condition('cond1', { e -> true } as Predicate).step('s1', new NoopStep())
            })

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            b.condition('cond2', { e -> true } as Predicate).step('s2', new NoopStep())
        })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("Branch ID 'b1'")
    }

    def 'a branch configurer declaring its own id on the choice it captured is rejected'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            cond.branch('b1', { BranchDef<Entity, TestContext> inner ->
                inner.condition('cond2', { e -> true } as Predicate).step('s2', new NoopStep())
            })
            b.condition('cond1', { e -> true } as Predicate).step('s1', new NoopStep())
        })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Branch ID 'b1' is already declared on choice 'c1'"
    }

    def 'declaring default branch twice is rejected'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
            .defaultBranch({ DefaultBranchDef<Entity, TestContext> d -> d.step('s1', new NoopStep()) })

        when:
        cond.defaultBranch({ DefaultBranchDef<Entity, TestContext> d -> d.step('s2', new NoopStep()) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('Default branch is already declared')
    }

    def 'multiple condition calls on the same branch: last-wins with warning'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            b.condition('first', { e -> true } as Predicate)
             .condition(spel('entity.value > 0'))
             .step('s1', new NoopStep())
        })

        then:
        def branch = cond.branches[0]
        def descriptor = branch.descriptor
        descriptor instanceof ConditionDescriptor.ExpressionBased
        (descriptor as ConditionDescriptor.ExpressionBased).expression() == 'entity.value > 0'
    }

    def 'BranchDef.condition(registeredId) builds a Reference descriptor'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            b.condition('global-id').step('s1', new NoopStep())
        })

        then:
        def descriptor = cond.branches[0].descriptor
        descriptor instanceof ConditionDescriptor.Reference
        descriptor.id() == 'global-id'
    }

    def 'BranchDef.condition(Expression) builds an ExpressionBased descriptor named by its text'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            b.condition(spel('entity.value > 0')).step('s1', new NoopStep())
        })

        then:
        def descriptor = cond.branches[0].descriptor
        descriptor instanceof ConditionDescriptor.ExpressionBased
        descriptor.id() == null
        (descriptor as ConditionDescriptor.ExpressionBased).expression() == 'entity.value > 0'
    }

    def 'BranchDef.condition(Expression) guards under condition when the configurer has returned'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
        BranchDef<Entity, TestContext> escaped = null

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            escaped = b
            b.condition(spel('entity.value > 0')).step('s1', new NoopStep())
        })
        escaped.condition(spel('entity.value > 1'))

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("'condition'")
        e.message.contains("branch 'b1'")
    }

    def 'BranchDef.condition(id, Condition) builds an InstanceBased descriptor'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
        Condition<Entity, TestContext> condition = { e, c, t -> true } as Condition

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            b.condition('inst', condition).step('s1', new NoopStep())
        })

        then:
        def descriptor = cond.branches[0].descriptor
        descriptor instanceof ConditionDescriptor.InstanceBased
        descriptor.id() == 'inst'
        (descriptor as ConditionDescriptor.InstanceBased).condition().is(condition)
    }

    def 'BranchDef.condition(id, BiPredicate) builds a PredicateBased descriptor'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
        BiPredicate<Entity, TestContext> predicate = { e, c -> true } as BiPredicate

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            b.condition('pred', predicate).step('s1', new NoopStep())
        })

        then:
        def descriptor = cond.branches[0].descriptor
        descriptor instanceof ConditionDescriptor.PredicateBased
        descriptor.id() == 'pred'
        (descriptor as ConditionDescriptor.PredicateBased).predicate().is(predicate)
    }

    def 'BranchDef.condition(id, Predicate) builds a PredicateBased descriptor that ignores the context'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }
        def calls = []
        Predicate<Entity> predicate = { e -> calls << e; true } as Predicate

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            b.condition('pred', predicate).step('s1', new NoopStep())
        })

        then:
        def descriptor = cond.branches[0].descriptor
        descriptor instanceof ConditionDescriptor.PredicateBased
        descriptor.id() == 'pred'

        when:
        def adapted = (descriptor as ConditionDescriptor.PredicateBased).predicate() as BiPredicate<Entity, TestContext>
        def entity = new Entity(value: 13)
        def result = adapted.test(entity, new TestContext())

        then:
        result
        calls == [entity]
    }

    def 'BranchDef.condition(id, expression) builds an ExpressionBased descriptor with explicit id'() {
        given:
        def cond = new ChoiceDefImpl<Entity, TestContext>('c1', null).tap { beginConfigurer() }

        when:
        cond.branch('b1', { BranchDef<Entity, TestContext> b ->
            b.condition('expr', spel('entity.value > 0')).step('s1', new NoopStep())
        })

        then:
        def descriptor = cond.branches[0].descriptor
        descriptor instanceof ConditionDescriptor.ExpressionBased
        descriptor.id() == 'expr'
        (descriptor as ConditionDescriptor.ExpressionBased).expression() == 'entity.value > 0'
    }

    private static OperationDefImpl<Entity, TestContext> transitionBody(String transitionId) {
        OperationDefImpl.transitionBody(transitionId, new SiblingIds("transition '" + transitionId + "'"))
    }

    private static ChoiceDefImpl<Entity, TestContext> inPlaceChoiceWithExpression(String transitionId) {
        def choice = ChoiceDefImpl.<Entity, TestContext>inPlace('route', transitionBody(transitionId))
            .tap { beginConfigurer() }
        choice.branch('b1', { BranchDef<Entity, TestContext> b ->
            b.condition(spel('value > 0')).step('s1', new NoopStep())
        })
        choice
    }
}
