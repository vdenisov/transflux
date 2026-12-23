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

import org.transflux.core.transition.TransitionResult;

/**
 * Rollback contract for the effects of an operation or step.
 * <p>
 * A {@code Compensation} undoes the side effects of a previously executed unit of work. The
 * runtime invokes registered compensations in LIFO order when a transition fails after one or
 * more steps have already run, giving each unit of work a chance to clean up before the
 * failure is reported to the caller.
 *
 * <p>The same contract is used for every authoring form, and there are three ways to supply one. A
 * {@link Step} can return its compensation from {@link Step#getCompensation(Object, Object)},
 * per invocation; any action's def can declare one statically through
 * {@link ActionDef#withCompensation(Compensation)}, which is the only channel open to a declarative
 * container since it has no Java body to override; and a def can declare rollbacks for particular
 * failures through {@link ActionDef#forException(Class, Compensation)}. Exactly one of them runs:
 * the first that answers for the failure, taking a matching route first, then the declared
 * fallback, then the dynamic hook.
 *
 * <p>Either way the runtime captures the compensation against the action's id and pushes it onto the
 * per-execution rollback stack <em>before</em> invoking {@code execute}. The compensation therefore
 * covers partial side effects from an action whose {@code execute} throws partway through, not just
 * actions that completed successfully.
 *
 * <p>Implementations should be best-effort: a throw from {@code compensate} is logged and the
 * runtime continues with the remaining compensations on the stack. During a transition's rollback
 * it is also listed on {@link TransitionResult#compensationFailures()}.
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
public interface Compensation<T, C> {

    /**
     * Reverses the effects of the unit of work this compensation was registered for.
     *
     * @param entity the entity the unit of work ran against; matches what was passed to the
     *               original {@code execute(...)} call
     * @param context the host-supplied context the unit of work ran against; matches what was
     *                passed to the original {@code execute(...)} call - the mapped child context
     *                where the call site mapped one - and may be {@code null}
     * @param failure the failure being rolled back - the one that ended the transition, or the
     *                async action this unit of work ran in - which routes are matched against and
     *                which this unit of work need not have thrown; never {@code null}
     */
    void compensate(T entity, C context, Throwable failure);
}
