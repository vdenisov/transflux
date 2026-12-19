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

package org.transflux.core.action

import org.transflux.core.transition.AsyncActionsDef
import org.transflux.core.transition.TransitionDef
import spock.lang.Specification

import java.lang.reflect.ParameterizedType

/**
 * The member grammar is public contract: five positions hold an ordered action list, and a host
 * writing one should not have to remember which subset that position happens to admit. Nothing
 * else notices when they drift apart, so the shape is pinned here.
 */
class ActionSequenceSpec extends Specification {

    /**
     * The five positions that hold an ordered list of actions. A transition is one of them: its
     * body is a member list, and what it carries beyond the list - states, conditions, triggers,
     * the commit - is around the list rather than in it. Its async actions are the fifth.
     */
    private static final List<Class<?>> SEQUENCES =
        [OperationDef, BranchDef, DefaultBranchDef, TransitionDef, AsyncActionsDef]

    def '#type binds ActionSequence to itself, so a chain keeps its concrete type'() {
        when: 'the ActionSequence among the type\'s generic interfaces'
        def bound = type.genericInterfaces
            .findAll { it instanceof ParameterizedType }
            .find { ((ParameterizedType) it).rawType == ActionSequence }

        then: 'its SELF argument is the subtype itself, not the base'
        bound != null
        ((ParameterizedType) ((ParameterizedType) bound).actualTypeArguments[2]).rawType == type

        where:
        type << SEQUENCES
    }

