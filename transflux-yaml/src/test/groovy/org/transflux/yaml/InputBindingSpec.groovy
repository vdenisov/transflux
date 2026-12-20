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

import java.util.function.BiFunction

class InputBindingSpec extends Specification {

    private static final Expressions EXPRESSIONS = new Expressions(InputBindingSpec.classLoader, null)
    private static final Set<String> VARIABLES = ['entity', 'context'] as Set

    static class Bean {
        String note
        public int count
        public final String fixed = 'x'
    }

    static abstract class AbstractCtx {
    }

    static class NoDefault {
        NoDefault(String note) {
        }
    }

    static class PrivateConstructor {
        private PrivateConstructor() {
        }
    }

    // ---- of ----

    def 'a record is built through its canonical constructor, every value converted'() {
        given:
        def block = map("note: n\ncents: 42\n")

        when:
        def built = InputBinding.of(InputRecords.Charge, block, values(block)).build(literals(block))

        then:
        built == new InputRecords.Charge('n', 42)
    }

    def 'a record with no components is built from an empty block'() {
        given:
        def block = map('{}\n')

        expect:
        InputBinding.of(InputRecords.Empty, block, [:]).build(literals(block)) == new InputRecords.Empty()
    }

    def 'any other class is built through its no-argument constructor, each key a setter or a public field'() {
        given:
        def block = map("note: n\ncount: 3\n")

        when:
        def built = InputBinding.of(Bean, block, values(block)).build(literals(block))

        then:
        built.note == 'n'
        built.count == 3
    }

    def 'refuses #what'() {
        given:
        def block = map(text)

        when:
        InputBinding.of(type, block, values(block))

        then:
        def e = thrown(DefinitionLoadException)
        e.message == message

        where:
        what                          | type                    | text                        || message
        'an unknown record component' | InputRecords.Charge     | 'note: n\ncents: 1\nx: 1\n' || "doc.yml:3:1: 'x' is not a component of record ${InputRecords.Charge.name}; its components are note, cents"
        'a missing record component'  | InputRecords.Charge     | 'note: n\n'                 || "doc.yml:1:1: 'cents' is required: record ${InputRecords.Charge.name} is built through its canonical constructor, which takes every component"
        'null for a primitive'        | InputRecords.Charge     | 'note: n\ncents: null\n'    || "doc.yml:2:8: 'cents' cannot be null: its type is the primitive int"
        'a key no property takes'     | Bean                    | 'missing: 1\n'              || "doc.yml:1:1: 'missing' names no writable property of ${Bean.name}; a public setter or a public non-final field is one"
        'a final field'               | Bean                    | 'fixed: y\n'                || "doc.yml:1:1: 'fixed' names no writable property of ${Bean.name}; a public setter or a public non-final field is one"
        'an abstract class'           | AbstractCtx             | '{}\n'                      || "doc.yml:1:1: ${AbstractCtx.name} is not a class 'input' can build; name a 'mapper' class"
        'an interface'                | Runnable                | '{}\n'                      || "doc.yml:1:1: java.lang.Runnable is not a class 'input' can build; name a 'mapper' class"
        'no no-argument constructor'  | NoDefault               | '{}\n'                      || "doc.yml:1:1: ${NoDefault.name} declares no no-argument constructor for 'input' to build it with; make it a record, or name a 'mapper' class"
        'a private constructor'       | PrivateConstructor      | '{}\n'                      || "doc.yml:1:1: the constructor 'input' builds ${PrivateConstructor.name} with is not accessible; make the class and the constructor public"
        'overloaded setters'          | InputRecords.Overloaded | 'amount: 1\n'               || "doc.yml:1:1: 'amount' names 2 setters of ${InputRecords.Overloaded.name}, which an untyped value cannot choose between; name a 'mapper' class"
        'a field on a hidden class'   | InputRecords.Exposed    | 'note: n\n'                 || "doc.yml:1:1: 'note' names a property of ${InputRecords.Exposed.name} declared on org.transflux.yaml.InputRecords\$Hidden, which is not public; make it public"
    }

    def "a setter a generic class overrides is one setter, its compiler bridge aside"() {
        given:
        def block = map("value: v\n")

        when:
        def built = InputBinding.of(InputRecords.StringValued, block, values(block)).build(literals(block))

        then:
        built.value() == 'v'
    }

    def 'a public class nested in one that is not has writable properties'() {
        given:
        def block = map('note: n\n')

        when:
        def built = InputBinding.of(InputRecords.HiddenOuter.Visible, block, values(block)).build(literals(block))

        then:
        built.note == 'n'
    }

    def 'targets name the type each key is written into'() {
        given:
        def block = map("note: n\ncents: 1\n")

        expect:
        InputBinding.of(InputRecords.Charge, block, values(block)).targets() == [note: String, cents: int]
    }

    // ---- build ----

    def "an unchecked exception the context's constructor throws propagates as it is"() {
        given:
        def block = map("cents: -1\n")

        when:
        InputBinding.of(InputRecords.Positive, block, values(block)).build(literals(block))

        then:
        def e = thrown(IllegalArgumentException)
        e.message == 'negative'
    }


    // ---- writable ----

    def 'output keys resolve to the writable properties of the caller\'s context'() {
        given:
        def block = map("note: n\ncount: 1\n")

        when:
        def properties = InputBinding.writable(Bean, block, values(block))
        def bean = new Bean()
        properties.each { key, property -> property.write(bean, key == 'note' ? 'w' : 7) }

        then:
        properties.keySet().toList() == ['note', 'count']
        bean.note == 'w'
        bean.count == 7
    }

    def 'an output key the caller\'s context cannot take is refused at its line'() {
        given:
        def block = map('missing: 1\n')

        when:
        InputBinding.writable(Bean, block, values(block))

        then:
        def e = thrown(DefinitionLoadException)
        e.message == "doc.yml:1:1: 'missing' names no writable property of ${Bean.name}, the caller's context; a public setter or a public non-final field is one"
    }

    private static NodeMap map(String text) {
        def document = Document.parse([], 'doc.yml', null, new StringReader(text), Document.DEFAULT_CODE_POINT_LIMIT)
        return NodeMap.of(document, document.root(), null, 'the document')
    }

    private static Map values(NodeMap block) {
        return block.keys().collectEntries { [(it): EXPRESSIONS.value(block, it, VARIABLES)] }
    }

    private static BiFunction literals(NodeMap block) {
        def context = EXPRESSIONS.inputContext(null, null)
        return { String key, Class type -> EXPRESSIONS.evaluate(EXPRESSIONS.value(block, key, VARIABLES), key, context, type) } as BiFunction
    }
}
