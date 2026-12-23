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
import org.transflux.core.action.Step
import org.transflux.core.state.StateResolver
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
        def probe = BoundAction.of('probe', { e, c, tr -> handed << tr } as Step)
        def sm = ((StateMachineImpl) viewHostStateMachine()).snapshot()
        def execution = new LiveExecution<TestEntity, TestContext>(
            sm.engine.notifier, sm.transitions['t1'], new TestEntity(state: 'TRIAL'), new TestContext(), 'ex-1')

        when:
        execution.runAction(probe, execution.context, null, null)

        then:
        handed.size() == 1
        handed[0].is(execution.asReadOnly())
        handed[0] instanceof TransitionImpl
        handed[0].executionId == 'ex-1'
        execution.executedPath*.toString() == ['probe']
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