    def 'the declared member grammar is exactly the documented one'() {
        expect: 'a widening is a deliberate edit here, not a side effect elsewhere'
        signatures(ActionSequence).toSorted() == [
            'choice(java.lang.String,java.lang.Class<N>,java.lang.String,java.util.function.Consumer<org.transflux.core.action.ChoiceDef<T, N>>)',
            'choice(java.lang.String,java.lang.Class<N>,java.util.function.Consumer<org.transflux.core.action.ChoiceDef<T, N>>)',
            'choice(java.lang.String,java.lang.Class<N>,org.transflux.core.action.ContextMapper<C, N>,java.util.function.Consumer<org.transflux.core.action.ChoiceDef<T, N>>)',
            'choice(java.lang.String,java.util.function.Consumer<org.transflux.core.action.ChoiceDef<T, C>>)',
            'fork(java.lang.String)',
            'fork(java.lang.String,java.lang.String)',
            'fork(java.lang.String,java.lang.String,org.transflux.core.action.AsyncRejectionPolicy)',
            'fork(java.lang.String,org.transflux.core.action.AsyncRejectionPolicy)',
            'fork(java.lang.String,org.transflux.core.action.ContextMapper<C, ?>)',
            'fork(java.lang.String,org.transflux.core.action.ContextMapper<C, ?>,org.transflux.core.action.AsyncRejectionPolicy)',
            'forkChoice(java.lang.String,java.lang.Class<N>,java.lang.String,java.util.function.Consumer<org.transflux.core.action.ChoiceDef<T, N>>)',
            'forkChoice(java.lang.String,java.lang.Class<N>,java.util.function.Consumer<org.transflux.core.action.ChoiceDef<T, N>>)',
            'forkChoice(java.lang.String,java.lang.Class<N>,org.transflux.core.action.ContextMapper<C, N>,java.util.function.Consumer<org.transflux.core.action.ChoiceDef<T, N>>)',
            'forkChoice(java.lang.String,java.util.function.Consumer<org.transflux.core.action.ChoiceDef<T, C>>)',
            'forkOperation(java.lang.String,java.lang.Class<N>,java.lang.String,java.util.function.Consumer<org.transflux.core.action.OperationDef<T, N>>)',
            'forkOperation(java.lang.String,java.lang.Class<N>,java.util.function.Consumer<org.transflux.core.action.OperationDef<T, N>>)',
            'forkOperation(java.lang.String,java.lang.Class<N>,org.transflux.core.action.ContextMapper<C, N>,java.util.function.Consumer<org.transflux.core.action.OperationDef<T, N>>)',
            'forkOperation(java.lang.String,java.util.function.Consumer<org.transflux.core.action.OperationDef<T, C>>)',
            'forkStep(java.lang.String,java.lang.Class<N>,java.lang.String,java.util.function.Consumer<org.transflux.core.action.StepDef<T, N>>)',
            'forkStep(java.lang.String,java.lang.Class<N>,java.lang.String,org.transflux.core.action.Step<? super T, N>)',
            'forkStep(java.lang.String,java.lang.Class<N>,java.util.function.Consumer<org.transflux.core.action.StepDef<T, N>>)',
            'forkStep(java.lang.String,java.lang.Class<N>,org.transflux.core.action.ContextMapper<C, N>,java.util.function.Consumer<org.transflux.core.action.StepDef<T, N>>)',
            'forkStep(java.lang.String,java.lang.Class<N>,org.transflux.core.action.ContextMapper<C, N>,org.transflux.core.action.Step<? super T, N>)',
            'forkStep(java.lang.String,java.lang.Class<N>,org.transflux.core.action.Step<? super T, N>)',
            'forkStep(java.lang.String,java.util.function.Consumer<org.transflux.core.action.StepDef<T, C>>)',
            'forkStep(java.lang.String,org.transflux.core.action.Step<? super T, C>)',
            'operation(java.lang.String,java.lang.Class<N>,java.lang.String,java.util.function.Consumer<org.transflux.core.action.OperationDef<T, N>>)',
            'operation(java.lang.String,java.lang.Class<N>,java.util.function.Consumer<org.transflux.core.action.OperationDef<T, N>>)',
            'operation(java.lang.String,java.lang.Class<N>,org.transflux.core.action.ContextMapper<C, N>,java.util.function.Consumer<org.transflux.core.action.OperationDef<T, N>>)',
            'operation(java.lang.String,java.util.function.Consumer<org.transflux.core.action.OperationDef<T, C>>)',
            'run(java.lang.String)',
            'run(java.lang.String,java.lang.String)',
            'run(java.lang.String,org.transflux.core.action.ContextMapper<C, ?>)',
            'step(java.lang.String,java.lang.Class<N>,java.lang.String,java.util.function.Consumer<org.transflux.core.action.StepDef<T, N>>)',
            'step(java.lang.String,java.lang.Class<N>,java.lang.String,org.transflux.core.action.Step<? super T, N>)',
            'step(java.lang.String,java.lang.Class<N>,java.util.function.Consumer<org.transflux.core.action.StepDef<T, N>>)',
            'step(java.lang.String,java.lang.Class<N>,org.transflux.core.action.ContextMapper<C, N>,java.util.function.Consumer<org.transflux.core.action.StepDef<T, N>>)',
            'step(java.lang.String,java.lang.Class<N>,org.transflux.core.action.ContextMapper<C, N>,org.transflux.core.action.Step<? super T, N>)',
            'step(java.lang.String,java.lang.Class<N>,org.transflux.core.action.Step<? super T, N>)',
            'step(java.lang.String,java.util.function.Consumer<org.transflux.core.action.StepDef<T, C>>)',
            'step(java.lang.String,org.transflux.core.action.Step<? super T, C>)',
        ]
    }

    def '#type offers every member form'() {
        expect:
        signatures(type).containsAll(signatures(ActionSequence))

        where:
        type << SEQUENCES
    }

    def '#type declares no member form of its own'() {
        expect: 'the grammar lives in exactly one place, so the five cannot drift'
        type.declaredMethods*.name.toSet()
            .intersect(['run', 'fork', 'step', 'choice', 'operation',
                        'forkStep', 'forkChoice', 'forkOperation'].toSet()).isEmpty()

        where:
        type << SEQUENCES
    }

    private static Set<String> signatures(Class<?> type) {
        return type.methods
            .collect { "${it.name}(${it.genericParameterTypes*.typeName.join(',')})".toString() }
            .toSet()
    }
}
