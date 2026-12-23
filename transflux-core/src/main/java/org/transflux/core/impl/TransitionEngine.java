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

import org.transflux.core.exception.TransfluxConditionException;
import org.transflux.core.exception.TransfluxReentrancyException;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.state.StateApplier;
import org.transflux.core.transition.Transition;
import org.transflux.core.transition.TransitionPhase;
import org.transflux.core.transition.TransitionResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Runs one snapshot's transitions end to end: the pre-conditions, the body, the post-conditions, the
 * state applier, the listeners and the async actions, and the rollback when any of it fails.
 *
 * @param <T> the type of entity managed by this state machine
 */
final class TransitionEngine<T> {
    private final StateMachineImpl<T> handle;
    private final StateApplier<? super T> stateApplier;
    private final ListenerNotifier<T> notifier;
    private final Supplier<String> executionIdFactory;

    /**
     * @param executionIdFactory the definition's execution id factory, or {@code null} for
     *                           {@link UUID#randomUUID()}
     */
    TransitionEngine(StateMachineImpl<T> handle, StateApplier<? super T> stateApplier,
                     ListenerNotifier<T> notifier, Supplier<String> executionIdFactory) {
        this.handle = handle;
        this.stateApplier = stateApplier;
        this.notifier = notifier;
        this.executionIdFactory = executionIdFactory == null
            ? () -> UUID.randomUUID().toString()
            : executionIdFactory;
    }

    /**
     * Runs one transition the host invoked directly, with no trigger.
     *
     * @param entity the entity under transition
     * @param firingContext the firing context, already checked against the transition's
     * @param transition the transition leaving the entity's current state
     *
     * @return the outcome
     */
    <C> TransitionResult<T> execute(T entity, Object firingContext,
                                    BoundTransition<T, C> transition) {
        return execute(entity, firingContext, transition, null);
    }

    /**
     * Runs one transition end to end.
     *
     * @param entity the entity under transition
     * @param firingContext the firing context, already checked against the transition's
     * @param transition the transition leaving the entity's current state
     * @param firingTrigger the trigger that caused this execution, or {@code null} when the host
     *                      invoked the transition directly. It contributes the pre-conditions its
     *                      kind imposes on top of the transition's own, and is what listeners see
     *                      as the execution's origin.
     *
     * @return the outcome, a failed one included; an {@link Error} is rolled back and rethrown
     *
     * @throws TransfluxReentrancyException if the calling thread is running this machine's async
     *         work, or already has a transition in flight for the entity
     * @throws TransfluxValidationException if the execution id factory throws or produces no id
     */
    @SuppressWarnings("unchecked")
    <C> TransitionResult<T> execute(T entity, Object firingContext,
                                    BoundTransition<T, C> transition,
                                    TriggerImpl firingTrigger) {
        String sourceStateId = transition.sourceStateId();
        String targetStateId = transition.targetStateId();
        String transitionId = transition.id();

        // The backstop for an EntityBinding captured on the submitting thread and used inside async
        // work, which would otherwise have passed the check at entity(...) before the submission.
        handle.rejectIfInsideAsyncWork();
        handle.enterTransition(entity, transitionId, targetStateId);
        // After the guard, so a reentrant call is refused before host code runs; outside the try
        // below, so a failing factory throws rather than becoming a result.
        String executionId;
        try {
            executionId = nextExecutionId(transitionId);
        } catch (RuntimeException | Error e) {
            handle.exitTransition(entity);
            throw e;
        }

        C context = (C) firingContext;
        Instant startedAt = Instant.now();
        LiveExecution<T, C> execution = new LiveExecution<>(notifier, transition, entity, context, executionId);

        if (Loggers.EXECUTION_TRANSITION.isDebugEnabled()) {
            Loggers.EXECUTION_TRANSITION.debug(
                "Transition starting, transitionId={}, sourceStateId={}, targetStateId={}",
                transitionId, sourceStateId, targetStateId);
        }

        try {
            TransitionResult<T> rejected = rejectIfPreConditionFails(execution, firingTrigger, startedAt);
            if (rejected != null) {
                return rejected;
            }
            return run(execution, firingTrigger, startedAt);
        } finally {
            handle.exitTransition(entity);
        }
    }

