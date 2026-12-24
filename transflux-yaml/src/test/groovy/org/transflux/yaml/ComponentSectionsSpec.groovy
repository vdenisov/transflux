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

class ComponentSectionsSpec extends Specification {

    def setup() {
        TRAIL.clear()
    }

    def 'a registered step runs wherever a transition names it'() {
        given:
        def sm = machine(load("""\
            steps:
              - id: record
                class: ${RecordingStep.name}
            """)) { it.run('record') }

        when:
        def result = sm.entity(new Order()).transitionTo('b')

        then:
        result.success
        TRAIL == ['step']

        cleanup:
        sm?.close()
    }

    def 'a step registered against a context runs against it'() {
        given:
        def sm = machine(load("""\
            steps:
              - id: typed
                context: ${Ctx.name}
                class: ${CtxStep.name}
            """), Ctx) { it.run('typed') }

        when:
        sm.entity(new Order()).transitionTo('b', new Ctx())

        then:
        TRAIL == ['ctx-step:from-parent']

        cleanup:
        sm?.close()
    }

    def 'a generic step named raw loads, its entity argument left to the runtime'() {
        given:
        def sm = machine(load("""\
            steps:
              - id: generic
                class: ${GenericStep.name}
            """)) { it.run('generic') }

        when:
        sm.entity(new Order()).transitionTo('b')

        then:
        TRAIL == ['generic-step']

        cleanup:
        sm?.close()
    }

    def 'a registered #form condition gates the transition naming it'() {
        given:
        def sm = machine(load("""\
            conditions:
              - id: urgent
                ${declaration}
            """)) { it.preCondition('urgent') }

        expect:
        !sm.entity(new Order(priority: 1)).transitionTo('b').success
        sm.entity(new Order(priority: 9)).transitionTo('b').success

        cleanup:
        sm?.close()

        where:
        form               | declaration
        'class'            | "class: ${PriorityCondition.name}"
        'BiPredicate'      | "class: ${PriorityBi.name}"
        'Predicate'        | "class: ${PriorityPredicate.name}"
        'expression'       | "spel: 'priority > 5'"
        'typed expression' | "spel: 'priority > 5'\n                context: ${Object.name}"
    }

    def 'a manual trigger fires through its own pre-conditions'() {
        given:
        def sm = machine(load("""\
            triggers:
              - id: go
                type: manual
                preConditions:
                  - spel: 'priority > 5'
                  - id: urgent-too
                    class: ${PriorityPredicate.name}
            """)) { it.trigger('go') }

        expect:
        !sm.entity(new Order(priority: 1)).fire('go').success
        sm.entity(new Order(priority: 9)).fire('go').success

        cleanup:
        sm?.close()
    }

    def 'an event trigger fires for a matching event through its #form filter'() {
        given:
        def sm = machine(load("""\
            triggers:
              - id: confirmed
                type: event
                event: VALIDATED
                filter:
                  ${filter}
            """)) { it.trigger('confirmed') }

        expect:
        !sm.entity(new Order()).processEvent('VALIDATED', 'PENDING').fired()
        sm.entity(new Order()).processEvent('VALIDATED', 'CONFIRMED').fired()

        cleanup:
        sm?.close()

        where:
        form                | filter
        'expression'        | "spel: \"#event == 'CONFIRMED'\""
        'BiPredicate class' | "class: ${ConfirmedEvent.name}"
        'Predicate class'   | "class: ${ConfirmedEventOnly.name}"
    }

    def 'a registered trigger builds the context it declares from its input'() {
        given:
        def sm = machine(load("""            triggers:
              - id: typed
                type: data
                context: ${Ctx.name}
                condition:
                  spel: 'priority > 5'
                input:
                  note: '#entity.priority'
            """), Ctx) { it.step('record', new CtxStep()).trigger('typed') }

        when:
        sm.entity(new Order(priority: 9)).processDataChange()

        then:
        TRAIL == ['ctx-step:9']

        cleanup:
        sm?.close()
    }

    def 'a data trigger fires when its #form gate holds'() {
        given:
        def sm = machine(load("""\
            conditions:
              - id: urgent
                spel: 'priority > 5'
            triggers:
              - id: escalate
                type: data
                condition: ${condition}
            """)) { it.trigger('escalate') }

        expect:
        !sm.entity(new Order(priority: 1)).processDataChange().fired()
        sm.entity(new Order(priority: 9)).processDataChange().fired()

        cleanup:
        sm?.close()

        where:
        form         | condition
        'referenced' | 'urgent'
        'inline'     | "{ id: urgent-inline, class: ${PriorityCondition.name} }"
        'expression' | "{ spel: 'priority > 5' }"
    }

    def 'a trigger registered against a context accepts that context'() {
        given:
        def sm = machine(load("""\
            triggers:
              - id: go
                type: manual
                context: ${Ctx.name}
                preConditions:
                  - id: ctx-ok
                    class: ${CtxBi.name}
            """), Ctx) { it.trigger('go') }

        expect:
        sm.entity(new Order()).fire('go', new Ctx()).success

        cleanup:
        sm?.close()
    }

