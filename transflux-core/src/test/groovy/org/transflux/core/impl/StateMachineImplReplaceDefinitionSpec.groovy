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
import org.transflux.core.exception.TransfluxReentrancyException
import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.state.StateApplier
import org.transflux.core.state.StateResolver
import spock.lang.Specification

import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

/**
 * Replacing the definition a state machine runs: what the swap guarantees, what it refuses, and
 * what it leaves alone.
 */
class StateMachineImplReplaceDefinitionSpec extends Specification {

    static final long WAIT_SECONDS = 5

    static class Entity {
        String state

        Entity(String state) {
            this.state = state
        }
    }

    static class SubEntity extends Entity {
        SubEntity(String state) {
            super(state)
        }
    }

    static class Unrelated {
        String state
    }

    /** Runs {@code onExecute} when asked to run a task, then refuses it as a shut-down executor would. */
    static class SwappingExecutor extends AbstractExecutorService {
        Closure onExecute = {}
        volatile boolean shut

        @Override
        void execute(Runnable command) {
            shut = true
            onExecute.call()
            throw new RejectedExecutionException('shut down')
        }

        @Override
        void shutdown() {
            shut = true
        }

        @Override
        List<Runnable> shutdownNow() {
            shut = true
            return []
        }

        @Override
        boolean isShutdown() {
            return shut
        }

        @Override
        boolean isTerminated() {
            return shut
        }

        @Override
        boolean awaitTermination(long timeout, TimeUnit unit) {
            return true
        }
    }

    /** A definition whose build parks until released, holding the swap lock while it does. */
    static class ParkingDef extends StateMachineDefImpl<Entity> {
        final CountDownLatch building = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)

        ParkingDef() {
            super(Entity)
        }

