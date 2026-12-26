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

import java.util.List;
import java.util.Map;

import static org.transflux.core.Preconditions.requireNotNull;
import static org.transflux.core.impl.ValidationUtils.warnIfSet;

/**
 * Shared base for the trigger definition family.
 * <p>
 * A trigger is either declared in place on a transition, which then owns it, or registered on the
 * state machine and attached by id. The owner is what tells the two apart: one declared in place
 * takes its owner's context and is visible to it alone, while a registration has no owner and
 * carries a context of its own.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
sealed abstract class TriggerDefImpl<T, C>
    extends IdentifiedDefImpl
    permits ManualTriggerDefImpl, EventTriggerDefImpl, DataTriggerDefImpl {

    private final TransitionDefImpl<T, C> owner;
    private final Class<C> registeredContext;
    private ContextMapper<Object, Object, Object> mapping;

    /** A trigger declared in place on a transition, which is the only one that may attach it. */
    TriggerDefImpl(String id, String kind, TransitionDefImpl<T, C> owner) {
        super(id, kind, "Trigger ID");
        requireNotNull(owner, "Trigger transition");
        this.owner = owner;
        this.registeredContext = null;
    }

    /** A trigger registered on the state machine, which any number of transitions may attach. */
    TriggerDefImpl(String id, String kind, Class<C> contextType) {
        super(id, kind, "Trigger ID");
        requireNotNull(contextType, "Trigger context type");
        this.owner = null;
        this.registeredContext = contextType;
    }

    /**
     * Returns the context class this trigger runs against - a registration's own, or the enclosing
     * transition's.
     *
     * @return the context type; never {@code null}
     */
    public Class<C> getContextType() {
        return owner == null ? registeredContext : owner.getContextType();
    }

    /**
     * @return the transition declaring this trigger in place, or {@code null} for a registration
     */
    TransitionDefImpl<T, C> getOwner() {
        return owner;
    }

    /**
     * Reports whether this trigger builds its transition's context itself rather than being handed
     * one by the host, which is what the build checks a mapping, and a registration's context,
     * against.
     *
     * @return {@code true} for a kind the framework selects
     */
    boolean suppliesContext() {
        return false;
    }

    /**
     * Returns the context this trigger's own conditions run against, which a reference among them
     * is checked against.
     *
     * @param runsAgainst the context the trigger runs against: its transition's, or its
     *                    registration's
     *
     * @return that context, or {@code null} where the conditions run before any context exists
     */
    Class<?> conditionContext(Class<?> runsAgainst) {
        return runsAgainst;
    }

    /**
     * @return the mapping declared on this trigger, erased; {@code null} when none was
     */
    ContextMapper<Object, Object, Object> mapping() {
        return mapping;
    }

    /**
     * Records the mapping a kind that {@link #suppliesContext() supplies its context} declared;
     * a second one replaces the first with a warning.
     *
     * @param incoming the mapping; never {@code null}
     */
    // Erased here: the runtime hands a mapping Objects, and checks what it produces at dispatch.
    @SuppressWarnings("unchecked")
    void setMapping(ContextMapper<?, ?, ?> incoming) {
        requireConfigurerActive("mapping");
        requireNotNull(incoming, "Mapping");
        warnIfSet(mapping != null, "Mapping", defLabel(), Loggers.BUILD_VALIDATION);
        mapping = (ContextMapper<Object, Object, Object>) incoming;
    }

    /**
     * Returns the conditions this trigger carries, which the build claims and checks like any
     * other condition declared in place.
     *
     * @return the descriptors, in declaration order; possibly empty
     */
    abstract List<ConditionDescriptor> conditionDescriptors();

    /**
     * Names what {@link #conditionDescriptors()} are, as a rejection of one of them names it; a
     * kind that carries conditions names its own.
     *
     * @return such as {@code pre-condition}
     */
    String conditionRole() {
        return "condition";
    }

    /**
     * Resolves this definition into the runtime trigger.
     *
     * @param registry the state machine's resolved conditions
     * @param evaluator the evaluator its expressions bind through
     *
     * @return the runtime trigger
     *
     * @throws TransfluxValidationException if the definition is incomplete
     */
    abstract TriggerImpl buildBound(Map<String, BoundCondition<T, C>> registry, SpelConditionEvaluator evaluator);
}
