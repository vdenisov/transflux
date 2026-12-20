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

package org.transflux.yaml

import org.transflux.core.exception.TransfluxValidationException
import spock.lang.Specification

import static org.transflux.yaml.LoaderFixtures.ChildCtx
import static org.transflux.yaml.LoaderFixtures.Ctx
import static org.transflux.yaml.LoaderFixtures.EnumOrder
import static org.transflux.yaml.LoaderFixtures.Order
import static org.transflux.yaml.LoaderFixtures.Status

class ExpressionsSpec extends Specification {

    private static final Expressions EXPRESSIONS = new Expressions(ExpressionsSpec.classLoader, null)
    private static final Set<String> VARIABLES = ['entity', 'context', 'result'] as Set

    def 'an input value written as #form evaluates to #expected'() {
        given:
        def value = EXPRESSIONS.value(map("a: ${text}\n"), 'a', VARIABLES)

        expect:
        EXPRESSIONS.evaluate(value, 'a', EXPRESSIONS.inputContext(new Order(state: 'x'), new Ctx()), String) == expected

        where:
        form                           | text              || expected
        'an expression over its root'  | '"#this.state"'   || 'x'
        'an expression over #entity'   | '"#entity.state"' || 'x'
        'an expression over #context'  | '"#context.note"' || 'from-parent'
        'unquoted text, a literal'     | 'state'           || 'state'
        'a number, a literal'          | '42'              || '42'
        'null'                         | 'null'            || null
        'a quoted empty string'        | '""'              || ''
    }

    def 'a literal converts to the type it is written into'() {
        given:
        def context = EXPRESSIONS.inputContext(new Order(), null)

        expect:
        EXPRESSIONS.evaluate(EXPRESSIONS.value(map("a: CHARGED\n"), 'a', VARIABLES), 'a', context, Status) == Status.CHARGED
        EXPRESSIONS.evaluate(EXPRESSIONS.value(map("a: 42\n"), 'a', VARIABLES), 'a', context, int) == 42
    }

    def "an output value reads the callee's context as its root and as #result, and the caller's as #context"() {
        given:
        def context = EXPRESSIONS.outputContext(new Ctx(), new ChildCtx(chargeId: 'ch-9'))

        expect:
        EXPRESSIONS.evaluate(EXPRESSIONS.value(map("a: '#this.chargeId'\n"), 'a', VARIABLES), 'a', context, String) == 'ch-9'
        EXPRESSIONS.evaluate(EXPRESSIONS.value(map("a: '#result.chargeId'\n"), 'a', VARIABLES), 'a', context, String) == 'ch-9'
        EXPRESSIONS.evaluate(EXPRESSIONS.value(map("a: '#context.note'\n"), 'a', VARIABLES), 'a', context, String) == 'from-parent'
    }

    def 'a failing evaluation names the key, the expression and the failure type, not the values'() {
        given:
        def context = EXPRESSIONS.inputContext(new Order(), new Ctx(note: 'SECRET-VALUE'))

        when:
        EXPRESSIONS.evaluate(EXPRESSIONS.value(map("a: '#context.note.missing'\n"), 'a', VARIABLES), 'a', context, String)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Failed to evaluate 'a' (#context.note.missing) as java.lang.String:" +
            ' org.springframework.expression.spel.SpelEvaluationException'
    }

    def 'a resolver reads the state off the entity, an enum contributing its name'() {
        given:
        def resolver = EXPRESSIONS.resolver(map("expression: 'status'\n"))

        expect:
        resolver.resolveState(new EnumOrder(status: Status.CHARGED)) == 'CHARGED'
    }

    def 'a resolver renders a non-enum state through toString, and passes null through'() {
        given:
        def resolver = EXPRESSIONS.resolver(map("expression: 'state'\n"))

        expect:
        resolver.resolveState(new Order(state: 'a')) == 'a'
        resolver.resolveState(new Order(state: null)) == null
    }

    def 'a resolver binds the entity under #entity as well as at the root'() {
        given:
        def resolver = EXPRESSIONS.resolver(map("expression: \"#entity.state + '/' + priority\"\n"))

        expect:
        resolver.resolveState(new Order(state: 'a', priority: 7)) == 'a/7'
    }

    def 'an applier assigns the state id, converting it to an enum-typed property'() {
        given:
        def applier = EXPRESSIONS.applier(map("expression: 'status'\n"))
        def order = new EnumOrder()

        when:
        applier.applyState(order, 'CHARGED')

        then:
        order.status == Status.CHARGED
    }

    def 'an applier assigns a String-typed property'() {
        given:
        def applier = EXPRESSIONS.applier(map("expression: 'state'\n"))
        def order = new Order()

        when:
        applier.applyState(order, 'b')

        then:
        order.state == 'b'
    }

    def 'an applier that cannot assign names the target and the failure type, not the value'() {
        given:
        def applier = EXPRESSIONS.applier(map("expression: 'priority'\n"))

        when:
        applier.applyState(new Order(), 'SECRET-VALUE')

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Failed to assign state applier target 'priority': org.springframework.expression.spel.SpelEvaluationException"
        !e.message.contains('SECRET-VALUE')
    }

    def 'refuses #what at its line'() {
        when:
        read(map(text))

        then:
        def e = thrown(DefinitionLoadException)
        e.message.startsWith(message)

        where:
        what                     | text             | read                                      || message
        'a malformed expression' | "a: '#x +'\n"    | { EXPRESSIONS.value(it, 'a', VARIABLES) } || "doc.yml:1:4: Invalid SpEL expression '#x +': "
        'an empty value'         | 'a:\n'           | { EXPRESSIONS.value(it, 'a', VARIABLES) } || "doc.yml:1:1: 'a' has no value; write null for none, and quote an expression, since an unquoted '#' starts a comment"
        'a list'                 | 'a: [x]\n'       | { EXPRESSIONS.value(it, 'a', VARIABLES) } || "doc.yml:1:4: 'a' takes one value; a list or a mapping is not one"
        'an unbound variable'    | "a: '#ff0000'\n" | { EXPRESSIONS.value(it, 'a', VARIABLES) } || "doc.yml:1:4: 'a' names #ff0000, which is not bound here; #context, #entity and #result are, and text starting with '#' or '@' is always an expression"
    }

    private static NodeMap map(String text) {
        def document = Document.parse([], 'doc.yml', null, new StringReader(text), Document.DEFAULT_CODE_POINT_LIMIT)
        return NodeMap.of(document, document.root(), null, 'the document')
    }
}
