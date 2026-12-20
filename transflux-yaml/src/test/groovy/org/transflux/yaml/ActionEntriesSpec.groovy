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

import ch.qos.logback.classic.Level
import org.transflux.core.ComponentFactory
import org.transflux.core.action.ActionSequence
import org.transflux.core.exception.TransfluxContextException
import org.transflux.core.exception.TransfluxNoMatchException
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.yaml.source.DefinitionResource
import org.transflux.yaml.source.DefinitionSource
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

import static org.transflux.yaml.LoaderFixtures.*

class ActionEntriesSpec extends Specification {

    def setup() {
        TRAIL.clear()
    }

    // ---- references ----

    def 'a run entry reaches a registered step, operation and choice, spelled the same'() {
        given:
        def sm = loadDocument(document(
            sections: """\
                steps:
                  - id: record
                    class: ${RecordingStep.name}
                operations:
                  - id: flow
                    actions:
                      - run: record
                choices:
                  - id: route
                    branches:
                      - id: always
                        condition:
                          expression: 'true'
                        actions:
                          - run: record
                """,
            body: '- run: record\n- run: flow\n- run: route')).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b')

        then:
        result.success
        result.executedPath*.toString() == ['record', 'flow', 'flow/record', 'route', 'route/record']

        cleanup:
        sm?.close()
    }

    def 'a registered operation and choice run against the context they name'() {
        given:
        def sm = loadDocument(document(
            sections: """\
                operations:
                  - id: flow
                    context: ${Ctx.name}
                    actions:
                      - step: in-flow
                        class: ${CtxStep.name}
                choices:
                  - id: route
                    context: ${Ctx.name}
                    branches:
                      - id: typed
                        condition:
                          id: ctx-bi
                          predicate: ${CtxBi.name}
                        actions:
                          - step: in-route
                            class: ${CtxStep.name}
                """,
            context: Ctx.name,
            body: '- run: flow\n- run: route')).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b', new Ctx())

        then:
        result.success
        TRAIL == ['ctx-step:from-parent', 'ctx-step:from-parent']

        cleanup:
        sm?.close()
    }

    // ---- declarations ----

    def 'declarations nest, each named by its path, so one id may repeat under another parent'() {
        given:
        def sm = loadDocument(document(body: """\
            - operation: outer
              actions:
                - step: inner
                  class: ${RecordingStep.name}
                - choice: pick
                  branches:
                    - id: taken
                      condition:
                        expression: 'true'
                      actions:
                        - operation: deepest
                          actions:
                            - step: inner
                              class: ${RecordingStep.name}
            """)).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b')

        then:
        result.success
        result.executedPath*.toString() ==
            ['outer', 'outer/inner', 'outer/pick', 'outer/pick/deepest', 'outer/pick/deepest/inner']

        cleanup:
        sm?.close()
    }

    def 'a choice runs its first matching branch, else its default'() {
        given:
        def sm = loadDocument(document(body: """\
            - choice: pick
              branches:
                - id: high
                  condition:
                    expression: 'priority > 5'
                  actions:
                    - step: on-high
                      class: ${RecordingStep.name}
                - id: any
                  condition:
                    id: priority-bi
                    predicate: ${PriorityBi.name}
                  actions:
                    - step: on-any
                      class: ${RecordingStep.name}
              default:
                actions:
                  - step: on-default
                    class: ${RecordingStep.name}
            """)).build()

        when:
        def result = sm.entity(new Order(priority: priority)).transitionTo('b')

        then:
        result.executedPath*.toString() == ['pick', "pick/${taken}".toString()]

        cleanup:
        sm?.close()

        where:
        priority || taken
        9        || 'on-high'
        1        || 'on-default'
    }

    def 'onNoMatch: #behavior decides a choice nothing matched'() {
        given:
        def sm = loadDocument(document(body: """\
            - choice: pick
              onNoMatch: ${behavior}
              branches:
                - id: never
                  condition:
                    expression: 'false'
                  actions:
                    - step: unreached
                      class: ${RecordingStep.name}
            """)).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b')

        then:
        result.success == succeeded
        (result.error instanceof TransfluxNoMatchException) == !succeeded

        cleanup:
        sm?.close()

        where:
        behavior || succeeded
        'SILENT' || true
        'ERROR'  || false
    }

    def 'a declaration carries its own compensation and routes'() {
        given:
        def sm = loadDocument(document(body: """\
            - operation: guarded
              compensation: ${Undo.name}
              actions:
                - step: record
                  class: ${RecordingStep.name}
                  compensationRoutes:
                    - exception: ${IllegalStateException.name}
                      compensation: ${RouteUndo.name}
                - step: fail
                  class: ${FailingStep.name}
            """)).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b')

        then: 'the members unwind first, then the container'
        !result.success
        TRAIL == ['step', 'route-undo', 'undo']

        cleanup:
        sm?.close()
    }

