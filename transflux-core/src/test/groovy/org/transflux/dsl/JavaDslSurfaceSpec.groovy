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

package org.transflux.dsl

import spock.lang.Specification

import java.util.concurrent.TimeUnit

/**
 * Drives the Java DSL fixtures, so the shapes that must compile also demonstrably run.
 * <p>
 * The compile-time half of this guardrail has already happened by the time a single feature method
 * executes: {@link JavaDslSurface} is Java, so javac has resolved every overload in it, and an
 * ambiguous or uninferable call shape fails {@code test-compile} rather than reaching here. What
 * this spec adds is proof that the shapes are not merely legal but wired - a call that compiles
 * against the wrong overload would build the wrong machine, and Groovy specs on their own could
 * never have caught the ambiguity that motivated the fixture.
 */
class JavaDslSurfaceSpec extends Specification {

    def 'every mapping call shape builds and runs'() {
        given:
        def sm = JavaDslSurface.mapperCallSites()
        def order = new JavaDslSurface.Order()
        def ctx = new JavaDslSurface.OrderCtx()

        when:
        def result = sm.entity(order).transitionTo('s2', ctx)

        then: 'every member ran, mapped ones against the mapped context'
        result.success
        order.state == 's2'
        order.trail == ['recording'] + ['notify:o-1'] * 4

        and: "the write-back function carried the callee's receipt home"
        ctx.receipt == 'r-o-1'

        cleanup:
        sm.close()
    }

    def 'a step written against a supertype of the context is declared and registered as it is'() {
        given:
        def sm = JavaDslSurface.widerContextShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then: 'every position handed the enclosing context to the wider step'
        result.success
        order.trail.count { it == 'widened:o-1' } == 7
        order.trail.contains('object')

        and: 'an implicitly-typed lambda is still typed against the enclosing context'
        order.trail.contains('inferred:c-1')

        cleanup:
        sm.close()
    }

    def 'conditions and listeners written against a supertype of the context are passed as they are, fired by #trigger'() {
        given:
        def sm = JavaDslSurface.widerConditionAndListenerShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).fire(trigger, new JavaDslSurface.OrderCtx())

        then: 'every condition position handed the transition context to the wider condition'
        result.success
        order.trail.count { it == 'condition:o-1' } == conditions
        order.trail.count { it == 'looped' } == 1
        order.trail.contains('taken')
        !order.trail.contains('skipped')
        !order.trail.contains('never')

        and: 'every listener hook did too'
        order.trail.count { it == 'transition:START:o-1' } == 1
        order.trail.count { it == 'transition:COMPLETE:o-1' } == 2
        order.trail.count { it == 'action:loop' } == 3

        cleanup:
        sm.close()

