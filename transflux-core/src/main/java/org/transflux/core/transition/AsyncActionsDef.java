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

import org.transflux.core.action.ActionSequence;

/**
 * Sub-builder for a transition's async actions, declared through
 * {@link TransitionDef#asyncActions TransitionDef.asyncActions(...)}: work nothing waits for, which
 * starts once the transition has committed.
 * <p>
 * The members are declared through the grammar every ordered action list shares, and this def adds
 * nothing to it. What differs is how they run: on one worker of the state machine's executor, in
 * declaration order, after the post-conditions, the state commit and the transition's synchronous
 * listeners, and only for a transition which succeeded. Each member is its own unit - a failure is
 * logged, that member's own compensations are rolled back, and the next member still runs - and none
 * of them appears on the {@link TransitionResult}. A member may not drive the state machine whose
 * transition submitted it, for any entity.
 *
 * <p>A member written against the transition's context receives a copy when the context implements
 * {@link org.transflux.core.action.ForkableContext ForkableContext}, one per member, made before
 * the transition returns; otherwise it shares the reference with the host. A member reached through
 * a mapper receives what the mapper produced, and nothing is written back.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the transition's context type
 */
public interface AsyncActionsDef<T, C> extends ActionSequence<T, C, AsyncActionsDef<T, C>> {
}