    def 'listeners declared on an inline declaration fire at its hooks'() {
        given:
        def sm = loadDocument(document(body: """\
            - step: record
              class: ${RecordingStep.name}
              listeners:
                onStart:
                  - id: own
                    class: ${ActionAudit.name}
                onComplete:
                  - id: own
                    class: ${ActionAudit.name}
            """)).build()

        when:
        sm.entity(new Order()).transitionTo('b')

        then:
        TRAIL == ['action:START:record', 'step', 'action:COMPLETE:record']

        cleanup:
        sm?.close()
    }

    // ---- context shapes ----

    def 'a declaration inherits the enclosing context, and its step class may be written against a supertype of it'() {
        given:
        def sm = loadDocument(document(
            context: Ctx.name,
            body: """\
                - step: inherits
                  class: ${CtxStep.name}
                - step: widens
                  class: ${RecordingStep.name}
                - operation: group
                  actions:
                    - step: nested
                      class: ${CtxStep.name}
                """)).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b', new Ctx())

        then:
        result.success
        TRAIL == ['ctx-step:from-parent', 'step', 'ctx-step:from-parent']

        cleanup:
        sm?.close()
    }

    def 'a run entry builds its callee\'s context from input, and output writes back into its own'() {
        given:
        def sm = loadDocument(document(
            sections: CHILD_STEP,
            context: Ctx.name,
            body: """\
                - run: child
                  input:
                    note: "#context.note"
                  output:
                    chargeId: "#result.chargeId"
                    status: CHARGED
                """)).build()
        def context = new Ctx()

        when:
        def result = sm.entity(new Order()).transitionTo('b', context)

        then: 'the enum property takes the literal'
        result.success
        TRAIL == ['child-step:from-parent']
        context.chargeId == 'ch-1'
        context.status == Status.CHARGED

        cleanup:
        sm?.close()
    }

    def 'an input value written as #form arrives as #expected'() {
        given:
        def sm = loadDocument(document(sections: CHILD_STEP, context: Ctx.name,
            body: "- run: child\n  input:\n    note: ${value}")).build()

        when:
        sm.entity(new Order()).transitionTo('b', new Ctx())

        then:
        TRAIL == ["child-step:${expected}".toString()]

        cleanup:
        sm?.close()

        where:
        form                           | value             || expected
        'an expression over #context'  | '"#context.note"' || 'from-parent'
        'an expression over #entity'   | '"#entity.state"' || 'a'
        'unquoted text, a literal'     | 'state'           || 'state'
        'a number, converted'          | '42'              || '42'
        'null'                         | 'null'            || 'null'
    }

    def 'a run entry builds its callee\'s context with a mapper class'() {
        given:
        def sm = loadDocument(document(sections: CHILD_STEP, context: Ctx.name,
            body: "- run: child\n  mapper: ${ChildMapper.name}")).build()

        when:
        sm.entity(new Order()).transitionTo('b', new Ctx())

        then:
        TRAIL == ['child-step:mapped-from-parent']

        cleanup:
        sm?.close()
    }

    def 'input may name a callee registered after it, in an imported document'() {
        given:
        def documents = [
            'root.yml': document(context: Ctx.name, body: '- run: child\n  input: {note: "#context.note"}')
                .replace('apiVersion: transflux/v1\n', 'apiVersion: transflux/v1\nimports:\n  - lib.yml\n'),
            'lib.yml' : 'apiVersion: transflux/v1\n' + CHILD_STEP.stripIndent()]
        def source = { String id -> Optional.of(new DefinitionResource(id, new ByteArrayInputStream(documents[id].bytes))) }
        def sm = YamlDefinitionLoader.builder(source as DefinitionSource).build().load('root.yml', Order).build()

        when:
        sm.entity(new Order()).transitionTo('b', new Ctx())

        then:
        TRAIL == ['child-step:from-parent']

        cleanup:
        sm?.close()
    }

    def "a mapper class producing another context than the callee's registered one is refused at its line"() {
        when:
        loadDocument(document(sections: CHILD_STEP, context: Ctx.name, body: "- run: child\n  mapper: ${CtxMapper.name}"))

        then:
        def e = thrown(DefinitionLoadException)
        e.declarationPath() == "state machine > transition 't' > run 'child'"
        e.problem() == "class ${CtxMapper.name} declares ContextMapper's N as ${Ctx.name}, where this position needs ${ChildCtx.name} or a subtype of it"
    }