    /**
     * Evaluates the pre-conditions and, when one rejects or throws, builds the failure result and
     * notifies the rejected hook. Either way the result's error names the condition; one which
     * threw carries what it threw as the cause.
     * <p>
     * Nothing is drained: no action has run yet, so the compensation stack is provably empty.
     *
     * @param execution the execution, whose executed path is still empty
     * @param firingTrigger the trigger that caused this execution, or {@code null}
     * @param startedAt when the execution started
     *
     * @return the rejected result, or {@code null} when every pre-condition held
     *
     * @throws Error what a pre-condition threw, once the rejected hook was notified; a
     *         {@link VirtualMachineError} at once
     */
    private <C> TransitionResult<T> rejectIfPreConditionFails(LiveExecution<T, C> execution,
                                                              TriggerImpl firingTrigger, Instant startedAt) {
        BoundTransition<T, C> transition = execution.getTransition();
        T entity = execution.getEntity();
        C context = execution.getContext();
        Transition view = execution.asReadOnly();

        TransfluxConditionException failure = null;
        Throwable thrown = null;
        for (BoundCondition<T, C> pc : preConditionsOf(transition, firingTrigger)) {
            boolean held;
            try {
                held = pc.evaluate(BoundCondition.Role.PRE_CONDITION, entity, context, view);
            } catch (Exception | Error e) {
                ThrowingUtils.rethrowIfFatal(e);
                Loggers.EXECUTION_TRANSITION.debug("Transition rejected, pre-condition threw, transitionId={}, conditionId={}",
                                                   transition.id(), pc.id());
                thrown = e;
                failure = new TransfluxConditionException(pc.id(), transition.id(), e);
                break;
            }
            if (!held) {
                Loggers.EXECUTION_TRANSITION.debug("Transition rejected by pre-condition, transitionId={}, conditionId={}",
                                                   transition.id(), pc.id());
                failure = new TransfluxConditionException(pc.id(), TransfluxConditionException.Role.PRE_CONDITION,
                                                          transition.id());
                break;
            }
        }
        if (failure == null) {
            return null;
        }

        TransitionResult<T> rejected = new TransitionResult<>(
            false, entity, transition.sourceStateId(), transition.targetStateId(), transition.id(),
            view.getExecutionId(), failure, execution.getExecutedPath(), null, null, startedAt, Instant.now());
        notifier.notifyTransitionListeners(transition, view, TransitionPhase.REJECTED, entity, context,
                                           firingTrigger, rejected);

        // Reported like any other failure, then rethrown as itself - an Error is never turned into
        // a result.
        if (thrown instanceof Error error) {
            throw error;
        }
        return rejected;
    }

