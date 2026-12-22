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

import org.transflux.core.state.State;
import org.transflux.core.state.StateDef;

/**
 * Default implementation of the {@link State} interface.
 * <p>
 * This implementation provides a straightforward concrete state that can be constructed from a
 * {@link StateDef} definition. It stores the state's identifier as an immutable property and
 * provides standard implementations for equality and hash code based on the state identifier.
 * 
 * <p>StateImpl instances are typically created internally by the framework during
 * state machine construction and should not be instantiated directly by client code.
 * 
 */
class StateImpl implements State {
    private final String id;

    /**
     * Constructs a new {@code StateImpl} from the provided state definition.
     * <p>
     * This package-private constructor is used internally by the framework to create
     * state instances during state machine construction, from a def whose id was validated when it
     * was declared.
     *
     * @param stateDef the state definition to construct this state from
     */
    StateImpl(StateDefImpl<?> stateDef) {
        this.id = stateDef.getId();
    }

    /**
     * {@inheritDoc}
     */
    public String getId() {
        return id;
    }

    @Override
    public String toString() {
        return "StateImpl{" +
            "id='" + id + '\'' +
            '}';
    }

    @Override
    public final boolean equals(Object o) {
        if (!(o instanceof StateImpl that)) return false;
        return id.equals(that.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }
}

