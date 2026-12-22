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
import org.transflux.core.action.ActionListener
import org.transflux.core.action.BranchDef
import org.transflux.core.action.ChoiceDef
import org.transflux.core.action.Compensation
import org.transflux.core.action.OperationDef
import org.transflux.core.action.Step
import org.transflux.core.action.StepDef
import org.transflux.core.condition.Condition
import org.transflux.core.exception.TransfluxIterationLimitException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.AsyncActionsDef
import org.transflux.core.transition.Transition
import spock.lang.Specification

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.BiConsumer
import java.util.function.BiFunction
import java.util.function.BiPredicate
import java.util.function.Consumer
import java.util.function.Predicate

import static org.transflux.core.condition.Expression.spel

/**
 * An action declared with {@code repeatWhile} runs again while its condition holds: each iteration
 * a full invocation, the context produced once for the whole loop, and the condition and the limit
 * the caller's.
 */
class StateMachineImplLoopSpec extends Specification {

    static class Entity {
        String state = 's1'
        int remaining
        List<String> trail = []

        Entity(int remaining) {
            this.remaining = remaining
        }
    }

    static class LoopCtx {
        int count
    }

    /** Records which entry it consumed, and rolls that one entry back. */
    static class Decrement implements Step<Entity, Object> {
        @Override
        void execute(Entity entity, Object context, Transition transition) {
            entity.trail << "d${entity.remaining}".toString()
            entity.remaining--
        }

        @Override
        Compensation<Entity, Object> getCompensation(Entity entity, Object context) {
            int captured = entity.remaining
            return { Entity e, c, f -> e.trail << "-d${captured}".toString() } as Compensation<Entity, Object>
        }
    }

    static final Predicate MORE = { Entity e -> e.remaining > 0 } as Predicate

    List<String> starts = []
    List<String> errors = []

    def 'a #form runs while its condition holds, recording its path once per iteration'() {
        given:
        def sm = build({ t -> declare.call(t) })
        def entity = new Entity(remaining)

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success()
        entity.trail == trail
        result.executedPath()*.toString() == executed

        where:
        form        | declare     | remaining || trail        | executed
        'step'      | LOOP_STEP   | 2         || ['d2', 'd1'] | ['drain', 'drain']
        'operation' | LOOP_OP     | 2         || ['d2', 'd1'] | ['drain', 'drain/d', 'drain', 'drain/d']
        'choice'    | LOOP_CHOICE | 2         || ['d2', 'd1'] | ['drain', 'drain/d', 'drain', 'drain/d']
    }

    def 'a #form whose condition fails at once runs nothing and records its path once'() {
        given:
        def sm = build({ t -> declare.call(t) })
        def entity = new Entity(0)

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then: 'the path says the loop was reached'
        result.success()
        result.executedPath()*.toString() == ['drain']

        and: 'nothing ran, so nothing is notified and nothing is rolled back'
        entity.trail.isEmpty()
        starts.isEmpty()

        where:
        form        | declare
        'step'      | LOOP_STEP
        'operation' | LOOP_OP
        'choice'    | LOOP_CHOICE
    }

    def 'every iteration notifies its listeners'() {
        given:
        def sm = build(LOOP_STEP)

        when:
        sm.entity(new Entity(3)).transitionTo('s2', new TestContext())

        then:
        starts == ['drain', 'drain', 'drain']
    }

    def 'a loop condition is declared as a #form'() {
        given:
        def smd = machine()
        smd.condition('more', MORE)
        smd.state('s1').state('s2').transition('t', 's1', 's2', TestContext, { t ->
            t.step('drain', { StepDef s -> condition.call(s.using(new Decrement())) } as Consumer)
        } as Consumer)
        def entity = new Entity(2)

        when:
        def result = smd.build().entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success()
        entity.trail == ['d2', 'd1']

        where:
        form                 | condition
        'reference'          | { s -> s.repeatWhile('more') }
        'id-less expression' | { s -> s.repeatWhile(spel('remaining > 0')) }
        'expression'         | { s -> s.repeatWhile('more-expr', spel('remaining > 0')) }
        'condition'          | { s -> s.repeatWhile('more-cond', { Entity e, c, tr -> e.remaining > 0 } as Condition) }
        'bi-predicate'       | { s -> s.repeatWhile('more-bi', { Entity e, c -> e.remaining > 0 } as BiPredicate) }
        'predicate'          | { s -> s.repeatWhile('more-mono', MORE) }
    }

