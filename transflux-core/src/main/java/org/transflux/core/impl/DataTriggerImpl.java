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

import org.transflux.core.action.ContextMapper;
import org.transflux.core.trigger.DataTrigger;

import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Runtime data trigger paired with its resolved gate condition and the mapping that builds its
 * transition's context.
 * <p>
 * Implements the public {@link DataTrigger} view. The gate is evaluated, against no context, during
 * {@code processDataChange} dispatch to decide whether the trigger fires.
 *
 * @param <T> the entity type the surrounding state machine manages
 */
final class DataTriggerImpl<T> extends TriggerImpl implements DataTrigger {

    private final BoundCondition<T, Object> gate;

    DataTriggerImpl(String id, BoundCondition<T, Object> gate, ContextMapper<Object, Object, Object> mapping) {
        super(id, mapping);
        requireNotNull(gate, "Trigger gate condition");
        this.gate = gate;
    }

    /**
     * Returns the resolved gate condition deciding whether this trigger fires.
     *
     * @return the bound gate condition
     */
    BoundCondition<T, Object> gate() {
        return gate;
    }

    @Override
    void checkDirectlyFireable() {
        throw notDirectlyFireable("a data trigger", "processDataChange()");
    }
}
