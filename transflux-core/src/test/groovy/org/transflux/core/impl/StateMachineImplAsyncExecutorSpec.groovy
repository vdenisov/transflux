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
import org.transflux.core.action.Step
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateListener
import org.transflux.core.state.StateResolver
import spock.lang.Specification

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * Who owns the executor, what closing the state machine does to it, and what a transition's async
 * actions do when their submission does not go through.
 */
class StateMachineImplAsyncExecutorSpec extends Specification {

    static final long WAIT_SECONDS = 5

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    LogCapture capture

    def cleanup() {
        capture?.stop()
    }

    def 'a definition with no async work builds no pool, and close does nothing'() {
        given:
        capture = LogCapture.start('org.transflux.execution.async')
        def sm = build({ smd -> smd.step('plain', { e, c, t -> } as Step) },
                       { op -> op.run('plain') }, { smd -> })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        sm.close()
        sm.close()

        then:
        capture.messages().isEmpty()
    }

    def 'sizing a pool builds none when nothing in the definition is async'() {
        given:
        capture = LogCapture.start('org.transflux.execution.async')
        def sm = build({ smd -> smd.step('plain', { e, c, t -> } as Step) },
                       { op -> op.run('plain') }, { smd -> smd.withAsyncPool(2, 8) })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        sm.close()

        then:
        capture.messages().isEmpty()
    }

    def 'an async listener builds a pool, though no transition declares async actions'() {
        given:
        capture = LogCapture.start('org.transflux.execution.async')
        def sm = build({ smd -> smd.step('plain', { e, c, t -> } as Step) },
                       { op -> op.run('plain') },
                       { smd ->
                           smd.onAnyStateEntry('audit', { l ->
                               l.using({ e, c, change -> } as StateListener).withAsync()
                           } as Consumer)
                       })

        when:
        sm.close()

        then:
        capture.messagesAtOrAbove(Level.INFO).any { it.contains('Async pool created') }
    }

    def 'a synchronous listener builds no pool'() {
        given:
        capture = LogCapture.start('org.transflux.execution.async')
        def sm = build({ smd -> smd.step('plain', { e, c, t -> } as Step) },
                       { op -> op.run('plain') },
                       { smd -> smd.onAnyStateEntry('audit', { e, c, change -> } as StateListener) })

        when:
        sm.close()

        then:
        capture.messages().isEmpty()
    }

    def 'a definition with async actions that sizes nothing builds a pool at the default sizing'() {
        given:
        def expected = AsyncPoolSpec.defaults()
        capture = LogCapture.start('org.transflux.execution.async')
        def sm = buildAsync(new CountDownLatch(1), { smd -> })

        when:
        sm.close()

        then:
        capture.messagesAtOrAbove(Level.INFO).any {
            it.contains('Async pool created') && it.contains("threads=${expected.threads()}")
                && it.contains("queueCapacity=${expected.queueCapacity()}")
        }
    }

    def 'a framework pool is announced once at build, and a transition with async actions announces nothing'() {
        given:
        def done = new CountDownLatch(1)
        capture = LogCapture.start('org.transflux.execution.async')
        def sm = buildAsync(done, { smd -> smd.withAsyncPool(2, 8) })

        when: 'the build line is the only INFO the async leaf ever emits'
        def atBuild = capture.messagesAtOrAbove(Level.INFO)
        sm.entity(new Entity('s1')).transitionTo('s2')
        done.await(WAIT_SECONDS, TimeUnit.SECONDS)

        then:
        atBuild.size() == 1
        atBuild.first().contains('Async pool created')
        atBuild.first().contains('threads=2')
        atBuild.first().contains('queueCapacity=8')
        capture.messagesAtOrAbove(Level.INFO).size() == 1

        cleanup:
        sm.close()
    }

    def 'a framework pool uses daemon threads, named for the framework'() {
        given:
        def done = new CountDownLatch(1)
        def threads = new ConcurrentLinkedQueue<String>()
        def daemon = new ConcurrentLinkedQueue<Boolean>()
        def sm = build({ smd ->
            smd.step('notify', { e, c, t ->
                threads.add(Thread.currentThread().name)
                daemon.add(Thread.currentThread().daemon)
                done.countDown()
            } as Step)
        }, { t -> t.asyncActions({ tail -> tail.run('notify') } as Consumer) }, { smd -> })

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        done.await(WAIT_SECONDS, TimeUnit.SECONDS)

        then:
        threads.peek().startsWith('transflux-async-')
        daemon.peek()

        cleanup:
        sm.close()
    }

    def 'a host-supplied executor is left running by close'() {
        given:
        def done = new CountDownLatch(1)
        ExecutorService hostPool = Executors.newSingleThreadExecutor()
        def sm = buildAsync(done, { smd -> smd.withAsyncExecutor(hostPool) })

        when:
        sm.close()

        then: 'a pool shared with the rest of an application is not ours to shut down'
        !hostPool.isShutdown()

        cleanup:
        hostPool.shutdownNow()
    }