    def 'an unchecked exception #source in an input value throws reaches the transition as it is'() {
        given:
        def sm = loadDocument(document(sections: CHILD_STEP, context: Ctx.name,
            body: "- run: child\n  input: {note: \"${value}\"}")).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b', new Ctx())

        then: 'so a compensation route can match its type'
        !result.success
        type.isInstance(result.error)

        cleanup:
        sm?.close()

        where:
        source     | value                           || type
        'a method' | '#context.note.substring(99)'   || StringIndexOutOfBoundsException
        'a getter' | '#context.exploding'            || IllegalStateException
    }

    def 'null written into a primitive where the caller declares no context fails the call'() {
        given:
        def sm = loadDocument(document(sections: CHILD_STEP, body: '- run: child\n  input: {}\n  output: {attempts: null}')).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b', new Ctx())

        then:
        !result.success
        result.error instanceof TransfluxContextException
        result.error.message == "'output' of action 'child' writes null into 'attempts', whose type is the primitive int"

        cleanup:
        sm?.close()
    }

    def 'a literal that does not convert to the type it is written into is refused at its line'() {
        when:
        loadDocument(document(sections: CHILD_STEP, context: Ctx.name,
            body: '- run: child\n  input: {}\n  output: {status: CHARGD}'))

        then:
        def e = thrown(DefinitionLoadException)
        e.declarationPath() == "state machine > transition 't' > run 'child' > output"
        e.problem().startsWith("'status' cannot be read as ${Status.name}: ")
    }

    def 'output keys are checked when the call runs where the caller declares no context, with a warning'() {
        given:
        def events = capture('org.transflux.yaml.binding')
        def sm = loadDocument(document(sections: CHILD_STEP,
            body: '- run: child\n  input: {}\n  output: {missing: "#result.chargeId"}')).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b', new Ctx())

        then:
        events.appender.list.findAll { it.level == Level.WARN }*.formattedMessage ==
            ['Output keys not checked, the caller declares no context, actionId=child']
        !result.success
        result.error instanceof TransfluxContextException
        result.error.subjectId == 'child'
        result.error.message == "'output' of action 'child' writes 'missing', which names no writable property of ${Ctx.name};" +
            ' a public setter or a public non-final field is one'

        cleanup:
        release(events)
        sm?.close()
    }

    // ---- asyncActions ----

    def 'asyncActions: runs a #verb member once the transition has committed, off its path'() {
        given:
        def sm = loadDocument(document(
            sections: """\
                steps:
                  - id: record
                    class: ${RecordingStep.name}
                """,
            async: entry)).build()

        when:
        def result = sm.entity(new Order()).transitionTo('b')

        then:
        result.success
        result.executedPath*.toString() == []
        new PollingConditions(timeout: 5).eventually {
            assert TRAIL == ['step']
        }

        cleanup:
        sm?.close()

        where:
        verb        | entry
        'run'       | '- run: record'
        'step'      | "- step: async\n  class: ${RecordingStep.name}"
        'operation' | '- operation: async\n  actions:\n    - run: record'
        'choice'    | "- choice: async\n  branches:\n    - id: always\n      condition:\n        expression: 'true'\n      actions:\n        - run: record"
    }

    def 'an async action builds the context of the action it runs with #form'() {
        given:
        def sm = loadDocument(document(sections: CHILD_STEP, context: Ctx.name, async: "- run: child\n  ${mapping}")).build()

        when:
        sm.entity(new Order()).transitionTo('b', new Ctx())

        then:
        new PollingConditions(timeout: 5).eventually {
            assert TRAIL == [trail]
        }

        cleanup:
        sm?.close()

        where:
        form             | mapping                             || trail
        'input'          | 'input: {note: "#context.note"}'    || 'child-step:from-parent'
        'a mapper class' | "mapper: ${ChildMapper.name}"       || 'child-step:mapped-from-parent'
    }

    def 'refuses output written at a top-level async #form'() {
        when:
        loadDocument(document(async: entry))

        then:
        def e = thrown(DefinitionLoadException)
        e.declarationPath() == "state machine > transition 't' > async actions > ${form}".toString()
        e.problem() == "'output' never runs for an async action; nothing waits to take its write-back"

        where:
        form      | entry
        "run 'a'" | '- run: a\n  input: {}\n  output: {x: "#result.x"}'
    }

    def 'a member nested in an async action may still write back, into the action it sits in'() {
        when:
        loadDocument(document(sections: CHILD_STEP,
            async: '- operation: o\n  actions:\n    - run: child\n      input: {}\n      output: {chargeId: "#result.chargeId"}'))

        then:
        noExceptionThrown()
    }

