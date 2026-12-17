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

package org.transflux.yaml.source

import org.transflux.core.exception.TransfluxValidationException
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

class CompositeDefinitionSourceSpec extends Specification {

    @TempDir
    Path dir

    /** Every identifier the fake sources were asked for, in order, as "source:identifier". */
    List<String> asked = []

    def 'an identifier is asked of every source in order, verbatim, and the first to find it wins'() {
        given: 'classpath, a config directory, the home directory and a database'
        def config = directory('config', ['definition.yaml': 'from config'])
        def home = directory('home', ['definition.yaml': 'from home', 'personal.yaml': 'from home'])
        def source = CompositeDefinitionSource.of(
            new ClasspathDefinitionSource(),
            new FileSystemDefinitionSource(config),
            new FileSystemDefinitionSource(home),
            fake('db', ['definition.yaml', 'only-in-db.yaml']))

        expect:
        read(source, 'definitions/sample.transflux.yml') == 'apiVersion: transflux/v1\n'
        read(source, 'definition.yaml') == 'from config'
        read(source, 'personal.yaml') == 'from home'
        read(source, 'only-in-db.yaml') == 'db:only-in-db.yaml'
        source.open('nowhere.yaml').empty
    }

    def 'the sources after the one that answered are not asked'() {
        given:
        def source = CompositeDefinitionSource.of(fake('first', []), fake('second', ['x']), fake('third', ['x']))

        expect:
        read(source, 'x') == 'second:x'
        asked == ['first:x', 'second:x']
    }

    def "the resource is the answering source's, location included"() {
        given:
        DefinitionSource db = { id -> Optional.of(new DefinitionResource(id, stream('db'), 'workflows#' + id)) }

        when:
        def resource = CompositeDefinitionSource.of(db).open('db://subscription').get()

        then:
        resource.identifier() == 'db://subscription'
        resource.location() == 'workflows#db://subscription'
    }

    def 'a failing source ends the search: a failure is not a miss'() {
        given:
        DefinitionSource failing = { id -> throw new UncheckedIOException(new IOException('down')) }
        def after = fake('after', ['x'])

        when:
        CompositeDefinitionSource.of(failing, after).open('x')

        then:
        thrown(UncheckedIOException)
        asked == []
    }

    def 'rejects a malformed configuration'() {
        when:
        factory.call()

        then:
        thrown(TransfluxValidationException)

        where:
        factory << [
            { -> CompositeDefinitionSource.of() },
            { -> CompositeDefinitionSource.of((DefinitionSource[]) null) },
            { -> CompositeDefinitionSource.of(new ClasspathDefinitionSource(), null) }
        ]
    }

    def 'rejects a blank identifier'() {
        when:
        CompositeDefinitionSource.of(new ClasspathDefinitionSource()).open(' ')

        then:
        thrown(TransfluxValidationException)
    }

    /** A source that holds exactly {@code documents}, each reading "name:identifier". */
    private DefinitionSource fake(String name, List<String> documents) {
        def log = asked
        return { String id ->
            log << "$name:$id".toString()
            return documents.contains(id)
                ? Optional.of(new DefinitionResource(id, stream("$name:$id")))
                : Optional.<DefinitionResource> empty()
        } as DefinitionSource
    }

    private Path directory(String name, Map<String, String> files) {
        def root = Files.createDirectory(dir.resolve(name))
        files.each { file, text -> Files.writeString(root.resolve(file), text) }
        return root
    }

    private static String read(DefinitionSource source, String identifier) {
        return source.open(identifier).get().withCloseable { it.bytes().text }
    }

    private static InputStream stream(String text) {
        return new ByteArrayInputStream(text.bytes)
    }
}
