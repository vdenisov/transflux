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
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.state.State;
import org.transflux.core.state.StateApplier;
import org.transflux.core.state.StateResolver;
import org.transflux.core.trigger.Trigger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * One built version of a state machine: the states, transitions, triggers, listeners and registries
 * a single definition resolved into, together with the engine that executes them.
 * <p>
 * Everything here is immutable once construction returns, which is what lets
 * {@link StateMachineImpl} hand out a snapshot per call and replace it underneath without splitting
 * an execution between two versions. What is <i>not</i> per version - the executor, the reentrancy
 * guard and the ban on driving the machine from its own async work - lives on the handle, which the
 * engine and the notifier hold.
 *
 * @param <T> the type of entity managed by this state machine
 */
class StateMachineSnapshot<T> {
    private final StateResolver<? super T> stateResolver;

    private final Map<String, State> states = new LinkedHashMap<>();
    private final Map<String, BoundTransition<T, ?>> transitions = new LinkedHashMap<>();
    private final Map<String, TriggerImpl> triggers = new LinkedHashMap<>();

    /** Transitions indexed by the source state they leave, so a targeted lookup scans only those. */
    private final Map<String, List<BoundTransition<T, ?>>> transitionsBySource = new LinkedHashMap<>();

    /**
     * Host-driven triggers indexed by the source state they leave, each paired with its already
     * resolved transition. Dispatch is a scan of the entity's current state only, and the lists
     * preserve declaration order so first-match semantics are unchanged.
     */
    private final Map<String, List<TriggerBinding<T, EventTriggerImpl<T>>>> eventTriggersBySource =
        new LinkedHashMap<>();
    private final Map<String, List<TriggerBinding<T, DataTriggerImpl<T, ?>>>> dataTriggersBySource =
        new LinkedHashMap<>();

    /**
     * For each manual trigger, the transition it fires from a given source state. A registered
     * trigger sits on any number of transitions, so {@code fire(id)} picks the attachment leaving
     * the entity's current state; the build rejects two attachments that would share one.
     */
    private final Map<String, Map<String, BoundTransition<T, ?>>> manualTriggerTargets =
        new LinkedHashMap<>();

    private final ListenerNotifier<T> notifier;
    private final TransitionEngine<T> engine;

    private final Registry<T> componentRegistry;

    /**
     * Copied rather than read back off the def, which nothing freezes at build: the same
     * definition builds any number of machines, and each answers with what it was built from.
     */
    private final String id;
    private final String version;

    @SuppressWarnings({"unchecked", "rawtypes"})
    StateMachineSnapshot(StateMachineDefImpl<T> def, StateMachineImpl<T> handle) {
        this.id = def.getId();
        this.version = def.getVersion();
        this.stateResolver = def.getStateResolver();

        this.states.putAll(def.getStates().values().stream()
                              .collect(Collectors.toMap(StateDefImpl::getId, StateImpl::new)));

        Map<String, List<BoundStateListener<T>>> entryListenersByState = new LinkedHashMap<>();
        Map<String, List<BoundStateListener<T>>> exitListenersByState = new LinkedHashMap<>();
        buildStateListenerIndexes(def, entryListenersByState, exitListenersByState);
        this.notifier = new ListenerNotifier<>(handle, states, entryListenersByState, exitListenersByState,
                                               bindGlobalActionListeners(def));
        this.engine = new TransitionEngine<>(handle, def.getStateApplier(), notifier);

        RegistryImpl<T> registry = new RegistryImpl<>();
        this.componentRegistry = registry;

        // Every registration is in the registry before any member binds, so a member may name a
        // registration declared after the position holding it.
        SpelConditionEvaluator evaluator = def.conditionEvaluator();
        Map<String, BoundCondition<T, ?>> conditionRegistry = def.buildBoundConditions(evaluator);
        for (BoundCondition<T, ?> bc : conditionRegistry.values()) {
            Class<?> ctx = effectiveContextType(def, bc.id());
            registry.register(new Component.Condition(bc.id(), ctx, bc));
        }

        // Before any action builds: a registered step's loop resolves its condition too.
        def.seedConditionRegistry(conditionRegistry);

        Map<String, BoundAction<T, ?>> boundSteps = def.buildBoundActions();
        for (BoundAction<T, ?> bs : boundSteps.values()) {
            Class<?> ctx = effectiveContextType(def, bs.id());
            registry.register(new Component.Action(bs.id(), ctx, bs));
        }

        def.buildBoundOperations(bo -> {
            Class<?> ctx = effectiveContextType(def, bo.id());
            registry.register(new Component.Action(bo.id(), ctx, bo));
        });

        BoundTransitionListeners<T, Object> globalTransitionListeners = bindGlobalTransitionListeners(def);
        for (TransitionDefImpl<T, ?> td : def.getTransitionsById().values()) {
            BoundTransition<T, ?> transition = buildTransition(td, conditionRegistry, globalTransitionListeners,
                                                               def.listenerBinder(), evaluator);
            this.transitions.put(td.getId(), transition);
            for (String source : transition.sourceStateIds()) {
                this.transitionsBySource.computeIfAbsent(source, s -> new ArrayList<>())
                                        .add(source.equals(transition.sourceStateId())
                                                 ? transition
                                                 : transition.leaving(source));
            }
        }

        registerTriggers(def, conditionRegistry, evaluator);

        def.bindDeferredMembers(registry);
    }

