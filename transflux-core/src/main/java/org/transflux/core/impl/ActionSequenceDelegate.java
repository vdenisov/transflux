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

package org.transflux.core.impl;

import org.transflux.core.action.ActionSequence;
import org.transflux.core.action.ChoiceDef;
import org.transflux.core.action.ContextMapper;
import org.transflux.core.action.OperationDef;
import org.transflux.core.action.Step;
import org.transflux.core.action.StepDef;

import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * The member grammar every position holding an ordered member list shares, written once: each
 * verb records its member on the position's {@link ActionSequenceSink} and returns the position,
 * so the call-site mapper of a form cannot differ between positions.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the context type the members run against
 * @param <SELF> the position's public def type, which every verb returns
 */
interface ActionSequenceDelegate<T, C, SELF extends ActionSequence<T, C, SELF>>
    extends ActionSequence<T, C, SELF> {

    /**
     * Returns the sink this position's members are recorded on.
     *
     * @return the sink
     */
    ActionSequenceSink<T, C> sequenceSink();

    /**
     * Returns the position itself, for the verbs to return.
     *
     * @return this position
     */
    SELF sequenceSelf();

    @Override
    default SELF run(String id) {
        sequenceSink().run(id);
        return sequenceSelf();
    }

    @Override
    default SELF run(String id, String mapperId) {
        sequenceSink().run(id, mapperId);
        return sequenceSelf();
    }

    @Override
    default SELF run(String id, ContextMapper<? super T, ? super C, ?> mapping) {
        sequenceSink().run(id, mapping);
        return sequenceSelf();
    }

    @Override
    default <N> SELF run(String id, BiFunction<? super T, ? super C, ? extends N> to,
                         BiConsumer<? super C, ? super N> from) {
        sequenceSink().run(id, to, from);
        return sequenceSelf();
    }

    @Override
    default SELF step(String id, Step<? super T, ? super C> step) {
        sequenceSink().step(id, step);
        return sequenceSelf();
    }

    @Override
    default SELF step(String id, Consumer<StepDef<T, C>> configurer) {
        sequenceSink().step(id, configurer);
        return sequenceSelf();
    }

    @Override
    default SELF choice(String id, Consumer<ChoiceDef<T, C>> configurer) {
        sequenceSink().choice(id, configurer);
        return sequenceSelf();
    }

    @Override
    default SELF operation(String id, Consumer<OperationDef<T, C>> configurer) {
        sequenceSink().operation(id, configurer);
        return sequenceSelf();
    }
}
