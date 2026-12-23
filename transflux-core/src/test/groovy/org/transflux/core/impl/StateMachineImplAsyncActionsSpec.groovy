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
import org.transflux.core.action.ActionListener
import org.transflux.core.action.ChoiceDef
import org.transflux.core.action.Compensation
import org.transflux.core.action.ContextMapper
import org.transflux.core.action.OperationDef
import org.transflux.core.action.Step
import org.transflux.core.action.StepDef
import org.transflux.core.exception.TransfluxReentrancyException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateListener
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.AsyncActionsDef
import org.transflux.core.transition.TransitionListener
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import java.util.function.Predicate

/**
 * A transition's async actions: when they start, how they run, and what their failure reaches.
 */
class StateMachineImplAsyncActionsSpec extends Specification {

    static final long WAIT_SECONDS = 5

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    static class ChildCtx {
    }

    static class TimeoutException extends RuntimeException {
        TimeoutException(String message) {
            super(message)
        }
    }

    static class ToChild implements ContextMapper<Object, Object, ChildCtx> {
        @Override
        ChildCtx mapTo(Object entity, Object parent) { return new ChildCtx() }
    }

    ExecutorService executor
    StateMachine<Entity> sm
    StateMachine<Entity> other
    ConcurrentLinkedQueue<String> trail
    LogCapture capture

    def setup() {
        executor = Executors.newSingleThreadExecutor()
        trail = new ConcurrentLinkedQueue<String>()
    }

    def cleanup() {
        capture?.stop()
        sm?.close()
        other?.close()
        executor.shutdownNow()
    }

    def 'async actions run on another thread, in declaration order'() {
        given:
        def threads = new ConcurrentLinkedQueue<String>()
        sm = build({ AsyncActionsDef tail ->
            tail.step('first', { e, c, t -> trail.add('first'); threads.add(Thread.currentThread().name) } as Step)
                .step('second', { e, c, t -> trail.add('second'); threads.add(Thread.currentThread().name) } as Step)
        })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        result.success
        trail.toList() == ['first', 'second']
        threads.every { it != Thread.currentThread().name }
    }

    def 'the transition returns without waiting for its async actions'() {
        given:
        def release = new CountDownLatch(1)
        def done = new CountDownLatch(1)
        sm = build({ AsyncActionsDef tail ->
            tail.step('slow', { e, c, t ->
                release.await(WAIT_SECONDS, TimeUnit.SECONDS)
                done.countDown()
            } as Step)
        })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then: 'the caller has its result while the async action is still held'
        result.success
        done.count == 1

        cleanup:
        release.countDown()
        done.await(WAIT_SECONDS, TimeUnit.SECONDS)
    }