    def 'a mapped context is produced once before the loop and written back once after it'() {
        given:
        int mapped = 0
        int written = 0
        def smd = machine()
        smd.step('count', LoopCtx, { StepDef s -> s
            .using({ e, LoopCtx c, tr -> c.count++ } as Step)
            .repeatWhile('under-three', { e, LoopCtx c -> c.count < 3 } as BiPredicate)
        } as Consumer)
        smd.state('s1').state('s2').transition('t', 's1', 's2', TestContext, { t ->
            t.run('count',
                  { e, TestContext c -> mapped++; new LoopCtx(count: start) } as BiFunction,
                  { TestContext c, LoopCtx r -> written++; c.counter = r.count } as BiConsumer)
        } as Consumer)
        def context = new TestContext()

        when:
        def result = smd.build().entity(new Entity(0)).transitionTo('s2', context)

        then:
        result.success()
        mapped == 1
        written == 1
        context.counter == counter
        result.executedPath().size() == recorded

        where:
        start || counter | recorded
        0     || 3       | 3
        5     || 5       | 1
    }

    def 'a limit lets the loop run that many iterations'() {
        given:
        def sm = build({ t -> t.step('drain', { StepDef s -> s
            .using(new Decrement()).repeatWhile('more', MORE).withMaxIterations(3) } as Consumer) })
        def entity = new Entity(3)

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.success()
        entity.trail == ['d3', 'd2', 'd1']
    }

    def 'a loop whose condition still holds past its limit fails, and every iteration is rolled back, last first'() {
        given:
        def sm = build({ t -> t.step('drain', { StepDef s -> s
            .using(new Decrement()).repeatWhile('more', MORE).withMaxIterations(3) } as Consumer) })
        def entity = new Entity(5)

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        !result.success()
        def error = result.error() as TransfluxIterationLimitException
        error.actionPath.toString() == 'drain'
        error.limit == 3
        error.message == "Action 'drain' ran its limit of 3 iterations and its loop condition still holds"
        entity.trail == ['d5', 'd4', 'd3', '-d3', '-d4', '-d5']
        result.compensatedPath()*.toString() == ['drain', 'drain', 'drain']
        entity.state == 's1'
    }

    def 'a failing iteration fails the transition at once, rolling back the iterations before it'() {
        given:
        def sm = build({ t -> t.step('drain', { StepDef s -> s
            .using({ Entity e, c, tr ->
                if (e.remaining == 1) {
                    throw new IllegalStateException('stuck')
                }
                new Decrement().execute(e, c, tr)
            } as Step)
            .withCompensation({ Entity e, c, f -> e.trail << 'undo' } as Compensation)
            .repeatWhile('more', MORE) } as Consumer) })
        def entity = new Entity(3)

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.error() instanceof IllegalStateException
        entity.trail == ['d3', 'd2', 'undo', 'undo', 'undo']
    }

    def 'the limit is the enclosing action failure, which a route tells apart by type'() {
        given:
        def sm = build({ t -> t.operation('outer', { OperationDef op -> op
            .forException(TransfluxIterationLimitException, { Entity e, c, f -> e.trail << "limit:${f.limit}".toString() } as Compensation)
            .withCompensation({ Entity e, c, f -> e.trail << 'other' } as Compensation)
            .step('drain', { StepDef s -> s.using({ e, c, tr -> } as Step).repeatWhile('more', MORE).withMaxIterations(2) } as Consumer)
        } as Consumer) })
        def entity = new Entity(1)

        when:
        def result = sm.entity(entity).transitionTo('s2', new TestContext())

        then:
        result.error() instanceof TransfluxIterationLimitException
        entity.trail == ['limit:2']

        and: 'every iteration completed, so only the operation reports the error'
        errors == ['outer']
    }

