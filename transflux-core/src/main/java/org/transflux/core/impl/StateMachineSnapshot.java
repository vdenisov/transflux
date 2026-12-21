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
import org.transflux.core.transition.ProcessResult;
import org.transflux.core.transition.Transition;
import org.transflux.core.transition.TransitionResult;
import org.transflux.core.trigger.Trigger;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;
import static org.transflux.core.impl.ThrowingUtils.sneakyGet;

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
        return new EntityBindingImpl(entity);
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
    private BoundTransition<T, ?> leavingOrNull(String sourceStateId, String transitionId) {
        for (BoundTransition<T, ?> candidate : transitionsBySource.getOrDefault(sourceStateId, List.of())) {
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
    private BoundTransition<T, ?> manualTarget(TriggerImpl trigger, String currentStateId) {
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
    private BoundTransition<T, ?> manualTargetOrNull(TriggerImpl trigger, String currentStateId) {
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

    private BoundTransition<T, ?> findTransition(String sourceStateId, String targetStateId) {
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
    private BoundTransition<T, ?> findTransitionOrNull(String sourceStateId, String targetStateId) {
        List<BoundTransition<T, ?>> leaving = transitionsBySource.getOrDefault(sourceStateId, List.of());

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
     * The single point every trigger-driven execution passes through, which is why the fired line is
     * emitted here rather than at each dispatch site — {@code Trigger fired} is then a complete
     * record of firings, manual ones included.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private TransitionResult<T> fireWith(T entity, Object firingContext,
                                         BoundTransition<T, ?> transition, TriggerImpl trigger) {
        Loggers.TRIGGER.debug("Trigger fired, triggerId={}, transitionId={}", trigger.getId(), transition.id());
        return engine.execute(entity, firingContext, (BoundTransition) transition, trigger);
    }

    /**
     * Reports whether a firing context satisfies a transition's declared context type: {@code Object}
     * accepts anything, {@code null} included, {@code Void} only {@code null}, and any other type a
     * non-null instance of it.
     * <p>
     * Targeted entry points turn a {@code false} here into a rejection, while the dispatch entry
     * points treat it as ineligibility and keep scanning — so a trigger's filter or gate never sees
     * a context its own transition would refuse.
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
        if (expected == null || expected == Object.class) {
            return true;
        }
        return expected.isInstance(firingContext);
    }

    /**
     * The same mismatch as {@link #contextMismatchMessage}, rendered as one compact token for the
     * {@code reason=} field of a trigger-scan line, so a host can grep {@code context-incompatible}
     * across a scan and still read which types disagreed.
     *
     * <p>The token holds no {@code ", "} and no whitespace: those separate the {@code key=} fields
     * of the surrounding line, and a consumer splitting on them must not find a phantom field inside
     * one field's value.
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

    /**
     * A host-driven trigger paired with the transition it fires, resolved once at build time so
     * dispatch does not re-look-up the transition per candidate.
     *
     * @param <T> the entity type the surrounding state machine manages
     * @param <X> the concrete trigger kind
     */
    private record TriggerBinding<T, X extends TriggerImpl>(X trigger, BoundTransition<T, ?> transition) {
    }

    private class EntityBindingImpl implements StateMachine.EntityBinding<T> {
        private final T entity;

        EntityBindingImpl(T entity) {
            this.entity = entity;
        }

        @Override
        public TransitionResult<T> transitionTo(String targetStateId) {
            return transitionTo(targetStateId, null);
        }

        @Override
        public TransitionResult<T> transitionTo(String targetStateId, Object firingContext) {
            requireNotBlank(targetStateId, "Target state ID");

            String currentStateId = resolveCurrentState(entity);
            BoundTransition<T, ?> transition = findTransition(currentStateId, targetStateId);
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

            String currentStateId = resolveCurrentState(entity);
            BoundTransition<T, ?> declared = StateMachineSnapshot.this.getTransition(transitionId);
            BoundTransition<T, ?> transition = leavingOrNull(currentStateId, transitionId);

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

            TriggerImpl trigger = StateMachineSnapshot.this.getTriggerImpl(triggerId);
            trigger.checkDirectlyFireable();

            String currentStateId = resolveCurrentState(entity);
            BoundTransition<T, ?> transition = StateMachineSnapshot.this.manualTarget(trigger, currentStateId);

            verifyFireContext(transition, firingContext);
            return fireWith(entity, firingContext, transition, trigger);
        }

        @Override
        public ProcessResult<T> processEvent(String eventId, Object eventData) {
            return processEvent(eventId, eventData, null);
        }

        @Override
        @SuppressWarnings("unchecked")
        public ProcessResult<T> processEvent(String eventId, Object eventData, Object context) {
            requireNotBlank(eventId, "Event ID");

            String currentStateId = resolveCurrentState(entity);
            // A trigger listening for another event was never a candidate, so it gets no skip line -
            // one per unrelated trigger would bury the reasons that do explain a fired() == false.
            // The count is the explanation instead, as it is for wrong-source-state, and 'leaving'
            // separates "nothing here listens for this event" from "no event trigger leaves at all".
            List<TriggerBinding<T, EventTriggerImpl<T>>> leaving = eventTriggersLeaving(currentStateId);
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
                if (!contextFits(binding.transition(), context)) {
                    logSkippedIncompatibleContext(trigger, binding.transition(), context);
                    continue;
                }
                boolean matches = sneakyGet(() -> trigger.matches(eventData, entity, context),
                    "Event trigger '" + trigger.getId() + "' filter failed");
                if (!matches) {
                    logSkipped(trigger, "filter-rejected");
                    continue;
                }
                return ProcessResult.fired(trigger.getId(),
                    fireWith(entity, context, binding.transition(), trigger));
            }

            Loggers.TRIGGER.debug("No trigger fired, eventId={}, currentState={}", eventId, currentStateId);
            return ProcessResult.notFired();
        }

        @Override
        public ProcessResult<T> processDataChange() {
            return processDataChange(null);
        }

        @Override
        public ProcessResult<T> processDataChange(Object context) {
            String currentStateId = resolveCurrentState(entity);
            List<TriggerBinding<T, DataTriggerImpl<T, ?>>> candidates = dataTriggersLeaving(currentStateId);
            if (Loggers.TRIGGER.isDebugEnabled()) {
                Loggers.TRIGGER.debug("Data change dispatch scan, currentState={}, candidates={}",
                                      currentStateId, candidates.size());
            }

            for (TriggerBinding<T, DataTriggerImpl<T, ?>> binding : candidates) {
                DataTriggerImpl<T, ?> trigger = binding.trigger();
                if (!contextFits(binding.transition(), context)) {
                    logSkippedIncompatibleContext(trigger, binding.transition(), context);
                    continue;
                }
                if (!gateHolds(trigger, binding.transition(), context)) {
                    logSkipped(trigger, "gate-rejected");
                    continue;
                }
                return ProcessResult.fired(trigger.getId(),
                    fireWith(entity, context, binding.transition(), trigger));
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
            StateMachineSnapshot.this.getState(targetStateId);

            BoundTransition<T, ?> transition = findTransitionOrNull(resolveCurrentState(entity), targetStateId);
            return transition != null && wouldStart(transition, null, context);
        }

        @Override
        public boolean canFire(String triggerId) {
            return canFire(triggerId, null);
        }

        @Override
        public boolean canFire(String triggerId, Object context) {
            TriggerImpl trigger = StateMachineSnapshot.this.getTriggerImpl(triggerId);
            trigger.checkDirectlyFireable();

            BoundTransition<T, ?> transition = manualTargetOrNull(trigger, resolveCurrentState(entity));
            return transition != null && wouldStart(transition, trigger, context);
        }

        @Override
        public List<Transition> availableTransitions() {
            return availableTransitions(null);
        }

        @Override
        public List<Transition> availableTransitions(Object context) {
            List<Transition> available = new ArrayList<>();
            for (BoundTransition<T, ?> transition
                    : transitionsBySource.getOrDefault(resolveCurrentState(entity), List.of())) {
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

        /** Guarded separately: the reason token is built by concatenation, not by the logger. */
        private void logSkippedIncompatibleContext(Trigger trigger, BoundTransition<T, ?> transition,
                                                   Object context) {
            if (Loggers.TRIGGER.isDebugEnabled()) {
                logSkipped(trigger, contextMismatchReason(transition, context));
            }
        }

        private List<TriggerBinding<T, EventTriggerImpl<T>>> eventTriggersLeaving(String currentStateId) {
            return eventTriggersBySource.getOrDefault(currentStateId, List.of());
        }

        private List<TriggerBinding<T, DataTriggerImpl<T, ?>>> dataTriggersLeaving(String currentStateId) {
            return dataTriggersBySource.getOrDefault(currentStateId, List.of());
        }

        /**
         * Evaluates a data trigger's gate ahead of any transition being entered, so the gate never
         * touches the reentrancy guard. The gate is a condition and therefore sees topology only;
         * a held gate fires a fresh execution.
         */
        @SuppressWarnings("unchecked")
        private <C> boolean gateHolds(DataTriggerImpl<T, C> trigger, BoundTransition<T, ?> transition,
                                      Object context) {
            C ctx = (C) context;
            Transition probe = TransitionImpl.of(transition);
            return sneakyGet(() -> trigger.gate().evaluate(BoundCondition.Role.TRIGGER_GATE, entity, ctx, probe),
                "Data trigger '" + trigger.getId() + "' gate condition failed");
        }

        private void verifyFireContext(BoundTransition<T, ?> transition, Object firingContext) {
            if (contextFits(transition, firingContext)) {
                return;
            }
            throw new TransfluxValidationException(contextMismatchMessage(transition, firingContext));
        }
    }
}