    def 'a host executor which refuses leaves the async actions to the calling thread'() {
        given: 'a closed executor refuses everything'
        def done = new CountDownLatch(1)
        ExecutorService hostPool = Executors.newSingleThreadExecutor()
        hostPool.shutdown()
        def sm = buildAsync(done, { smd -> smd.withAsyncExecutor(hostPool) })
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        def result = sm.entity(new Entity('s1')).transitionTo('s2')

        then: 'they already ran when the transition returned'
        result.success
        done.count == 0
        capture.messages().any { it.startsWith('Async work running inline') }

        cleanup:
        sm.close()
    }

    def 'declaring both an executor and a pool warns and takes the later one'() {
        given:
        capture = LogCapture.start('org.transflux.build.validation')
        ExecutorService hostPool = Executors.newSingleThreadExecutor()
        def done = new CountDownLatch(1)

        when:
        def sm = buildAsync(done, { smd -> smd.withAsyncExecutor(hostPool).withAsyncPool(1, 1) })

        then:
        capture.messages().any {
            it.contains('Definition value overwritten') && it.contains('field=Async executor')
        }

        and: 'the pool won, so the host executor was never used'
        sm.entity(new Entity('s1')).transitionTo('s2')
        done.await(WAIT_SECONDS, TimeUnit.SECONDS)
        !hostPool.isShutdown()

        cleanup:
        sm.close()
        hostPool.shutdownNow()
    }

    def 'an unusable pool size is rejected at declaration'() {
        when:
        new StateMachineDefImpl<Entity>(Entity).withAsyncPool(0, 10)

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('thread count must be positive')
    }

    def 'the pool admits everything it has room for, running plus queued'() {
        given: 'one worker and one queue slot, so two submissions fit with none run inline'
        def release = new CountDownLatch(1)
        def done = new CountDownLatch(2)
        def sm = build({ smd ->
            smd.step('hold', { e, c, t ->
                release.await(WAIT_SECONDS, TimeUnit.SECONDS)
                done.countDown()
            } as Step)
        }, { t -> t.asyncActions({ tail -> tail.run('hold') } as Consumer) }, { smd -> smd.withAsyncPool(1, 1) })
        capture = LogCapture.start('org.transflux.execution.async')

        when: 'the first transition occupies the worker and the second takes the empty queue slot'
        def first = sm.entity(new Entity('s1')).transitionTo('s2')
        def second = sm.entity(new Entity('s1')).transitionTo('s2')
        release.countDown()

        then: 'neither is refused - the executor decides admission, and nothing shadows it'
        first.success
        second.success
        done.await(WAIT_SECONDS, TimeUnit.SECONDS)
        capture.messages().every { !it.startsWith('Async work running inline') }

        cleanup:
        sm?.close()
    }

    def 'an executor throwing something other than a rejection loses the async actions, not the transition'() {
        given: 'a host executor whose first submission blows up in a way no refusal covers'
        def attempts = new ConcurrentLinkedQueue<String>()
        ExecutorService hostPool = new ThreadPoolExecutor(
            1, 1, 60L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4)) {
            @Override
            void execute(Runnable command) {
                attempts.add('x')
                if (attempts.size() == 1) {
                    throw new IllegalStateException('cannot start a thread')
                }
                super.execute(command)
            }
        }
        def done = new CountDownLatch(1)
        def sm = buildAsync(done, { smd -> smd.withAsyncExecutor(hostPool) })
        capture = LogCapture.start('org.transflux.execution.async')
        def entity = new Entity('s1')

        when: 'the first transition commits, and its submission fails'
        def first = sm.entity(entity).transitionTo('s2')

        then: 'it committed, so the failure is a warning'
        first.success
        capture.messagesAtOrAbove(Level.WARN) ==
            ["Async actions not started, transitionId=t, errorType=java.lang.IllegalStateException"]

        when: 'a second transition submits to the same executor'
        entity.state = 's1'
        def second = sm.entity(entity).transitionTo('s2')

        then: 'nothing was left behind by the failed submission'
        second.success
        done.await(WAIT_SECONDS, TimeUnit.SECONDS)

        cleanup:
        sm?.close()
        hostPool.shutdownNow()
    }

    private StateMachine<Entity> buildAsync(CountDownLatch done, Closure asyncConfig) {
        return build({ smd -> smd.step('notify', { e, c, t -> done.countDown() } as Step) },
                     { t -> t.asyncActions({ tail -> tail.run('notify') } as Consumer) }, asyncConfig)
    }

    private StateMachine<Entity> build(Closure registrations, Closure members, Closure asyncConfig) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        asyncConfig.call(builder)
        registrations.call(builder)
        builder.state('s1')
            .transition('t', 's1', 's2', { t -> members.call(t) } as Consumer)
        builder.state('s2')
        return smd.build()
    }
}