    def 'a loop condition that throws fails the enclosing action, not the looping one'() {
        given:
        def sm = build({ t -> t.operation('outer', { OperationDef op -> op
            .step('drain', { StepDef s -> s.using(new Decrement())
                .repeatWhile('boom', { Entity e -> throw new IllegalStateException('no') } as Predicate) } as Consumer)
        } as Consumer) })

        when:
        def result = sm.entity(new Entity(2)).transitionTo('s2', new TestContext())

        then:
        result.error() instanceof IllegalStateException
        starts == ['outer']
        errors == ['outer']
    }

    def 'a registered looping action loops at every call site'() {
        given:
        def smd = machine()
        smd.step('drain', { StepDef s -> s.using(new Decrement()).repeatWhile('more', MORE) } as Consumer)
        smd.state('s1').state('s2').transition('t', 's1', 's2', TestContext, { t ->
            t.run('drain').run('drain')
        } as Consumer)
        def entity = new Entity(2)

        when:
        def result = smd.build().entity(entity).transitionTo('s2', new TestContext())

        then: 'the second call site finds nothing left, and still records that it was reached'
        entity.trail == ['d2', 'd1']
        result.executedPath()*.toString() == ['drain', 'drain', 'drain']
    }

    def 'an async action loops on the worker, a limit hit failing that action alone'() {
        given:
        ExecutorService executor = Executors.newSingleThreadExecutor()
        def smd = machine().withAsyncExecutor(executor)
        smd.state('s1').state('s2').transition('t', 's1', 's2', TestContext, { t ->
            t.asyncActions({ AsyncActionsDef tail -> tail
                .step('capped', { StepDef s -> s.using(new Decrement()).repeatWhile('more', MORE).withMaxIterations(1) } as Consumer)
                .step('drain', { StepDef s -> s.using(new Decrement()).repeatWhile('more', MORE) } as Consumer)
            } as Consumer)
        } as Consumer)
        def entity = new Entity(3)

        when:
        def result = smd.build().entity(entity).transitionTo('s2', new TestContext())
        executor.submit({ } as Runnable).get(5, TimeUnit.SECONDS)

        then: 'the capped action is rolled back, and the next one still runs'
        result.success()
        entity.trail == ['d3', '-d3', 'd2', 'd1']

        cleanup:
        executor.shutdownNow()
    }

    static final Closure LOOP_STEP = { t ->
        t.step('drain', { StepDef s -> s.using(new Decrement()).repeatWhile('more', MORE) } as Consumer)
    }

    static final Closure LOOP_OP = { t ->
        t.operation('drain', { OperationDef op -> op.repeatWhile('more', MORE).step('d', new Decrement()) } as Consumer)
    }

    static final Closure LOOP_CHOICE = { t ->
        t.choice('drain', { ChoiceDef c -> c
            .repeatWhile('more', MORE)
            .branch('b', { BranchDef b -> b.condition('always', { Entity e -> true } as Predicate)
                .step('d', new Decrement()) } as Consumer)
        } as Consumer)
    }

    private StateMachineDef<Entity> machine() {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
            .onAnyActionStart('starts', { e, c, x -> starts << x.path().toString() } as ActionListener)
            .onAnyActionError('errors', { e, c, x -> errors << x.path().toString() } as ActionListener)
        return smd
    }

    private StateMachine<Entity> build(Closure transition) {
        def smd = machine()
        smd.state('s1').state('s2').transition('t', 's1', 's2', TestContext, { t -> transition.call(t) } as Consumer)
        return smd.build()
    }
}