    def 'async actions start once the state is applied and every synchronous listener has run'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s; trail.add('applied') } as StateApplier<Entity>)
            .withAsyncExecutor(executor)
            .state('s1', { s -> s.onExit('exit', { e, c, ch -> trail.add('exit') } as StateListener) } as Consumer)
            .transition('t', 's1', 's2', { t ->
                t.step('body', { e, c, tr -> trail.add('body') } as Step)
                    .onComplete('complete', { e, c, x -> trail.add('complete') } as TransitionListener)
                    .asyncActions({ AsyncActionsDef tail ->
                        tail.step('async', { e, c, tr -> trail.add('async') } as Step)
                    } as Consumer)
            } as Consumer)
            .state('s2', { s -> s.onEntry('entry', { e, c, ch -> trail.add('entry') } as StateListener) } as Consumer)
        sm = smd.build()

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        trail.toList() == ['body', 'applied', 'complete', 'exit', 'entry', 'async']
    }

    @Unroll
    def 'a transition which fails at #stage starts none of its async actions'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier(applier as StateApplier<Entity>)
            .withAsyncExecutor(executor)
            .state('s1')
            .transition('t', 's1', 's2', { t ->
                body.call(t)
                t.asyncActions({ AsyncActionsDef tail ->
                    tail.step('async', { e, c, tr -> trail.add('async') } as Step)
                } as Consumer)
            } as Consumer)
            .state('s2')
        sm = smd.build()

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        !result.success
        trail.isEmpty()

        where:
        stage            | body                                                                                       | applier
        'pre-condition'  | { t -> t.preCondition('never', { e -> false } as Predicate) }                              | { e, s -> e.state = s }
        'the body'       | { t -> t.step('boom', { e, c, tr -> throw new IllegalStateException('body') } as Step) }   | { e, s -> e.state = s }
        'post-condition' | { t -> t.postCondition('never', { e -> false } as Predicate) }                             | { e, s -> e.state = s }
        'the applier'    | { t -> }                                                                                   | { e, s -> throw new IllegalStateException('applier') }
    }

    def 'async actions appear on neither path of the result'() {
        given:
        sm = build({ AsyncActionsDef tail -> tail.step('async', { e, c, t -> } as Step) },
                   { t -> t.step('sync', { e, c, tr -> } as Step) })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        result.executedPath*.toString() == ['sync']
        result.compensatedPath.isEmpty()
    }

    def 'a failing async action rolls back its own work, last in first out, and the next one still runs'() {
        given:
        def failures = new ConcurrentLinkedQueue<String>()
        capture = LogCapture.start('org.transflux.execution.async')
        sm = build({ AsyncActionsDef tail ->
            tail.operation('group', { OperationDef<Entity, Object> op ->
                op.step('first', { StepDef<Entity, Object> s ->
                    s.using({ e, c, t -> trail.add('first') } as Step)
                     .withCompensation({ e, c, f -> trail.add('-first'); failures.add(f.message) } as Compensation)
                } as Consumer)
                  .step('second', { StepDef<Entity, Object> s ->
                      s.using({ e, c, t -> trail.add('second') } as Step)
                       .withCompensation({ e, c, f -> trail.add('-second') } as Compensation)
                  } as Consumer)
                  .step('boom', { e, c, t -> throw new IllegalStateException('async failed') } as Step)
            } as Consumer)
                .step('after', { e, c, t -> trail.add('after') } as Step)
        })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        result.success
        trail.toList() == ['first', 'second', '-second', '-first', 'after']
        failures.toList() == ['async failed']
        capture.messagesAtOrAbove(Level.WARN) ==
            ['Async action failed, path=group, errorType=java.lang.IllegalStateException']
    }

    def 'a compensation which throws in an async action\'s drain is logged, having no result to reach'() {
        given:
        capture = LogCapture.start('org.transflux.execution.compensation')
        sm = build({ AsyncActionsDef tail ->
            tail.step('undoable', { StepDef<Entity, Object> s ->
                s.using({ e, c, t -> throw new IllegalStateException('async failed') } as Step)
                 .withCompensation({ e, c, f -> throw new UnsupportedOperationException('undo failed') } as Compensation)
            } as Consumer)
        })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        result.success
        capture.messagesAtOrAbove(Level.WARN) ==
            ['Compensation threw, actionPath=undoable, errorType=java.lang.UnsupportedOperationException']
    }

    def 'a non-fatal Error is contained as an exception is'() {
        given:
        sm = build({ AsyncActionsDef tail ->
            tail.step('asserts', { StepDef<Entity, Object> s ->
                s.using({ e, c, t -> throw new AssertionError('broken') } as Step)
                 .withCompensation({ e, c, f -> trail.add('-asserts') } as Compensation)
            } as Consumer)
                .step('after', { e, c, t -> trail.add('after') } as Step)
        })

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        result.success
        trail.toList() == ['-asserts', 'after']
    }

    def 'routes are matched against the async action\'s own failure'() {
        given:
        sm = build({ AsyncActionsDef tail ->
            tail.step('routed', { StepDef<Entity, Object> s ->
                s.using({ e, c, t -> throw new TimeoutException('gateway') } as Step)
                 .withCompensation({ e, c, f -> trail.add('-fallback') } as Compensation)
                 .forException(TimeoutException, { e, c, f -> trail.add('-routed') } as Compensation)
            } as Consumer)
        })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        trail.toList() == ['-routed']
    }

    def 'every member form runs as an async action'() {
        given:
        Step<Entity, Object> record = { e, c, t -> trail.add(c?.getClass()?.simpleName ?: 'null') } as Step
        sm = build({ AsyncActionsDef tail ->
            tail.run('referenced')
                .run('typed', new ToChild())
                .step('in-place', record)
                .step('configured', { StepDef<Entity, Object> s -> s.using(record) } as Consumer)
                .operation('group', { OperationDef<Entity, Object> op -> op.step('inner', record) } as Consumer)
                .choice('route', { ChoiceDef<Entity, Object> cs ->
                    cs.branch('only', { b -> b.condition('always', { e -> true } as Predicate).step('chosen', record) } as Consumer)
                } as Consumer)
        }, { t -> }, { StateMachineDef smd ->
            smd.step('referenced', record)
               .step('typed', ChildCtx, { e, c, t -> trail.add('typed:' + c.getClass().simpleName) } as Step)
        })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2', 'ctx')
        settle()

        then:
        trail.toList() == ['String', 'typed:ChildCtx', 'String', 'String', 'String', 'String']
    }

    def 'an action listener sees an async action under its own path'() {
        given:
        def paths = new ConcurrentLinkedQueue<String>()
        sm = build({ AsyncActionsDef tail ->
            tail.step('notify', { e, c, t -> } as Step)
                .operation('group', { OperationDef<Entity, Object> op -> op.step('inner', { e, c, t -> } as Step) } as Consumer)
        }, { t -> }, { StateMachineDef smd ->
            smd.onAnyActionComplete('watch', { e, c, execution -> paths.add(execution.path().toString()) } as ActionListener)
        })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        paths.toList() == ['notify', 'group/inner', 'group']
    }

    def 'an executor which refuses the work leaves it to run on the calling thread'() {
        given:
        def threads = new ConcurrentLinkedQueue<String>()
        sm = build({ AsyncActionsDef tail ->
            tail.step('async', { e, c, t -> threads.add(Thread.currentThread().name) } as Step)
        })
        executor.shutdown()

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then: 'nothing is lost: it already ran when the transition returned'
        result.success
        threads.toList() == [Thread.currentThread().name]
    }

    @Unroll
    def 'an async action calling #entry on the machine which submitted it is refused'() {
        given:
        def caught = new AtomicReference<Throwable>()
        def handle = new AtomicReference<StateMachine<Entity>>()
        sm = build({ AsyncActionsDef tail ->
            tail.step('reentrant', { e, c, t ->
                try {
                    call.call(handle.get())
                } catch (Throwable thrown) {
                    caught.set(thrown)
                }
            } as Step)
        })
        handle.set(sm)

        when: 'the entity it drives is not the one under transition'
        sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        caught.get() instanceof TransfluxReentrancyException

        where:
        entry               | call
        'transitionTo'      | { machine -> machine.entity(new Entity('s1')).transitionTo('s2') }
        'execute'           | { machine -> machine.entity(new Entity('s1')).execute('t') }
        'fire'              | { machine -> machine.entity(new Entity('s1')).fire('trigger') }
        'processEvent'      | { machine -> machine.entity(new Entity('s1')).processEvent('evt', null) }
        'processDataChange' | { machine -> machine.entity(new Entity('s1')).processDataChange() }
    }

    def 'another state machine may be driven from an async action'() {
        given:
        def outcome = new AtomicReference<Boolean>()
        def handle = new AtomicReference<StateMachine<Entity>>()
        sm = build({ AsyncActionsDef tail ->
            tail.step('drives-other', { e, c, t ->
                outcome.set(handle.get().entity(new Entity('s1')).transitionTo('s2').success)
            } as Step)
        })
        other = build({ AsyncActionsDef tail -> tail.step('noop', { e, c, t -> } as Step) })
        handle.set(other)

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then:
        outcome.get()
    }

    def 'the mark is gone once the async actions return, so a pooled thread is left clean'() {
        given:
        sm = build({ AsyncActionsDef tail -> tail.step('quiet', { e, c, t -> } as Step) })

        when: 'the same worker is reused for an ordinary host call afterwards'
        sm.entity(new Entity('s1')).transitionTo('s2')
        def later = executor.submit({ -> sm.entity(new Entity('s1')).transitionTo('s2') } as Callable)

        then:
        later.get(WAIT_SECONDS, TimeUnit.SECONDS).success
    }

    def 'a definition whose only async work is a transition\'s async actions gets a pool'() {
        given:
        def done = new CountDownLatch(1)
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
            .state('s1')
            .transition('t', 's1', 's2', { t ->
                t.asyncActions({ AsyncActionsDef tail ->
                    tail.step('async', { e, c, tr -> trail.add(Thread.currentThread().name); done.countDown() } as Step)
                } as Consumer)
            } as Consumer)
            .state('s2')
        sm = smd.build()

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        result.success
        done.await(WAIT_SECONDS, TimeUnit.SECONDS)
        trail.peek() != Thread.currentThread().name
    }

    def 'a second asyncActions call appends to the first'() {
        given:
        sm = build({ AsyncActionsDef tail -> tail.step('first', { e, c, t -> trail.add('first') } as Step) },
                   { t ->
                       t.asyncActions({ AsyncActionsDef tail ->
                           tail.step('second', { e, c, tr -> trail.add('second') } as Step)
                       } as Consumer)
                   })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        settle()

        then: 'the body closure runs first, so its declaration comes first'
        trail.toList() == ['second', 'first']
    }

    def 'a transition leaving several states runs its async actions from each'() {
        given:
        def smd = new StateMachineDefImpl<Entity>(Entity)
        smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
            .withAsyncExecutor(executor)
            .state('s1')
            .state('s3')
            .transition('t', ['s1', 's3'], 's2', { t ->
                t.asyncActions({ AsyncActionsDef tail ->
                    tail.step('async', { e, c, tr -> trail.add('async') } as Step)
                } as Consumer)
            } as Consumer)
            .state('s2')
        sm = smd.build()

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        sm.entity(new Entity('s3')).transitionTo('s2')
        settle()

        then:
        trail.toList() == ['async', 'async']
    }

    /** Waits until everything submitted to the single worker so far has run. */
    private void settle() {
        executor.submit({ } as Runnable).get(WAIT_SECONDS, TimeUnit.SECONDS)
    }

    private StateMachine<Entity> build(Closure asyncActions, Closure body = { t -> },
                                       Closure registrations = { smd -> }) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
            .withAsyncExecutor(executor)
        registrations.call(builder)
        builder.state('s1')
            .transition('t', 's1', 's2', { t ->
                body.call(t)
                t.asyncActions({ AsyncActionsDef tail -> asyncActions.call(tail) } as Consumer)
            } as Consumer)
        builder.state('s2')
        return smd.build()
    }
}