    /**
     * Runs a transition whose pre-conditions held, from the start hook to the async actions, and
     * rolls it back when any of it fails.
     *
     * @param execution the execution
     * @param firingTrigger the trigger that caused this execution, or {@code null}
     * @param startedAt when the execution started
     *
     * @return the outcome, a failed one included; an {@link Error} is rolled back and rethrown
     */
    private <C> TransitionResult<T> run(LiveExecution<T, C> execution, TriggerImpl firingTrigger,
                                        Instant startedAt) {
        BoundTransition<T, C> transition = execution.getTransition();
        T entity = execution.getEntity();
        C context = execution.getContext();
        Transition view = execution.asReadOnly();
        String transitionId = transition.id();
        String targetStateId = transition.targetStateId();

        try {
            notifier.notifyTransitionListeners(transition, view, TransitionPhase.START, entity, context,
                                               firingTrigger, null);

            BoundAction<T, C> body = transition.boundAction();
            if (body != null) {
                runBody(execution, body);
            }

            // Thrown rather than returned so a violation unwinds through the catch below, which
            // drains the compensation stack and reports what it rolled back. That is the same
            // path a post-condition that *throws* already takes, and it leaves the state applier
            // below unreached, so the entity's state is not committed.
            for (BoundCondition<T, C> pc : transition.boundPostConditions()) {
                if (!pc.evaluate(BoundCondition.Role.POST_CONDITION, entity, context, view)) {
                    throw new TransfluxConditionException(
                        pc.id(), TransfluxConditionException.Role.POST_CONDITION, transitionId);
                }
            }

            if (stateApplier != null) {
                stateApplier.applyState(entity, targetStateId);
                Loggers.EXECUTION_TRANSITION.debug("State applied, transitionId={}, state={}",
                                                   transitionId, targetStateId);
            } else {
                Loggers.EXECUTION_TRANSITION.debug(
                    "No state applier configured, state not written, transitionId={}, state={}",
                    transitionId, targetStateId);
            }

            TransitionResult<T> succeeded = new TransitionResult<>(
                true, entity, transition.sourceStateId(), targetStateId, transitionId, view.getExecutionId(), null,
                execution.getExecutedPath(), null, null, startedAt, Instant.now());

            Loggers.EXECUTION_TRANSITION.debug("Transition succeeded, transitionId={}, actions={}",
                                               transitionId, succeeded.executedPath().size());

            notifier.notifyTransitionListeners(transition, view, TransitionPhase.COMPLETE, entity, context,
                                               firingTrigger, succeeded);
            notifier.notifyStateChange(view, entity, context);
            submitAsyncActions(execution, transition);

            return succeeded;

        } catch (Exception e) {
            return rollBack(execution, firingTrigger, e, startedAt);
        } catch (Error e) {
            // Rolled back and reported to listeners like any other failure, then rethrown - an
            // Error is never turned into a result. The exception is a JVM that can no longer be
            // trusted to run rollback handlers. Nothing past the applier can land here: observers
            // contain their own failures.
            if (!ThrowingUtils.isFatal(e)) {
                rollBack(execution, firingTrigger, e, startedAt);
            }
            throw e;
        }
    }

    /**
     * Hands a committed transition's async actions to the executor, as one task its members run in
     * declaration order. Each member's context is produced here, on this thread; a member whose
     * context cannot be produced is not started and the others are. An executor which will not take
     * the task leaves it to run on this thread.
     * <p>
     * Nothing here fails the transition: it has committed and its listeners have been told, so a
     * failure is logged and contained.
     *
     * @param execution the transition's execution, whose context the members take
     * @param transition the committed transition
     */
    private <C> void submitAsyncActions(LiveExecution<T, C> execution, BoundTransition<T, C> transition) {
        BoundAction<T, C> asyncActions = transition.boundAsyncActions();
        if (asyncActions == null) {
            return;
        }

        try {
            List<CompositeMember<T, C>> members = ((CompositeOperationExecutor<T, C>) asyncActions.action()).members();
            List<AsyncActionsTask.Unit<T>> units = new ArrayList<>(members.size());
            for (CompositeMember<T, C> member : members) {
                try {
                    units.add(execution.asyncActionUnit(member));
                } catch (Exception | Error e) {
                    ThrowingUtils.rethrowIfFatal(e);
                    Loggers.EXECUTION_ASYNC.warn("Async action not started, path={}, errorType={}",
                                                 member.action().id(), e.getClass().getName());
                }
            }
            if (units.isEmpty()) {
                return;
            }

            // Before the submission: a refused one runs inline and reports that itself.
            Loggers.EXECUTION_ASYNC.debug("Submitting async actions, transitionId={}, members={}",
                                          transition.id(), units.size());
            handle.submitAsync(new AsyncActionsTask<>(handle, units),
                               "async actions of transition '" + transition.id() + "'");
        } catch (Exception | Error e) {
            ThrowingUtils.rethrowIfFatal(e);
            Loggers.EXECUTION_ASYNC.warn("Async actions not started, transitionId={}, errorType={}",
                                         transition.id(), e.getClass().getName());
        }
    }

