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

import org.transflux.core.action.ActionExecution;
import org.transflux.core.action.ActionPhase;
import org.transflux.core.action.ForkableContext;
import org.transflux.core.exception.TransfluxContextException;
import org.transflux.core.state.State;
import org.transflux.core.state.StateChange;
import org.transflux.core.state.StatePhase;
import org.transflux.core.transition.ActionPath;
import org.transflux.core.transition.Transition;
import org.transflux.core.transition.TransitionExecution;
import org.transflux.core.transition.TransitionListener;
import org.transflux.core.transition.TransitionPhase;
import org.transflux.core.transition.TransitionResult;
import org.transflux.core.trigger.Trigger;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Notifies one snapshot's state, transition and action listeners, in line or on the handle's
 * executor as each declared, and keeps every listener's failure from reaching the transition.
 *
 * @param <T> the type of entity managed by this state machine
 */
final class ListenerNotifier<T> {
    private final StateMachineImpl<T> handle;
    private final Map<String, State> states;

    /**
     * State listeners indexed by the state they observe, in notification order: the state's own
     * listeners first, then the ones registered against every state. Merging at build time keeps
     * notification a single map lookup.
     */
    private final Map<String, List<BoundStateListener<T>>> entryListenersByState;
    private final Map<String, List<BoundStateListener<T>>> exitListenersByState;

    /**
     * Listeners registered against every action, bound once. They are notified after the running
     * action's own listeners rather than merged into each bound action, because one bound action is
     * shared by every call site that reaches it and merging would bind the same global listener
     * once per action.
     */
    private final BoundActionListeners<T, Object> globalActionListeners;

    ListenerNotifier(StateMachineImpl<T> handle, Map<String, State> states,
                     Map<String, List<BoundStateListener<T>>> entryListenersByState,
                     Map<String, List<BoundStateListener<T>>> exitListenersByState,
                     BoundActionListeners<T, Object> globalActionListeners) {
        this.handle = handle;
        this.states = states;
        this.entryListenersByState = entryListenersByState;
        this.exitListenersByState = exitListenersByState;
        this.globalActionListeners = globalActionListeners;
    }

    /**
     * Notifies a committed transition's source state's exit listeners, then its target state's entry
     * listeners.
     *
     * @param transition the committed transition's view - the execution's own
     * @param entity the entity, as the state applier left it
     * @param context the transition's context
     */
    <C> void notifyStateChange(Transition transition, T entity, C context) {
        notifyStateListeners(transition.getSourceStateId(), StatePhase.EXIT, transition, entity, context);
        notifyStateListeners(transition.getTargetStateId(), StatePhase.ENTRY, transition, entity, context);
    }

    /**
     * Notifies one state's listeners, in order, isolating each from the others and from the
     * transition. A listener that throws is logged and skipped: listeners observe, and both hooks
     * run after the state has been committed, where failing the transition would not be honest.
     *
     * @param stateId the state whose listeners are notified
     * @param phase which of its hooks fires
     * @param transition the committed transition's view
     * @param entity the entity, as the state applier left it
     * @param context the transition's context
     */
    private <C> void notifyStateListeners(String stateId, StatePhase phase,
                                          Transition transition, T entity, C context) {
        List<BoundStateListener<T>> listeners = phase == StatePhase.ENTRY
            ? entryListenersByState.get(stateId)
            : exitListenersByState.get(stateId);

        if (listeners == null || listeners.isEmpty()) {
            return;
        }

        StateChange change =
            new StateChange(phase, states.get(stateId), transition);

        for (BoundStateListener<T> listener : listeners) {
            deliver(listener.id(), listener.async(), context, ctx -> {
                try {
                    listener.listener().onState(entity, ctx, change);
                } catch (Exception | Error e) {
                    ThrowingUtils.rethrowIfFatal(e);
                    // The class name, never the message: a host's own exception can carry anything
                    // at all, including the entity the listener was handed.
                    Loggers.EXECUTION_LISTENER.warn(
                        "State listener threw, listenerId={}, phase={}, stateId={}, errorType={}",
                        listener.id(), phase, stateId, e.getClass().getName());
                }
            });
        }
    }

    /**
     * Notifies one hook of a transition's listeners, in order, isolating each from the others and
     * from the transition. A listener that throws is logged and skipped: listeners observe, and no
     * hook is positioned where failing the transition would be honest — the start hook runs before
     * any step could be compensated, and the two terminal hooks after the outcome is settled.
     *
     * @param transition the transition being executed
     * @param view the execution's read-only view, which the payload carries
     * @param phase which hook fires
     * @param entity the entity under transition
     * @param context the transition's context
     * @param firedBy the trigger that caused the execution, or {@code null} for a direct call
     * @param result the outcome at {@link TransitionPhase#COMPLETE} and {@link TransitionPhase#ERROR},
     *               {@code null} at {@link TransitionPhase#START}
     */
    <C> void notifyTransitionListeners(BoundTransition<T, C> transition, Transition view,
                                       TransitionPhase phase, T entity, C context, Trigger firedBy,
                                       TransitionResult<T> result) {
        List<BoundTransitionListener<T, C>> listeners = transition.boundListeners().forPhase(phase);
        if (listeners.isEmpty()) {
            return;
        }

        TransitionExecution<T> execution = new TransitionExecution<>(phase, view, firedBy, result);

        for (BoundTransitionListener<T, C> listener : listeners) {
            // The payload record is invariant, so a listener written against a supertype cannot be
            // handed it directly; it only ever produces T, which is what makes the cast sound.
            @SuppressWarnings("unchecked")
            TransitionListener<T, C> target = (TransitionListener<T, C>) listener.listener();
            deliver(listener.id(), listener.async(), context, ctx -> {
                try {
                    target.onTransition(entity, ctx, execution);
                } catch (Exception | Error e) {
                    ThrowingUtils.rethrowIfFatal(e);
                    Loggers.EXECUTION_LISTENER.warn(
                        "Transition listener threw, listenerId={}, phase={}, transitionId={}, errorType={}",
                        listener.id(), phase, transition.id(), e.getClass().getName());
                }
            });
        }
    }

