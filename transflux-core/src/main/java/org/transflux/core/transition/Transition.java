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

package org.transflux.core.transition;

/**
 * A transition between two states — the path an entity may take out of one state and into
 * another, together with the operation, conditions, triggers and listeners declared on it.
 * <p>
 * This is the read-only runtime view: it answers what the transition <em>is</em> and which execution
 * of it is running, and nothing it exposes can run work or change anything. One view is handed out
 * per execution, so everything an execution reaches sees the same execution id. Views of one
 * transition from two executions are not equal: tell transitions apart by {@link #getId()}.
 *
 * <p>Transitions are the core mechanism through which entities move through their lifecycle,
 * coordinating business logic, error handling, and compensation patterns similar to the Saga
 * pattern.
 *
 * <p>Every piece of host code an execution reaches - a step, a condition, a listener, a data
 * trigger's gate - receives this view. None of them can run other actions: what runs, and in
 * what order, is declared in the definition.
 *
 * <p>Configuration of transitions (actions, conditions, triggers, listeners) is done on
 * {@link TransitionDef} during state machine construction, not on this runtime interface.
 */
public interface Transition {

    /**
     * Returns this transition's id - the one it was declared under.
     *
     * @return the id; never {@code null} or blank
     */
    String getId();

    /**
     * Returns the state this transition leaves. A transition declared with several source states
     * reports the one this execution left.
     *
     * @return the source state identifier; never {@code null} or blank
     */
    String getSourceStateId();

    /**
     * Returns the identifier of the target state to which the entity will transition.
     * <p>
     * The target state ID must correspond to a state defined in the state machine.
     * Upon successful completion of the transition, the entity will be in the target state.
     *
     * @return the target state identifier; never {@code null} or blank
     */
    String getTargetStateId();

    /**
     * Returns the id of the execution this view belongs to - the one {@link TransitionResult#executionId()}
     * reports, and a transition's async actions carry. A view belonging to no execution, which a query
     * such as {@code canFire} or a data trigger's gate receives, has none.
     *
     * @return the execution id, or {@code null} outside an execution
     */
    String getExecutionId();
}