    // ---- the specification's own example ----

    def "the specification's complex-activation operation loads, builds and runs"() {
        given: 'its structure verbatim, with the example classes swapped for fixtures'
        def sm = loadResource('action-entries/complex-activation.transflux.yml').build()

        when:
        def result = sm.entity(new Order(priority: 9)).transitionTo('b', new Ctx())

        then: 'the members ran in order, the high-priority branch taken; the async actions are off the path'
        result.success
        result.executedPath*.toString() == [
            'complex-activation',
            'complex-activation/prepare-event-actor',
            'complex-activation/validate-prerequisites',
            'complex-activation/charge-card',
            'complex-activation/lock-resources',
            'complex-activation/notify-flow',
            'complex-activation/notify-flow/prepare-notifications',
            'complex-activation/notify-flow/send-notifications',
            'complex-activation/priority-routing',
            'complex-activation/priority-routing/high-priority-processing',
            'complex-activation/priority-routing/urgent-notification',
            'complex-activation/finalize']

        cleanup:
        sm?.close()
    }

    // ---- dispatch ----

    def "a run entry #entry reaches #overload"() {
        expect:
        dispatched("{run: a${entry}}") == [overload]

        where:
        entry                              || overload
        ''                                 || 'run(String)'
        ", mapper: ${ChildMapper.name}"    || 'run(String, ContextMapper)'
        ', input: {}'                      || 'run(String, ContextMapper)'
    }

    def "a '#verb:' entry #shape reaches #overload"() {
        given:
        def entry = "{${verb}: d" + SHAPES[shape].entry + '}'

        expect:
        dispatched(entry) == [overload]

        where:
        [verb, shape] << [['step', 'operation', 'choice'], SHAPES.keySet()].combinations()
        overload = verb + '(' + SHAPES[shape].parameters + ')'
    }

    // ---- refusals ----

    def 'refuses #what'() {
        when:
        loadDocument(document(body: body))

        then:
        def e = thrown(DefinitionLoadException)
        e.declarationPath() == "state machine > transition 't'${path}".toString()
        e.problem().startsWith(problem)

        where:
        what                                  | body                                                                                                                  || path                             | problem
        'two verbs'                           | '- run: a\n  step: b'                                                                                                 || ''                               | "exactly one of 'run', 'step', 'operation', 'choice' is allowed; found both 'run' and 'step'"
        'no verb'                             | '- mapper: m'                                                                                                         || ''                               | "exactly one of 'run', 'step', 'operation', 'choice' is required"
        'listeners on a reference'            | '- run: a\n  listeners:\n    onStart: [x]'                                                                            || " > run 'a'"                     | "'listeners' belongs on the declaration of action 'a'"
        'a context on a reference'            | "- run: a\n  context: ${Ctx.name}"                                                                                    || " > run 'a'"                     | "unknown key 'context'"
        'a context on a declaration'          | "- step: s\n  context: ${Ctx.name}\n  class: ${RecordingStep.name}"                                                   || " > step 's'"                    | "unknown key 'context'"
        'a mapper on a declaration'           | "- operation: o\n  mapper: m\n  actions: [{run: a}]"                                                                  || " > operation 'o'"               | "unknown key 'mapper'"
        'input beside a mapper'               | "- run: a\n  mapper: ${ChildMapper.name}\n  input: {}"                                                                || " > run 'a'"                     | "'mapper' builds the callee's context itself; it cannot stand beside 'input' or 'output'"
        'output without input'                | '- run: a\n  output: {x: y}'                                                                                          || " > run 'a'"                     | "'output' needs 'input' beside it; a write-back reads the context built for the callee"
        'a mapper block'                      | '- run: a\n  mapper: {class: x}'                                                                                      || " > run 'a'"                     | "'mapper' must be a string"
        'a mapper over another parent'        | "- run: a\n  mapper: ${ChildMapper.name}"                                                                             || " > run 'a'"                     | "class ${ChildMapper.name} declares ContextMapper's P as ${Ctx.name}, where this position needs java.lang.Object or a supertype of it"
        'a mapper over another entity'        | "- run: a\n  mapper: ${OtherEntityMapper.name}"                                                                       || " > run 'a'"                     | "class ${OtherEntityMapper.name} declares ContextMapper's T as java.lang.String, where this position needs ${Order.name} or a supertype of it"
        'an input value that is a mapping'    | '- run: a\n  input: {note: {x: y}}'                                                                                   || " > run 'a' > input"             | "'note' takes one value; a list or a mapping is not one"
        'an unquoted expression'              | '- run: a\n  input:\n    note: #context.note'                                                                         || " > run 'a' > input"             | "'note' has no value; write null for none, and quote an expression, since an unquoted '#' starts a comment"
        'input for an unregistered action'    | '- run: a\n  input: {}'                                                                                               || " > run 'a'"                     | "'input' builds the context of a registered action, and no document this load read registers 'a'; name a 'mapper' class instead"
        'an unbound variable'                 | '- run: a\n  input: {note: "#ff0000"}'                                                                                || " > run 'a' > input"             | "'note' names #ff0000, which is not bound here; #context and #entity are, and text starting with '#' or '@' is always an expression"
        'a step class for another context'    | "- step: s\n  class: ${CtxStep.name}"                                                                                 || " > step 's'"                    | "class ${CtxStep.name} declares Step's C as ${Ctx.name}, where this position needs java.lang.Object or a supertype of it"
        'an operation with no actions'        | '- operation: o'                                                                                                      || " > operation 'o'"               | "'actions' is required"
        'a choice with no branches'           | '- choice: c'                                                                                                         || " > choice 'c'"                  | "'branches' is required"
        'a branch with no condition'          | '- choice: c\n  branches: [{id: b, actions: [{run: a}]}]'                                                             || " > choice 'c' > branch 'b'"     | "'condition' is required"
        'a branch with a compensation'        | '- choice: c\n  branches: [{id: b, condition: x, actions: [{run: a}], compensation: x}]'                              || " > choice 'c' > branch 'b'"     | "unknown key 'compensation'"
        'a default with a context'            | '- choice: c\n  branches: [{id: b, condition: x, actions: [{run: a}]}]\n  default: {context: x, actions: [{run: a}]}' || " > choice 'c' > default branch" | "unknown key 'context'"
    }

