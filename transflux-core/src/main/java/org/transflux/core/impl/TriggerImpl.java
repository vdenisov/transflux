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
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.trigger.Trigger;

import java.util.List;

import static org.transflux.core.Preconditions.requireNotBlank;

/**
 * Shared base for the runtime trigger family, carrying the id that makes up the whole of the public
 * {@link Trigger} contract.
 * <p>
 * Beyond the id it declares the two seams the dispatch path needs from every kind: the
 * pre-conditions a trigger contributes on top of its transition's own gate, and whether the trigger
 * may be fired directly by the host. Both default to the behaviour of a gate-less, host-driven kind,
 * so a new kind only overrides what actually differs.
 */
sealed abstract class TriggerImpl implements Trigger
    permits ManualTriggerImpl, EventTriggerImpl, DataTriggerImpl {

    private final String id;
    private final ContextMapper<Object, Object, Object> mapping;

    TriggerImpl(String id) {
        this(id, null);
    }

    TriggerImpl(String id, ContextMapper<Object, Object, Object> mapping) {
        requireNotBlank(id, "Trigger ID");
        this.id = id;
        this.mapping = mapping;
    }

    @Override
    public final String getId() {
        return id;
    }

    /**
     * Returns what builds the context of the transition this trigger fires, from the entity and the
     * payload; a manual trigger is handed its context by the host and has none.
     *
     * @return the mapping, or {@code null} when the transition runs with {@code null}
     */
    ContextMapper<Object, Object, Object> mapping() {
        return mapping;
    }

    /**
     * Returns the pre-conditions this trigger contributes on top of its transition's own, evaluated
     * after them. Kinds whose gate lives elsewhere — an event filter, a data-trigger condition —
     * contribute none.
     *
     * @return the trigger-scoped pre-conditions in declaration order; never {@code null}
     */
    List<? extends BoundCondition<?, ?>> preConditions() {
        return List.of();
    }

    /**
     * Verifies that this trigger may be fired directly by the host. Kinds whose gate is only
     * evaluated by a dispatch entry point reject the attempt, because firing them directly would
     * skip that gate entirely.
     *
     * @throws TransfluxValidationException if this trigger is not directly fireable
     */
    abstract void checkDirectlyFireable();

    /**
     * Builds the refusal a kind which is not directly fireable throws.
     *
     * @param kindPhrase the kind, with its article, e.g. {@code "an event trigger"}
     * @param entryPoint the entry point that fires this kind
     *
     * @return the exception to throw
     */
    TransfluxValidationException notDirectlyFireable(String kindPhrase, String entryPoint) {
        return new TransfluxValidationException(
            "Trigger '" + getId() + "' is " + kindPhrase + " and cannot be fired directly; use " + entryPoint
                + " instead");
    }
}