    Registry<T> getComponentRegistry() {
        return componentRegistry;
    }

    int stateCount() {
        return states.size();
    }

    int transitionCount() {
        return transitions.size();
    }

    int triggerCount() {
        return triggers.size();
    }

    /** Registrations only; an action declared in place is in no registry. */
    int componentCount() {
        return componentRegistry.ids().size();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    BoundAction<T, ?> getBoundAction(String id) {
        return componentRegistry.get(id)
            .filter(Component.Action.class::isInstance)
            .map(c -> ((Component.Action) c).bound())
            .orElse(null);
    }

    StateApplier<? super T> getStateApplier() {
        return engine.getStateApplier();
    }

    /** @return the id the definition declared, or {@code null} */
    String getId() {
        return id;
    }

    /** @return the version the definition declared, or {@code null} */
    String getVersion() {
        return version;
    }

    StateMachine.EntityBinding<T> entity(T entity) {
        requireNotNull(entity, "Entity");
        return new EntityBindingImpl<>(this, engine, entity);
    }

    String resolveCurrentState(T entity) {
        requireNotNull(entity, "Entity");
        if (stateResolver == null) {
            throw new TransfluxValidationException(
                "No state resolver configured for this state machine"
            );
        }

        String stateId = stateResolver.resolveState(entity);

        // The entity's type, never the entity: it belongs to the host and may be full of PII, and
        // this message surfaces wherever the resulting stack trace is printed.
        if (stateId == null || stateId.isBlank()) {
            throw new TransfluxValidationException(
                "State resolver returned null or blank state ID, entityType=" + entity.getClass().getName()
            );
        }

        if (!states.containsKey(stateId)) {
            throw new TransfluxValidationException(
                String.format("State resolver returned unknown state ID '%s', entityType=%s",
                           stateId, entity.getClass().getName())
            );
        }

        return stateId;
    }

    /**
     * Resolves a registered trigger to its runtime implementation, which carries the dispatch seams
     * the public {@link Trigger} view does not expose.
     *
     * @param triggerId the trigger id to resolve
     *
     * @return the registered trigger
     *
     * @throws TransfluxValidationException if no trigger is registered under that id
     */
    TriggerImpl getTriggerImpl(String triggerId) {
        requireNotBlank(triggerId, "Trigger ID");
        TriggerImpl trigger = triggers.get(triggerId);
        if (trigger == null) {
            throw new TransfluxValidationException("Trigger '" + triggerId + "' does not exist");
        }
        return trigger;
    }

    State getState(String stateId) {
        requireNotBlank(stateId, "State ID");

        State state = states.get(stateId);
        if (state == null) {
            throw new TransfluxValidationException("State '" + stateId + "' does not exist");
        }

        return state;
    }

    BoundTransition<T, ?> getTransition(String transitionId) {
        requireNotBlank(transitionId, "Transition ID");

        BoundTransition<T, ?> transition = transitions.get(transitionId);
        if (transition == null) {
            throw new TransfluxValidationException("Transition '" + transitionId + "' does not exist");
        }

        return transition;
    }

    /**
     * Returns the record for one transition leaving one state.
     *
     * @param sourceStateId the state left
     * @param transitionId the transition's id
     *
     * @return the record, or {@code null} when that transition does not leave that state
     */
    BoundTransition<T, ?> leavingOrNull(String sourceStateId, String transitionId) {
        for (BoundTransition<T, ?> candidate : transitionsLeaving(sourceStateId)) {
            if (candidate.id().equals(transitionId)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Builds every trigger the definition declares and indexes it per attachment.
     * <p>
     * A trigger is built exactly once however many transitions attach it, because it is one
     * trigger, and a listener's payload names it whichever attachment fired. The scan order a
     * transition contributes is its own declarations first, then the registrations it attached,
     * which is what first-match dispatch reads.
     *
     * @param def the definition being built
     * @param conditionRegistry the resolved conditions a manual trigger's pre-conditions and a data
     *                          trigger's gate reference by id
     * @param evaluator the evaluator the triggers' expressions bind through
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void registerTriggers(StateMachineDefImpl<T> def,
                                  Map<String, BoundCondition<T, ?>> conditionRegistry,
                                  SpelConditionEvaluator evaluator) {
        Map<String, TriggerDefImpl<T, ?>> defsById = new LinkedHashMap<>();

        for (TransitionDefImpl<T, ?> td : def.getTransitionsById().values()) {
            for (TriggerDefImpl<T, ?> declared : td.getDeclaredTriggers()) {
                claimTriggerId(defsById, declared);
            }
            for (String ref : td.getTriggerRefs()) {
                claimTriggerId(defsById, def.getTriggerRegistrations().get(ref));
            }
        }

        // A registration nothing attached is still built, so its own definition errors fail the
        // build and fire(id) reports that it leaves no state; a library may register what goes unused.
        for (TriggerDefImpl<T, ?> registered : def.getTriggerRegistrations().values()) {
            claimTriggerId(defsById, registered);
        }

        for (TriggerDefImpl<T, ?> triggerDef : defsById.values()) {
            putTrigger(buildTrigger(triggerDef, conditionRegistry, evaluator));
        }

        // Indexing walks the transitions again rather than the triggers, because a source state's
        // scan order is the order its transitions declared their triggers - and a registration
        // attached by an earlier transition must not drag a later one's attachment up with it.
        for (TransitionDefImpl<T, ?> td : def.getTransitionsById().values()) {
            for (String source : td.getSourceStateIds()) {
                BoundTransition<T, ?> transition = leavingOrNull(source, td.getId());
                for (TriggerDefImpl<T, ?> declared : td.getDeclaredTriggers()) {
                    indexAttachment(triggers.get(declared.getId()), transition);
                }
                for (String ref : td.getTriggerRefs()) {
                    indexAttachment(triggers.get(ref), transition);
                }
            }
        }
    }

    /**
     * Claims one id for one trigger def. Attaching a registration several times names the same def
     * every time and is the point of the feature; two <em>different</em> defs under one id is the
     * ordinary duplicate, whichever kinds they are and wherever each was declared.
     *
     * @param defsById the ids claimed so far
     * @param triggerDef the def claiming its id
     *
     * @throws TransfluxValidationException if another def claimed the id
     */
    private void claimTriggerId(Map<String, TriggerDefImpl<T, ?>> defsById, TriggerDefImpl<T, ?> triggerDef) {
        String id = triggerDef.getId();
        TriggerDefImpl<T, ?> prior = defsById.putIfAbsent(id, triggerDef);
        if (prior == null || prior == triggerDef) {
            return;
        }
        String first = prior.getOwner() == null ? null : prior.getOwner().getId();
        String second = triggerDef.getOwner() == null ? null : triggerDef.getOwner().getId();
        String where;
        if (first != null && first.equals(second)) {
            where = "declared twice on transition '" + first + "'";
        } else if (first != null && second != null) {
            where = "declared on transition '" + first + "' and on transition '" + second + "'";
        } else {
            // Exactly one is a registration: a second registration under one id is refused when it is made.
            where = "registered on the state machine and declared on transition '"
                + (first != null ? first : second) + "'";
        }
        // A trigger named after its event and declared in place on two transitions lands here.
        String advice = prior instanceof EventTriggerDefImpl<?, ?> a && triggerDef instanceof EventTriggerDefImpl<?, ?> b
            && a.getEventId() != null && a.getEventId().equals(b.getEventId()) && first != null && second != null
            ? "; to fire several transitions on one event, register the trigger once with eventTrigger(...) and"
                + " attach it to each with trigger(id)"
            : "";
        throw new TransfluxValidationException(
            "Trigger id '" + id + "' is " + where + "; ids are unique across this state machine's triggers" + advice);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private TriggerImpl buildTrigger(TriggerDefImpl<T, ?> triggerDef,
                                     Map<String, BoundCondition<T, ?>> conditionRegistry,
                                     SpelConditionEvaluator evaluator) {
        return triggerDef.buildBound((Map) conditionRegistry, evaluator);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void indexAttachment(TriggerImpl trigger, BoundTransition<T, ?> transition) {
        String source = transition.sourceStateId();
        if (trigger instanceof EventTriggerImpl<?> event) {
            eventTriggersBySource.computeIfAbsent(source, s -> new ArrayList<>())
                                 .add(new TriggerBinding(event, transition));
        } else if (trigger instanceof DataTriggerImpl<?, ?> data) {
            dataTriggersBySource.computeIfAbsent(source, s -> new ArrayList<>())
                                .add(new TriggerBinding(data, transition));
        } else {
            manualTriggerTargets.computeIfAbsent(trigger.getId(), t -> new LinkedHashMap<>())
                                .put(source, transition);
        }
        Loggers.BUILD_BINDING.debug("Trigger attached, triggerId={}, transitionId={}, sourceStateId={}",
                                    trigger.getId(), transition.id(), source);
    }

    /**
     * Picks the transition a manual trigger fires from the entity's current state.
     * <p>
     * One trigger may sit on several transitions, so the current state is what selects between
     * them. The build rejects two attachments leaving one state, which is what makes the choice
     * unambiguous here.
     *
     * @param trigger the trigger being fired
     * @param currentStateId the state the entity is in
     *
     * @return the transition to execute; never {@code null}
     *
     * @throws TransfluxValidationException if the trigger sits on no transition leaving that state
     */
    BoundTransition<T, ?> manualTarget(TriggerImpl trigger, String currentStateId) {
        BoundTransition<T, ?> transition = manualTargetOrNull(trigger, currentStateId);
        if (transition == null) {
            Map<String, BoundTransition<T, ?>> bySource =
                manualTriggerTargets.getOrDefault(trigger.getId(), Map.of());
            throw new TransfluxValidationException(
                String.format("Entity is in state '%s' but trigger '%s' leaves %s",
                              currentStateId, trigger.getId(),
                              bySource.isEmpty() ? "no state" : "only " + bySource.keySet()));
        }

        return transition;
    }

    /**
     * As {@link #manualTarget}, but {@code null} when the trigger leaves no transition from that
     * state.
     *
     * @param trigger the manual trigger
     * @param currentStateId the state the entity is in
     *
     * @return the transition the trigger fires from that state, or {@code null}
     */
    BoundTransition<T, ?> manualTargetOrNull(TriggerImpl trigger, String currentStateId) {
        return manualTriggerTargets.getOrDefault(trigger.getId(), Map.of()).get(currentStateId);
    }

    private void putTrigger(TriggerImpl trigger) {
        // Ids are unique by now: every def reached here was claimed by claimTriggerId.
        triggers.put(trigger.getId(), trigger);
    }

    /**
     * Resolves every declared state's entry and exit listeners into notification order. The
     * globals are bound once and shared across states rather than rebound per state.
     */
    private void buildStateListenerIndexes(StateMachineDefImpl<T> def,
                                           Map<String, List<BoundStateListener<T>>> entryListenersByState,
                                           Map<String, List<BoundStateListener<T>>> exitListenersByState) {
        ListenerRegistrations<T> binder = def.listenerBinder();
        List<BoundStateListener<T>> globalEntry = binder.bindStates(def.getGlobalEntryListeners());
        List<BoundStateListener<T>> globalExit = binder.bindStates(def.getGlobalExitListeners());

        for (StateDefImpl<T> sd : def.getStates().values()) {
            entryListenersByState.put(sd.getId(),
                concatListeners(binder.bindStates(sd.getEntryListeners()), globalEntry));
            exitListenersByState.put(sd.getId(),
                concatListeners(binder.bindStates(sd.getExitListeners()), globalExit));
        }
    }

    /**
     * Resolves the state machine's global action listeners once, so every action shares one bound
     * record rather than rebinding them per action.
     */
    private BoundActionListeners<T, Object> bindGlobalActionListeners(StateMachineDefImpl<T> def) {
        ListenerRegistrations<T> binder = def.listenerBinder();
        return new BoundActionListeners<>(
            binder.bindActions(def.getGlobalActionStartListeners()),
            binder.bindActions(def.getGlobalActionCompleteListeners()),
            binder.bindActions(def.getGlobalActionErrorListeners()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private <C> BoundTransition<T, C> buildTransition(TransitionDefImpl<T, C> td,
                                                      Map<String, BoundCondition<T, ?>> conditionRegistry,
                                                      BoundTransitionListeners<T, Object> globals,
                                                      ListenerRegistrations<T> binder,
                                                      SpelConditionEvaluator evaluator) {
        BoundTransitionListeners<T, C> listeners = new BoundTransitionListeners<>(
            concatListeners(binder.bindTransitions(td.getStartListeners()), (List) globals.onStart()),
            concatListeners(binder.bindTransitions(td.getCompleteListeners()), (List) globals.onComplete()),
            concatListeners(binder.bindTransitions(td.getErrorListeners()), (List) globals.onError()));

        return BoundTransition.from(td, (Map) conditionRegistry, listeners, evaluator);
    }

    /**
     * Resolves the state machine's global transition listeners once, so every transition shares
     * one bound record rather than rebinding them per transition.
     */
    private BoundTransitionListeners<T, Object> bindGlobalTransitionListeners(StateMachineDefImpl<T> def) {
        ListenerRegistrations<T> binder = def.listenerBinder();
        return new BoundTransitionListeners<>(
            binder.bindTransitions(def.getGlobalStartListeners()),
            binder.bindTransitions(def.getGlobalCompleteListeners()),
            binder.bindTransitions(def.getGlobalErrorListeners()));
    }

    private <X> List<X> concatListeners(List<X> own, List<X> global) {
        if (global.isEmpty()) {
            return own;
        }
        if (own.isEmpty()) {
            return global;
        }

        List<X> all = new ArrayList<>(own.size() + global.size());
        all.addAll(own);
        all.addAll(global);

        return List.copyOf(all);
    }

    private Class<?> effectiveContextType(StateMachineDefImpl<T> def, String id) {
        Class<?> declared = def.getComponentContextType(id);
        return declared != null ? declared : Object.class;
    }

    BoundTransition<T, ?> findTransition(String sourceStateId, String targetStateId) {
        BoundTransition<T, ?> match = findTransitionOrNull(sourceStateId, targetStateId);
        if (match == null) {
            throw new TransfluxValidationException(
                String.format("No transition exists from state '%s' to state '%s'",
                           sourceStateId, targetStateId)
            );
        }

        return match;
    }

    /**
     * As {@link #findTransition}, but {@code null} when no transition leads there.
     *
     * @param sourceStateId the state the entity is in
     * @param targetStateId the requested target state
     *
     * @return the one transition leading there, or {@code null}
     *
     * @throws TransfluxValidationException if several transitions lead there
     */
    BoundTransition<T, ?> findTransitionOrNull(String sourceStateId, String targetStateId) {
        List<BoundTransition<T, ?>> leaving = transitionsLeaving(sourceStateId);

        // A plain loop: this is on every transitionTo(target), and the ambiguous case is an error path.
        BoundTransition<T, ?> match = null;
        for (BoundTransition<T, ?> candidate : leaving) {
            if (!candidate.targetStateId().equals(targetStateId)) {
                continue;
            }
            if (match != null) {
                String candidateIds = leaving.stream()
                    .filter(t -> t.targetStateId().equals(targetStateId))
                    .map(BoundTransition::id)
                    .collect(Collectors.joining(", ", "[", "]"));

                throw new TransfluxValidationException(
                    String.format("Multiple transitions exist from state '%s' to state '%s': %s. " +
                               "Name one through execute(transitionId).",
                               sourceStateId, targetStateId, candidateIds)
                );
            }
            match = candidate;
        }

        return match;
    }

    /**
     * Lists the transitions leaving one state, which a targeted lookup and a query scan.
     *
     * @param sourceStateId the state the entity is in
     *
     * @return the transitions leaving that state, in declaration order; empty when none does
     */
    List<BoundTransition<T, ?>> transitionsLeaving(String sourceStateId) {
        return transitionsBySource.getOrDefault(sourceStateId, List.of());
    }

    /**
     * Lists the event triggers an event dispatch scans from one state, first match winning.
     *
     * @param currentStateId the state the entity is in
     *
     * @return the event triggers leaving that state with their transitions, in scan order
     */
    List<TriggerBinding<T, EventTriggerImpl<T>>> eventTriggersLeaving(String currentStateId) {
        return eventTriggersBySource.getOrDefault(currentStateId, List.of());
    }

    /**
     * Lists the data triggers a data-change dispatch scans from one state, first match winning.
     *
     * @param currentStateId the state the entity is in
     *
     * @return the data triggers leaving that state with their transitions, in scan order
     */
    List<TriggerBinding<T, DataTriggerImpl<T, ?>>> dataTriggersLeaving(String currentStateId) {
        return dataTriggersBySource.getOrDefault(currentStateId, List.of());
    }

    /**
     * A host-driven trigger paired with the transition it fires, resolved once at build time so
     * dispatch does not re-look-up the transition per candidate.
     *
     * @param <T> the entity type the surrounding state machine manages
     * @param <X> the concrete trigger kind
     */
    record TriggerBinding<T, X extends TriggerImpl>(X trigger, BoundTransition<T, ?> transition) {
    }
}
