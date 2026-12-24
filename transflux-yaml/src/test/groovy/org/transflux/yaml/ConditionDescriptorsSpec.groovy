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

import spock.lang.Specification

import static org.transflux.yaml.LoaderFixtures.*

class ConditionDescriptorsSpec extends Specification {

    def 'a pre-condition list mixes every form: #form'() {
        given:
        def sm = machine(load("""\
            conditions:
              - id: urgent
                spel: 'priority > 5'
            triggers:
              - id: go
                type: manual
                preConditions:
                  - ${descriptor}
            """)) { it.trigger('go') }

        expect:
        !sm.entity(new Order(priority: 1)).fire('go').success
        sm.entity(new Order(priority: 9)).fire('go').success

        cleanup:
        sm?.close()

        where:
        form                 | descriptor
        'a reference'        | 'urgent'
        'a class'            | "{ id: c, class: ${PriorityCondition.name} }"
        'a BiPredicate'      | "{ id: c, class: ${PriorityBi.name} }"
        'a Predicate'        | "{ id: c, class: ${PriorityPredicate.name} }"
        'a named expression' | "{ id: c, spel: 'priority > 5' }"
        'an id-less one'     | "{ spel: 'priority > 5' }"
    }

    def 'a condition on a trigger declaring no context is checked against Object'() {
        when:
        load("triggers:\n  - id: t\n    type: manual\n    preConditions:\n      - { id: c, class: ${CtxBi.name} }\n")

        then:
        def e = thrown(DefinitionLoadException)
        e.message == "root.yml:8:25: trigger 't' > condition 'c': class ${CtxBi.name} declares BiPredicate's U as ${Ctx.name}, where this position needs java.lang.Object"
    }

    def 'accepts #form written against a supertype of the context'() {
        when:
        load("triggers:\n  - id: t\n    type: manual\n    context: ${Ctx.name}\n    preConditions:\n      - ${descriptor}\n")

        then:
        noExceptionThrown()

        where:
        form          | descriptor
        'a condition' | "{ id: c, class: ${PriorityCondition.name} }"
        'a predicate' | "{ id: c, class: ${PriorityBi.name} }"
    }

    def 'refuses #what'() {
        when:
        load("triggers:\n  - id: t\n    type: manual\n    context: ${Ctx.name}\n    preConditions:\n      - ${descriptor}\n")

        then:
        def e = thrown(DefinitionLoadException)
        e.message == message

        where:
        what                             | descriptor                                    || message
        'a list for a descriptor'        | '[a]'                                         || "root.yml:9:9: trigger 't': a condition must be a mapping"
        'no form'                        | '{ id: c }'                                   || "root.yml:9:9: trigger 't' > condition 'c': exactly one of 'class', 'bean', 'spel' is required"
        'a class without an id'          | "{ class: ${PriorityCondition.name} }"        || "root.yml:9:9: trigger 't' > condition: 'id' is required; only a condition written as 'spel' may omit it"
        'an id that is not a string'     | "{ id: [x], spel: 'true' }"                   || "root.yml:9:15: trigger 't' > condition: 'id' must be a string"
        'a null id on a class'           | "{ id: ~, class: ${PriorityCondition.name} }" || "root.yml:9:11: trigger 't' > condition: 'id' requires a value"
        'a name'                         | "{ id: c, spel: 'true', name: C }"            || "root.yml:9:32: trigger 't' > condition 'c': unknown key 'name'; expected one of id, spel"
        'a class of no condition form'   | "{ id: c, class: ${RecordingStep.name} }"     || "root.yml:9:25: trigger 't' > condition 'c': class ${RecordingStep.name} is not a Condition, a BiPredicate or a Predicate"
        'a class of two condition forms' | "{ id: c, class: ${ConditionAndBi.name} }"    || "root.yml:9:25: trigger 't' > condition 'c': class ${ConditionAndBi.name} implements both Condition and BiPredicate; implement one"
        'a class of both predicates'     | "{ id: c, class: ${BothPredicates.name} }"    || "root.yml:9:25: trigger 't' > condition 'c': class ${BothPredicates.name} implements both BiPredicate and Predicate; implement one"
        'another context'                | "{ id: c, class: ${ChildCondition.name} }"    || "root.yml:9:25: trigger 't' > condition 'c': class ${ChildCondition.name} declares Condition's C as ${ChildCtx.name}, where this position needs ${Ctx.name} or a supertype of it"
        'a predicate of another context' | "{ id: c, class: ${ChildBi.name} }"           || "root.yml:9:25: trigger 't' > condition 'c': class ${ChildBi.name} declares BiPredicate's U as ${ChildCtx.name}, where this position needs ${Ctx.name} or a supertype of it"
    }
}