    /** A step registered against a context of its own, for a call site to build. */
    private static final String CHILD_STEP = """\
        steps:
          - id: child
            context: ${ChildCtx.name}
            class: ${ChildStep.name}
        """

    /** How a declaration is written, and the parameters of the overload it reaches. */
    private static final Map<String, Map<String, String>> SHAPES = [
        'inheriting its context': [entry: '', parameters: 'String, Consumer']]

    /**
     * Reads one {@code actions:} entry onto a sequence that records each call it receives, the
     * enclosing context being {@code Ctx}. A declaration's configurer never runs, so an entry
     * carries only the keys read before the call.
     *
     * @param entry the entry, in flow style
     *
     * @return each call, as the method's name and its parameter types
     */
    private List<String> dispatched(String entry) {
        def calls = []
        def sequence = Proxy.newProxyInstance(getClass().classLoader, [ActionSequence] as Class[],
            { proxy, Method method, Object[] args ->
                calls << "${method.name}(${method.parameterTypes*.simpleName.join(', ')})".toString()
                proxy
            } as InvocationHandler) as ActionSequence
        def readers = Readers.of(new Classes(getClass().classLoader, ComponentFactory.reflective()), Order,
            new DeclarationSites(), null)
        def document = Document.parse([], 'doc.yml', null, new StringReader("actions:\n  - ${entry}\n"), Document.DEFAULT_CODE_POINT_LIMIT)
        readers.actions().list(NodeMap.of(document, document.root(), null, 'the document'), sequence, Ctx)
        return calls
    }

    /**
     * Composes a root document of states {@code a} and {@code b} and a transition {@code t} between
     * them, resolved and applied through {@code state}.
     *
     * @param parts any of {@code sections} (above {@code stateMachine:}), {@code context} (the
     *        transition's), {@code body} (its {@code actions:} list) and {@code async} (its
     *        {@code asyncActions:} list)
     *
     * @return the document
     */
    private static String document(Map<String, String> parts) {
        return 'apiVersion: transflux/v1\n\n' +
            (parts.sections ? parts.sections.stripIndent().trim() + '\n\n' : '') +
            'stateMachine:\n' +
            "  entityType: ${Order.name}\n" +
            "  stateResolver:\n    expression: 'state'\n" +
            "  stateApplier:\n    expression: 'state'\n" +
            '  states:\n    - id: a\n    - id: b\n' +
            '  transitions:\n    - id: t\n      from: a\n      to: b\n' +
            (parts.context ? "      context: ${parts.context}\n" : '') +
            (parts.body ? '      actions:\n' + indent(parts.body, 8) + '\n' : '') +
            (parts.async ? '      asyncActions:\n' + indent(parts.async, 8) + '\n' : '')
    }

    private static String indent(String text, int spaces) {
        return text.stripIndent().trim().readLines().collect { ' ' * spaces + it }.join('\n')
    }
}
