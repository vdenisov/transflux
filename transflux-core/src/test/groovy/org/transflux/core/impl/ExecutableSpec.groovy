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
import org.transflux.core.action.NoMatchBehavior
import org.transflux.core.action.Step
import org.transflux.core.state.StateResolver
import spock.lang.Specification

import static org.transflux.core.condition.Expression.spel

/**
 * The bound tree a snapshot runs can be walked from a transition's body down: each executor exposes
 * the children it runs, and each member says whether it names a registration or was declared in place.
 */
class ExecutableSpec extends Specification {

    static class Entity {
        String state
    }

    def 'a transition body walks down to every member, branch and default branch'() {
        given:
        def step = { e, c, t -> } as Step
        def machine = Transflux.defineStateMachine(Entity)
            .withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .step('registered', step)
            .state('a').state('b')
            .transition('t', 'a', 'b', { t -> t
                .run('registered')
                .operation('op', { op -> op.step('inner', step) })
                .choice('ch', { ch -> ch
                    .branch('first', { b -> b.condition(spel('true')).run('registered') })
                    .defaultBranch({ d -> d.step('fallback', step) })
                    .withNoMatchBehavior(NoMatchBehavior.ERROR) })
            })
            .build() as StateMachineImpl<Entity>

        when:
        def body = machine.snapshot().transitions['t'].boundAction().action() as CompositeOperationExecutor
        def members = body.members()

        then: 'the body lists its members in order, each marked as a reference or a declaration'
        members*.action()*.id() == ['registered', 'op', 'ch']
        members*.reference() == [true, false, false]

        and: 'an operation exposes its members'
        def op = members[1].action().action() as CompositeOperationExecutor
        op.members()*.action()*.id() == ['inner']
        op.members()*.reference() == [false]

        and: 'a choice exposes its branches, its default branch and its no-match behaviour'
        def choice = members[2].action().action() as ChoiceBranchExecutor
        choice.branches().size() == 1
        choice.branches()[0].members()*.reference() == [true]
        choice.defaultMembers()*.action()*.id() == ['fallback']
        choice.noMatchBehavior() == NoMatchBehavior.ERROR
    }
}
