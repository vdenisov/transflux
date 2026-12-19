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
import org.transflux.core.action.AsyncRejectionPolicy
import org.transflux.core.action.Step
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import org.transflux.core.transition.AsyncActionsDef
import org.transflux.core.transition.TransitionListener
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
 * What the executor's refusals reach: the build-time rule for {@code BLOCK}, and what a transition's
 * async actions do when their submission does not go through. An async listener's own policy is
 * covered by {@code StateMachineImplAsyncListenerSpec}.
 */
class StateMachineImplAsyncRejectionSpec extends Specification {

    static final long WAIT_SECONDS = 5

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    StateMachine<Entity> sm
    LogCapture capture

    def cleanup() {
        capture?.stop()
        sm?.close()
    }

    def 'BLOCK as the state machine default fails the build against a host-supplied executor'() {
        given:
        ExecutorService hostPool = Executors.newSingleThreadExecutor()

        when:
        build({ smd ->
            smd.withAsyncExecutor(hostPool)
               .withAsyncRejectionPolicy(AsyncRejectionPolicy.BLOCK)
               .step('plain', { entity, ctx, tr -> } as Step)
        }, { t -> t.run('plain') })

        then:
        def ex = thrown(TransfluxValidationException)
        ex.message.contains('BLOCK')
        ex.message.contains('withAsyncPool')

        cleanup:
        hostPool.shutdownNow()
    }

    def 'BLOCK declared on an async listener fails the build against a host-supplied executor'() {
        given:
        ExecutorService hostPool = Executors.newSingleThreadExecutor()

        when:
        build({ smd ->
            smd.withAsyncExecutor(hostPool)
               .step('plain', { entity, ctx, tr -> } as Step)
               .onAnyTransitionComplete('audit', { l ->
                   l.using({ e, c, x -> } as TransitionListener)
                    .withAsync(AsyncRejectionPolicy.BLOCK)
               } as Consumer)
        }, { t -> t.run('plain') })

        then:
        def ex = thrown(TransfluxValidationException)
        ex.message.contains('BLOCK')
        ex.message.contains("transition listener 'audit'")

        cleanup:
        hostPool.shutdownNow()
    }

    def 'the pool admits everything it has room for, running plus queued'() {
        given: 'one worker and one queue slot, so two submissions fit with none run inline'
        def release = new CountDownLatch(1)
        def done = new CountDownLatch(2)
        sm = build({ smd ->
            smd.withAsyncPool(1, 1)
               .step('hold', { e, c, t ->
                   release.await(WAIT_SECONDS, TimeUnit.SECONDS)
                   done.countDown()
               } as Step)
        }, { t -> t.asyncActions({ AsyncActionsDef tail -> tail.run('hold') } as Consumer) })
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
        sm = build({ smd ->
            smd.withAsyncExecutor(hostPool)
               .step('notify', { e, c, t -> done.countDown() } as Step)
        }, { t -> t.asyncActions({ AsyncActionsDef tail -> tail.run('notify') } as Consumer) })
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
        hostPool.shutdownNow()
    }

    private StateMachine<Entity> build(Closure smConfig, Closure transition) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
            .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
        smConfig.call(builder)
        builder.state('s1')
            .transition('t', 's1', 's2', { t -> transition.call(t) } as Consumer)
        builder.state('s2')
        return smd.build()
    }
}
