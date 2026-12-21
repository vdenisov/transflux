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

import org.transflux.core.transition.ActionPath;

import java.util.List;

/**
 * A committed transition's async actions, on the executor's thread: each member in declaration
 * order, each its own unit - a failure is logged and rolls back that member's work, and the next
 * member still runs.
 * <p>
 * The mapper handed to {@link LiveExecution#runAction} is always {@code null}: any mapping was
 * applied when the unit was prepared, so its execution already carries the member's context, and
 * the write-back at the end of that method is unreachable here by construction.
 *
 * @param <T> the entity type the enclosing state machine manages
 */
final class AsyncActionsTask<T> implements Runnable {

    /**
     * One prepared member.
     *
     * @param execution the member's own execution, carrying its context and an empty rollback stack
     * @param action the member to run
     * @param <T> the entity type
     */
    record Unit<T>(LiveExecution<T, Object> execution, BoundAction<T, Object> action) {
    }

    private final StateMachineSnapshot<T> stateMachine;
    private final List<Unit<T>> units;

    AsyncActionsTask(StateMachineSnapshot<T> stateMachine, List<Unit<T>> units) {
        this.stateMachine = stateMachine;
        this.units = List.copyOf(units);
    }

    @Override
    public void run() {
        stateMachine.enterAsyncWork();
        try {
            for (Unit<T> unit : units) {
                runUnit(unit);
            }
        } finally {
            stateMachine.exitAsyncWork();
        }
    }

    private static <T> void runUnit(Unit<T> unit) {
        try {
            unit.execution().runAction(unit.action(), null);
            Loggers.EXECUTION_ASYNC.trace("Async action completed, path={}", unit.action().id());
        } catch (Exception | Error e) {
            // A non-fatal Error is contained as an exception is: the transition has committed and
            // returned, so there is nobody to rethrow it to, and the next member is independent.
            ThrowingUtils.rethrowIfFatal(e);
            // A top-level member's path is its own id. The one place its failure is reported: nothing joins it.
            ActionPath path = ActionPath.of(unit.action().id());
            Loggers.EXECUTION_ASYNC.warn("Async action failed, path={}, errorType={}", path, e.getClass().getName());
            CompensationDrain.forAsyncAction(unit.execution(), unit.execution().getEntity(), e, path);
        }
    }
}
