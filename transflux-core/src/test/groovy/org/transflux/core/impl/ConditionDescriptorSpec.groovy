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

import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxValidationException
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.BiPredicate

class ConditionDescriptorSpec extends Specification {

    private static final Condition<Object, Object> ALWAYS = { e, c, t -> true } as Condition
    private static final BiPredicate<Object, Object> TRUE = { e, c -> true } as BiPredicate

    @Unroll
    def "#form rejects a null or blank id (id='#id')"() {
        when:
        construct.call(id)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('cannot be null or blank')

        where:
        form             | construct                                                 | id
        'Reference'      | { i -> new ConditionDescriptor.Reference(i) }             | null
        'Reference'      | { i -> new ConditionDescriptor.Reference(i) }             | ''
        'Reference'      | { i -> new ConditionDescriptor.Reference(i) }             | '  '
        'InstanceBased'  | { i -> new ConditionDescriptor.InstanceBased(i, ALWAYS) } | null
        'InstanceBased'  | { i -> new ConditionDescriptor.InstanceBased(i, ALWAYS) } | ''
        'InstanceBased'  | { i -> new ConditionDescriptor.InstanceBased(i, ALWAYS) } | '  '
        'PredicateBased' | { i -> new ConditionDescriptor.PredicateBased(i, TRUE) }  | null
        'PredicateBased' | { i -> new ConditionDescriptor.PredicateBased(i, TRUE) }  | ''
        'PredicateBased' | { i -> new ConditionDescriptor.PredicateBased(i, TRUE) }  | '  '
    }

    def "InstanceBased rejects a null condition"() {
        when:
        new ConditionDescriptor.InstanceBased('a', null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Condition cannot be null'
    }

    def "PredicateBased rejects a null predicate"() {
        when:
        new ConditionDescriptor.PredicateBased('a', null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Predicate cannot be null'
    }

    def "ExpressionBased accepts a null id, left for derivation"() {
        expect:
        new ConditionDescriptor.ExpressionBased(null, 'value > 0').id() == null
    }

    @Unroll
    def "ExpressionBased rejects a blank id (id='#id')"() {
        when:
        new ConditionDescriptor.ExpressionBased(id, 'value > 0')

        then:
        thrown(TransfluxValidationException)

        where:
        id << ['', '  ']
    }

    @Unroll
    def "ExpressionBased rejects a null or blank expression (expr='#expr')"() {
        when:
        new ConditionDescriptor.ExpressionBased('a', expr)

        then:
        thrown(TransfluxValidationException)

        where:
        expr << [null, '', '  ']
    }
}