        where:
        trigger || conditions
        'go'    || 5
        'here'  || 5
    }

    def 'every condition registration form resolves under the one condition name'() {
        given:
        def sm = JavaDslSurface.typedConditions()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then: 'all six pre-conditions held, so the steps ran'
        result.success
        order.trail == ['recording', 'untyped']
    }

    def 'a choice registered at SM level builds and runs, in both registration forms'() {
        given:
        def sm = JavaDslSurface.registeredChoice()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then:
        result.success
        order.trail == ['recording', 'fallback', 'untyped-op', 'untyped-choice']
        result.executedPath*.toString() == ['op', 'op/flat', 'op/flat/record',
                                            'op/defaulted', 'op/defaulted/fallback',
                                            'op/untyped-op', 'op/untyped-op/untyped-op-member',
                                            'op/untyped-choice', 'op/untyped-choice/untyped-choice-member']

        cleanup:
        sm.close()
    }

    def 'a choice attached to a transition builds and runs'() {
        given:
        def sm = JavaDslSurface.transitionChoice()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then: 'the choice is the transition root, so no wrapper appears on the path'
        result.success
        order.trail == ['shared', 'recording']
        result.executedPath*.toString() == ['route', 'route/shared', 'route/record']

        cleanup:
        sm.close()
    }

    def 'a sequence declared in place builds and runs at every position that holds one'() {
        given:
        def sm = JavaDslSurface.inlineSequenceShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then: 'each nested container ran, including the one two levels down'
        result.success
        order.trail.contains('in-container')
        order.trail.contains('nested')
        order.trail.contains('two-deep')
        order.trail.contains('in-branch')

        and: 'the default branch did not run, since the first branch matched'
        !order.trail.contains('in-default')

        and: 'nesting shows in the reported path'
        result.executedPath*.toString().contains('op/in-container/in-container-step')
        result.executedPath*.toString().contains('op/nested/two-deep/two-deep-step')

        cleanup:
        sm.close()
    }

    def 'the execution logging shapes build and run'() {
        given:
        def sm = JavaDslSurface.executionLoggingShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then:
        result.success
        order.trail.contains('recording')

        cleanup:
        sm.close()
    }

    def 'the async listener shapes build and run'() {
        given:
        def sm = JavaDslSurface.asyncListenerShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then:
        result.success
        waitFor { order.trail.containsAll(['state-async', 'transition-async', 'action-async']) }

        cleanup:
        sm.close()
    }

    def 'the declaration shapes build and run'() {
        given:
        def sm = JavaDslSurface.declarationShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then:
        result.success
        order.trail.contains('inline')

        cleanup:
        sm.close()
    }

    def 'every branch member shape builds and runs, on a branch and on the default branch'() {
        given:
        def sm = JavaDslSurface.branchMemberShapes()
        def order = new JavaDslSurface.Order()

        def ctx = new JavaDslSurface.OrderCtx()

        when:
        def result = sm.entity(order).transitionTo('s2', ctx)

        then: 'the taken branch ran its members; the default branch was not reached'
        result.success
        order.trail.contains('branch-inline')
        !order.trail.contains('default-inline')
        ctx.receipt == 'r-o-1'

        cleanup:
        sm.close()
    }

    def 'the compensation shapes build, and the routed rollback runs'() {
        given:
        def sm = JavaDslSurface.compensationShapes()
        def order = new JavaDslSurface.Order()

        expect: 'nothing fails here; the chain compiling is the point, and it still executes'
        sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx()).success

        cleanup:
        sm.close()
    }

    def 'every loop condition form builds and runs, on each action form and on a registration'() {
        given:
        def sm = JavaDslSurface.loopShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then:
        result.success
        order.trail == ['mono', 'mono', 'bi', 'cond', 'expr', 'derived', 'ref', 'registered']

        cleanup:
        sm.close()
    }

    def 'the executor configuration builds, runs async actions, and closes'() {
        given:
        def sm = JavaDslSurface.executorConfiguration()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then:
        result.success

        and: 'the async actions land on a thread the host named'
        waitFor { order.trail.contains('recording') }
        order.trail.first() == 'host-named-async'

        cleanup:
        sm.close()
    }

    def "every member form resolves and runs at a transition position"() {
        given:
        def sm = JavaDslSurface.transitionSequenceShapes()
        def order = new JavaDslSurface.Order()
        def ctx = new JavaDslSurface.OrderCtx()

        when:
        def result = sm.entity(order).transitionTo('s2', ctx)

        then: 'the synchronous members ran in the order written'
        result.success
        order.state == 's2'
        order.trail.indexOf('inline:o-1') < order.trail.indexOf('widened:o-1')

        and: 'each member is a root of the executed path; only a container adds a level'
        def paths = result.executedPath*.toString()
        paths.first() == 'record'
        paths.contains('group')
        paths.contains('group/grouped')
        paths.contains('route/branch-member')

        and: 'every notify reference is on the path, as is the one record'
        paths.count { it == 'notify' } == 2
        paths.count { it == 'record' } == 1
        order.trail.count { it == 'notify:o-1' } == 2
        order.trail.count { it == 'recording' } == 4
        ctx.receipt == 'r-o-1'

        cleanup:
        sm.close()
    }

    def 'every member form runs as an async action, after the body and off its path'() {
        given:
        def sm = JavaDslSurface.asyncActionsShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then:
        result.success
        result.executedPath*.toString() == ['commit']

        and: 'one worker runs them in the order written'
        waitFor { order.trail.size() == 8 }
        order.trail == ['commit', 'recording', 'notify:o-1', 'a-inline:o-1', 'recording',
                        'recording', 'recording', 'widened:o-1']

        cleanup:
        sm.close()
    }


    def 'every host entry point runs from Java, and its result reads back'() {
        when:
        def outcomes = JavaDslSurface.hostEntryPoints()

        then: 'every condition form passed, so every targeted call succeeded against the same transition'
        def succeeded = 'true:s1>s2:t:1:0:true:true:true'
        outcomes.findAll { it.endsWith(succeeded) }*.takeBefore(':') ==
            ['transitionTo', 'execute', 'transitionTo-ctx', 'execute-ctx',
             'fire', 'fire-ctx', 'processEvent', 'processEvent-mapped', 'processDataChange']

        and: 'the scanning entry points name the trigger that fired, or report that none did'
        outcomes.contains("processEvent:true:on-paid:$succeeded".toString())
        outcomes.contains("processEvent-mapped:true:on-mapped:$succeeded".toString())
        outcomes.contains('processEvent-unknown:false:null:false')
        outcomes.contains("processDataChange:when-registered:$succeeded".toString())

        and: 'the queries answer what those calls then bore out'
        outcomes.findAll { it.startsWith('can') || it.startsWith('available') } ==
            ['canTransitionTo:true:true', 'canFire:true:true', 'canExecute:true:true', 'availableTransitions:[t]:[t]']
    }

    def 'every listener hook fires in both forms'() {
        given:
        def sm = JavaDslSurface.listenerHookShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then:
        result.success
        order.trail.containsAll(['s-exit', 't-complete', 'START:t:direct:-', 'COMPLETE:t:direct:true',
                                 'g-action-start', 'g-action-complete', 'g-action-complete-cfg',
                                 'START:record:STEP:record:t:true:true',
                                 'COMPLETE:record:STEP:record:t:true:false',
                                 'EXIT:s1:t', 'ENTRY:s2:t', 'any:START', 'any:COMPLETE'])

        and: 'nothing failed'
        !order.trail.any { it.contains('error') }

        cleanup:
        sm.close()
    }

    def 'the registration shapes build and run'() {
        given:
        def sm = JavaDslSurface.registrationShapes()
        def order = new JavaDslSurface.Order()

        when:
        def result = sm.entity(order).transitionTo('s2', new JavaDslSurface.OrderCtx())

        then: 'the routed container ran its member, and the first branch won'
        result.success
        order.trail == ['self-compensating', 'notify:o-1', 'labelled']

        cleanup:
        sm.close()
    }

    def 'a definition is replaced in place, and the next transition runs the new one'() {
        expect: 'generation 1 before the swap, 2 after, and one line from each version'
        JavaDslSurface.definitionReplacement() == '1:2:first,second'
    }

    def 'a refusal carries the ids a host would otherwise parse out of a message'() {
        expect:
        JavaDslSurface.refusalIds() == 'never:PRE_CONDITION:t'
    }

    def 'a choice matching nothing is reported by its path, with its id as the leaf'() {
        expect:
        JavaDslSurface.noMatchRefusalIds() == 'op/route:route'
    }

    def 'one set of components, written against a shared trait, drives a machine per entity type'() {
        given: 'two machines built from the same component instances'
        def (orders, shipments) = JavaDslSurface.sharedAcrossEntityTypes()
        def order = new JavaDslSurface.Order()
        def shipment = new JavaDslSurface.Shipment()

        when:
        def orderResult = orders.entity(order).transitionTo('s2')
        def shipmentResult = shipments.entity(shipment).transitionTo('s2')

        then: 'the shared resolver and applier drove both'
        orderResult.success
        shipmentResult.success
        order.currentState() == 's2'
        shipment.currentState() == 's2'

        and: 'the shared step ran at each of its three positions, on either entity'
        order.trail().count { it == 'tracked' } == 3
        shipment.trail().count { it == 'tracked' } == 3

        and: 'and so did each listener category'
        order.trail().any { it.startsWith('state:') }
        order.trail().any { it.startsWith('transition:') }
        order.trail().any { it.startsWith('action:') }
        shipment.trail().any { it.startsWith('state:') }
        shipment.trail().any { it.startsWith('transition:') }
        shipment.trail().any { it.startsWith('action:') }

        cleanup:
        orders.close()
        shipments.close()
    }

    def 'the state machine reports its own metadata, and an expression can pass the entity whole'() {
        expect:
        JavaDslSurface.stateMachineMetadata() == 'orders:3:true'
    }

    def 'a component library is a generic method reference, attached through include'() {
        expect:
        JavaDslSurface.includeShape() == ['tracked']
    }

    def 'a bean resolver is a method reference, and an expression condition reaches it'() {
        expect:
        JavaDslSurface.beanResolverShape()
    }

    def 'an execution id factory is a lambda, and its id reaches the step and the result'() {
        expect:
        JavaDslSurface.executionIdShape() == 'req-1|req-1'
    }

    def 'a transition leaving several states is declared in both context shapes'() {
        expect:
        JavaDslSurface.severalSourceShapes() == 's1:s3:s2'
    }

    def 'one registered trigger sits on two transitions and fires from either state'() {
        expect:
        JavaDslSurface.sharedTriggerShapes() == 'from-s1:from-s2:untyped-event:typed-data:from-s1:false'
    }

    def 'every listener registration form attaches by id, across categories'() {
        expect: 'each attachment that fires delivered - a dropped one changes the sequence, not just its length'
        // The error hooks never fire on this success path; the build resolving their by-id references is their proof.
        JavaDslSurface.listenerRegistrationShapes() ==
            ('START,typed-transition-cfg,any,START,untyped-action,recording,typed-action-lambda,'
                + 'typed-action-cfg,untyped-action,untyped-action,recording,typed-action-cfg,'
                + 'typed-action-cfg,untyped-action,untyped-action,recording,typed-action-cfg,'
                + 'typed-transition-lambda,any,EXIT,exit-audit,ENTRY')
    }

    def 'a rejected transition notifies both rejected hooks in every form, its own first'() {
        expect:
        JavaDslSurface.rejectedListenerShapes() ==
            't-rejected:false,REJECTED:t:direct:false,typed-rejected:REJECTED,g-rejected,g-rejected-cfg,any:REJECTED'
    }

    def 'a listener declared in place at several hooks under one id is a listener per hook'() {
        expect:
        JavaDslSurface.inPlaceListenerShapes() == 'transition-START,action-START,body,transition-COMPLETE'
    }

    def 'a component factory is a lambda, and may delegate to the reflective default'() {
        expect:
        JavaDslSurface.componentFactoryShapes() == 'TrackStep:true:OrderIsOpen'
    }

    private static boolean waitFor(Closure<Boolean> condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (condition.call()) {
                return true
            }
            Thread.sleep(10)
        }
        return false
    }
}
