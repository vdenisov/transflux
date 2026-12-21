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

import groovy.transform.CompileStatic
import spock.lang.Specification

/**
 * Core runs with {@code spring-expression} absent, and refuses an expression where it is declared.
 * {@link org.transflux.dsl.WithoutSpring} is loaded, with every Transflux class it reaches, through
 * a class loader that refuses Spring's.
 */
class SpelGateSpec extends Specification {

    def 'a definition without expressions builds and runs, and an expression is refused at every position'() {
        given:
        def loader = new HidingClassLoader(getClass().classLoader)

        when:
        def outcomes = loader.loadClass('org.transflux.dsl.WithoutSpring').getMethod('run').invoke(null)

        then:
        def refusal = "Expression 'true' needs org.springframework:spring-expression on the classpath"
        outcomes == [
            'fire:true:s2:[marked]',
            'data:true:s3',
            'event:true:s2',
            "registered condition: $refusal",
            "scoped condition: $refusal",
            "pre-condition: $refusal",
            "pre-condition, id derived: $refusal",
            "branch condition: $refusal",
            "loop condition: $refusal",
            "loop condition, id derived: $refusal",
            "data trigger gate: $refusal",
            "event filter: $refusal"]*.toString()
    }

    def 'the loader defines Transflux itself and refuses Spring, so the feature above proves something'() {
        given:
        def loader = new HidingClassLoader(getClass().classLoader)

        expect:
        loader.loadClass('org.transflux.core.Transflux').classLoader.is(loader)

        when:
        loader.loadClass('org.springframework.expression.spel.standard.SpelExpressionParser')

        then:
        thrown(ClassNotFoundException)
    }

    /** Defines Transflux's classes itself, from the same class files, and refuses every Spring class. */
    @CompileStatic // reaches ClassLoader's protected methods, which dynamic dispatch can't
    private static final class HidingClassLoader extends ClassLoader {

        HidingClassLoader(ClassLoader parent) {
            super(parent)
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith('org.springframework.')) {
                throw new ClassNotFoundException(name)
            }
            if (!name.startsWith('org.transflux.')) {
                return super.loadClass(name, resolve)
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name)
                if (loaded == null) {
                    InputStream classFile = parent.getResourceAsStream(name.replace('.', '/') + '.class')
                    if (classFile == null) {
                        throw new ClassNotFoundException(name)
                    }
                    byte[] bytes = classFile.withCloseable { InputStream in -> in.bytes }
                    loaded = defineClass(name, bytes, 0, bytes.length)
                }
                if (resolve) {
                    resolveClass(loaded)
                }
                return loaded
            }
        }
    }
}
