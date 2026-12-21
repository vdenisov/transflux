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
import org.transflux.core.action.Step
import org.transflux.core.condition.Condition
import org.transflux.core.condition.Expression
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.transition.Transition
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

class StateMachineDefImplConditionRegistrationSpec extends Specification {

    static final Step STEP = { en, ctx, tr -> } as Step

    static class TestEntity {
        int value
    }

    static class CondA implements Condition<TestEntity, TestContext> {
        @Override
        boolean test(TestEntity entity, TestContext context, Transition transition) {
            entity.value > 0
        }
    }


    @Unroll
    def "condition(...) should reject null or blank id (instance form, id='#id')"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)

        when:
        smd.condition((String) id, new CondA())

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Condition ID cannot be null or blank'

        where:
        id << [null, '', '  ']
    }

    def "condition(...) should reject null instance"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)

        when:
        smd.condition('a', (Condition<TestEntity, TestContext>) null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Condition cannot be null'
    }

    def "condition(...) should reject null predicate"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)

        when:
        smd.condition('a', (Predicate<TestEntity>) null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Predicate cannot be null'
    }

    def "condition(...) should reject a null expression"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)

        when:
        smd.condition('a', null as Expression)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Expression cannot be null'
    }

    def "registering two different instances under the same id should fail"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .condition('shared', new CondA())

        when:
        smd.condition('shared', new CondA())

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("'shared'")
        e.message.contains('already registered')
    }

    def "registering the same instance twice under the same id should be a no-op"() {
        given:
        def instance = new CondA()
        def smd = Transflux.defineStateMachine(TestEntity)
            .condition('shared', instance)
            .condition('shared', instance)

        when:
        def map = ((StateMachineDefImpl) smd).buildBoundConditions(new SpelConditionEvaluator(getClass().classLoader, null))

        then:
        map.keySet() == ['shared'] as Set
        map['shared'].condition.is(instance)
    }

    def "buildBoundConditions should expose all three registration forms"() {
        given:
        def instance = new CondA()
        Predicate<TestEntity> pred = { e -> e.value > 5 }
        def smd = Transflux.defineStateMachine(TestEntity)
            .condition('inst', instance)
            .condition('pred', pred)
            .condition('expr', spel('value > 0'))

        when:
        def map = ((StateMachineDefImpl) smd).buildBoundConditions(new SpelConditionEvaluator(getClass().classLoader, null))

        then:
        map.keySet() == ['inst', 'pred', 'expr'] as Set
        map['inst'].condition.is(instance)

        and: 'predicate adapter delegates to the predicate'
        def predBound = map['pred'].condition
        predBound.test(new TestEntity(value: 10), null, null)
        !predBound.test(new TestEntity(value: 1), null, null)

        and: 'expression adapter delegates to the shared evaluator'
        def exprBound = map['expr'].condition
        exprBound.test(new TestEntity(value: 1), null, null)
        !exprBound.test(new TestEntity(value: 0), null, null)
    }

    def "a reference to no registered condition names where it is written: #position"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> 's1' })
            .state('s1')
            .state('s2')
        cfg(smd)

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        position               | cfg                                                                                                                                     || message
        'pre-condition'        | { d -> d.transition('t', 's1', 's2', { t -> t.preCondition('nothing') }) }                                                              || "transition 't' references pre-condition 'nothing', which is not a registered condition"
        'post-condition'       | { d -> d.transition('t', 's1', 's2', { t -> t.postCondition('nothing') }) }                                                             || "transition 't' references post-condition 'nothing', which is not a registered condition"
        'an inline trigger'    | { d -> d.transition('t', 's1', 's2', { t -> t.manualTrigger('m', { m -> m.preCondition('nothing') }) }) }                            || "transition 't' > manual trigger 'm' references pre-condition 'nothing', which is not a registered condition"
        'an inline gate'       | { d -> d.transition('t', 's1', 's2', { t -> t.dataTrigger('d', { g -> g.condition('nothing') }) }) }                                 || "transition 't' > data trigger 'd' references gate condition 'nothing', which is not a registered condition"
        'a registered trigger' | { d -> d.manualTrigger('m', { m -> m.preCondition('nothing') }) }                                                                       || "manual trigger 'm' references pre-condition 'nothing', which is not a registered condition"
        'a branch'             | { d -> d.transition('t', 's1', 's2', { t -> t.choice('c', { c -> c.branch('b', { b -> b.condition('nothing').step('x', STEP) }) }) }) } || "transition 't' > choice 'c' > branch 'b' references branch condition 'nothing', which is not a registered condition"
        'a registered choice'  | { d -> d.choice('c', Object, { c -> c.branch('b', { b -> b.condition('nothing').step('x', STEP) }) }) }                                 || "choice 'c' > branch 'b' references branch condition 'nothing', which is not a registered condition"
    }

    def "a reference shaped like an expression points at spel: #id"() {
        given:
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> 's1' })
            .state('s1')
            .state('s2')
            .transition('t', 's1', 's2', { t -> t.preCondition(id) })

        when:
        smd.build()

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' references pre-condition '$id', which is not a registered condition; " +
            "a String names a registered condition, and an expression is written spel(\"$id\")"

        where:
        id << ['value > 0', '#context.ok', '@limits.ok(#entity)', '!approved']
    }
}
