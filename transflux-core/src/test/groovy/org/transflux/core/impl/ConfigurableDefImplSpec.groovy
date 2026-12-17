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
//file:noinspection GroovyPointlessBoolean

package org.transflux.core.impl

import org.transflux.core.exception.TransfluxValidationException
import org.transflux.core.action.Compensation
import org.transflux.core.action.ContextMapper
import org.transflux.core.action.NoMatchBehavior
import org.transflux.core.action.Action
import org.transflux.core.action.ActionListener
import org.transflux.core.transition.TransitionListener
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Consumer

class ConfigurableDefImplSpec extends Specification {

    static final Action<Object, Object> NOOP_OP = { e, c, t -> } as Action
    static final ContextMapper<Object, Object> IDENTITY = { p -> p } as ContextMapper
    static final Action<Object, Object> NOOP_STEP = { e, c, t -> } as Action
    static final Compensation<Object, Object> NOOP_COMP = { e, c -> } as Compensation

    def 'requireConfigurerActive should throw before beginConfigurer'() {
        given:
        def def_ = new IdLessDef("foo")

        when:
        def_.callMutator()

        then:
        def ex = thrown(TransfluxValidationException)
        ex.message.contains("foo-scope")
        ex.message.contains("'doStuff'")
    }

    def 'requireConfigurerActive should not throw between begin and end'() {
        given:
        def def_ = new IdLessDef("foo")
        def_.beginConfigurer()

        when:
        def_.callMutator()

        then:
        noExceptionThrown()
    }

    def 'requireConfigurerActive should throw again after endConfigurer'() {
        given:
        def def_ = new IdLessDef("foo")
        def_.beginConfigurer()
        def_.endConfigurer()

        when:
        def_.callMutator()

        then:
        thrown(TransfluxValidationException)
    }

    def 'runConfigurer should set the flag for the duration of the lambda and clear on normal return'() {
        given:
        def def_ = new IdLessDef("foo")
        def insideFlag = null

        when:
        ConfigurableDefImpl.runConfigurer(def_, { d ->
            insideFlag = d.isActive()
        })

        then:
        insideFlag == true
        !def_.isActive()
    }

    def 'runConfigurer should clear the flag even when the lambda throws'() {
        given:
        def def_ = new IdLessDef("foo")

        when:
        ConfigurableDefImpl.runConfigurer(def_, { d -> throw new RuntimeException("boom") })

        then:
        thrown(RuntimeException)
        !def_.isActive()
    }

    def 'id-bearing subclass should embed defKind and id into the guard message'() {
        given:
        def def_ = new TestIdDef("bar")

        when:
        def_.withName("name")

        then:
        def ex = thrown(TransfluxValidationException)
        ex.message.contains("test 'bar'")
    }

    def 'id-less subclass should embed its own defLabel into the guard message'() {
        given:
        def def_ = new IdLessDef("baz")

        when:
        def_.callMutator()

        then:
        def ex = thrown(TransfluxValidationException)
        ex.message.contains("baz-scope")
    }

