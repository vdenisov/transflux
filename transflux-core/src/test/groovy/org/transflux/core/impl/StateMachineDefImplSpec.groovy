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
import org.transflux.core.action.BranchDef
import org.transflux.core.action.ChoiceDef
import org.transflux.core.action.OperationDef
import org.transflux.core.action.Step
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

import static org.transflux.core.TestStateEnum.ACTIVE
import static org.transflux.core.TestStateEnum.EXPIRED
import static org.transflux.core.TestStateEnum.TRIAL
import static org.transflux.core.condition.Expression.spel

class StateMachineDefImplSpec extends Specification {

    def "getTransition by id should return correct transition definition"() {
        given:
        def smd = Transflux.defineStateMachine(Object)
        smd.state(TRIAL.id)
            .transition("trial-to-active", TRIAL.id, ACTIVE.id, {})
        smd.state(ACTIVE.id)

        expect:
        smd.getTransition("trial-to-active").with {
            id == "trial-to-active"
                && sourceStateIds == [TRIAL.id] && targetStateId == ACTIVE.id
        }
    }

    def "getTransition by id should error when transition not found"() {
        given:
        def smd = Transflux.defineStateMachine(Object)
        smd.state(TRIAL.id)
            .transition("trial-to-active", TRIAL.id, ACTIVE.id, {})
        smd.state(ACTIVE.id)

        when:
        smd.getTransition("NOPE")

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Transition 'NOPE' not found"
    }

    def "transition id must be unique"() {
        given:
        def smd = Transflux.defineStateMachine(Object)
        smd.state(TRIAL.id)
            .transition("DUP", TRIAL.id, ACTIVE.id, {})

        when:
        smd.state(ACTIVE.id)
            .transition("DUP", ACTIVE.id, EXPIRED.id, {})

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Transition ID DUP already defined"
    }

    @Unroll
    def "a #kind whose configurer throws is not registered, so a corrected retry under its id succeeds"() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl

        when:
        declare.call(smd, { throw new IllegalStateException('bad configurer') })

        then:
        thrown(IllegalStateException)
        registered.call(smd).isEmpty()

        when:
        declare.call(smd, { })

        then:
        registered.call(smd).keySet() == ['x'] as Set

