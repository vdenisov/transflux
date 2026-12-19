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

/**
 * What an async listener's delivery does when the state machine's executor cannot take it right
 * now - a full queue, or a pool that has already been closed. A listener declares it on its own def,
 * through {@code withAsync(policy)}, where {@link #FAIL} is refused: a listener can fail nothing.
 * <p>
 * A transition's async actions are not governed by it: a refused submission of theirs runs on the
 * submitting thread.
 */
public enum AsyncRejectionPolicy {

    /**
     * Lose the notification. A warning is logged naming the listener.
     * <p>
     * The default.
     */
    DROP,

    /**
     * Raise the rejection on the submitting thread. Refused on a listener, which has nothing to
     * fail.
     */
    FAIL,

    /**
     * Wait for capacity, then submit. The submitting thread parks until a queue slot frees up,
     * which makes the transition as slow as the executor is busy - back-pressure applied to the
     * caller instead of to the work.
     * <p>
     * There is no timeout, deliberately: the wait is bounded by the work already queued ahead.
     * Two cases cannot wait and do something else instead. A thread already running async work of
     * this state machine runs the notification inline like {@link #CALLER_RUNS} rather than
     * parking, because a pool worker waiting on its own pool can be waiting for a slot only it could
     * free. Otherwise a closed executor never frees a slot, so the notification is lost. The first
     * case is checked first, so async work still finishing after {@code close()} delivers inline.
     *
     * <p>Requires the pool the framework builds for itself. The wait happens inside that pool's
     * rejection handler, which is the only place a refusal can still be turned into an enqueue; a
     * host-supplied executor is not the framework's to reconfigure, so declaring this alongside
     * {@code StateMachineDef.withAsyncExecutor(...)} fails the build. A host that wants this
     * back-pressure installs a blocking rejection handler on its own pool.
     */
    BLOCK,

    /**
     * Deliver the notification on the submitting thread instead of an executor thread.
     * <p>
     * Only the thread changes: the listener's failure is still logged and swallowed, and the thread
     * delivering it is under the same ban on driving the state machine that a pool thread is. It is
     * the one policy that still delivers after {@link org.transflux.core.StateMachine#close()}.
     */
    CALLER_RUNS
}
