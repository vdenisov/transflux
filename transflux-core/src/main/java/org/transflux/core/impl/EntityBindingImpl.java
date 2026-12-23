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

import org.transflux.core.StateMachine;
import org.transflux.core.action.ContextMapper;
import org.transflux.core.exception.TransfluxContextException;
import org.transflux.core.exception.TransfluxException;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.impl.StateMachineSnapshot.TriggerBinding;
import org.transflux.core.transition.ProcessResult;
import org.transflux.core.transition.Transition;
import org.transflux.core.transition.TransitionResult;
import org.transflux.core.trigger.Trigger;

import java.util.ArrayList;
import java.util.List;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.impl.ThrowingUtils.sneakyGet;

/**
 * One entity bound to one snapshot: every host entry point - a targeted transition, a trigger, an
 * event or data change, and the queries - resolved against the state that snapshot was built with.
 *
 * @param <T> the type of entity managed by this state machine
 */
final class EntityBindingImpl<T> implements StateMachine.EntityBinding<T> {
    private final StateMachineSnapshot<T> snapshot;
    private final TransitionEngine<T> engine;
    private final T entity;

    EntityBindingImpl(StateMachineSnapshot<T> snapshot, TransitionEngine<T> engine, T entity) {
        this.snapshot = snapshot;
        this.engine = engine;
        this.entity = entity;
    }

    @Override
    public TransitionResult<T> transitionTo(String targetStateId) {
        return transitionTo(targetStateId, null);
    }

    @Override
    public TransitionResult<T> transitionTo(String targetStateId, Object firingContext) {
        requireNotBlank(targetStateId, "Target state ID");

        String currentStateId = snapshot.resolveCurrentState(entity);
        BoundTransition<T, ?> transition = snapshot.findTransition(currentStateId, targetStateId);
        verifyFireContext(transition, firingContext);
        return engine.execute(entity, firingContext, transition);
    }

    @Override
    public TransitionResult<T> execute(String transitionId) {
        return execute(transitionId, null);
    }

    @Override
    public TransitionResult<T> execute(String transitionId, Object firingContext) {
        requireNotBlank(transitionId, "Transition ID");

        String currentStateId = snapshot.resolveCurrentState(entity);
        BoundTransition<T, ?> declared = snapshot.getTransition(transitionId);
        BoundTransition<T, ?> transition = snapshot.leavingOrNull(currentStateId, transitionId);

        if (transition == null) {
            List<String> sources = declared.sourceStateIds();
            throw new TransfluxValidationException(
                String.format("Entity is in state '%s' but transition '%s' requires source state %s",
                    currentStateId, transitionId,
                    sources.size() == 1 ? "'" + sources.get(0) + "'" : "one of " + sources)
            );
        }

        verifyFireContext(transition, firingContext);
        return engine.execute(entity, firingContext, transition);
    }

    @Override
    public TransitionResult<T> fire(String triggerId) {
        return fire(triggerId, null);
    }

    @Override
    public TransitionResult<T> fire(String triggerId, Object firingContext) {
        requireNotBlank(triggerId, "Trigger ID");

        TriggerImpl trigger = snapshot.getTriggerImpl(triggerId);
        trigger.checkDirectlyFireable();

        String currentStateId = snapshot.resolveCurrentState(entity);
        BoundTransition<T, ?> transition = snapshot.manualTarget(trigger, currentStateId);

        verifyFireContext(transition, firingContext);
        return fireWith(firingContext, transition, trigger);
    }