        @Override
        StateMachineSnapshot<Entity> buildSnapshot(StateMachineImpl<Entity> handle, long generation) {
            building.countDown()
            release.await(WAIT_SECONDS, TimeUnit.SECONDS)
            return super.buildSnapshot(handle, generation)
        }
    }

    StateMachine<Entity> sm
    ExecutorService hostExecutor
    LogCapture capture

    def cleanup() {
        capture?.stop()
        sm?.close()
        hostExecutor?.shutdownNow()
    }

    // --- generation ---------------------------------------------------------

    def 'a built state machine starts at generation 1'() {
        when:
        sm = definition('v1', []).build()

        then:
        sm.getGeneration() == 1
    }

    def 'each successful replacement returns the next generation and adds exactly one'() {
        given:
        def trail = []
        sm = definition('v1', trail).build()

        expect:
        sm.replaceDefinition(definition('v2', trail)) == 2
        sm.replaceDefinition(definition('v3', trail)) == 3
        sm.getGeneration() == 3
    }

    def 'a rejected replacement leaves the generation and the behaviour untouched'() {
        given:
        def trail = []
        sm = definition('v1', trail).build()

        and: 'a definition that cannot build - a member naming an action nothing declares'
        def broken = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = accessors(broken)
        builder.state('s1')
            .transition('t', 's1', 's2', { t -> t.run('nothing-declares-this') } as Consumer)
        builder.state('s2')

        when:
        sm.replaceDefinition(broken)

        then:
        thrown(TransfluxValidationException)
        sm.getGeneration() == 1

        and: 'the definition in force still runs'
        sm.entity(new Entity('s1')).transitionTo('s2').success
        trail == ['v1']
    }

    // --- what the swap installs --------------------------------------------

    def 'the new definition is what runs, metadata included'() {
        given:
        def trail = []
        sm = definition('v1', trail).build()
        sm.entity(new Entity('s1')).transitionTo('s2')

        when:
        sm.replaceDefinition(definition('v2', trail))
        def entity = new Entity('s1')
        def result = sm.entity(entity).transitionTo('s2')

        then:
        result.success
        entity.state == 's2'
        trail == ['v1', 'v2']
        sm.getVersion() == 'v2'
    }

    def 'a topology the new definition dropped is gone'() {
        given:
        def trail = []
        sm = definition('v1', trail).build()

        when: 'the replacement routes s1 somewhere else entirely'
        def rerouted = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = accessors(rerouted)
        builder.state('s1')
            .transition('t-other', 's1', 's3', {} as Consumer)
        builder.state('s3')
        sm.replaceDefinition(rerouted)
        sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('s2')
    }

    // --- entity type --------------------------------------------------------

    def 'only the same entity class may replace the definition - #kind'() {
        given:
        sm = definition('v1', []).build()

        when:
        sm.replaceDefinition(typed(entityType))

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains(Entity.name)
        e.message.contains(entityType.name)
        sm.getGeneration() == 1

        where:
        kind          || entityType
        'a subtype'   || SubEntity
        'a supertype' || Object
        'unrelated'   || Unrelated
    }

    def 'a definition built elsewhere is not a definition this state machine can install'() {
        given:
        sm = definition('v1', []).build()

        when:
        sm.replaceDefinition(Stub(StateMachineDef))

        then:
        thrown(TransfluxValidationException)
        sm.getGeneration() == 1
    }

    def 'a null definition is refused'() {
        given:
        sm = definition('v1', []).build()

        when:
        sm.replaceDefinition(null)

        then:
        thrown(TransfluxValidationException)
    }

    // --- in-flight isolation ------------------------------------------------

    def 'a transition in flight finishes against the definition it started under'() {
        given: 'a step that parks until the swap has happened'
        def trail = []
        def parked = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        sm = definition('v1', trail, {
            parked.countDown()
            release.await(WAIT_SECONDS, TimeUnit.SECONDS)
        }).build()

        and:
        hostExecutor = Executors.newSingleThreadExecutor()
        def outcome = hostExecutor.submit(
            { sm.entity(new Entity('s1')).transitionTo('s2') } as Callable)
        parked.await(WAIT_SECONDS, TimeUnit.SECONDS)

        when: 'two replacements land while it is parked'
        sm.replaceDefinition(definition('v2', trail))
        sm.replaceDefinition(definition('v3', trail))
        release.countDown()

        then: 'it completes, and it ran generation 1\'s step'
        outcome.get(WAIT_SECONDS, TimeUnit.SECONDS).success
        trail == ['v1']
        sm.getGeneration() == 3
    }

    def 'an entity binding runs against the definition it captured'() {
        given:
        def trail = []
        sm = definition('v1', trail).build()
        def binding = sm.entity(new Entity('s1'))

        when:
        sm.replaceDefinition(definition('v2', trail))
        binding.transitionTo('s2')

        then:
        trail == ['v1']
    }

    // --- the guards ---------------------------------------------------------

    def 'reentering through the handle is rejected across a replacement'() {
        given: 'a step that swaps the definition and then calls back in for the same entity'
        def trail = []
        def entity = new Entity('s1')
        def reentrant = new AtomicReference()
        sm = definition('v1', trail, {
            sm.replaceDefinition(definition('v2', trail))
            try {
                sm.entity(entity).transitionTo('s2')
            } catch (Throwable failure) {
                reentrant.set(failure)
            }
        }).build()

        when:
        sm.entity(entity).transitionTo('s2')

        then: 'the guard keys on the state machine, not on the version the execution started under'
        sm.getGeneration() == 2
        reentrant.get() instanceof TransfluxReentrancyException
    }

    def 'an async action submitted under one generation may not drive the next'() {
        given:
        def trail = []
        def rejected = new ConcurrentLinkedQueue()
        def swapped = new CountDownLatch(1)
        def done = new CountDownLatch(1)
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = accessors(smd)
        builder.withAsyncPool(1, 4)
        builder.state('s1')
            .transition('t', 's1', 's2', { t ->
                t.asyncActions({ tail -> tail.step('async', { e, c, tr ->
                    swapped.await(WAIT_SECONDS, TimeUnit.SECONDS)
                    try {
                        sm.entity(new Entity('s1')).transitionTo('s2')
                    } catch (Throwable failure) {
                        rejected.add(failure)
                    } finally {
                        done.countDown()
                    }
                } as Step) } as Consumer)
            } as Consumer)
        builder.state('s2')
        sm = smd.build()

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')
        sm.replaceDefinition(definition('v2', trail))
        swapped.countDown()
        done.await(WAIT_SECONDS, TimeUnit.SECONDS)

        then: 'the ban is on the state machine, so a later generation is closed to the async action too'
        done.count == 0
        rejected.size() == 1
        rejected.peek() instanceof TransfluxReentrancyException
    }

    // --- the executor -------------------------------------------------------

    def 'a definition that needs an executor gets one at the swap'() {
        given: 'generation 1 declares no async work, so no pool was built'
        capture = LogCapture.start('org.transflux.execution.async')
        sm = definition('v1', []).build()

        and:
        def ran = new CountDownLatch(1)

        when:
        sm.replaceDefinition(withAsyncActions(ran, { builder -> builder.withAsyncPool(1, 4) }))
        sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        ran.await(WAIT_SECONDS, TimeUnit.SECONDS)
        capture.messages().any { it.contains('Async pool created') }
    }

    def 'a later definition sizing another pool installs it, and the earlier pool finishes its queue'() {
        given: 'a pool of one, its thread held by a task, a second task queued behind it'
        def release = new CountDownLatch(1)
        def ranOn = new ConcurrentLinkedQueue<String>()
        sm = asyncWork({ entity -> release.await(WAIT_SECONDS, TimeUnit.SECONDS); ranOn << Thread.currentThread().name },
                       { builder -> builder.withAsyncPool(1, 4, named('old')) }).build()
        sm.entity(new Entity('s1')).transitionTo('s2')
        sm.entity(new Entity('s1')).transitionTo('s2')
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.replaceDefinition(asyncWork({ entity -> ranOn << Thread.currentThread().name },
                                       { builder -> builder.withAsyncPool(2, 8, named('new')) }))
        sm.entity(new Entity('s1')).transitionTo('s2')
        release.countDown()

        then: 'the new generation runs on the new pool, and the old one ran what it had queued'
        waitUntil { ranOn.size() == 3 }
        ranOn.count { it.startsWith('new') } == 1
        ranOn.count { it.startsWith('old') } == 2

        and:
        capture.messages().contains('Async pool created, threads=2, queueCapacity=8')
        capture.messages().contains('Async pool retired, threads=1, queueCapacity=4')
        capture.messagesAtOrAbove(Level.WARN).isEmpty()
    }

    def 'a later definition declaring #declared keeps the pool in force'() {
        given:
        def factory = named('kept')
        sm = asyncWork({ entity -> }, { builder -> builder.withAsyncPool(1, 4, factory) }).build()
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.replaceDefinition(replacement.call(factory))

        then:
        capture.messages().isEmpty()

        where:
        declared                         | replacement
        'an equal pool'                  | { f -> asyncWork({ entity -> }, { builder -> builder.withAsyncPool(1, 4, f) }) }
        'a pool, but no async work'      | { f -> definition('v2', []).withAsyncPool(8, 64) }
        'no async work at all'           | { f -> definition('v2', []) }
    }

    def 'a later definition naming no size returns to the default pool'() {
        given:
        sm = asyncWork({ entity -> }, { builder -> builder.withAsyncPool(1, 4) }).build()
        capture = LogCapture.start('org.transflux.execution.async')
        def defaults = AsyncPoolSpec.defaults()

        when:
        sm.replaceDefinition(asyncWork({ entity -> }, { builder -> }))

        then:
        capture.messages() == ["Async pool created, threads=${defaults.threads()}, queueCapacity=${defaults.queueCapacity()}".toString(),
                               'Async pool retired, threads=1, queueCapacity=4']
    }

    def 'a later definition naming no size keeps a default pool in force'() {
        given:
        sm = asyncWork({ entity -> }, { builder -> }).build()
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.replaceDefinition(asyncWork({ entity -> }, { builder -> }))

        then:
        capture.messages().isEmpty()
    }

    def 'a later definition naming no executor runs on the default pool, as it would built fresh'() {
        given:
        hostExecutor = Executors.newSingleThreadExecutor({ r -> new Thread(r, 'host') })
        def ranOn = new ConcurrentLinkedQueue<String>()
        sm = asyncWork({ entity -> }, { builder -> builder.withAsyncExecutor(hostExecutor) }).build()
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.replaceDefinition(asyncWork({ entity -> ranOn << Thread.currentThread().name }, { builder -> }))
        sm.entity(new Entity('s1')).transitionTo('s2')

        then: 'the host executor is let go of, and left running'
        waitUntil { !ranOn.isEmpty() }
        ranOn.peek().startsWith('transflux-async-')
        capture.messages().any { it.startsWith('Async pool created') }
        !hostExecutor.isShutdown()
    }

    def 'a submission refused by an executor a swap just let go of reaches the executor installed'() {
        given: 'an executor that, asked to run the work, is replaced and shut down, and refuses it'
        hostExecutor = Executors.newSingleThreadExecutor({ r -> new Thread(r, 'installed') })
        def ranOn = new ConcurrentLinkedQueue<String>()
        def swapping = new SwappingExecutor()
        sm = asyncWork({ entity -> ranOn << Thread.currentThread().name },
                       { builder -> builder.withAsyncExecutor(swapping) }).build()
        swapping.onExecute = {
            sm.replaceDefinition(asyncWork({ entity -> }, { builder -> builder.withAsyncExecutor(hostExecutor) }))
        }
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')

        then: 'not run on the caller, and the one warning about saturation is not spent on it'
        waitUntil { !ranOn.isEmpty() }
        ranOn.peek() == 'installed'
        capture.messagesAtOrAbove(Level.WARN).isEmpty()
    }

    def 'the same sizes with another thread factory build a new pool'() {
        given:
        sm = asyncWork({ entity -> }, { builder -> builder.withAsyncPool(1, 4, named('a')) }).build()
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.replaceDefinition(asyncWork({ entity -> }, { builder -> builder.withAsyncPool(1, 4, named('a')) }))

        then: 'two factories alike are two instances, and a factory is compared by equals'
        capture.messages().contains('Async pool created, threads=1, queueCapacity=4')
        capture.messages().contains('Async pool retired, threads=1, queueCapacity=4')
    }

    def 'a host executor taking a pool\'s place runs the work, and close leaves it running'() {
        given:
        hostExecutor = Executors.newSingleThreadExecutor({ r -> new Thread(r, 'host') })
        def ranOn = new ConcurrentLinkedQueue<String>()
        sm = asyncWork({ entity -> }, { builder -> builder.withAsyncPool(1, 4) }).build()
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.replaceDefinition(asyncWork({ entity -> ranOn << Thread.currentThread().name },
                                       { builder -> builder.withAsyncExecutor(hostExecutor) }))
        sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        waitUntil { !ranOn.isEmpty() }
        ranOn.peek() == 'host'
        capture.messages().any { it.startsWith('Async pool retired') }

        when:
        sm.close()

        then:
        !hostExecutor.isShutdown()
    }

    def 'a pool taking a host executor\'s place leaves the host\'s running'() {
        given:
        hostExecutor = Executors.newSingleThreadExecutor()
        sm = asyncWork({ entity -> }, { builder -> builder.withAsyncExecutor(hostExecutor) }).build()
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.replaceDefinition(asyncWork({ entity -> }, { builder -> builder.withAsyncPool(2, 8) }))
        sm.close()

        then:
        capture.messages().contains('Async pool created, threads=2, queueCapacity=8')
        !hostExecutor.isShutdown()
    }

    def 'another host executor replaces the first and shuts neither down; the same one changes nothing'() {
        given:
        hostExecutor = Executors.newSingleThreadExecutor()
        def second = Executors.newSingleThreadExecutor({ r -> new Thread(r, 'second') })
        def ranOn = new ConcurrentLinkedQueue<String>()
        sm = asyncWork({ entity -> }, { builder -> builder.withAsyncExecutor(hostExecutor) }).build()
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.replaceDefinition(asyncWork({ entity -> }, { builder -> builder.withAsyncExecutor(hostExecutor) }))

        then:
        capture.messages().isEmpty()

        when:
        sm.replaceDefinition(asyncWork({ entity -> ranOn << Thread.currentThread().name },
                                       { builder -> builder.withAsyncExecutor(second) }))
        sm.entity(new Entity('s1')).transitionTo('s2')
        waitUntil { !ranOn.isEmpty() }
        sm.close()

        then:
        ranOn.peek() == 'second'
        capture.messages().count { it.startsWith('Async executor supplied by host') } == 1
        !hostExecutor.isShutdown()
        !second.isShutdown()

        cleanup:
        second.shutdownNow()
    }

    def 'a rejected replacement builds no pool and leaves the one in force running'() {
        given:
        def ran = new CountDownLatch(1)
        sm = withAsyncActions(ran, { builder -> builder.withAsyncPool(1, 4) }).build()
        capture = LogCapture.start('org.transflux.execution.async')
        def broken = withAsyncActions(new CountDownLatch(1), { builder -> builder.withAsyncPool(2, 8) })
        broken.transition('dangling', 's1', 'nowhere', { t -> } as Consumer)

        when:
        sm.replaceDefinition(broken)

        then:
        thrown(TransfluxValidationException)
        capture.messages().isEmpty()

        when:
        sm.entity(new Entity('s1')).transitionTo('s2')

        then:
        ran.await(WAIT_SECONDS, TimeUnit.SECONDS)
    }

    def 'close waits for work still running on a pool a replacement retired'() {
        given:
        def started = new CountDownLatch(1)
        def finished = new CountDownLatch(1)
        sm = asyncWork({ entity -> started.countDown(); Thread.sleep(200); finished.countDown() },
                       { builder -> builder.withAsyncPool(1, 4) }).build()
        sm.entity(new Entity('s1')).transitionTo('s2')
        started.await(WAIT_SECONDS, TimeUnit.SECONDS)
        sm.replaceDefinition(asyncWork({ entity -> }, { builder -> builder.withAsyncPool(2, 8) }))
        capture = LogCapture.start('org.transflux.execution.async')

        when:
        sm.close()

        then:
        finished.count == 0
        capture.messages().contains('Async pool shut down, terminated=true, pools=2')
    }

    def 'a closed state machine refuses a replacement'() {
        given:
        sm = definition('v1', []).build()
        sm.close()

        when: 'a definition installed here would have no executor to run its async work'
        sm.replaceDefinition(definition('v2', []))

        then:
        def e = thrown(TransfluxValidationException)
        e.message.contains('closed')
        sm.getGeneration() == 1
    }

    def 'a close racing a replacement waits for it, and shuts down the pool it adopted'() {
        given: 'generation 1 declares no async work, so no executor is running'
        sm = definition('v1', []).build()
        capture = LogCapture.start('org.transflux.execution.async')
        def parking = new ParkingDef()
        withAsyncActions(new CountDownLatch(1), { builder -> builder.withAsyncPool(1, 4) }, parking)

        and: 'a replacement parked mid-build'
        def swap = new Thread({ sm.replaceDefinition(parking) })
        swap.start()
        parking.building.await(WAIT_SECONDS, TimeUnit.SECONDS)

        when: 'close arrives while the replacement is still building'
        def closer = new Thread({ sm.close() })
        closer.start()
        waitUntil { closer.state in [Thread.State.BLOCKED, Thread.State.TERMINATED] }
        parking.release.countDown()
        swap.join(WAIT_SECONDS * 1000)
        closer.join(WAIT_SECONDS * 1000)

        then: 'the replacement landed, and the pool it adopted did not outlive the close'
        sm.getGeneration() == 2
        capture.messages().any { it.contains('Async pool created') }
        capture.messages().any { it.contains('Async pool shut down') }
    }

    def 'closing after a replacement shuts the one pool down'() {
        given:
        capture = LogCapture.start('org.transflux.execution.async')
        sm = withAsyncActions(new CountDownLatch(1), { builder -> builder.withAsyncPool(1, 4) }).build()
        sm.replaceDefinition(withAsyncActions(new CountDownLatch(1), { builder -> builder.withAsyncPool(1, 4) }))

        when:
        sm.close()
        sm.close()

        then:
        capture.messages().count { it.contains('Async pool shut down') } == 1
    }

    // --- helpers ------------------------------------------------------------

    private static StateMachineDefImpl<Entity> definition(String tag, List trail, Closure body = null) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = accessors(smd)
        builder.withVersion(tag)
        builder.state('s1')
            .transition('t', 's1', 's2', { t ->
                t.step('mark', { e, c, tr ->
                    trail << tag
                    body?.call()
                } as Step)
            } as Consumer)
        builder.state('s2')
        return smd
    }

    private static StateMachineDefImpl<Entity> withAsyncActions(
        CountDownLatch done, Closure asyncConfig, StateMachineDefImpl<Entity> smd = new StateMachineDefImpl<>(Entity)) {
        StateMachineDef<Entity> builder = accessors(smd)
        asyncConfig.call(builder)
        builder.state('s1')
            .transition('t', 's1', 's2', { t ->
                t.asyncActions({ tail -> tail.step('async', { e, c, tr -> done.countDown() } as Step) } as Consumer)
            } as Consumer)
        builder.state('s2')
        return smd
    }

    private static StateMachineDefImpl<Entity> asyncWork(Closure asyncBody, Closure asyncConfig) {
        def smd = new StateMachineDefImpl<Entity>(Entity)
        StateMachineDef<Entity> builder = accessors(smd)
        asyncConfig.call(builder)
        builder.state('s1')
            .transition('t', 's1', 's2', { t ->
                t.asyncActions({ tail -> tail.step('async', { e, c, tr -> asyncBody.call(e) } as Step) } as Consumer)
            } as Consumer)
        builder.state('s2')
        return smd
    }

    private static ThreadFactory named(String prefix) {
        def counter = new AtomicInteger()
        return { Runnable r ->
            def thread = new Thread(r, prefix + '-' + counter.incrementAndGet())
            thread.daemon = true
            thread
        } as ThreadFactory
    }

    private static void waitUntil(Closure<Boolean> condition) {
        long deadline = System.currentTimeMillis() + WAIT_SECONDS * 1000
        while (!condition.call() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
    }

    private static StateMachineDefImpl typed(Class entityType) {
        def smd = new StateMachineDefImpl(entityType)
        smd.withStateResolver({ e -> 's1' } as StateResolver)
           .state('s1')
        return smd
    }

    private static StateMachineDef<Entity> accessors(StateMachineDefImpl<Entity> smd) {
        return smd.withStateResolver({ e -> e.state } as StateResolver<Entity>)
                  .withStateApplier({ e, s -> e.state = s } as StateApplier<Entity>)
    }
}
