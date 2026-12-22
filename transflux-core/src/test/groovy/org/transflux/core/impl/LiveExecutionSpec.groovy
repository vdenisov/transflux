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

import org.transflux.core.TestContext
import org.transflux.core.Transflux
import org.transflux.core.action.Compensation
import org.transflux.core.action.Step
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.ActionPath
import spock.lang.Specification

import static org.transflux.core.TestStateEnum.ACTIVE
import static org.transflux.core.TestStateEnum.TRIAL

class LiveExecutionSpec extends Specification {

    static class TestEntity {
        String state
        List<String> trail = []
    }

    def "runAction hands a step the read-only transition, never the execution"() {
        given:
        def handed = []
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
            .step('probe', { e, c, tr -> handed << tr } as Step)
        smd.state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, {})
        smd.state(ACTIVE.id)

        def sm = ((StateMachineImpl) smd.build()).snapshot()
        def execution = new LiveExecution<TestEntity, TestContext>(
            sm.notifier, sm.transitions['t1'], new TestEntity(state: 'TRIAL'), new TestContext())

        when:
        execution.runAction(sm.getBoundAction('probe'), execution.context, null)

        then:
        handed.size() == 1
        handed[0].is(execution.asReadOnly())
        handed[0] instanceof TransitionImpl
        execution.executedPath*.toString() == ['probe']
    }

    def "pushCompensation should record the context the compensated action ran against"() {
        given:
        def sm = ((StateMachineImpl) viewHostStateMachine()).snapshot()
        def ctx = new TestContext('parent')
        def childCtx = new TestContext('child')
        def execution = new LiveExecution<TestEntity, TestContext>(
            sm.notifier, sm.transitions['t1'], new TestEntity(state: 'TRIAL'), ctx)

        when:
        execution.pushCompensation(ActionPath.of('s1'),
                                   BoundCompensationRouter.always({ e, c, f -> } as Compensation), childCtx)

        then:
        def drained = execution.drainCompensationsLifo()
        drained.size() == 1
        drained[0].context().is(childCtx)
        drained[0].path().toString() == 's1'
    }

    def "pushCompensation should ignore a null router"() {
        given:
        def sm = ((StateMachineImpl) viewHostStateMachine()).snapshot()
        def execution = new LiveExecution<TestEntity, TestContext>(
            sm.notifier, sm.transitions['t1'], new TestEntity(state: 'TRIAL'), new TestContext())

        when:
        execution.pushCompensation(ActionPath.of('s1'), null, new TestContext())

        then:
        execution.drainCompensationsLifo().isEmpty()
    }

    private static viewHostStateMachine() {
        def smd = Transflux.defineStateMachine(TestEntity)
            .withStateResolver({ e -> e.state } as StateResolver<TestEntity>)
        smd.state(TRIAL.id)
            .transition('t1', TRIAL.id, ACTIVE.id, {})
        smd.state(ACTIVE.id)
        return smd.build()
    }
}