    @Override
    public ProcessResult<T> processEvent(String eventId, Object eventData) {
        requireNotBlank(eventId, "Event ID");

        String currentStateId = snapshot.resolveCurrentState(entity);
        // A trigger listening for another event was never a candidate, so it gets no skip line -
        // one per unrelated trigger would bury the reasons that do explain a fired() == false.
        // The count is the explanation instead, as it is for wrong-source-state, and 'leaving'
        // separates "nothing here listens for this event" from "no event trigger leaves at all".
        List<TriggerBinding<T, EventTriggerImpl<T>>> leaving = snapshot.eventTriggersLeaving(currentStateId);
        if (Loggers.TRIGGER.isDebugEnabled()) {
            // Counted here rather than filtered into a list the scan below would reuse: the
            // count exists for this line alone, and the scan runs on every event dispatch.
            long candidates = leaving.stream()
                .filter(binding -> binding.trigger().getEventId().equals(eventId))
                .count();
            Loggers.TRIGGER.debug("Event dispatch scan, eventId={}, currentState={}, candidates={}, leaving={}",
                                  eventId, currentStateId, candidates, leaving.size());
        }

        for (TriggerBinding<T, EventTriggerImpl<T>> binding : leaving) {
            EventTriggerImpl<T> trigger = binding.trigger();
            if (!trigger.getEventId().equals(eventId)) {
                continue;
            }
            boolean matches = sneakyGet(() -> trigger.matches(entity, eventData),
                "Event trigger '" + trigger.getId() + "' filter failed");
            if (!matches) {
                logSkipped(trigger, "filter-rejected");
                continue;
            }
            // Selected: a mapping that fails is reported, not a reason to fire a later trigger.
            Object context = triggerContext(trigger, "Event trigger", binding.transition(), eventData);
            return ProcessResult.fired(trigger.getId(),
                fireWith(context, binding.transition(), trigger));
        }

        Loggers.TRIGGER.debug("No trigger fired, eventId={}, currentState={}", eventId, currentStateId);
        return ProcessResult.notFired();
    }

    @Override
    public ProcessResult<T> processDataChange() {
        String currentStateId = snapshot.resolveCurrentState(entity);
        List<TriggerBinding<T, DataTriggerImpl<T>>> candidates = snapshot.dataTriggersLeaving(currentStateId);
        if (Loggers.TRIGGER.isDebugEnabled()) {
            Loggers.TRIGGER.debug("Data change dispatch scan, currentState={}, candidates={}",
                                  currentStateId, candidates.size());
        }

        for (TriggerBinding<T, DataTriggerImpl<T>> binding : candidates) {
            DataTriggerImpl<T> trigger = binding.trigger();
            if (!gateHolds(trigger, binding.transition())) {
                logSkipped(trigger, "gate-rejected");
                continue;
            }
            Object context = triggerContext(trigger, "Data trigger", binding.transition(), null);
            return ProcessResult.fired(trigger.getId(),
                fireWith(context, binding.transition(), trigger));
        }

        Loggers.TRIGGER.debug("No trigger fired, currentState={}", currentStateId);
        return ProcessResult.notFired();
    }

    @Override
    public boolean canTransitionTo(String targetStateId) {
        return canTransitionTo(targetStateId, null);
    }

    @Override
    public boolean canTransitionTo(String targetStateId, Object context) {
        requireNotBlank(targetStateId, "Target state ID");
        snapshot.getState(targetStateId);

        String currentStateId = snapshot.resolveCurrentState(entity);
        BoundTransition<T, ?> transition = snapshot.findTransitionOrNull(currentStateId, targetStateId);
        return transition != null && wouldStart(transition, null, context);
    }

    @Override
    public boolean canFire(String triggerId) {
        return canFire(triggerId, null);
    }

    @Override
    public boolean canFire(String triggerId, Object context) {
        TriggerImpl trigger = snapshot.getTriggerImpl(triggerId);
        trigger.checkDirectlyFireable();

        BoundTransition<T, ?> transition =
            snapshot.manualTargetOrNull(trigger, snapshot.resolveCurrentState(entity));
        return transition != null && wouldStart(transition, trigger, context);
    }

    @Override
    public boolean canExecute(String transitionId) {
        return canExecute(transitionId, null);
    }

    @Override
    public boolean canExecute(String transitionId, Object context) {
        // An unknown id throws, as execute does; one leaving another state answers false.
        snapshot.getTransition(transitionId);

        BoundTransition<T, ?> transition =
            snapshot.leavingOrNull(snapshot.resolveCurrentState(entity), transitionId);
        return transition != null && wouldStart(transition, null, context);
    }

