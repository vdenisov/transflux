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

import ch.qos.logback.classic.Level
import org.transflux.core.StateMachine
import org.transflux.core.StateMachineDef
import org.transflux.core.action.Compensation
import org.transflux.core.action.ContextMapper
import org.transflux.core.action.ForkableContext
import org.transflux.core.action.Step
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.AsyncActionsDef
import org.transflux.core.transition.Transition
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

/**
 * Which context an async action runs against, and who produced it: a call-site mapper first, then
 * the context's own fork, then the transition's reference.
 */
class StateMachineImplAsyncActionsContextSpec extends Specification {

    static final long WAIT_SECONDS = 5

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    static class ForkableCtx implements ForkableContext<ForkableCtx> {
        static final AtomicInteger FORKS = new AtomicInteger()
        static final ConcurrentLinkedQueue<String> FORK_THREADS = new ConcurrentLinkedQueue<>()

        @Override
        ForkableCtx fork() {
            FORKS.incrementAndGet()
            FORK_THREADS.add(Thread.currentThread().name)
            return new ForkableCtx()
        }
    }

    static class ThrowingCtx implements ForkableContext<ThrowingCtx> {
        @Override
        ThrowingCtx fork() {
            throw new IllegalStateException('cannot fork')
        }
    }

    static class NullForkCtx implements ForkableContext<NullForkCtx> {
        @Override
        NullForkCtx fork() {
            return null
        }
    }

    static class PlainCtx {
    }

    static class ChildCtx {
    }

    /** Real classes rather than coerced closures, which would implement mapFrom as well. */
    static class ToChild implements ContextMapper<Object, Object> {
        @Override
        Object mapTo(Object parent) { return new ChildCtx() }
    }

    static class NullMapper implements ContextMapper<Object, Object> {
        @Override
        Object mapTo(Object parent) { return null }
    }

    static class WrongMapper implements ContextMapper<Object, Object> {
        @Override
        Object mapTo(Object parent) { return new PlainCtx() }
    }

    static class ThrowingMapper implements ContextMapper<Object, Object> {
        @Override
        Object mapTo(Object parent) { throw new IllegalStateException('cannot project') }
    }

    ExecutorService executor
    StateMachine<Entity> sm
    ConcurrentLinkedQueue<Object> seen
    LogCapture capture

    def setup() {
        executor = Executors.newSingleThreadExecutor()
        seen = new ConcurrentLinkedQueue<Object>()
        ForkableCtx.FORKS.set(0)
        ForkableCtx.FORK_THREADS.clear()
    }

    def cleanup() {
        capture?.stop()
        sm?.close()
        executor.shutdownNow()
    }

    def 'fork is called once per async action, on the submitting thread'() {
        given:
        sm = build(ForkableCtx, { AsyncActionsDef tail -> tail.run('one').run('two') })
        def parent = new ForkableCtx()

        when:
        sm.entity(new Entity('s1')).transitionTo('s2', parent)
        settle()

        then: 'each action got a copy of its own'
        ForkableCtx.FORKS.get() == 2
        seen.size() == 2
        seen.every { !it.is(parent) }
        !seen.toList()[0].is(seen.toList()[1])

        and: 'made before the transition returned, on its thread'
        ForkableCtx.FORK_THREADS.every { it == Thread.currentThread().name }
    }

    def 'a call-site mapper wins over a forkable context'() {
        given:
        sm = build(ForkableCtx, { AsyncActionsDef tail -> tail.run('one', new ToChild()) })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2', new ForkableCtx())
        settle()

        then:
        seen.peek() instanceof ChildCtx
        ForkableCtx.FORKS.get() == 0
    }

    def 'without a mapper or a forkable context an async action shares the reference'() {
        given:
        sm = build(PlainCtx, { AsyncActionsDef tail -> tail.run('one') })
        def parent = new PlainCtx()

        when:
        sm.entity(new Entity('s1')).transitionTo('s2', parent)
        settle()

        then:
        seen.peek().is(parent)
    }

    @Unroll
    def 'a mapper which #problem leaves that async action unstarted, and the next one starts'() {
        given:
        capture = LogCapture.start('org.transflux.execution.async')
        sm = build(PlainCtx, { AsyncActionsDef tail -> tail.run('typed', mapper).run('two') })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2', new PlainCtx())
        settle()

        then: 'the transition has committed, so the failure is contained'
        result.success
        seen.size() == 1
        seen.peek() instanceof PlainCtx
        capture.messagesAtOrAbove(Level.WARN) == ["Async action not started, path=typed, errorType=$errorType".toString()]

        where:
        problem                     | mapper               || errorType
        'throws'                    | new ThrowingMapper() || 'java.lang.IllegalStateException'
        'produces null'             | new NullMapper()     || 'org.transflux.core.exception.TransfluxContextException'
        'produces the wrong type'   | new WrongMapper()    || 'org.transflux.core.exception.TransfluxContextException'
    }

    def 'a fork which throws starts no async action, and the transition still succeeds'() {
        given:
        capture = LogCapture.start('org.transflux.execution.async')
        sm = build(ThrowingCtx, { AsyncActionsDef tail -> tail.run('one').run('two') })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2', new ThrowingCtx())
        settle()

        then:
        result.success
        seen.isEmpty()
        capture.messagesAtOrAbove(Level.WARN).size() == 2
    }

    def 'a fork which returns null starts no async action, rather than running one without a context'() {
        given:
        capture = LogCapture.start('org.transflux.execution.async')
        sm = build(NullForkCtx, { AsyncActionsDef tail -> tail.run('one').run('two') })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2', new NullForkCtx())
        settle()

        then:
        result.success
        seen.isEmpty()
        capture.messagesAtOrAbove(Level.WARN) == [
            'Async action not started, path=one, errorType=org.transflux.core.exception.TransfluxContextException',
            'Async action not started, path=two, errorType=org.transflux.core.exception.TransfluxContextException']
    }

    def 'a compensation inside an async action receives that action\'s context'() {
        given:
        def failing = new Step<Entity, Object>() {
            @Override
            void execute(Entity entity, Object context, Transition transition) {
                throw new IllegalStateException('async failed')
            }

            @Override
            Compensation<Entity, Object> getCompensation(Entity entity, Object context) {
                return { e, ctx, f -> seen.add(ctx) } as Compensation
            }
        }
        sm = build(ForkableCtx, { AsyncActionsDef tail -> tail.step('failing', failing) })
        def parent = new ForkableCtx()

        when:
        sm.entity(new Entity('s1')).transitionTo('s2', parent)
        settle()

        then:
        seen.size() == 1
        seen.peek() instanceof ForkableCtx
        !seen.peek().is(parent)
    }

    /** Waits until everything submitted to the single worker so far has run. */
    private void settle() {
        executor.submit({ } as Runnable).get(WAIT_SECONDS, TimeUnit.SECONDS)
    }

    private StateMachine<Entity> build(Class ctxType, Closure asyncActions) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
            .withAsyncExecutor(executor)
            .step('one', { e, c, t -> seen.add(c) } as Step)
            .step('two', { e, c, t -> seen.add(c) } as Step)
            .step('typed', ChildCtx, { e, c, t -> seen.add(c) } as Step)
        builder.state('s1')
            .transition('t', 's1', 's2', ctxType, { t ->
                t.asyncActions({ AsyncActionsDef tail -> asyncActions.call(tail) } as Consumer)
            } as Consumer)
        builder.state('s2')
        return smd.build()
    }
}