    /**
     * Drains the failed execution's compensations, builds its failure result, and notifies the
     * error hook.
     *
     * @param failure what ended the transition; every compensation routes against it
     *
     * @return the failure result
     */
    private <C> TransitionResult<T> rollBack(LiveExecution<T, C> execution, TriggerImpl firingTrigger,
                                             Throwable failure, Instant startedAt) {
        BoundTransition<T, C> transition = execution.getTransition();
        CompensationDrain.Outcome drained = CompensationDrain.forTransition(execution, failure, transition.id());

        Transition view = execution.asReadOnly();
        TransitionResult<T> failed = new TransitionResult<>(
            false, execution.getEntity(), transition.sourceStateId(), transition.targetStateId(), transition.id(),
            view.getExecutionId(), failure, execution.getExecutedPath(), drained.compensated(),
            drained.failures(), startedAt, Instant.now());

        if (Loggers.EXECUTION_TRANSITION.isDebugEnabled()) {
            Loggers.EXECUTION_TRANSITION.debug(
                "Transition failed, transitionId={}, errorType={}, compensated={}, compensationFailures={}",
                transition.id(), failure.getClass().getName(), drained.compensated().size(),
                drained.failures().size());
        }

        notifier.notifyTransitionListeners(transition, view, TransitionPhase.ERROR, execution.getEntity(),
                                           execution.getContext(), firingTrigger, failed);

        return failed;
    }

    /**
     * Evaluates the transition's pre-conditions, then the trigger's, stopping at the first that
     * rejects.
     *
     * @param transition the transition whose pre-conditions apply
     * @param trigger the firing trigger, or {@code null} for a direct invocation
     * @param entity the entity
     * @param context the firing context
     * @param readOnly the read-only transition the conditions receive
     *
     * @return the rejecting condition, or {@code null} when all hold
     */
    static <T, C> BoundCondition<T, C> firstRejecting(BoundTransition<T, C> transition,
                                                      TriggerImpl trigger,
                                                      T entity, C context, Transition readOnly) {
        for (BoundCondition<T, C> pc : preConditionsOf(transition, trigger)) {
            if (!pc.evaluate(BoundCondition.Role.PRE_CONDITION, entity, context, readOnly)) {
                return pc;
            }
        }
        return null;
    }

    /**
     * Returns the pre-conditions an execution evaluates, in order: the transition's, then the
     * trigger's.
     *
     * @param transition the transition
     * @param trigger the firing trigger, or {@code null} for a direct invocation
     *
     * @return the pre-conditions
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T, C> List<BoundCondition<T, C>> preConditionsOf(BoundTransition<T, C> transition,
                                                                     TriggerImpl trigger) {
        List<BoundCondition<T, C>> own = transition.boundPreConditions();
        if (trigger == null || trigger.preConditions().isEmpty()) {
            return own;
        }
        List<BoundCondition<T, C>> all = new ArrayList<>(own);
        all.addAll((List) trigger.preConditions());
        return all;
    }

    /**
     * Runs a transition's body - its members, in order.
     * <p>
     * Invoked directly rather than through {@link LiveExecution#runAction}, because the
     * body is not an action: it has no id in the action namespace, so there is nothing to qualify
     * a path with, nothing to capture a compensation for, and no listener to notify. The executor
     * dispatches each member, and every member takes the one execution path from there.
     *
     * @param execution the transition's execution
     * @param body the transition's body
     */
    private static <T, C> void runBody(LiveExecution<T, C> execution, BoundAction<T, C> body) {
        body.action().execute(execution.getEntity(), execution.getContext(), execution);
    }

    /**
     * Draws one execution's id from the factory, on the calling thread.
     *
     * @param transitionId the transition about to run, for the failure message
     *
     * @return the id; never {@code null} or blank
     *
     * @throws TransfluxValidationException if the factory throws, or returns {@code null} or blank
     */
    private String nextExecutionId(String transitionId) {
        String executionId;
        try {
            executionId = executionIdFactory.get();
        } catch (Exception e) {
            throw new TransfluxValidationException("Execution id factory failed for transition '"
                + transitionId + "': " + e.getClass().getName(), e);
        }
        if (executionId == null || executionId.isBlank()) {
            throw new TransfluxValidationException("Execution id factory returned "
                + (executionId == null ? "null" : "a blank id") + " for transition '" + transitionId + "'");
        }
        return executionId;
    }
}
