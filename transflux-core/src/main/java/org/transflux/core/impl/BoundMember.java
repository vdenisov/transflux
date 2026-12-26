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

/**
 * A member of an ordered action list, resolved: the bound action and its call-site context mapping.
 * A declarative container, a choice's branches and a transition's body dispatch theirs through
 * {@link #dispatch}; a transition's async actions run each on an execution of its own.
 *
 * @param action the bound action this position invokes
 * @param mapper the call-site mapping, or {@code null} for pass-through
 * @param calleeContext the context type the action was declared against, which a mapped call
 *                      site's result is checked against at dispatch
 * @param reference whether the member names a registered action, rather than declaring one in place
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
record BoundMember<T, C>(BoundAction<T, C> action, ContextMapper<Object, Object, Object> mapper,
                         Class<?> calleeContext, boolean reference) {

    /**
     * Binds a member referencing a registered action.
     *
     * @param callee the resolved action, tagged with the context type it was declared against
     * @param mapper the call-site mapping, or {@code null} for pass-through
     * @param <T> the entity type
     * @param <C> the context type
     *
     * @return the bound member
     */
    @SuppressWarnings("unchecked")
    static <T, C> BoundMember<T, C> of(BuildContext.RegisteredAction<T> callee,
                                       ContextMapper<Object, Object, Object> mapper) {
        return new BoundMember<>((BoundAction<T, C>) callee.bound(), mapper, callee.contextType(), true);
    }

    /**
     * Invokes this member against the supplied execution.
     *
     * <p>Every member goes through {@link LiveExecution#runAction}, whatever form it was
     * authored in, so compensation capture, id recording and nesting are identical here and at
     * every other dispatch site. Pass-through mode runs the member against the parent context
     * verbatim; mapped mode produces a child context via {@code mapTo}, runs against it, then
     * folds back through {@code mapFrom} on success.
     *
     * <p>Mapper failure attribution: a {@code mapTo} failure throws before the member starts
     * and therefore surfaces as a parent member failure at the member's position — no
     * action paths are recorded for it, and no compensation is captured for it either. A
     * {@code mapFrom} failure throws after the member has returned successfully, so its
     * action paths are already on the executed path; the failure attaches to the
     * parent's position and is treated as a parent failure. The child's own completion stands,
     * but its compensations still run: a compensation is captured before the action executes and
     * the enclosing transition drains the whole stack on any failure, whatever completed.
     *
     * @param execution the execution this member runs against
     * @param context the context of the action this member belongs to; may be {@code null}
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    void dispatch(LiveExecution<T, C> execution, C context) {
        execution.runAction((BoundAction) action, context, mapper, calleeContext);
    }
}