        where:
        kind         | declare                                          || registered
        'state'      | { d, cfg -> d.state('x', cfg) }                  || { d -> d.getStates() }
        'transition' | { d, cfg -> d.transition('x', 'a', 'b', cfg) }   || { d -> d.getTransitionsById() }
    }

    @Unroll
    def "a #kind declared again from inside its own configurer is refused"() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl

        when:
        declare.call(smd, { declare.call(smd, { }) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == message

        where:
        kind         | declare                                          || message
        'state'      | { d, cfg -> d.state('x', cfg) }                  || 'State ID x already defined'
        'transition' | { d, cfg -> d.transition('x', 'a', 'b', cfg) }   || 'Transition ID x already defined'
    }

    @Unroll
    def "#method should override previous value"() {
        given:
        def smd = Transflux.defineStateMachine(Object)

        when:
        smd."$method"(firstValue)."$method"(secondValue)

        then:
        smd."$getter"() == expectedValue

        where:
        method            | getter           | firstValue | secondValue | expectedValue
        'withId'          | 'getId'          | 'i1'       | 'i2'        | 'i2'
        'withVersion'     | 'getVersion'     | 'v1'       | 'v2'        | 'v2'
    }

    def "withStateResolver should reject null"() {
        given:
        def smd = Transflux.defineStateMachine(Object)

        when:
        smd.withStateResolver(null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'State resolver cannot be null'
    }

    def "withStateResolver should override previous state resolver"() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl
        def r1 = { o -> 'A' } as StateResolver<Object>
        def r2 = { o -> 'B' } as StateResolver<Object>

        when:
        smd.withStateResolver(r1).withStateResolver(r2)

        then:
        smd.getStateResolver().resolveState(new Object()) == 'B'
    }

    def "withStateApplier should reject null"() {
        given:
        def smd = Transflux.defineStateMachine(Object)

        when:
        smd.withStateApplier(null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'State applier cannot be null'
    }

    def "withStateApplier should override previous state applier"() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl
        def captured = []
        def a1 = { e, s -> captured << ('a1:' + s) } as StateApplier<Object>
        def a2 = { e, s -> captured << ('a2:' + s) } as StateApplier<Object>

        when:
        smd.withStateApplier(a1).withStateApplier(a2)
        smd.getStateApplier().applyState(new Object(), 'X')

        then:
        captured == ['a2:X']
    }

    def "state applier should propagate to built state machine"() {
        given:
        def entity = [state: 'a']
        def machine = Transflux.defineStateMachine(Map)
            .withStateResolver({ e -> e.state } as StateResolver<Map>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Map>)
            .state('a').state('b')
            .transition('t', 'a', 'b', {})
            .build()

        when:
        def result = machine.entity(entity).transitionTo('b')

        then:
        result.success()
        entity.state == 'b'
    }

    def "a machine built without a state applier commits without writing the state"() {
        given:
        def entity = [state: 'a']
        def machine = Transflux.defineStateMachine(Map)
            .withStateResolver({ e -> e.state } as StateResolver<Map>)
            .state('a').state('b')
            .transition('t', 'a', 'b', {})
            .build()

        when:
        def result = machine.entity(entity).transitionTo('b')

        then:
        result.success()
        entity.state == 'a'
    }

    def "state should reject duplicate state ID"() {
        given:
        def smd = Transflux.defineStateMachine(Object)
        smd.state('S1')

        when:
        smd.state('S1')

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'State ID S1 already defined'
    }

    def "build should return StateMachine instance"() {
        given:
        def smd = Transflux.defineStateMachine(Object)
        smd.state('S1')

        when:
        def machine = smd.build()

        then:
        machine != null
    }

    def "one definition builds on several threads at once, each machine with its own members"() {
        given: 'an operation and a choice, whose members each build installs on an executor of its own'
        def smd = Transflux.defineStateMachine(List)
            .withStateResolver({ e -> TRIAL.id } as StateResolver<List>)
            .step('a', { e, c, t -> e << 'a' } as Step)
            .operation('wrap', { OperationDef<List, Object> op ->
                op.run('a').choice('route', { ChoiceDef<List, Object> ch ->
                    ch.branch('only', { BranchDef<List, Object> b ->
                        b.condition(spel('true')).step('b', { e, c, t -> e << 'b' } as Step)
                    })
                })
            })
            .state(TRIAL.id)
            .state(ACTIVE.id)
            .transition('t1', TRIAL.id, ACTIVE.id, { t -> t.run('wrap') })
        def threads = 8
        def start = new CountDownLatch(1)
        def pool = Executors.newFixedThreadPool(threads)

        when:
        def futures = (1..threads).collect { pool.submit({ start.await(); smd.build() } as Callable) }
        start.countDown()
        def machines = futures*.get(10, TimeUnit.SECONDS)

        then: 'every machine runs the whole body'
        machines.every { sm ->
            def trail = []
            sm.entity(trail).transitionTo(ACTIVE.id).success && trail == ['a', 'b']
        }

        cleanup:
        pool?.shutdownNow()
    }

    def "getters should return correct values"() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl
        smd.withVersion('1')
        smd.state('S1')

        expect:
        smd.getStates().keySet() == ['S1'] as Set
        smd.getTransitionsById().isEmpty()
        smd.getVersion() == '1'
    }

    @Unroll
    def "newTransition should validate arguments: #scenario"() {
        given:
        def smd = Transflux.defineStateMachine(Object) as StateMachineDefImpl

        when:
        smd.newTransition([sourceStateId], targetStateId, transitionId, Object)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == expectedMessage

        where:
        scenario               | sourceStateId | targetStateId | transitionId | expectedMessage
        'null source state ID' | null          | 'T'           | 'X'          | 'Source state ID cannot be null or blank'
        'null target state ID' | 'S'           | null          | 'X'          | 'Target state ID cannot be null or blank'
        'null transition ID'   | 'S'           | 'T'           | null         | 'Transition ID cannot be null or blank'
    }

    def "defineStateMachine should reject a null entity type"() {
        when:
        Transflux.defineStateMachine(null)

        then:
        def e = thrown(TransfluxValidationException)
        e.message == 'Entity type cannot be null'
    }

    def "step(id, Class, Consumer) registers an SM-level operation invokable by id"() {
        given:
        def ran = []
        def captured = null
        def smd = Transflux.defineStateMachine(Object)
            .withStateResolver({ e -> TRIAL.id } as StateResolver<Object>)
        smd.step('op', Object, { d ->
            captured = d
            d.using({ e, c, t -> ran << 'op' } as Step)
        })
        smd.state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, { t ->
                t.operation('wrap', { c -> c.run('op') })
            })
        smd.state(ACTIVE.id)
        def sm = smd.build()

        when:
        def result = sm.entity(new Object()).transitionTo(ACTIVE.id)

        then: 'the SM-level operation runs through the composite reference'
        result.success
        ran == ['op']

        and: 'the id lives on the def'
        captured.getId() == 'op'
    }

    def "step(id, Class, Consumer) rejects post-configurer mutation of the captured def"() {
        given:
        def captured = null
        def smd = Transflux.defineStateMachine(Object)
        smd.step('op', Object, { d -> captured = d; d.using({ e, c, t -> } as Step) })

        when:
        captured.using({ e, c, t -> } as Step)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains("step 'op'")
        e.message.contains('after its configurer has returned')
    }





}
