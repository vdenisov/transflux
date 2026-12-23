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
import org.transflux.core.StateMachineDef
import org.transflux.core.TestContext
import org.transflux.core.action.Step
import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxConditionException
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.Transition
import spock.lang.Specification

import java.util.function.Consumer
import java.util.function.Supplier

import static org.transflux.core.condition.Expression.spel

class TransitionImplSpec extends Specification {

    def 'the topology accessors answer from the bound transition'() {
        given:
        def view = topologyView()

        expect:
        view.id == 't'
        view.sourceStateId == 's1'
        view.targetStateId == 's2'
    }

    def 'the view carries no dispatch surface at all'() {
        given:
        def view = topologyView()

        expect:
        TransitionImpl.methods.every { !it.name.startsWith('run') }
    }

    def 'the view copies the topology rather than holding the bound transition'() {
        expect: 'nothing on it can lead a reflective caller - SpEL included - back to the resolved graph'
        TransitionImpl.declaredFields
            .findAll { !it.synthetic }
            .every { it.type == String }
    }

    def 'a data-trigger gate reading topology is allowed, and sees no execution id'() {
        given:
        def seen = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.dataTrigger('gated', { dt -> dt
                .condition('reads', { e, c, tr ->
                    seen << "${tr.id}:${tr.sourceStateId}->${tr.targetStateId}:${tr.executionId}".toString()
                    true
                } as Condition) }) })
            .state('s2') })

        when:
        def result = sm.entity(entity).processDataChange()

        then: 'the gate runs before the trigger is selected, so no execution exists yet'
        result.fired()
        seen == ['t:s1->s2:null']
        entity.state == 's2'
    }

    def 'an expression condition can read the execution id'() {
        given:
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .withExecutionIdFactory({ 'ex-7' } as Supplier<String>)
            .state('s1')
            .transition('t', 's1', 's2', { t -> t.preCondition(spel("#transition.executionId == 'ex-7'")) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then:
        result.success
        result.executionId == 'ex-7'
    }

    def 'an expression condition can read the transition it is evaluated against'() {
        given:
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition(spel("#transition.id == 't' and #transition.sourceStateId == 's1'")) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then: 'the read-only view is reachable through SpEL, which resolves against the runtime object'
        result.success
        entity.state == 's2'
    }

    def 'an expression condition cannot dispatch through the transition it is handed'() {
        given:
        def stepRuns = []
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .step('audit', { e, c, tr -> stepRuns << 'ran' } as Step)
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition(spel("#transition.run('audit') == null")) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then: 'there is no run method to find on the read-only view'
        !result.success
        result.error instanceof TransfluxConditionException
        result.error.cause instanceof TransfluxValidationException
        result.error.cause.message.startsWith('Failed to evaluate SpEL expression')
        stepRuns.isEmpty()
        entity.state == 's1'
    }

    def 'an expression condition cannot reach the resolved graph behind the view'() {
        given:
        def entity = new Entity('s1')
        def sm = build({ d -> d
            .state('s1')
            .transition('t', 's1', 's2', { t -> t
                .preCondition(spel('#transition.boundAction == null')) })
            .state('s2') })

        when:
        def result = sm.entity(entity).transitionTo('s2')

        then: 'the view copies strings only, so there is no bound transition to walk into'
        !result.success
        result.error instanceof TransfluxConditionException
        result.error.cause instanceof TransfluxValidationException
        result.error.cause.message.startsWith('Failed to evaluate SpEL expression')
        entity.state == 's1'
    }

    private static Transition topologyView(Consumer cfg = { t -> }) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', TestContext, cfg)
            .state('s2')
        def sm = ((StateMachineImpl<Entity>) smd.build()).snapshot()
        return TransitionImpl.of(sm.getTransition('t'))
    }

    private static StateMachine<Entity> build(Consumer<StateMachineDef<Entity>> cfg) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        cfg.accept(builder)
        return smd.build()
    }

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }
}
