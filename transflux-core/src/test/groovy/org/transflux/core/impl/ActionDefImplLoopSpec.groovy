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
import org.transflux.core.TestContext
import org.transflux.core.action.OperationDef
import org.transflux.core.action.Step
import org.transflux.core.action.StepDef
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import spock.lang.Specification

import java.util.function.Consumer
import java.util.function.Predicate

/**
 * What a loop's declaration is refused for, at the declaring call or at build, and how its
 * condition's id is claimed.
 */
class ActionDefImplLoopSpec extends Specification {

    static class Entity {
        String state = 's1'
        int remaining
    }

    static class OtherCtx {
    }

    static final Step NOOP = { e, c, t -> } as Step
    static final Predicate NEVER = { e -> false } as Predicate

    def 'a limit below 1 is refused at the call'() {
        when:
        build({ t -> t.step('drain', { StepDef s -> s.using(NOOP).repeatWhile('never', NEVER).maxIterations(0) } as Consumer) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "Iteration limit on transition 't' > step 'drain' must be at least 1; got 0"
    }

    def 'a limit without a loop condition is refused at build'() {
        when:
        build({ t -> t.step('drain', { StepDef s -> s.using(NOOP).maxIterations(3) } as Consumer) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' > step 'drain' declares maxIterations but no repeatWhile condition;" +
            ' a limit guards a loop, so declare one or drop the limit'
    }

    def 'a loop condition referencing nothing registered is refused at build'() {
        when:
        build({ t -> t.operation('outer', { OperationDef op ->
            op.step('drain', { StepDef s -> s.using(NOOP).repeatWhile('nope') } as Consumer) } as Consumer) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message == "transition 't' > operation 'outer' > step 'drain' references loop condition 'nope'," +
            ' which is not a registered condition'
    }

    def 'a loop condition registered for another context is refused at build'() {
        when:
        build({ t -> t.step('drain', { StepDef s -> s.using(NOOP).repeatWhile('other') } as Consumer) },
              { smd -> smd.condition('other', OtherCtx, NEVER) })

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("Context type mismatch: transition 't' > step 'drain' (context ${TestContext.name})" +
            " references loop condition 'other' declared for context ${OtherCtx.name}")
    }

    def 'repeatWhile is refused once the configurer has returned'() {
        given:
        StepDef held = null
        build({ t -> t.step('drain', { StepDef s -> held = s.using(NOOP) } as Consumer) })

        when:
        held.repeatWhile('never', NEVER)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.startsWith("Cannot call 'repeatWhile' on step 'drain' after its configurer has returned")
    }

    def 'a second repeatWhile replaces the first'() {
        given:
        def entity = new Entity(remaining: 1)
        int runs = 0

        when:
        def sm = build({ t -> t.step('drain', { StepDef s -> s
            .using({ Entity e, c, tr -> runs++; e.remaining-- } as Step)
            .repeatWhile('never', NEVER)
            .repeatWhile('more', { Entity e -> e.remaining > 0 } as Predicate) } as Consumer) })
        sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        runs == 1
    }

    def 'a loop condition declared in place claims nothing, so it may share a registered id'() {
        given:
        def entity = new Entity(remaining: 2)

        when:
        def sm = build({ t -> t.step('drain', { StepDef s -> s
            .using({ Entity e, c, tr -> e.remaining-- } as Step)
            .repeatWhile('more', { Entity e -> e.remaining > 0 } as Predicate) } as Consumer) },
            { smd -> smd.condition('more', NEVER) })
        sm.entity(entity).transitionTo('s2', new TestContext())

        then: 'the in-place condition ran, not the registered one'
        entity.remaining == 0
    }

    def 'two in-place loops of one id derive different condition ids from their positions'() {
        given:
        def capture = LogCapture.start('org.transflux.execution.condition')
        def sm = build({ t -> t
            .operation('a', { OperationDef op ->
                op.step('drain', { StepDef s -> s.using(NOOP).repeatWhileExpression('remaining > 0') } as Consumer) } as Consumer)
            .operation('b', { OperationDef op ->
                op.step('drain', { StepDef s -> s.using(NOOP).repeatWhileExpression('remaining > 0') } as Consumer) } as Consumer) })

        when:
        sm.entity(new Entity(remaining: 0)).transitionTo('s2', new TestContext())

        then:
        def ids = capture.messages().findAll { it.contains('role=LOOP') }
            .collect { (it =~ /conditionId=([^,]+)/)[0][1] }
        ids.size() == 2
        ids.toSet().size() == 2

        cleanup:
        capture.stop()
    }

    private static def build(Closure transition, Closure registrations = { }) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        registrations.call(builder)
        builder.state('s1').state('s2')
            .transition('t', 's1', 's2', TestContext, { t -> transition.call(t) } as Consumer)
        return smd.build()
    }
}
