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

import org.transflux.core.StateMachineDef
import org.transflux.core.Transflux
import org.transflux.core.action.Action
import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import spock.lang.Specification

import java.util.function.Consumer

class StateMachineDefImplIncludeSpec extends Specification {

    static class Entity {
        String state
        List<String> trail = []

        Entity(String state) {
            this.state = state
        }
    }

    def 'include applies a library whose components a transition references, wherever it sits in the chain'() {
        given:
        def library = { StateMachineDef<Entity> d -> d
            .step('lib-step', { e, c, t -> e.trail << 'lib' } as Action)
            .condition('lib-ready', { e, c, t -> true } as Condition)
        } as Consumer
        def sm = Transflux.defineStateMachine(Entity)
            .withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.preCondition('lib-ready').run('lib-step') })
            .include(library)
            .state('s2')
            .build()
        def entity = new Entity('s1')

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        result.success
        entity.trail == ['lib']
    }

    def 'a null library is refused'() {
        when:
        Transflux.defineStateMachine(Entity).include(null)

        then:
        thrown(TransfluxValidationException)
    }
}