    def 'a registered listener is attached by id'() {
        given:
        def sm = machine(load("""\
            listeners:
              - id: audit
                class: ${TransitionAudit.name}
            """)) { it.onStart('audit').onComplete('audit') }

        when:
        sm.entity(new Order()).transitionTo('b')

        then:
        TRAIL == ['transition:START', 'transition:COMPLETE']

        cleanup:
        sm?.close()
    }

    def 'refuses #what'() {
        when:
        load(sections)

        then:
        def e = thrown(DefinitionLoadException)
        e.message == message

        where:
        what                            | sections                                                                              || message
        'a section that is not a list'  | 'steps: {}\n'                                                                         || "root.yml:4:8: 'steps' must be a list"
        'an entry that is not a map'    | 'steps:\n  - record\n'                                                                || 'root.yml:5:5: a step must be a mapping'
        'a step without an id'          | "steps:\n  - class: ${RecordingStep.name}\n"                                          || "root.yml:5:5: step: 'id' is required"
        'a step without a class'        | 'steps:\n  - id: s\n'                                                                 || "root.yml:5:5: step 's': exactly one of 'class', 'bean' is required"
        'an unknown step key'           | "steps:\n  - id: s\n    class: ${RecordingStep.name}\n    extra: 1\n"               || "root.yml:7:5: step 's': unknown key 'extra'; expected one of id, context, class, compensation, compensationRoutes, while, maxIterations, listeners"
        'a class that is not an action' | "steps:\n  - id: s\n    class: ${Undo.name}\n"                                        || "root.yml:6:12: step 's': class ${Undo.name} is not a subtype of org.transflux.core.action.Step"
        'another context argument'      | "steps:\n  - id: s\n    context: ${ChildCtx.name}\n    class: ${CtxStep.name}\n"    || "root.yml:7:12: step 's': class ${CtxStep.name} declares Step's C as ${Ctx.name}, where this position needs ${ChildCtx.name} or a supertype of it"
        'a typed step with no context'  | "steps:\n  - id: s\n    class: ${CtxStep.name}\n"                                     || "root.yml:6:12: step 's': class ${CtxStep.name} declares Step's C as ${Ctx.name}, where this position needs java.lang.Object; a class written against a context is registered with 'context:' naming it"
        'an id claimed twice'           | "steps:\n  - id: s\n    class: ${RecordingStep.name}\n  - id: s\n    class: ${RecordingStep.name}\n" || "root.yml:7:9: step 's': Step id 's' is already registered by another step. Registered actions and conditions share one id namespace across the state machine, so give one of them another id, or declare it once and reference it by id. 's' was first declared at root.yml:5:9"
        'a condition with a name'       | "conditions:\n  - id: c\n    spel: 'true'\n    name: C\n"                           || "root.yml:7:5: condition 'c': unknown key 'name'; expected one of context, id, spel"
        'a condition with two forms'    | "conditions:\n  - id: c\n    spel: 'true'\n    class: ${PriorityCondition.name}\n" || "root.yml:6:5: condition 'c': exactly one of 'class', 'bean', 'spel' is allowed; found both 'class' and 'spel'"
        'a typed condition, no context' | "conditions:\n  - id: c\n    class: ${CtxBi.name}\n"                                  || "root.yml:6:12: condition 'c': class ${CtxBi.name} declares BiPredicate's U as ${Ctx.name}, where this position needs java.lang.Object; a class written against a context is registered with 'context:' naming it"
        'a registered condition sans id'| "conditions:\n  - spel: 'true'\n"                                                     ||"root.yml:5:5: condition: 'id' is required"
        'a malformed expression'        | "conditions:\n  - id: c\n    spel: 'priority >'\n"                                  || "root.yml:6:11: condition 'c': Invalid SpEL expression 'priority >': Expression [priority >] @9: EL1042E: Problem parsing right operand"
        'an unknown trigger type'       | 'triggers:\n  - id: t\n    type: cron\n'                                             || "root.yml:6:11: trigger 't': 'type' must be one of manual, event, data, not 'cron'"
        'another kind\'s key'           | 'triggers:\n  - id: t\n    type: manual\n    event: E\n'                            || "root.yml:7:5: trigger 't': unknown key 'event'; expected one of id, type, context, preConditions"
        'an event trigger with no event'| 'triggers:\n  - id: t\n    type: event\n'                                            || "root.yml:5:5: trigger 't': 'event' is required"
        'a data trigger with no gate'   | 'triggers:\n  - id: t\n    type: data\n'                                             || "root.yml:5:5: trigger 't': 'condition' is required"
        'a filter implementing both'    | "triggers:\n  - id: t\n    type: event\n    event: E\n    filter:\n      class: ${BothPredicates.name}\n" || "root.yml:9:14: trigger 't' > filter: class ${BothPredicates.name} implements both BiPredicate and Predicate; implement one"
        'a filter written event first'  | "triggers:\n  - id: t\n    type: event\n    event: E\n    filter:\n      class: ${EventFirst.name}\n" || "root.yml:9:14: trigger 't' > filter: class ${EventFirst.name} declares BiPredicate's U as ${Order.name}, where this position needs java.lang.Object"
    }
}