    @Override
    public List<Transition> availableTransitions() {
        return availableTransitions(null);
    }

    @Override
    public List<Transition> availableTransitions(Object context) {
        List<Transition> available = new ArrayList<>();
        for (BoundTransition<T, ?> transition
                : snapshot.transitionsLeaving(snapshot.resolveCurrentState(entity))) {
            if (wouldStart(transition, null, context)) {
                available.add(TransitionImpl.of(transition));
            }
        }
        return List.copyOf(available);
    }

    /**
     * Answers a query the way {@link TransitionEngine#execute} would decide it before its
     * start hook, without entering the transition: the context check, then the pre-conditions.
     *
     * @param transition the transition queried
     * @param trigger the trigger whose pre-conditions also apply, or {@code null}
     * @param context the firing context
     *
     * @return whether the transition would start
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private boolean wouldStart(BoundTransition<T, ?> transition, TriggerImpl trigger, Object context) {
        boolean fits = contextFits(transition, context);
        BoundCondition<T, ?> rejecting = fits
            ? TransitionEngine.firstRejecting((BoundTransition) transition, trigger, entity, context,
                             TransitionImpl.of(transition))
            : null;

        if (Loggers.EXECUTION_TRANSITION.isDebugEnabled()) {
            String reason = !fits ? contextMismatchReason(transition, context)
                : rejecting != null ? "pre-condition-rejected(" + rejecting.id() + ")"
                : "none";
            Loggers.EXECUTION_TRANSITION.debug("Transition queried, transitionId={}, startable={}, reason={}",
                                               transition.id(), fits && rejecting == null, reason);
        }
        return fits && rejecting == null;
    }

    private void logSkipped(Trigger trigger, String reason) {
        Loggers.TRIGGER.debug("Trigger skipped, triggerId={}, reason={}", trigger.getId(), reason);
    }

    /**
     * Evaluates a data trigger's gate ahead of any transition being entered, so the gate never
     * touches the reentrancy guard. The gate is a condition and therefore sees topology only, and
     * it runs before any context or execution exists, so it is handed neither a context nor an
     * execution id; a held gate fires a fresh execution.
     *
     * @param trigger the data trigger whose gate is evaluated
     * @param transition the transition it would fire, for the read-only view the gate receives
     *
     * @return whether the gate holds
     *
     * @throws TransfluxValidationException if the gate throws, naming the trigger
     */
    private boolean gateHolds(DataTriggerImpl<T> trigger, BoundTransition<T, ?> transition) {
        Transition probe = TransitionImpl.of(transition);
        return sneakyGet(() -> trigger.gate().evaluate(BoundCondition.Role.TRIGGER_GATE, entity, null, probe),
            "Data trigger '" + trigger.getId() + "' gate condition failed");
    }

    /**
     * Builds the context a selected trigger fires its transition with: what its mapping produces
     * from the entity and the payload, or {@code null} without one. Runs on the calling thread,
     * before anything is entered.
     *
     * @param trigger the selected trigger
     * @param kind the trigger's kind as a message opens, e.g. {@code "Event trigger"}
     * @param transition the transition it fires
     * @param payload what the mapping reads beside the entity: the event payload, or {@code null}
     *                for a data trigger
     *
     * @return the firing context
     *
     * @throws TransfluxValidationException if the mapping throws, naming the trigger; a
     *         {@code TransfluxException} it throws propagates as it is
     * @throws TransfluxContextException if it produced {@code null} or a type the transition refuses
     */
    private Object triggerContext(TriggerImpl trigger, String kind, BoundTransition<T, ?> transition,
                                  Object payload) {
        ContextMapper<Object, Object, Object> mapping = trigger.mapping();
        if (mapping == null) {
            return null;
        }
        Object context;
        try {
            context = mapping.mapTo(entity, payload);
        } catch (TransfluxException e) {
            // Already names what failed, as a YAML input: block's refusal does; wrapping would bury its type.
            throw e;
        } catch (Exception e) {
            throw new TransfluxValidationException(
                kind + " '" + trigger.getId() + "' mapping failed: " + e.getClass().getName(), e);
        }
        Class<?> expected = transition.contextType();
        // The build proves a mapping may stand here; what it returns is only known now.
        if (expected != Object.class && !expected.isInstance(context)) {
            throw new TransfluxContextException(trigger.getId(), kind + " '" + trigger.getId()
                + "' fires transition '" + transition.id() + "', declared for context " + expected.getName()
                + ", but its mapping produced " + (context == null ? "null" : "a " + context.getClass().getName()));
        }
        Loggers.TRIGGER.debug("Trigger context mapped, triggerId={}, contextType={}",
                              trigger.getId(), LiveExecution.describeType(context));
        return context;
    }

