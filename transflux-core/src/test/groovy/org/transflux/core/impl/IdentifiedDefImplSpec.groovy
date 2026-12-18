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

import org.transflux.core.Transflux
import org.transflux.core.exception.TransfluxValidationException
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Function

class IdentifiedDefImplSpec extends Specification {

    def 'constructor should reject null id with the supplied id label'() {
        when:
        new TestDef(null)

        then:
        def ex = thrown(TransfluxValidationException)
        ex.message.contains("Test ID")
    }

    def 'constructor should reject blank id with the supplied id label'() {
        when:
        new TestDef("   ")

        then:
        def ex = thrown(TransfluxValidationException)
        ex.message.contains("Test ID")
    }

    def 'getId should return the constructor id'() {
        expect:
        new TestDef("foo").getId() == "foo"
    }

    @Unroll
    def 'concrete subclass #subclass rejects blank id with its own idLabel'() {
        when:
        factory.apply('   ')

        then:
        def ex = thrown(TransfluxValidationException)
        ex.message.contains(expectedIdLabel)

        where:
        subclass            | factory                                                                                                || expectedIdLabel
        'StateDefImpl'      | ({ id -> new StateDefImpl(Transflux.defineStateMachine(Object) as StateMachineDefImpl, id) } as Function) || 'State ID'
        'TransitionDefImpl' | ({ id -> new TransitionDefImpl(new StateMachineDefImpl(Object), id, ['src'], 'tgt', Object) } as Function)                                     || 'Transition ID'
    }

    @Unroll
    def 'concrete subclass #subclass surfaces its own kind in defLabel-driven guard messages'() {
        given:
        def def_ = factory.apply('my-id') as IdentifiedDefImpl

        when: 'mutation outside the configurer-active window'
        def_.requireConfigurerActive('probe')

        then:
        def ex = thrown(TransfluxValidationException)
        ex.message.contains("${expectedKind} 'my-id'")
        ex.message.contains("'probe'")

        where:
        subclass            | factory                                                                                                || expectedKind
        'StateDefImpl'      | ({ id -> new StateDefImpl(Transflux.defineStateMachine(Object) as StateMachineDefImpl, id) } as Function) || 'state'
        'TransitionDefImpl' | ({ id -> new TransitionDefImpl(new StateMachineDefImpl(Object), id, ['src'], 'tgt', Object) } as Function)                                     || 'transition'
    }

    private static class TestDef extends IdentifiedDefImpl {
        TestDef(String id) {
            super(id, "test", "Test ID")
        }
    }
}
