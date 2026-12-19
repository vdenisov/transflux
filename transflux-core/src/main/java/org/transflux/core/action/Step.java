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

package org.transflux.core.action;

import org.transflux.core.transition.Transition;

/**
 * A step: the Java body of an action, and the one action form a host implements. Operations and
 * choices are declared, and the framework runs them.
 * <p>
 * A step is entity-aware: it receives the entity under transition along with the host-supplied
 * context and the read-only {@link Transition} it runs inside. It is a leaf: it does its work and
 * returns, and cannot run other actions - what runs, and in what order, is declared in the
 * definition. Parallelism it needs it does itself, returning once it is done.
 *
 * <p>A step carries no identity. Identity and declared context type live on the def side, which
 * pairs the executable with a framework-owned id. The same class or instance can therefore be
 * registered under multiple ids in the same state machine.
 *
 * <p>The method returns {@code void}: side effects on the entity and any results the caller
 * cares about flow through the host-supplied context object.
 *
 * <p><b>Do not assume an invocation has an instance to itself.</b> Nothing promises that each call
 * site, or each invocation, is given its own object. A registration may be an instance the host
 * built and handed over; one object normally serves every call site that reaches it, and the
 * host may be sharing it more widely still.
 *
 * <p>Invocations can also overlap in time. A host driving two transitions at once is enough for
 * that on its own, and a transition's async actions (see
 * {@link org.transflux.core.transition.TransitionDef#asyncActions TransitionDef.asyncActions(...)})
 * run while its caller goes on - beside that caller's next transition, or another one's async actions.
 * Implementations should therefore be stateless, or thread-safe about whatever state they keep.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 */
@FunctionalInterface
public interface Step<T, C> {

    /**
     * Runs the step's business logic.
     *
     * @param entity the entity undergoing the transition; never {@code null}
     * @param context the host-supplied context for this execution; may be {@code null} when
     *                the caller opted not to attach one
     * @param transition the transition this step is running inside
     */
    void execute(T entity, C context, Transition transition);

    /**
     * Returns the {@link Compensation} that rolls back this step's effects, or {@code null}
     * when this step has nothing to roll back.
     * <p>
     * The runtime invokes this method at most once per invocation, <em>before</em>
     * {@link #execute(Object, Object, Transition)} runs. The returned compensation is pushed
     * onto the per-execution LIFO rollback stack at that point; if the enclosing transition
     * later fails (this step's own {@code execute} throws, or a subsequent one does), the
     * stack is drained in reverse-push order and each compensation runs in turn.
     *
     * <p><b>This is the last of the three channels a compensation can come from, and it is
     * consulted only when nothing more specific already answers every failure.</b> One step runs
     * one compensation, so a compensation declared on the def through
     * {@link ActionDef#withCompensation(Compensation) ActionDef.withCompensation(...)} suppresses this method entirely - it is the more specific
     * statement, and it answers every failure anyway.
     * {@link ActionDef#forException(Class, Compensation) forException(...)}
     * routes do not suppress it: a route that misses has said nothing about the failure at hand, so
     * what this method returns stays in place as the fallback those routes fall through to.
     *
     * <p>Treat this method as a source of a rollback handler and nothing else: any side effect
     * performed inside it stops happening the day someone declares a def-side compensation, with
     * no other change to this class.
     *
     * <p>Capturing the compensation before {@code execute} is deliberate: a step that throws
     * partway through producing side effects - created remote entities, inserted database rows,
     * published messages - should still have its compensation invoked so the partial work can
     * be cleaned up. The {@code entity} and {@code context} references handed in here are the
     * same references {@code execute} will see; the compensation is free to close over them and
     * read whatever state {@code execute} has accumulated by the time the rollback runs (for
     * example, a list of created ids the step appends to as it goes).
     *
     * <p>If the compensation depends on completion-time state (e.g. a "before" snapshot of the
     * entity), write that state into the entity or context during {@code execute} and have the
     * returned compensation read it back at rollback time.
     *
     * <p>Returning {@code null} means "no compensation registered for this step's effects" and
     * leaves the rollback stack unchanged.
     *
     * @param entity the entity this step is about to be invoked against; never {@code null}
     * @param context the host-supplied context this step is about to be invoked against; may
     *                be {@code null} when the caller opted not to attach one
     *
     * @return the compensation to register against this step's id, or {@code null}
     */
    default Compensation<T, C> getCompensation(T entity, C context) {
        return null;
    }
}