    private void verifyFireContext(BoundTransition<T, ?> transition, Object firingContext) {
        if (contextFits(transition, firingContext)) {
            return;
        }
        throw new TransfluxValidationException(contextMismatchMessage(transition, firingContext));
    }

    /**
     * The single point every trigger-driven execution passes through, which is why the fired line is
     * emitted here rather than at each dispatch site — {@code Trigger fired} is then a complete
     * record of firings, manual ones included.
     *
     * @param firingContext the context, already checked against the transition's
     * @param transition the transition the trigger fires from the entity's current state
     * @param trigger the trigger that fired
     *
     * @return the transition's outcome
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private TransitionResult<T> fireWith(Object firingContext, BoundTransition<T, ?> transition,
                                         TriggerImpl trigger) {
        Loggers.TRIGGER.debug("Trigger fired, triggerId={}, transitionId={}", trigger.getId(), transition.id());
        return engine.execute(entity, firingContext, (BoundTransition) transition, trigger);
    }

    /**
     * Reports whether a firing context satisfies a transition's declared context type: {@code Object}
     * accepts anything, {@code null} included, {@code Void} only {@code null}, and any other type a
     * non-null instance of it.
     * <p>
     * The targeted entry points turn a {@code false} here into a rejection, and the queries into an
     * answer.
     *
     * @param transition the transition whose declared context type applies
     * @param firingContext the host-supplied context; may be {@code null}
     *
     * @return {@code true} if the context is acceptable
     */
    private static boolean contextFits(BoundTransition<?, ?> transition, Object firingContext) {
        Class<?> expected = transition.contextType();
        if (expected == Void.class) {
            return firingContext == null;
        }
        if (expected == Object.class) {
            return true;
        }
        return expected.isInstance(firingContext);
    }

    /**
     * The same mismatch as {@link #contextMismatchMessage}, rendered as one compact token for the
     * {@code reason=} field of a query's log line, so a host can grep {@code context-incompatible}
     * and still read which types disagreed.
     *
     * <p>The token holds no {@code ", "} and no whitespace: those separate the {@code key=} fields
     * of the surrounding line, and a consumer splitting on them must not find a phantom field inside
     * one field's value.
     *
     * @param transition the transition whose declared context type applies
     * @param firingContext the context it refused; may be {@code null}
     *
     * @return the reason token
     */
    private static String contextMismatchReason(BoundTransition<?, ?> transition, Object firingContext) {
        String expected = transition.contextType() == Void.class
            ? "Void"
            : transition.contextType().getName();
        return "context-incompatible(expects=" + expected
            + ";got=" + LiveExecution.describeType(firingContext) + ")";
    }

    private static String contextMismatchMessage(BoundTransition<?, ?> transition, Object firingContext) {
        if (transition.contextType() == Void.class) {
            return "Context type mismatch: transition '" + transition.id()
                + "' expects Void (no context) but received "
                + firingContext.getClass().getName();
        }
        String received = firingContext == null
            ? ", but no context was supplied"
            : " but received " + firingContext.getClass().getName();
        return "Context type mismatch: transition '" + transition.id()
            + "' expects " + transition.contextType().getName() + received;
    }
}
