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
import org.transflux.core.StateMachine
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.yaml.source.FileSystemDefinitionSource
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

import static org.transflux.yaml.LoaderFixtures.*

/**
 * Reloading a YAML definition is loading it again through the source and handing the result to
 * {@link StateMachine#replaceDefinition}: the documents here live in a directory and are rewritten
 * between loads, as an operator would edit them.
 */
class YamlDefinitionLoaderHotSwapSpec extends Specification {

    @TempDir
    Path dir

    YamlDefinitionLoader loader

    StateMachine<Order> sm

    def setup() {
        TRAIL.clear()
        loader = YamlDefinitionLoader.builder(new FileSystemDefinitionSource(dir)).build()
        write(root('b'), library(RecordingStep))
        sm = loader.load('root.transflux.yml', Order).build()
    }

    def cleanup() {
        sm?.close()
    }

    def 'an edited definition is loaded again and replaces the running one'() {
        expect: 'the first version runs'
        sm.entity(new Order()).transitionTo('b').success

        when: 'both documents are edited: another target, and the library step swapped'
        write(root('c'), library(GenericStep))
        long generation = sm.replaceDefinition(loader.load('root.transflux.yml', Order))
        Order order = new Order()
        def result = sm.entity(order).transitionTo('c')

        then: 'the same handle runs the new version, the imported library re-read with it'
        generation == 2
        sm.getGeneration() == 2
        result.success
        order.state == 'c'
        TRAIL == ['step', 'generic-step']
    }

    def 'an edit the loader refuses never reaches the running machine'() {
        when:
        Files.writeString(dir.resolve('root.transflux.yml'), root('c') + '  initialState: a\n')
        loader.load('root.transflux.yml', Order)

        then:
        def e = thrown(DefinitionLoadException)
        e.getIdentifier() == 'root.transflux.yml'
        e.getLocation() == dir.resolve('root.transflux.yml').toRealPath().toString()
        e.getProblem().startsWith("unknown key 'initialState'")

        and: 'the first version is still the one running'
        sm.getGeneration() == 1
        sm.entity(new Order()).transitionTo('b').success
    }

    def 'an edit that loads but does not build leaves the running machine as it was'() {
        given:
        Files.writeString(dir.resolve('root.transflux.yml'), root('c').replace('run: mark', 'run: nothing'))

        when:
        sm.replaceDefinition(loader.load('root.transflux.yml', Order))

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' references unknown action id 'nothing': a reference reaches registered actions only, and an action declared in place is referenced by nothing"

        and:
        sm.getGeneration() == 1
        sm.entity(new Order()).transitionTo('b').success
        TRAIL == ['step']
    }

    def 'a reloaded config.async resizes the pool at the swap, and an unchanged one keeps it'() {
        given:
        sm.close()
        write(asyncRoot(1, 4), library(RecordingStep))
        sm = loader.load('root.transflux.yml', Order).build()
        Map captured = capture('org.transflux.execution.async')
        // The pool's lines are INFO; at TRACE an async action's own lines would race the clears below.
        captured.logger.level = Level.INFO

        when: 'the operator resizes the pool'
        write(asyncRoot(2, 8), library(RecordingStep))
        sm.replaceDefinition(loader.load('root.transflux.yml', Order))

        then:
        messages(captured) == ['Async pool created, threads=2, queueCapacity=8',
                               'Async pool retired, threads=1, queueCapacity=4']

        when: 'the document is reloaded as it is'
        captured.appender.list.clear()
        sm.replaceDefinition(loader.load('root.transflux.yml', Order))

        then: 'no factory in a document, so an equal size is an equal pool'
        messages(captured).isEmpty()

        and: 'the async action runs on the pool kept'
        TRAIL.clear()
        sm.entity(new Order()).transitionTo('b').success
        waitFor { TRAIL.size() == 2 }
        TRAIL == ['step', 'step']

        when: 'the sizes are dropped'
        captured.appender.list.clear()
        Files.writeString(dir.resolve('root.transflux.yml'), asyncRoot(2, 8).replaceAll(/(?s)  config:.*/, ''))
        sm.replaceDefinition(loader.load('root.transflux.yml', Order))

        then: 'the definition asks for the default sizing again'
        messages(captured).size() == 2
        messages(captured)[0].startsWith('Async pool created')
        messages(captured)[1] == 'Async pool retired, threads=2, queueCapacity=8'

        cleanup:
        release(captured)
    }

    private void write(String root, String library) {
        Files.writeString(dir.resolve('root.transflux.yml'), root)
        Files.writeString(dir.resolve('lib.transflux.yml'), library)
    }

    /**
     * @param target where the one transition leads from {@code a}
     *
     * @return a root document importing the library and running its step
     */
    private static String root(String target) {
        return """\
            apiVersion: transflux/v1
            imports:
              - lib.transflux.yml
            stateMachine:
              entityType: ${Order.name}
              stateResolver:
                spel: state
              stateApplier:
                spel: state
              states:
                - id: a
                - id: ${target}
              transitions:
                - id: t
                  from: a
                  to: ${target}
                  actions:
                    - run: mark
            """.stripIndent()
    }

    /**
     * @param threads the pool's thread count
     * @param queueCapacity the pool's queue capacity
     *
     * @return a root document sizing its pool and running the library's step as an async action
     */
    private static String asyncRoot(int threads, int queueCapacity) {
        return root('b').replace('        - run: mark\n', '        - run: mark\n      asyncActions:\n        - run: mark\n') +
            "  config:\n    async:\n      threadPoolSize: ${threads}\n      queueCapacity: ${queueCapacity}\n"
    }

    private static boolean waitFor(Closure<Boolean> condition) {
        long deadline = System.currentTimeMillis() + 5000
        while (!condition.call() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        return condition.call()
    }

    private static List<String> messages(Map captured) {
        return captured.appender.list*.formattedMessage
    }

    /**
     * @param step the class the library's {@code mark} step is
     *
     * @return a library declaring it
     */
    private static String library(Class<?> step) {
        return "apiVersion: transflux/v1\nsteps:\n  - id: mark\n    class: ${step.name}\n"
    }
}