    /**
     * Notifies one hook of an action's listeners - the action's own first, then the ones registered
     * against every action - isolating each from the others and from the execution. A listener that
     * throws is logged and skipped: listeners observe, and this hook sits in the middle of a live
     * execution, where failing on an observer's behalf would compensate work the transition itself
     * had no complaint about.
     *
     * @param bound the action being run
     * @param phase which hook is firing
     * @param entity the entity the transition is running against
     * @param context the context the action itself runs against - the mapped child context at a
     *                mapped call site
     * @param path the action's qualified path within this execution
     * @param transition the read-only view of the transition being executed - the caller's own, so
     *                   that the one view built per execution serves every notification in it
     * @param error the failure at {@link ActionPhase#ERROR}, otherwise {@code null}
     * @param duration how long the body ran, or {@code null} at {@link ActionPhase#START}
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    <C> void notifyActionListeners(BoundAction<T, C> bound, ActionPhase phase, T entity, C context,
                                   ActionPath path, Transition transition, Throwable error,
                                   Duration duration) {
        List<BoundActionListener<T, C>> own = bound.listeners().forPhase(phase);
        List<BoundActionListener<T, Object>> global = globalActionListeners.forPhase(phase);
        if (own.isEmpty() && global.isEmpty()) {
            return;
        }

        ActionExecution execution = new ActionExecution(
            phase, path, bound.kind(), transition, error, duration);

        for (BoundActionListener<T, C> listener : own) {
            notifyActionListener(listener, entity, context, execution);
        }
        for (BoundActionListener<T, Object> listener : global) {
            notifyActionListener((BoundActionListener) listener, entity, context, execution);
        }
    }

    private <C> void notifyActionListener(BoundActionListener<T, C> listener, T entity, C context,
                                          ActionExecution execution) {
        deliver(listener.id(), listener.async(), context, ctx -> {
            try {
                listener.listener().onAction(entity, ctx, execution);
            } catch (Exception | Error e) {
                ThrowingUtils.rethrowIfFatal(e);
                Loggers.EXECUTION_LISTENER.warn(
                    "Action listener threw, listenerId={}, phase={}, actionPath={}, errorType={}",
                    listener.id(), execution.phase(), execution.path(), e.getClass().getName());
            }
        });
    }

    /**
     * Notifies one listener, in line or on the executor as it declared.
     * <p>
     * An async notification is fire-and-forget like an async action, and runs under the same mark:
     * it may not drive this state machine. Nothing about it can fail the transition - a context that
     * will not fork, or an executor that fails outright, loses this one notification with a warning;
     * one the executor refuses runs on this thread instead.
     *
     * @param listenerId the listener's id, for diagnostics
     * @param async whether the listener is notified on the executor
     * @param context the context the listener would receive in line
     * @param notification the invocation, carrying its own catch-and-warn
     * @param <C> the context type
     */
    private <C> void deliver(String listenerId, boolean async, C context, Consumer<C> notification) {
        if (!async) {
            notification.accept(context);
            return;
        }

        C listenerContext;
        try {
            listenerContext = forkForListener(context, listenerId);
        } catch (Exception | Error e) {
            ThrowingUtils.rethrowIfFatal(e);
            Loggers.EXECUTION_LISTENER.warn("Async listener not notified, listenerId={}, errorType={}",
                                            listenerId, e.getClass().getName());
            return;
        }

        Runnable task = () -> {
            handle.enterAsyncWork();
            try {
                notification.accept(listenerContext);
            } finally {
                handle.exitAsyncWork();
            }
        };

        try {
            handle.submitAsync(task, "listener '" + listenerId + "'");
        } catch (Exception | Error e) {
            // A host executor failing outright: a listener has no transition to fail - which may
            // have committed already - so it is lost.
            ThrowingUtils.rethrowIfFatal(e);
            Loggers.EXECUTION_ASYNC.warn("Async listener not started, listenerId={}, errorType={}",
                                         listenerId, e.getClass().getName());
        }
    }

    @SuppressWarnings("unchecked")
    private static <C> C forkForListener(C context, String listenerId) {
        if (!(context instanceof ForkableContext<?> forkable)) {
            return context;
        }

        Object forked = forkable.fork();
        if (forked == null) {
            throw new TransfluxContextException(listenerId,
                "ForkableContext returned null while notifying async listener '" + listenerId
                    + "'; fork() must produce a context");
        }
        return (C) forked;
    }
}
