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

import org.transflux.core.StateMachine
import org.transflux.core.Transflux
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import spock.lang.Specification

import java.util.function.Function

import static org.transflux.core.condition.Expression.spel

class StateMachineDefImplBeanResolverSpec extends Specification {

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    def 'a bean reference in a condition resolves through the bean resolver: limit #limit'() {
        given:
        def sm = machine({ name -> [limit: limit][name] } as Function)

        expect:
        sm.entity(new Entity('s1')).transitionTo('s2').success == success

        where:
        limit || success
        5     || true
        1     || false
    }

    def 'without a resolver, a bean reference builds and fails when the condition is first evaluated'() {
        given:
        def sm = machine(null)

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        !result.success
        causes(result.error).any { it.message?.contains("No bean resolver registered") }
    }

    def 'a name the resolver does not know fails, naming it, rather than evaluating to null'() {
        given:
        def sm = machine({ name -> [limit: 5][name] } as Function, '@limt > 3')

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        !result.success
        causes(result.error).any { it.message?.contains("No bean named 'limt'") }
    }

    def 'a resolver that throws fails the evaluation, naming the bean'() {
        given:
        def sm = machine({ name -> throw new IllegalStateException('no such bean') } as Function)

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        !result.success
        causes(result.error).any { it.message?.contains("Bean 'limit' could not be resolved") }
    }

    def 'a null resolver is refused'() {
        when:
        Transflux.defineStateMachine(Entity).withBeanResolver(null)

        then:
        thrown(TransfluxValidationException)
    }

    private static List<Throwable> causes(Throwable error) {
        def chain = []
        for (def t = error; t != null; t = t.cause) {
            chain << t
        }
        chain
    }

    private static StateMachine<Entity> machine(Function<String, Object> resolver, String expression = '@limit > 3') {
        def smd = Transflux.defineStateMachine(Entity)
            .withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        if (resolver != null) {
            smd.withBeanResolver(resolver)
        }
        smd.state('s1')
            .transition('t', 's1', 's2', { t -> t.preCondition('limit-ok', spel(expression)) })
            .state('s2')
            .build()
    }
}