    @Unroll
    def 'post-configurer #mutator on #desc throws naming the def'() {
        given: 'a real def whose configurer has begun and returned'
        def def_ = factory.call()
        def_.beginConfigurer()
        def_.endConfigurer()

        when: 'a mutator is invoked after the configurer returned'
        action.call(def_)

        then: 'the guard rejects it, naming the def and the inert-reference reason'
        def e = thrown(TransfluxValidationException)
        e.message.contains(label)
        e.message.contains("after its configurer has returned")

        where:
        desc                  | mutator              | factory                                                  | action                                    | label
        'composite operation' | 'step'               | { new OperationDefImpl<Object, Object>('op1') } | { it.run('s') }                          | "operation 'op1'"
        'composite operation' | 'operation'          | { new OperationDefImpl<Object, Object>('op1') } | { it.run('o') }                     | "operation 'op1'"
        'composite operation' | 'fork'               | { new OperationDefImpl<Object, Object>('op1') } | { it.fork('f') }                          | "operation 'op1'"
        'composite operation' | 'choice'        | { new OperationDefImpl<Object, Object>('op1') } | { it.choice('cc', {}) }              | "operation 'op1'"
        'composite operation' | 'step(ctx)'          | { new OperationDefImpl<Object, Object>('op1') } | { it.step('s', Object, NOOP_OP) }         | "operation 'op1'"
        'composite operation' | 'operation(ctx,map)' | { new OperationDefImpl<Object, Object>('op1') } | { it.operation('o', Object, IDENTITY, {}) } | "operation 'op1'"
        'composite operation' | 'withName'           | { new OperationDefImpl<Object, Object>('op1') } | { it.withName('n') }                      | "operation 'op1'"
        'composite operation' | 'withCompensation'   | { new OperationDefImpl<Object, Object>('op1') } | { it.withCompensation(NOOP_COMP) }        | "operation 'op1'"
        'composite operation' | 'forException'       | { new OperationDefImpl<Object, Object>('op1') } | { it.forException(RuntimeException) }     | "operation 'op1'"
        'composite operation' | 'disableGlobalListener' | { new OperationDefImpl<Object, Object>('op1') } | { it.disableGlobalListener('g') }      | "operation 'op1'"
        'composite operation' | 'disableGlobalListeners' | { new OperationDefImpl<Object, Object>('op1') } | { it.disableGlobalListeners('g', 'h') } | "operation 'op1'"
        'composite operation' | 'disableAllGlobalListeners' | { new OperationDefImpl<Object, Object>('op1') } | { it.disableAllGlobalListeners() } | "operation 'op1'"
        'step'                | 'using'              | { new StepDefImpl<Object, Object>('op1') }    | { it.using(NOOP_OP) }                     | "step 'op1'"
        'step'                | 'withName'           | { new StepDefImpl<Object, Object>('op1') }    | { it.withName('n') }                      | "step 'op1'"
        'step'                | 'withCompensation'   | { new StepDefImpl<Object, Object>('op1') }    | { it.withCompensation(NOOP_COMP) }        | "step 'op1'"
        'step'                | 'forException'       | { new StepDefImpl<Object, Object>('op1') }    | { it.forException(RuntimeException) }     | "step 'op1'"
        'step'                | 'disableGlobalListener' | { new StepDefImpl<Object, Object>('op1') }  | { it.disableGlobalListener('g') }         | "step 'op1'"
        'step'                | 'disableGlobalListeners' | { new StepDefImpl<Object, Object>('op1') } | { it.disableGlobalListeners('g', 'h') }   | "step 'op1'"
        'choice'    | 'branch'             | { new ChoiceDefImpl<Object, Object>('c1') }     | { it.branch('b', {}) }                    | "choice 'c1'"
        'choice'    | 'defaultBranch'      | { new ChoiceDefImpl<Object, Object>('c1') }     | { it.defaultBranch({}) }                  | "choice 'c1'"
        'choice'    | 'onNoMatch'          | { new ChoiceDefImpl<Object, Object>('c1') }     | { it.onNoMatch(NoMatchBehavior.SILENT) }  | "choice 'c1'"
        'choice'    | 'withName'           | { new ChoiceDefImpl<Object, Object>('c1') }     | { it.withName('n') }                      | "choice 'c1'"
        'choice'    | 'withCompensation'   | { new ChoiceDefImpl<Object, Object>('c1') }     | { it.withCompensation(NOOP_COMP) }        | "choice 'c1'"
        'choice'    | 'forException'       | { new ChoiceDefImpl<Object, Object>('c1') }     | { it.forException(RuntimeException) }     | "choice 'c1'"
        'choice'    | 'disableGlobalListeners' | { new ChoiceDefImpl<Object, Object>('c1') } | { it.disableGlobalListeners('g', 'h') } | "choice 'c1'"
        'choice'    | 'disableAllGlobalListeners' | { new ChoiceDefImpl<Object, Object>('c1') } | { it.disableAllGlobalListeners() }  | "choice 'c1'"
        'branch'              | 'condition'          | { new BranchDefImpl<Object, Object>('b1') }              | { it.condition('cnd') }                   | "branch 'b1'"
        'branch'              | 'step'               | { new BranchDefImpl<Object, Object>('b1') }              | { it.run('s') }                          | "branch 'b1'"
        'default branch'      | 'step'               | { new DefaultBranchDefImpl<Object, Object>() }           | { it.run('s') }                          | 'default branch'
        'forContext scope'    | 'step'               | { newScope() }                                           | { it.step('s', NOOP_STEP) }               | 'forContext scope for Object'
        'forContext scope'    | 'condition'          | { newScope() }                                           | { it.condition('cnd', 'entity != null') } | 'forContext scope for Object'
        'forContext scope'    | 'compositeOperation' | { newScope() }                                           | { it.operation('co', {}) }       | 'forContext scope for Object'
        'forContext scope'    | 'operation'          | { newScope() }                                           | { it.step('o', NOOP_OP) }            | 'forContext scope for Object'
        'forContext scope'    | 'transitionListener' | { newScope() }                                           | { it.transitionListener('l', { en, c, x -> } as TransitionListener) } | 'forContext scope for Object'
        'forContext scope'    | 'transitionListener cfg' | { newScope() }                                       | { it.transitionListener('l', { l -> } as Consumer) } | 'forContext scope for Object'
        'forContext scope'    | 'actionListener'     | { newScope() }                                           | { it.actionListener('l', { en, c, x -> } as ActionListener) } | 'forContext scope for Object'
        'forContext scope'    | 'actionListener cfg' | { newScope() }                                           | { it.actionListener('l', { l -> } as Consumer) } | 'forContext scope for Object'
    }

    private static ContextScopeImpl<Object, Object> newScope() {
        return new ContextScopeImpl<Object, Object>(new StateMachineDefImpl<Object>(Object), Object)
    }

    private static class IdLessDef extends ConfigurableDefImpl {
        private final String label

        IdLessDef(String label) {
            this.label = label
        }

        @Override
        protected String defLabel() {
            return label + "-scope"
        }

        void callMutator() {
            requireConfigurerActive("doStuff")
        }

        boolean isActive() {
            try {
                requireConfigurerActive("probe")
                return true
            } catch (TransfluxValidationException ignored) {
                return false
            }
        }
    }

    private static class TestIdDef extends IdentifiedDefImpl<TestIdDef> {
        TestIdDef(String id) {
            super(id, "test", "Test ID")
        }
    }
}
