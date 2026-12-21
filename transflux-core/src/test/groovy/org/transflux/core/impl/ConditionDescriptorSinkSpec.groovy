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

import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.transflux.core.TestContext
import org.transflux.core.condition.Condition
import org.transflux.core.condition.Expression
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.transition.Transition
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.BiPredicate
import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

class ConditionDescriptorSinkSpec extends Specification {

    private static final def LOG = LoggerFactory.getLogger(ConditionDescriptorSinkSpec)

    def 'a multi-descriptor sink appends in declaration order'() {
        given:
        def owner = activeOwner()
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(owner, 'self', 'preCondition')

        when:
        sink.ref('first')
        sink.ref('second')
        sink.expression('third', spel('entity.value > 0'))

        then:
        sink.descriptors()*.id() == ['first', 'second', 'third']
    }

    def 'a multi-descriptor sink exposes an unmodifiable view'() {
        given:
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'preCondition')
        sink.ref('only')

        when:
        sink.descriptors().add(new ConditionDescriptor.Reference('sneaky'))

        then:
        thrown(UnsupportedOperationException)
    }

    def 'a single-descriptor sink keeps the last write'() {
        given:
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'condition', LOG)

        when:
        sink.ref('first')
        sink.ref('second')

        then:
        sink.descriptor().id() == 'second'
        sink.descriptors().size() == 1
    }

    def 'the override warning names a descriptor declared under an id by form and id, never by its contents'() {
        given:
        def log = Mock(Logger)
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'condition', log)

        when: 'an expression carrying a literal is overridden'
        sink.expression('first', spel('entity.ssn == "123-45-6789"'))
        sink.ref('second')

        then: 'the descriptor toString - which would render the literal - never reaches the logger'
        1 * log.warn(_ as String, 'Condition on stub owner',
                     'ExpressionBased[id=first]', 'Reference[id=second]')
    }

    def 'the override warning names an id-less expression by its text, on one line'() {
        given:
        def log = Mock(Logger)
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'condition', log)

        when:
        sink.expression(spel('entity.value >\n    0'))
        sink.expression(spel('entity.value > 1'))

        then:
        1 * log.warn(_ as String, 'Condition on stub owner',
                     'ExpressionBased[id=entity.value > 0]', 'ExpressionBased[id=entity.value > 1]')
    }

    def 'a single-descriptor sink reports no descriptor before anything is declared'() {
        expect:
        new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'condition', LOG)
            .descriptor() == null
    }

    def 'every overload returns the supplied self reference for chaining'() {
        given:
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'preCondition')

        expect:
        sink.ref('a') === 'self'
        sink.instanceBased('b', new AlwaysTrue()) === 'self'
        sink.predicate('c', { e -> true } as Predicate) === 'self'
    }

    @Unroll
    def 'the #form form builds a #expectedType descriptor'() {
        given:
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'preCondition')

        when:
        call.call(sink)

        then:
        expectedType.isInstance(sink.descriptors()[0])

        where:
        form           | call                                                        || expectedType
        'reference'    | { s -> s.ref('registered') }                                || ConditionDescriptor.Reference
        'instance'     | { s -> s.instanceBased('i', new AlwaysTrue()) }             || ConditionDescriptor.InstanceBased
        'BiPredicate'  | { s -> s.predicate('bp', { e, c -> true } as BiPredicate) } || ConditionDescriptor.PredicateBased
        'Predicate'    | { s -> s.predicate('p', { e -> true } as Predicate) }       || ConditionDescriptor.PredicateBased
        'expression'   | { s -> s.expression('x', spel('entity.value > 0')) }        || ConditionDescriptor.ExpressionBased
        'id-less expr' | { s -> s.expression(spel('entity.value > 0')) }             || ConditionDescriptor.ExpressionBased
    }

    def 'the Predicate form adapts to a BiPredicate that ignores the context'() {
        given:
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'preCondition')
        def calls = []

        when:
        sink.predicate('p', { e -> calls << e; true } as Predicate)
        def adapted = (sink.descriptors()[0] as ConditionDescriptor.PredicateBased).predicate() as BiPredicate

        then:
        adapted.test('entity-x', 'context-y')
        calls == ['entity-x']
    }

    def 'every form guards under the method name, the id-less expression too'() {
        given:
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(inertOwner(), 'self', 'preCondition')

        when:
        declare(sink)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("'preCondition'")

        where:
        declare << [{ it.expression(spel('entity.value > 0')) }, { it.ref('registered') }]
    }

    def 'one id-less expression may repeat in a list'() {
        given:
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'preCondition')

        when:
        sink.expression(spel('entity.value > 0'))
        sink.expression(spel('entity.value > 0'))

        then:
        sink.descriptors().size() == 2
    }

    @Unroll
    def 'the #form form rejects a blank or null argument'() {
        given:
        def sink = new ConditionDescriptorSink<Entity, TestContext, String>(activeOwner(), 'self', 'preCondition')

        when:
        call.call(sink)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains(expectedLabel)

        where:
        form                 | call                                             || expectedLabel
        'blank reference id' | { s -> s.ref('  ') }                             || 'Registered condition ID'
        'blank condition id' | { s -> s.instanceBased('  ', new AlwaysTrue()) } || 'Condition ID'
        'null condition'     | { s -> s.instanceBased('i', (Condition) null) }  || 'Condition'
        'null BiPredicate'   | { s -> s.predicate('bp', (BiPredicate) null) }   || 'Predicate'
        'null Predicate'     | { s -> s.predicate('p', (Predicate) null) }      || 'Predicate'
        'null expression'    | { s -> s.expression('x', null as Expression) }   || 'Expression'
        'null id-less expr'  | { s -> s.expression(null as Expression) }        || 'Expression'
    }

    private static ConfigurableDefImpl activeOwner() {
        return new StubOwner().tap { beginConfigurer() }
    }

    private static ConfigurableDefImpl inertOwner() {
        return new StubOwner()
    }


    static class StubOwner extends ConfigurableDefImpl {
        StubOwner() {
            super(null)
        }

        @Override
        protected String defLabel() {
            return "stub owner"
        }
    }

    static class Entity {
        String state
        int value
    }

    static class AlwaysTrue implements Condition<Entity, TestContext> {
        @Override
        boolean test(Entity entity, TestContext context, Transition transition) {
            return true
        }
    }
}
