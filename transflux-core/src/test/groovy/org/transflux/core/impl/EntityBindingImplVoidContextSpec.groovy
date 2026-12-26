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

import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateResolver
import spock.lang.Specification

class EntityBindingImplVoidContextSpec extends Specification {

    static class Entity {
        String state
        Entity(String state) { this.state = state }
    }

    static class CtxA { }

    def 'firing a Void-context transition with null context succeeds'() {
        given:
        def sm = baseDef(Void).build()

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2', (Object) null)

        then:
        result.success
    }

    def 'firing a Void-context transition with a non-null context is rejected'() {
        given:
        def sm = baseDef(Void).build()

        when:
        sm.entity(new Entity('s1')).transitionTo('s2', new CtxA())

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('Void')
        e.message.contains("'t'")
    }

    def 'pre-binding Void via the typed transition overload yields the same Void semantics'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', Void, {})
            .state('s2')
        def sm = smd.build()

        when:
        sm.entity(new Entity('s1')).transitionTo('s2', new CtxA())

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('Void')
    }

    private static StateMachineDefImpl<Entity> baseDef(Class<?> ctx) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', ctx, { t -> })
            .state('s2')
        return smd
    }
}
