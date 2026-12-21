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
import org.transflux.core.StateMachineDef;
import org.transflux.core.action.ActionKind;
import org.transflux.core.action.ActionListener;
import org.transflux.core.action.ActionListenerDef;
import org.transflux.core.action.ActionPhase;
import org.transflux.core.action.ChoiceDef;
import org.transflux.core.action.OperationDef;
import org.transflux.core.action.Step;
import org.transflux.core.action.StepDef;
import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.logging.ExecutionLogging;
import org.transflux.core.state.StateApplier;
import org.transflux.core.state.StateDef;
import org.transflux.core.state.StateListener;
import org.transflux.core.state.StateListenerDef;
import org.transflux.core.state.StateResolver;
import org.transflux.core.transition.TransitionDef;
import org.transflux.core.transition.TransitionListener;
import org.transflux.core.transition.TransitionListenerDef;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.function.BiFunction;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.function.BiPredicate;
import org.transflux.core.trigger.DataTriggerDef;
import org.transflux.core.trigger.EventTriggerDef;
import org.transflux.core.trigger.ManualTriggerDef;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;
import static org.transflux.core.impl.ValidationUtils.warnIfSet;

/**
 * Builder class for defining and constructing state machines.
 *
 * @param <T> the type of entity managed by the state machine being defined
 */
public class StateMachineDefImpl<T> implements StateMachineDef<T> {
    private final Class<T> entityType;
    private String id;
    private String version;

    private StateResolver<? super T> stateResolver;
    private StateApplier<? super T> stateApplier;

    private final Map<String, StateDefImpl<T>> states = new LinkedHashMap<>();

    /**
     * SM-level imperative actions, whichever verb declared them. There is one map because there
     * is one id namespace; keeping two was only ever a way to tell the kinds apart inside it.
     */
    private final Map<String, StepRegistration<T>> stepRegistrations = new LinkedHashMap<>();

    private final Map<String, ConditionRegistration<T>> conditionRegistrations = new LinkedHashMap<>();

    private final Map<String, ActionDefImpl<T, ?, ?>> smCompositeOperations = new LinkedHashMap<>();

    /**
     * Resolves listener references for the build in progress. Per build rather than per definition:
     * it caches one bound record per registration, and a second build must not hand out the first
     * build's.
     * <p>
     * Held on the definition, so one definition builds one machine at a time. Building the same
     * definition twice is supported and is what the clearing in {@code build()} is for; building it
     * twice <em>concurrently</em> is not: concurrency is the host's to manage, and a def is mutable
     * throughout its life and was never safe to share across threads.
     */
    private ListenerRegistrations<T> listenerBinder;

    /** Binds this build's expressions; held on the definition for the reason {@link #listenerBinder} is. */
    private SpelConditionEvaluator conditionEvaluator;

    /**
     * Registered listeners, per category, sharing the state-machine-wide listener namespace. A
     * listener declared in place claims nothing there.
     */
    private final Map<String, StateListenerDefImpl<T>> stateListenerRegistrations = new LinkedHashMap<>();
    private final Map<String, TransitionListenerDefImpl<T, ?>> transitionListenerRegistrations =
        new LinkedHashMap<>();
    private final Map<String, ActionListenerDefImpl<T, ?>> actionListenerRegistrations = new LinkedHashMap<>();

    /** Registered triggers, in their own state-machine-wide namespace. */
    private final Map<String, TriggerDefImpl<T, ?>> triggerRegistrations = new LinkedHashMap<>();

    /**
     * Every registered action and condition id, claimed as it is registered. The kinds are
     * kept in maps of their own, which the build reads at different points, but they share this one
     * namespace. Nothing declared in place enters it: such a declaration is named by its position.
     */
    private final Map<String, CanonicalClaim> componentIds = new LinkedHashMap<>();

    private final Map<String, Class<?>> componentContextTypes = new LinkedHashMap<>();

    /** The step and condition ids registered without a context, which a typed re-registration may not re-type. */
    private final Set<String> untypedComponentIds = new HashSet<>();

    private final Map<String, TransitionDefImpl<T, ?>> transitionsById = new LinkedHashMap<>();

    private ExecutorService asyncExecutor;

    private AsyncPoolSpec asyncPoolSpec;

    private ClassLoader classLoader;
    private Function<? super String, ?> beanResolver;

    /** The listeners attached to every state, transition or action rather than to one. */
    private final GlobalListenerHooks<T> globalHooks = new GlobalListenerHooks<>();

    /** Names the eight state-machine-wide hooks in a rejection. */
    static final String GLOBAL_OWNER = "the state machine";

    /**
     * Creates an empty definition for the given entity class.
     *
     * @param entityType the entity class; never {@code null}
     *
     * @throws TransfluxValidationException if {@code entityType} is {@code null}
     */
    public StateMachineDefImpl(Class<T> entityType) {
        requireNotNull(entityType, "Entity type");
        this.entityType = entityType;
    }

    @Override
    public StateMachineDef<T> withId(String id) {
        warnIfSet(this.id, id, "Id", Loggers.BUILD_VALIDATION);

        this.id = id;
        return this;
    }

    @Override
    public StateMachineDef<T> withVersion(String version) {
        warnIfSet(this.version, version, "Version", Loggers.BUILD_VALIDATION);

        this.version = version;
        return this;
    }

    @Override
    public StateMachineDef<T> withStateResolver(StateResolver<? super T> stateResolver) {
        requireNotNull(stateResolver, "State resolver");

        if (this.stateResolver != null) {
            Loggers.BUILD_VALIDATION.warn("State resolver overwritten, current={}, incoming={}",
                                          this.stateResolver.getClass().getName(),
                                          stateResolver.getClass().getName());
        }

        this.stateResolver = stateResolver;
        return this;
    }

    @Override
    public StateMachineDef<T> withAsyncExecutor(ExecutorService executor) {
        requireNotNull(executor, "Async executor");
        warnIfAsyncTargetSet();

        this.asyncPoolSpec = null;
        this.asyncExecutor = executor;
        return this;
    }

    @Override
    public StateMachineDef<T> withAsyncPool(int threads, int queueCapacity) {
        return applyPoolSpec(new AsyncPoolSpec(threads, queueCapacity, null));
    }

    @Override
    public StateMachineDef<T> withAsyncPool(int threads, int queueCapacity, ThreadFactory threadFactory) {
        requireNotNull(threadFactory, "Async thread factory");
        return applyPoolSpec(new AsyncPoolSpec(threads, queueCapacity, threadFactory));
    }

    @Override
    public StateMachineDef<T> withClassLoader(ClassLoader classLoader) {
        requireNotNull(classLoader, "Class loader");
        ValidationUtils.warnIfSet(this.classLoader != null, "Class loader", "StateMachineDef",
                                  Loggers.BUILD_VALIDATION);

        this.classLoader = classLoader;
        return this;
    }

    @Override
    public StateMachineDef<T> withBeanResolver(Function<? super String, ?> beanResolver) {
        requireNotNull(beanResolver, "Bean resolver");
        ValidationUtils.warnIfSet(this.beanResolver != null, "Bean resolver", "StateMachineDef",
                                  Loggers.BUILD_VALIDATION);

        this.beanResolver = beanResolver;
        return this;
    }

    @Override
    public StateMachineDef<T> include(Consumer<? super StateMachineDef<T>> library) {
        requireNotNull(library, "Library");
        library.accept(this);
        return this;
    }

    @Override
    public StateMachineDef<T> step(String id, Step<? super T, ?> step) {
        requireNotBlank(id, "Step ID");
        requireNotNull(step, "Step");
        registerStepInstance(id, step);
        tagContextType(id, null, "Step");
        return this;
    }

    @Override
    public StateMachineDef<T> step(String id, Consumer<StepDef<T, Object>> configurer) {
        requireNotBlank(id, "Step ID");
        requireNotNull(configurer, "Step configurer");
        registerConfiguredStep(new StepDefImpl<>(id), configurer, null);
        return this;
    }

    @Override
    public <C> StateMachineDef<T> step(String id, Class<C> contextType, Step<? super T, ? super C> step) {
        requireNotBlank(id, "Step ID");
        requireNotNull(contextType, "Context type");
        requireNotNull(step, "Step");
        registerStepInstance(id, step);
        tagContextType(id, contextType, "Step");
        return this;
    }

    @Override
    public <C> StateMachineDef<T> step(String id, Class<C> contextType, Consumer<StepDef<T, C>> configurer) {
        requireNotBlank(id, "Step ID");
        requireNotNull(contextType, "Context type");
        requireNotNull(configurer, "Step configurer");
        registerConfiguredStep(new StepDefImpl<>(id, contextType), configurer, contextType);
        return this;
    }

    /**
     * Runs a step registration's configurer, then claims its id and records its context.
     *
     * @param def the freshly-constructed def
     * @param configurer the caller's configurer
     * @param contextType the declared context; {@code null} for an untyped registration
     * @param <C> the step's context type
     */
    private <C> void registerConfiguredStep(StepDefImpl<T, C> def, Consumer<StepDef<T, C>> configurer,
                                            Class<C> contextType) {
        ConfigurableDefImpl.runConfigurer(def, configurer);
        claimCanonical(componentIds, def.getId(), def, "Step");
        stepRegistrations.put(def.getId(), StepRegistration.ofDef(def));
        tagContextType(def.getId(), contextType, "Step");
    }

    private void registerStepInstance(String id, Step<? super T, ?> step) {
        // The same instance registered again is one registration; the claim says so.
        claimCanonical(componentIds, id, step, "Step");
        stepRegistrations.putIfAbsent(id, StepRegistration.ofInstance(step));
    }

    /**
     * Hands every action def the resolved condition registry a loop and a choice's branches bind
     * against, before any action is built.
     *
     * @param conditionRegistry the state machine's registered conditions
     */
    @SuppressWarnings("unchecked")
    void seedConditionRegistry(Map<String, BoundCondition<T, ?>> conditionRegistry) {
        visitActionDefs(def -> ((ActionDefImpl<T, ?, ?>) def).setConditionRegistry(conditionRegistry));
    }

    /**
     * Claims a registration's {@code id}. The same payload claimed again - the same instance - is one
     * registration seen twice.
     *
     * @param canonical the table
     * @param id the id
     * @param payload what is declared under it
     * @param kind the declaring kind, capitalised as it leads the message
     *
     * @throws TransfluxValidationException if the id is taken by anything else
     */
    static void claimCanonical(Map<String, CanonicalClaim> canonical, String id, Object payload, String kind) {
        CanonicalClaim existing = canonical.get(id);

        if (existing == null) {
            canonical.put(id, new CanonicalClaim(payload, kind));
            return;
        }

        if (existing.payload() == payload) {
            return;
        }

        String clash = existing.kind().equals(kind)
            ? "is already registered by another " + kind.toLowerCase(Locale.ROOT)
            : "is already registered as " + article(existing.kind()) + " " + existing.kind().toLowerCase(Locale.ROOT);
        // One declaration referenced from both places helps within a kind or between actions, not across kinds.
        String reference = existing.kind().equals(kind) || isAction(existing.kind()) && isAction(kind)
            ? ", or declare it once and reference it by id"
            : "";

        throw new TransfluxValidationException(kind + " id '" + id + "' " + clash + ". Registered actions and"
            + " conditions share one id namespace across the state machine, so give one of them another id"
            + reference + ".");
    }

    private static boolean isAction(String kind) {
        return kind.equals("Step") || kind.equals("Operation") || kind.equals("Choice");
    }

    static String article(String kind) {
        return "aeiou".indexOf(Character.toLowerCase(kind.charAt(0))) >= 0 ? "an" : "a";
    }

    @Override
    public StateMachineDef<T> condition(String id, Condition<? super T, ?> condition) {
        requireNotBlank(id, "Condition ID");
        requireNotNull(condition, "Condition");
        registerConditionInstance(id, condition);
        tagContextType(id, null, "Condition");
        return this;
    }

    @Override
    public StateMachineDef<T> condition(String id, BiPredicate<? super T, ?> predicate) {
        requireNotBlank(id, "Condition ID");
        requireNotNull(predicate, "Predicate");
        registerConditionPredicate(id, predicate);
        tagContextType(id, null, "Condition");
        return this;
    }

    @Override
    public StateMachineDef<T> condition(String id, Predicate<? super T> predicate) {
        requireNotNull(predicate, "Predicate");
        return condition(id, adaptEntityPredicate(predicate));
    }

    @Override
    public StateMachineDef<T> condition(String id, Expression expression) {
        requireNotBlank(id, "Condition ID");
        requireNotNull(expression, "Expression");
        registerConditionExpression(id, expression.text());
        tagContextType(id, null, "Condition");
        return this;
    }

    @Override
    public <C> StateMachineDef<T> condition(String id, Class<C> contextType, Condition<? super T, C> condition) {
        requireNotBlank(id, "Condition ID");
        requireNotNull(contextType, "Context type");
        requireNotNull(condition, "Condition");
        registerConditionInstance(id, condition);
        tagContextType(id, contextType, "Condition");
        return this;
    }

    @Override
    public <C> StateMachineDef<T> condition(String id, Class<C> contextType, BiPredicate<? super T, C> predicate) {
        requireNotBlank(id, "Condition ID");
        requireNotNull(contextType, "Context type");
        requireNotNull(predicate, "Predicate");
        registerConditionPredicate(id, predicate);
        tagContextType(id, contextType, "Condition");
        return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <C> StateMachineDef<T> condition(String id, Class<C> contextType, Predicate<? super T> predicate) {
        requireNotNull(predicate, "Predicate");
        BiPredicate<? super T, C> adapted = (BiPredicate<? super T, C>) adaptEntityPredicate(predicate);
        return condition(id, contextType, adapted);
    }

    @Override
    public <C> StateMachineDef<T> condition(String id, Class<C> contextType, Expression expression) {
        requireNotBlank(id, "Condition ID");
        requireNotNull(contextType, "Context type");
        requireNotNull(expression, "Expression");
        registerConditionExpression(id, expression.text());
        tagContextType(id, contextType, "Condition");
        return this;
    }

    @Override
    public StateMachineDef<T> operation(String id, Consumer<OperationDef<T, Object>> configurer) {
        return operation(id, Object.class, configurer);
    }

    @Override
    public <C> StateMachineDef<T> operation(String id, Class<C> contextType, Consumer<OperationDef<T, C>> configurer) {
        requireNotBlank(id, "Operation ID");
        requireNotNull(contextType, "Context type");
        requireNotNull(configurer, "Operation configurer");
        OperationDefImpl<T, C> operation = new OperationDefImpl<>(id, contextType);
        registerComposite(operation, configurer, contextType, "Operation");
        return this;
    }

    @Override
    public StateMachineDef<T> choice(String id, Consumer<ChoiceDef<T, Object>> configurer) {
        return choice(id, Object.class, configurer);
    }

    @Override
    public <C> StateMachineDef<T> choice(String id, Class<C> contextType, Consumer<ChoiceDef<T, C>> configurer) {
        requireNotBlank(id, "Choice ID");
        requireNotNull(contextType, "Context type");
        requireNotNull(configurer, "Choice configurer");
        ChoiceDefImpl<T, C> choice = new ChoiceDefImpl<>(id, contextType);
        registerComposite(choice, configurer, contextType, "Choice");
        return this;
    }

    /**
     * Runs an operation or choice registration's configurer, then claims its id and records it with
     * its context. A choice shares the container's namespace and build passes: being registered is
     * a property of the declaration site rather than of the form.
     *
     * @param def the freshly-constructed def
     * @param configurer the caller's configurer
     * @param contextType the context the action runs against
     * @param kind the registration's kind, capitalised as it leads a message
     * @param <D> the def type
     */
    private <D extends ActionDefImpl<T, ?, ?>> void registerComposite(D def, Consumer<? super D> configurer,
                                                                    Class<?> contextType, String kind) {
        ConfigurableDefImpl.runConfigurer(def, configurer);
        // Claimed once the configurer returned, so one that throws leaves the id free for a retry.
        claimCanonical(componentIds, def.getId(), def, kind);
        smCompositeOperations.put(def.getId(), def);
        tagContextType(def.getId(), contextType, kind);
    }

    @Override
    public StateMachineDef<T> manualTrigger(String id, Consumer<ManualTriggerDef<T, Object>> configurer) {
        return manualTrigger(id, Object.class, configurer);
    }

    @Override
    public <C> StateMachineDef<T> manualTrigger(String id, Class<C> contextType,
                                     Consumer<ManualTriggerDef<T, C>> configurer) {
        registerTrigger(id, contextType, configurer, ManualTriggerDefImpl::new, "manual trigger");
        return this;
    }

    @Override
    public StateMachineDef<T> eventTrigger(String id, Consumer<EventTriggerDef<T, Object>> configurer) {
        return eventTrigger(id, Object.class, configurer);
    }

    @Override
    public <C> StateMachineDef<T> eventTrigger(String id, Class<C> contextType,
                                     Consumer<EventTriggerDef<T, C>> configurer) {
        registerTrigger(id, contextType, configurer, EventTriggerDefImpl::new, "event trigger");
        return this;
    }

    @Override
    public StateMachineDef<T> dataTrigger(String id, Consumer<DataTriggerDef<T, Object>> configurer) {
        return dataTrigger(id, Object.class, configurer);
    }

    @Override
    public <C> StateMachineDef<T> dataTrigger(String id, Class<C> contextType,
                                     Consumer<DataTriggerDef<T, C>> configurer) {
        registerTrigger(id, contextType, configurer, DataTriggerDefImpl::new, "data trigger");
        return this;
    }

    private void registerConditionInstance(String id, Condition<? super T, ?> condition) {
        ConditionRegistration<T> existing = conditionRegistrations.get(id);
        if (existing != null && existing.instance != null && existing.instance == condition) {
            return;
        }
        claimCondition(id, ConditionRegistration.ofInstance(condition));
    }

    private void registerConditionPredicate(String id, BiPredicate<? super T, ?> predicate) {
        ConditionRegistration<T> existing = conditionRegistrations.get(id);
        if (existing != null && existing.predicate != null && existing.predicate == predicate) {
            return;
        }
        claimCondition(id, ConditionRegistration.ofPredicate(predicate));
    }

    private static <T> BiPredicate<T, Object> adaptEntityPredicate(Predicate<? super T> predicate) {
        return (entity, context) -> predicate.test(entity);
    }

    private void registerConditionExpression(String id, String expression) {
        SpelGate.validate(expression);
        ConditionRegistration<T> existing = conditionRegistrations.get(id);
        if (existing != null && existing.expression != null && existing.expression.equals(expression)) {
            return;
        }
        claimCondition(id, ConditionRegistration.ofExpression(expression));
    }

    /**
     * Claims a condition registration's id and records it.
     *
     * @param id the condition's id
     * @param registration what is registered under it
     *
     * @throws TransfluxValidationException if the id is already taken
     */
    private void claimCondition(String id, ConditionRegistration<T> registration) {
        claimCanonical(componentIds, id, registration, "Condition");
        conditionRegistrations.put(id, registration);
    }

    /**
     * Resolves the condition registrations into {@link BoundCondition} instances. Called from
     * {@link StateMachineSnapshot} during state machine construction.
     */
    Map<String, BoundCondition<T, ?>> buildBoundConditions(SpelConditionEvaluator evaluator) {
        Map<String, BoundCondition<T, ?>> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, ConditionRegistration<T>> e : conditionRegistrations.entrySet()) {
            resolved.put(e.getKey(), e.getValue().toBoundCondition(e.getKey(), evaluator));
        }

        return Collections.unmodifiableMap(resolved);
    }

    /**
     * Resolves the SM-level step registrations into {@link BoundAction} instances. A step declared
     * in place is built where it is bound, by {@link #bindDeferredMembers}.
     *
     * @return an unmodifiable map of SM-level step id to bound step
     */
    Map<String, BoundAction<T, ?>> buildBoundActions() {
        Map<String, BoundAction<T, ?>> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, StepRegistration<T>> e : stepRegistrations.entrySet()) {
            resolved.put(e.getKey(), e.getValue().toBoundAction(e.getKey()));
        }
        return Collections.unmodifiableMap(resolved);
    }

    /**
     * Resolves the SM-level declarative containers into {@link BoundAction} instances and
     * surfaces each one to the supplied callback. The members each one will iterate are installed
     * later, by {@link #bindDeferredMembers}. Framework-internal.
     */
    void buildBoundOperations(Consumer<BoundAction<T, ?>> afterBuild) {
        for (ActionDefImpl<T, ?, ?> composite : smCompositeOperations.values()) {
            afterBuild.accept(composite.buildBound());
        }
    }

    /**
     * Records the context a registration declared. An id registered again - the same instance or
     * expression, which the id claim takes as one registration - must declare the same context,
     * so a second registration cannot re-type the first; declaring none is declaring {@code Object}.
     *
     * @param id the registered id
     * @param contextType the declared context; {@code null} for an untyped registration
     * @param kind the registration's kind, capitalised as it leads a message
     *
     * @throws TransfluxValidationException if the id was registered with another context, or none
     */
    private void tagContextType(String id, Class<?> contextType, String kind) {
        Class<?> existing = componentContextTypes.get(id);
        boolean untyped = untypedComponentIds.contains(id);
        Class<?> effective = contextType == null ? Object.class : contextType;
        if ((existing != null || untyped) && (untyped ? Object.class : existing) != effective) {
            throw new TransfluxValidationException(kind + " '" + id + "' is registered "
                + (untyped ? "without a context" : "against " + existing.getName())
                + "; registering it again " + (contextType == null ? "without one" : "against " + contextType.getName())
                + " would re-type it");
        }
        if (contextType == null) {
            untypedComponentIds.add(id);
        } else {
            componentContextTypes.put(id, contextType);
        }
    }

    Class<?> getComponentContextType(String id) {
        return componentContextTypes.get(id);
    }

    /**
     * Records a pool spec, which competes with a host-supplied executor for the same slot: where
     * async work runs. The later declaration wins, as it does for every other def-side setter.
     *
     * @param spec the sizing to build from
     *
     * @return this def for chaining
     */
    private StateMachineDef<T> applyPoolSpec(AsyncPoolSpec spec) {
        warnIfAsyncTargetSet();

        this.asyncExecutor = null;
        this.asyncPoolSpec = spec;
        return this;
    }

    private void warnIfAsyncTargetSet() {
        ValidationUtils.warnIfSet(asyncExecutor != null || asyncPoolSpec != null,
                                  "Async executor", "StateMachineDef", Loggers.BUILD_VALIDATION);
    }

    /**
     * Returns the executor the host supplied for async work.
     *
     * @return the executor, or {@code null} when the state machine should build its own
     */
    ExecutorService getAsyncExecutor() {
        return asyncExecutor;
    }

    /**
     * Returns the pool sizing to build from, which is the default unless the host said otherwise.
     *
     * @return the pool spec; never {@code null}
     */
    AsyncPoolSpec getAsyncPoolSpec() {
        return asyncPoolSpec != null ? asyncPoolSpec : AsyncPoolSpec.defaults();
    }

    /**
     * Reports whether the host sized the pool, which a replacement definition is compared on.
     *
     * @return whether any {@code withAsyncPool} form was called
     */
    boolean declaresAsyncPool() {
        return asyncPoolSpec != null;
    }

    /**
     * Reports whether any listener in this definition runs async, one of the two reasons to build
     * a pool.
     *
     * @return whether any listener declared {@code withAsync}
     */
    boolean declaresAsyncListener() {
        boolean[] async = {false};
        visitListenerDefs(listener -> async[0] |= listener.isAsync());
        return async[0];
    }

    /**
     * Reports whether any transition declares async actions, the other reason to build a pool.
     *
     * @return whether any transition's async actions hold a member
     */
    boolean declaresAsyncActions() {
        return transitionsById.values().stream().anyMatch(td -> td.getAsyncActionsDef() != null);
    }

    /**
     * Reports whether anything in this definition runs on an executor, which is what decides
     * whether the state machine builds a pool.
     *
     * @return whether the definition declares any async work
     */
    boolean declaresAsyncWork() {
        return declaresAsyncListener() || declaresAsyncActions();
    }

    /** @return the registered operations and choices, by id */
    Map<String, ActionDefImpl<T, ?, ?>> getCompositeRegistrations() {
        return smCompositeOperations;
    }

    /** @return the registered conditions, by id */
    Map<String, ?> getConditionRegistrations() {
        return conditionRegistrations;
    }

    /** @return the eight state-machine-wide listener hooks */
    GlobalListenerHooks<T> getGlobalHooks() {
        return globalHooks;
    }

    @Override
    public StateMachineDef<T> stateListener(String id, StateListener<? super T> listener) {
        requireNotNull(listener, "State listener");
        return stateListener(id, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> stateListener(String id, Consumer<StateListenerDef<T>> configurer) {
        StateListenerDefImpl<T> def = new StateListenerDefImpl<>(requireListenerId(id));
        registerListener(id, def, configurer, "State listener configurer", stateListenerRegistrations);
        return this;
    }

    @Override
    public StateMachineDef<T> transitionListener(String id, TransitionListener<? super T, Object> listener) {
        requireNotNull(listener, "Transition listener");
        return transitionListener(id, Object.class, l -> l.using(listener));
    }

    @Override
    public <C> StateMachineDef<T> transitionListener(String id, Class<C> contextType,
                                                     TransitionListener<? super T, C> listener) {
        requireNotNull(listener, "Transition listener");
        return transitionListener(id, contextType, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> transitionListener(String id,
                                                 Consumer<TransitionListenerDef<T, Object>> configurer) {
        return transitionListener(id, Object.class, configurer);
    }

    @Override
    public <C> StateMachineDef<T> transitionListener(String id, Class<C> contextType,
                                                     Consumer<TransitionListenerDef<T, C>> configurer) {
        requireNotNull(contextType, "Listener context type");
        TransitionListenerDefImpl<T, C> def = new TransitionListenerDefImpl<>(requireListenerId(id), contextType);
        registerListener(id, def, configurer, "Transition listener configurer", transitionListenerRegistrations);
        return this;
    }

    @Override
    public StateMachineDef<T> actionListener(String id, ActionListener<? super T, Object> listener) {
        requireNotNull(listener, "Action listener");
        return actionListener(id, Object.class, l -> l.using(listener));
    }

    @Override
    public <C> StateMachineDef<T> actionListener(String id, Class<C> contextType,
                                                 ActionListener<? super T, C> listener) {
        requireNotNull(listener, "Action listener");
        return actionListener(id, contextType, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> actionListener(String id, Consumer<ActionListenerDef<T, Object>> configurer) {
        return actionListener(id, Object.class, configurer);
    }

    @Override
    public <C> StateMachineDef<T> actionListener(String id, Class<C> contextType,
                                                 Consumer<ActionListenerDef<T, C>> configurer) {
        requireNotNull(contextType, "Listener context type");
        ActionListenerDefImpl<T, C> def = new ActionListenerDefImpl<>(requireListenerId(id), contextType);
        registerListener(id, def, configurer, "Action listener configurer", actionListenerRegistrations);
        return this;
    }

    private static String requireListenerId(String id) {
        requireNotBlank(id, "Listener ID");
        return id;
    }

    /**
     * Runs a registration's configurer, then claims its id and files it.
     * <p>
     * In that order: a configurer that throws leaves the id free for the caller's corrected
     * retry. The listener has to have one by the time this returns - a registration is what an
     * owner attaches by id, so discovering it declared nothing only when something attaches it
     * would report the failure at the wrong place, and never at all for one nothing attaches.
     *
     * @param id the registration's id
     * @param def the freshly-constructed def
     * @param configurer the caller's configurer
     * @param label names the configurer argument in a rejection
     * @param registrations the category's registration map
     * @param <D> the category's def type
     * @param <X> the def type the caller's configurer sees
     */
    private <D extends ListenerDefImpl<?>, X> void registerListener(
            String id, D def, Consumer<X> configurer, String label, Map<String, ? super D> registrations) {
        requireNotNull(configurer, label);
        ConfigurableDefImpl.runConfigurer(def, (Consumer) configurer);
        def.requireListenerDeclared();
        requireListenerIdFree(id);
        registrations.put(id, def);
    }

    /**
     * Returns the resolver binding this build's listener references.
     *
     * @return the binder; never {@code null} while a build is running
     */
    ListenerRegistrations<T> listenerBinder() {
        return listenerBinder;
    }

    /**
     * Returns the evaluator binding this build's expressions.
     *
     * @return the evaluator; never {@code null} while a build is running
     */
    SpelConditionEvaluator conditionEvaluator() {
        return conditionEvaluator;
    }

    Map<String, StateListenerDefImpl<T>> getStateListenerRegistrations() {
        return stateListenerRegistrations;
    }

    Map<String, TransitionListenerDefImpl<T, ?>> getTransitionListenerRegistrations() {
        return transitionListenerRegistrations;
    }

    Map<String, ActionListenerDefImpl<T, ?>> getActionListenerRegistrations() {
        return actionListenerRegistrations;
    }

    /**
     * Registers a trigger of any kind under its own namespace, running the configurer against a
     * freshly-constructed def that carries the declared context rather than a transition's.
     *
     * @param id the trigger id
     * @param contextType the context the trigger was declared against
     * @param configurer the caller's configurer
     * @param factory builds the def for this kind
     * @param kind the kind's label, for the rejection message
     * @param <C> the trigger's context type
     * @param <D> the def type this kind exposes
     */
    private <C, D> void registerTrigger(String id, Class<C> contextType, Consumer<D> configurer,
                                        BiFunction<String, Class<C>, TriggerDefImpl<T, C>> factory,
                                        String kind) {
        requireNotBlank(id, "Trigger ID");
        requireNotNull(contextType, "Trigger context type");
        requireNotNull(configurer, "Trigger configurer");

        requireTriggerIdFree(id);
        TriggerDefImpl<T, C> def = factory.apply(id, contextType);
        ConfigurableDefImpl.runConfigurer(def, (Consumer) configurer);
        requireTriggerIdFree(id);
        triggerRegistrations.put(id, def);
        Loggers.BUILD_VALIDATION.debug("Trigger registered, triggerId={}, kind={}, contextType={}",
                                       new Object[] {id, kind, contextType.getName()});
    }

    private void requireTriggerIdFree(String id) {
        TriggerDefImpl<T, ?> existing = triggerRegistrations.get(id);
        if (existing != null) {
            throw new TransfluxValidationException(
                "Trigger id '" + id + "' is already registered as a " + existing.defLabel()
                    + "; ids are unique across this state machine's triggers");
        }
    }

    /**
     * Returns the registered triggers, keyed by id, in declaration order.
     *
     * @return the trigger registrations; never {@code null}
     */
    Map<String, TriggerDefImpl<T, ?>> getTriggerRegistrations() {
        return triggerRegistrations;
    }

    @Override
    public StateMachineDef<T> withStateApplier(StateApplier<? super T> stateApplier) {
        requireNotNull(stateApplier, "State applier");

        if (this.stateApplier != null) {
            Loggers.BUILD_VALIDATION.warn("State applier overwritten, current={}, incoming={}",
                                          this.stateApplier.getClass().getName(),
                                          stateApplier.getClass().getName());
        }

        this.stateApplier = stateApplier;

        return this;
    }

    @Override
    public StateMachineDef<T> state(String stateId, Consumer<StateDef<T>> configurer) {
        requireNotBlank(stateId, "State ID");
        requireNotNull(configurer, "State configurer");
        requireStateIdFree(stateId);
        StateDefImpl<T> stateDef = new StateDefImpl<>(this, stateId);
        // Registered only once the configurer has returned, so one that throws leaves the id free for a retry.
        ConfigurableDefImpl.runConfigurer(stateDef, configurer);
        registerState(stateDef);
        return this;
    }

    @Override
    public StateMachineDef<T> state(String stateId) {
        requireNotBlank(stateId, "State ID");
        registerState(new StateDefImpl<>(this, stateId));
        return this;
    }

    @Override
    public StateMachineDef<T> transition(String transitionId, String sourceStateId, String targetStateId,
                                         Consumer<TransitionDef<T, Object>> configurer) {
        return transition(transitionId, sourceStateId, targetStateId, Object.class, configurer);
    }

    @Override
    public <C> StateMachineDef<T> transition(String transitionId, String sourceStateId, String targetStateId,
                                             Class<C> contextType, Consumer<TransitionDef<T, C>> configurer) {
        // singletonList, unlike List.of, takes a null, so the def refuses it with its own message.
        return transition(transitionId, Collections.singletonList(sourceStateId), targetStateId, contextType,
                          configurer);
    }

    @Override
    public StateMachineDef<T> transition(String transitionId, List<String> sourceStateIds, String targetStateId,
                                         Consumer<TransitionDef<T, Object>> configurer) {
        return transition(transitionId, sourceStateIds, targetStateId, Object.class, configurer);
    }

    @Override
    public <C> StateMachineDef<T> transition(String transitionId, List<String> sourceStateIds, String targetStateId,
                                             Class<C> contextType, Consumer<TransitionDef<T, C>> configurer) {
        requireNotNull(configurer, "Transition configurer");
        TransitionDefImpl<T, C> td = newTransition(sourceStateIds, targetStateId, transitionId, contextType);
        ConfigurableDefImpl.runConfigurer(td, configurer);
        registerTransition(td);
        return this;
    }

    @Override
    public StateMachineDef<T> withExecutionLogging() {
        return withExecutionLogging(ExecutionLogging.defaults());
    }

    @Override
    public StateMachineDef<T> withExecutionLogging(ExecutionLogging<? super T> logging) {
        requireNotNull(logging, "Execution logging");
        return onAnyStateEntry(ExecutionLogging.STATE_ENTRY_LISTENER_ID, logging.<T>stateListener())
            .onAnyStateExit(ExecutionLogging.STATE_EXIT_LISTENER_ID, logging.<T>stateListener())
            .onAnyTransitionStart(ExecutionLogging.TRANSITION_START_LISTENER_ID,
                                  logging.<T, Object>transitionListener())
            .onAnyTransitionComplete(ExecutionLogging.TRANSITION_COMPLETE_LISTENER_ID,
                                     logging.<T, Object>transitionListener())
            .onAnyTransitionError(ExecutionLogging.TRANSITION_ERROR_LISTENER_ID,
                                  logging.<T, Object>transitionListener())
            .onAnyActionStart(ExecutionLogging.ACTION_START_LISTENER_ID,
                              logging.<T, Object>actionListener())
            .onAnyActionComplete(ExecutionLogging.ACTION_COMPLETE_LISTENER_ID,
                                 logging.<T, Object>actionListener())
            .onAnyActionError(ExecutionLogging.ACTION_ERROR_LISTENER_ID,
                              logging.<T, Object>actionListener());
    }

    @Override
    public StateMachineDef<T> onAnyStateEntry(String listenerId) {
        requireNotBlank(listenerId, "State listener ID");
        attachGlobal(globalHooks.stateEntry, ListenerEntry.reference(listenerId), "onAnyStateEntry");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyStateEntry(String listenerId, StateListener<? super T> listener) {
        requireNotBlank(listenerId, "State listener ID");
        requireNotNull(listener, "State listener");
        return onAnyStateEntry(listenerId, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> onAnyStateEntry(String listenerId, Consumer<StateListenerDef<T>> configurer) {
        attachGlobal(globalHooks.stateEntry, declareStateListener(listenerId, configurer), "onAnyStateEntry");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyStateExit(String listenerId) {
        requireNotBlank(listenerId, "State listener ID");
        attachGlobal(globalHooks.stateExit, ListenerEntry.reference(listenerId), "onAnyStateExit");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyStateExit(String listenerId, StateListener<? super T> listener) {
        requireNotBlank(listenerId, "State listener ID");
        requireNotNull(listener, "State listener");
        return onAnyStateExit(listenerId, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> onAnyStateExit(String listenerId, Consumer<StateListenerDef<T>> configurer) {
        attachGlobal(globalHooks.stateExit, declareStateListener(listenerId, configurer), "onAnyStateExit");
        return this;
    }

    /**
     * Returns the state listeners notified on entry to every state, in declaration order.
     *
     * @return the live global entry-listener list
     */
    List<ListenerEntry<StateListenerDefImpl<T>>> getGlobalEntryListeners() {
        return globalHooks.stateEntry;
    }

    /**
     * Returns the state listeners notified on exit from every state, in declaration order.
     *
     * @return the live global exit-listener list
     */
    List<ListenerEntry<StateListenerDefImpl<T>>> getGlobalExitListeners() {
        return globalHooks.stateExit;
    }

    @Override
    public StateMachineDef<T> onAnyTransitionStart(String listenerId) {
        requireNotBlank(listenerId, "Transition listener ID");
        attachGlobal(globalHooks.transitionStart, ListenerEntry.reference(listenerId), "onAnyTransitionStart");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyTransitionStart(String listenerId, TransitionListener<? super T, Object> listener) {
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(listener, "Transition listener");
        return onAnyTransitionStart(listenerId, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> onAnyTransitionStart(String listenerId,
                                                   Consumer<TransitionListenerDef<T, Object>> configurer) {
        attachGlobal(globalHooks.transitionStart, declareTransitionListener(listenerId, configurer),
                     "onAnyTransitionStart");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyTransitionComplete(String listenerId) {
        requireNotBlank(listenerId, "Transition listener ID");
        attachGlobal(globalHooks.transitionComplete, ListenerEntry.reference(listenerId), "onAnyTransitionComplete");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyTransitionComplete(String listenerId, TransitionListener<? super T, Object> listener) {
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(listener, "Transition listener");
        return onAnyTransitionComplete(listenerId, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> onAnyTransitionComplete(String listenerId,
                                                      Consumer<TransitionListenerDef<T, Object>> configurer) {
        attachGlobal(globalHooks.transitionComplete, declareTransitionListener(listenerId, configurer),
                     "onAnyTransitionComplete");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyTransitionError(String listenerId) {
        requireNotBlank(listenerId, "Transition listener ID");
        attachGlobal(globalHooks.transitionError, ListenerEntry.reference(listenerId), "onAnyTransitionError");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyTransitionError(String listenerId, TransitionListener<? super T, Object> listener) {
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(listener, "Transition listener");
        return onAnyTransitionError(listenerId, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> onAnyTransitionError(String listenerId,
                                                   Consumer<TransitionListenerDef<T, Object>> configurer) {
        attachGlobal(globalHooks.transitionError, declareTransitionListener(listenerId, configurer),
                     "onAnyTransitionError");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyActionStart(String listenerId) {
        requireNotBlank(listenerId, "Action listener ID");
        attachGlobal(globalHooks.actionStart, ListenerEntry.reference(listenerId), "onAnyActionStart");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyActionStart(String listenerId, ActionListener<? super T, Object> listener) {
        requireNotBlank(listenerId, "Action listener ID");
        requireNotNull(listener, "Action listener");
        return onAnyActionStart(listenerId, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> onAnyActionStart(String listenerId,
                                               Consumer<ActionListenerDef<T, Object>> configurer) {
        attachGlobal(globalHooks.actionStart, declareActionListener(listenerId, configurer), "onAnyActionStart");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyActionComplete(String listenerId) {
        requireNotBlank(listenerId, "Action listener ID");
        attachGlobal(globalHooks.actionComplete, ListenerEntry.reference(listenerId), "onAnyActionComplete");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyActionComplete(String listenerId, ActionListener<? super T, Object> listener) {
        requireNotBlank(listenerId, "Action listener ID");
        requireNotNull(listener, "Action listener");
        return onAnyActionComplete(listenerId, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> onAnyActionComplete(String listenerId,
                                                  Consumer<ActionListenerDef<T, Object>> configurer) {
        attachGlobal(globalHooks.actionComplete, declareActionListener(listenerId, configurer), "onAnyActionComplete");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyActionError(String listenerId) {
        requireNotBlank(listenerId, "Action listener ID");
        attachGlobal(globalHooks.actionError, ListenerEntry.reference(listenerId), "onAnyActionError");
        return this;
    }

    @Override
    public StateMachineDef<T> onAnyActionError(String listenerId, ActionListener<? super T, Object> listener) {
        requireNotBlank(listenerId, "Action listener ID");
        requireNotNull(listener, "Action listener");
        return onAnyActionError(listenerId, l -> l.using(listener));
    }

    @Override
    public StateMachineDef<T> onAnyActionError(String listenerId,
                                               Consumer<ActionListenerDef<T, Object>> configurer) {
        attachGlobal(globalHooks.actionError, declareActionListener(listenerId, configurer), "onAnyActionError");
        return this;
    }

    /**
     * Returns the listeners notified when any action starts, in declaration order.
     *
     * @return the live global action-start listener list
     */
    List<ListenerEntry<ActionListenerDefImpl<T, Object>>> getGlobalActionStartListeners() {
        return globalHooks.actionStart;
    }

    /**
     * Returns the listeners notified when any action completes, in declaration order.
     *
     * @return the live global action-complete listener list
     */
    List<ListenerEntry<ActionListenerDefImpl<T, Object>>> getGlobalActionCompleteListeners() {
        return globalHooks.actionComplete;
    }

    /**
     * Returns the listeners notified when any action fails, in declaration order.
     *
     * @return the live global action-error listener list
     */
    List<ListenerEntry<ActionListenerDefImpl<T, Object>>> getGlobalActionErrorListeners() {
        return globalHooks.actionError;
    }

    /**
     * Returns the listeners notified when any transition starts, in declaration order.
     *
     * @return the live global start-listener list
     */
    List<ListenerEntry<TransitionListenerDefImpl<T, Object>>> getGlobalStartListeners() {
        return globalHooks.transitionStart;
    }

    /**
     * Returns the listeners notified when any transition completes, in declaration order.
     *
     * @return the live global completion-listener list
     */
    List<ListenerEntry<TransitionListenerDefImpl<T, Object>>> getGlobalCompleteListeners() {
        return globalHooks.transitionComplete;
    }

    /**
     * Returns the listeners notified when any transition fails, in declaration order.
     *
     * @return the live global error-listener list
     */
    List<ListenerEntry<TransitionListenerDefImpl<T, Object>>> getGlobalErrorListeners() {
        return globalHooks.transitionError;
    }

    /**
     * Refuses a registration's id when any category already registered it.
     *
     * @param listenerId the id; never {@code null} or blank
     *
     * @throws TransfluxValidationException if the id is blank or already registered
     */
    private void requireListenerIdFree(String listenerId) {
        requireNotBlank(listenerId, "Listener ID");
        if (stateListenerRegistrations.containsKey(listenerId)
            || transitionListenerRegistrations.containsKey(listenerId)
            || actionListenerRegistrations.containsKey(listenerId)) {
            throw new TransfluxValidationException("Listener ID '" + listenerId + "' is already registered");
        }
    }

    /**
     * Visits every listener def in this definition, of all three categories, owned and global.
     *
     * @param visitor what to apply to each
     */
    private void visitListenerDefs(Consumer<ListenerDefImpl<?>> visitor) {
        globalHooks.all().forEach(hook -> ListenerRegistrations.declaredOf(hook).forEach(visitor));
        // A registration is visited once here rather than once per attachment: an unattached one
        // still declares what it declares, and a doubly-attached one must not count twice.
        stateListenerRegistrations.values().forEach(visitor);
        transitionListenerRegistrations.values().forEach(visitor);
        actionListenerRegistrations.values().forEach(visitor);
        for (StateDefImpl<T> sd : states.values()) {
            ListenerRegistrations.declaredOf(sd.getEntryListeners()).forEach(visitor);
            ListenerRegistrations.declaredOf(sd.getExitListeners()).forEach(visitor);
        }
        for (TransitionDefImpl<T, ?> td : transitionsById.values()) {
            ListenerRegistrations.declaredOf(td.getStartListeners()).forEach(visitor);
            ListenerRegistrations.declaredOf(td.getCompleteListeners()).forEach(visitor);
            ListenerRegistrations.declaredOf(td.getErrorListeners()).forEach(visitor);
        }
        visitActionDefs(def -> {
            for (ActionPhase phase : ActionPhase.values()) {
                ListenerRegistrations.declaredOf(def.getListeners(phase)).forEach(visitor);
            }
        });
    }

    /**
     * Visits every action def in this definition: registered steps and containers, transition
     * bodies, and every action declared inline beneath any of them, at any depth.
     * <p>
     * The three roots are what a def is reachable through - a registration, an SM-level container,
     * or a transition's body - and the recursion beneath each is the def's own. Registered steps
     * are a root of their own because a step declares no members and so is reachable nowhere else.
     * A bare {@link Step} instance has no def and is correctly outside
     * this walk.
     *
     * @param visitor receives each def exactly once
     */
    void visitActionDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
        for (StepRegistration<T> registration : stepRegistrations.values()) {
            if (registration.def() != null) {
                registration.def().visitDefs(visitor);
            }
        }
        for (ActionDefImpl<T, ?, ?> composite : smCompositeOperations.values()) {
            composite.visitDefs(visitor);
        }
        for (TransitionDefImpl<T, ?> td : transitionsById.values()) {
            for (ActionDefImpl<T, ?, ?> sequence : td.getSequenceDefs()) {
                sequence.visitDefs(visitor);
            }
        }
    }

    private static <D> void attachGlobal(List<ListenerEntry<D>> hook, ListenerEntry<D> entry, String hookName) {
        ListenerEntry.attach(hook, entry, GLOBAL_OWNER, hookName);
    }

    private ListenerEntry<StateListenerDefImpl<T>> declareStateListener(String listenerId,
                                                         Consumer<StateListenerDef<T>> configurer) {
        requireNotBlank(listenerId, "State listener ID");
        requireNotNull(configurer, "State listener configurer");
        StateListenerDefImpl<T> listenerDef = new StateListenerDefImpl<>(listenerId);
        ConfigurableDefImpl.runConfigurer(listenerDef, configurer);
        return ListenerEntry.declared(listenerId, listenerDef);
    }

    private ListenerEntry<TransitionListenerDefImpl<T, Object>> declareTransitionListener(
            String listenerId, Consumer<TransitionListenerDef<T, Object>> configurer) {
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(configurer, "Transition listener configurer");
        TransitionListenerDefImpl<T, Object> listenerDef = new TransitionListenerDefImpl<>(listenerId);
        ConfigurableDefImpl.runConfigurer(listenerDef, configurer);
        return ListenerEntry.declared(listenerId, listenerDef);
    }

    private ListenerEntry<ActionListenerDefImpl<T, Object>> declareActionListener(
            String listenerId, Consumer<ActionListenerDef<T, Object>> configurer) {
        requireNotBlank(listenerId, "Action listener ID");
        requireNotNull(configurer, "Action listener configurer");
        ActionListenerDefImpl<T, Object> listenerDef = new ActionListenerDefImpl<>(listenerId);
        ConfigurableDefImpl.runConfigurer(listenerDef, configurer);
        return ListenerEntry.declared(listenerId, listenerDef);
    }

    private void requireStateIdFree(String stateId) {
        if (states.containsKey(stateId)) {
            throw new TransfluxValidationException("State ID " + stateId + " already defined");
        }
    }

    /**
     * Registers a configured state.
     *
     * @param stateDef the state, its configurer returned
     *
     * @throws TransfluxValidationException if the state id is taken
     */
    private void registerState(StateDefImpl<T> stateDef) {
        // Checked again: the configurer may have declared the same id on the state machine it captured,
        // as a transition's or a trigger registration's may.
        requireStateIdFree(stateDef.getId());
        states.put(stateDef.getId(), stateDef);
    }

    /**
     * Creates a transition between two states tagged with the supplied context type, once its id
     * is known to be free; it is registered by {@link #registerTransition} after its configurer.
     *
     * @param sourceStateIds the states the transition may leave
     * @param targetStateId the ID of the target state
     * @param transitionId the unique identifier for the transition
     * @param contextType the transition's context class; never {@code null}
     * @param <C> the context type
     *
     * @return the new transition def, not yet registered
     *
     * @throws TransfluxValidationException if an argument is null or blank, or the id is taken
     */
    <C> TransitionDefImpl<T, C> newTransition(List<String> sourceStateIds, String targetStateId,
                                              String transitionId, Class<C> contextType) {
        requireNotBlank(targetStateId, "Target state ID");
        requireNotBlank(transitionId, "Transition ID");
        requireNotNull(contextType, "Context type");
        requireTransitionIdFree(transitionId);
        return new TransitionDefImpl<>(this, transitionId, sourceStateIds, targetStateId, contextType);
    }

    private void registerTransition(TransitionDefImpl<T, ?> td) {
        requireTransitionIdFree(td.getId());
        transitionsById.put(td.getId(), td);
    }

    private void requireTransitionIdFree(String transitionId) {
        if (transitionsById.containsKey(transitionId)) {
            throw new TransfluxValidationException("Transition ID " + transitionId + " already defined");
        }
    }

    @Override
    public StateMachine<T> build() {
        StateMachineImpl<T> handle = new StateMachineImpl<>(entityType);
        handle.install(buildSnapshot(handle, 1L));
        return handle;
    }

    /**
     * Resolves the class loader this build's expressions resolve type references through: the one
     * set, else the thread context class loader now, else this library's own.
     *
     * @return the class loader
     */
    private ClassLoader effectiveClassLoader() {
        String source = "explicit";
        ClassLoader resolved = classLoader;
        if (resolved == null) {
            source = "thread-context";
            resolved = Thread.currentThread().getContextClassLoader();
        }
        if (resolved == null) {
            source = "framework";
            resolved = StateMachineDefImpl.class.getClassLoader();
        }
        Loggers.BUILD_BINDING.debug("Expression class loader resolved, source={}, classLoader={}", source, resolved);
        return resolved;
    }

    /**
     * Runs the build pipeline and produces one snapshot for {@code handle}. Shared by
     * {@link #build()} and by definition replacement, so both go through the same validation, the
     * same binding and the same completion line.
     *
     * @param handle the state machine the snapshot will run under; never {@code null}
     * @param generation the generation number the snapshot will be installed as
     *
     * @return the built snapshot
     *
     * @throws TransfluxValidationException if the definition is incomplete or inconsistent
     */
    StateMachineSnapshot<T> buildSnapshot(StateMachineImpl<T> handle, long generation) {
        // The three phase boundaries, reported so that "why did my definition build into *that*" has
        // somewhere to start. Each phase names itself before running, so a throw is attributable to
        // the phase whose line was last emitted — which is why all three go to one logger rather than
        // to the logger of the phase they announce: split across leaves, the attribution would hold
        // only for a host who enabled every one of them.
        Loggers.BUILD_LIFECYCLE.debug("Validating context compatibility and cycles");
        new DefinitionValidator<>(this).validate();

        Loggers.BUILD_LIFECYCLE.debug("Populating registries and binding components");
        listenerBinder = new ListenerRegistrations<>(this);
        conditionEvaluator = SpelGate.evaluatorForBuild(effectiveClassLoader(), beanResolver);
        Loggers.BUILD_BINDING.debug("Expression bean resolver, configured={}", beanResolver != null);
        visitActionDefs(actionDef -> {
            ((ActionDefImpl) actionDef).setListenerBinder(listenerBinder);
            ((ActionDefImpl) actionDef).setConditionEvaluator(conditionEvaluator);
        });
        StateMachineSnapshot<T> snapshot;
        try {
            snapshot = new StateMachineSnapshot<>(this, handle);
        } finally {
            listenerBinder = null;
            conditionEvaluator = null;
            visitActionDefs(actionDef -> {
                ((ActionDefImpl) actionDef).setListenerBinder(null);
                ((ActionDefImpl) actionDef).setConditionEvaluator(null);
                ((ActionDefImpl) actionDef).setConditionRegistry(null);
            });
        }

        Loggers.BUILD_LIFECYCLE.debug("Validating registered components");
        validateComponents(snapshot.getComponentRegistry());

        // The executor comes last, so a definition that fails validation never leaves a pool behind.
        handle.adoptExecutorIfNeeded(this);

        // The one build-time INFO: rare, and the only report a host gets that its definition
        // resolved into the shape it expected. The component count is the root registry's, matching
        // the name the binding pass uses.
        Loggers.BUILD_LIFECYCLE.info(
            "State machine built, id={}, version={}, generation={}, states={}, transitions={},"
                + " triggers={}, rootComponents={}",
            new Object[] {id, version, generation, snapshot.stateCount(), snapshot.transitionCount(),
                          snapshot.triggerCount(), snapshot.componentCount()});

        return snapshot;
    }

    /**
     * Binds every member - a container's own, and those of anything declared in place within it -
     * and installs the bound members on the executors that iterate them.
     * <p>
     * Members cannot bind during {@link OperationDefImpl#buildBound}: a member may name any
     * registration, and binding here, once every registration is in the registry, frees it to name
     * one declared after its own position.
     *
     * @param registered the state machine's registrations
     *
     * @throws TransfluxValidationException if a member names an id no registered action carries
     */
    void bindDeferredMembers(Registry<T> registered) {
        for (TransitionDefImpl<T, ?> td : transitionsById.values()) {
            for (ActionDefImpl<T, ?, ?> op : td.getSequenceDefs()) {
                op.bindMembers(registered);
            }
        }

        for (ActionDefImpl<T, ?, ?> composite : smCompositeOperations.values()) {
            composite.bindMembers(registered);
        }
    }

    /**
     * Runs {@link Component#validate()} over every registered component, once, after the registry
     * is built. Validating here rather than at registration time means a component's rules can rely
     * on the whole definition being settled.
     *
     * @param registry the state machine's registrations
     *
     * @throws TransfluxValidationException if any component rejects itself; the variant's own
     *         message names the offending component
     */
    void validateComponents(Registry<T> registry) {
        for (String id : registry.ids()) {
            registry.get(id).orElseThrow().validate();
        }
    }

    /** @return the bound entity class */
    public Class<T> getEntityType() {
        return entityType;
    }

    /** @return the state machine id, or {@code null} if unset */
    public String getId() {
        return id;
    }

    /** @return the state machine version, or {@code null} if unset */
    public String getVersion() {
        return version;
    }

    /** @return the state resolver, or {@code null} if unset */
    public StateResolver<? super T> getStateResolver() {
        return stateResolver;
    }

    /** @return the state applier, or {@code null} if unset */
    public StateApplier<? super T> getStateApplier() {
        return stateApplier;
    }

    Map<String, StateDefImpl<T>> getStates() {
        return states;
    }

    Map<String, TransitionDefImpl<T, ?>> getTransitionsById() {
        return transitionsById;
    }

    private record StepRegistration<T>(Step<? super T, ?> instance, StepDefImpl<T, ?> def) {

        static <T> StepRegistration<T> ofInstance(Step<? super T, ?> instance) {
            return new StepRegistration<>(instance, null);
        }

        static <T> StepRegistration<T> ofDef(StepDefImpl<T, ?> def) {
            return new StepRegistration<>(null, def);
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        BoundAction<T, ?> toBoundAction(String id) {
            if (def != null) {
                return def.buildBoundAction();
            }
            return BoundAction.of(id, (Step) instance, ActionKind.STEP);
        }
    }

    /**
     * One id's entry in the per-build table: what declared it, and as which kind, so a clash can
     * name both sides.
     *
     * @param payload the declared instance, def or expression; compared by identity, or by equality
     *        for an expression
     * @param kind the declaring kind, capitalised as it leads a message: {@code Step},
     *        {@code Operation}, {@code Choice} or {@code Condition}
     */
    record CanonicalClaim(Object payload, String kind) {
    }

    private record ConditionRegistration<T>(Condition<? super T, ?> instance, BiPredicate<? super T, ?> predicate,
                                            String expression) {

        static <T> ConditionRegistration<T> ofInstance(Condition<? super T, ?> instance) {
                return new ConditionRegistration<>(instance, null, null);
            }

            static <T> ConditionRegistration<T> ofPredicate(BiPredicate<? super T, ?> predicate) {
                return new ConditionRegistration<>(null, predicate, null);
            }

            static <T> ConditionRegistration<T> ofExpression(String expression) {
                return new ConditionRegistration<>(null, null, expression);
            }

            @SuppressWarnings({"unchecked", "rawtypes"})
            BoundCondition<T, ?> toBoundCondition(String id, SpelConditionEvaluator evaluator) {
                if (instance != null) {
                    return BoundCondition.of(id, (Condition) instance);
                }
                if (predicate != null) {
                    BiPredicate<? super T, Object> p = (BiPredicate<? super T, Object>) predicate;
                    Condition<T, Object> adapted = (entity, ctx, transition) -> p.test(entity, ctx);
                    return BoundCondition.of(id, (Condition) adapted);
                }
                return BoundCondition.fromExpression(id, expression, evaluator);
            }
        }

    TransitionDef<T, ?> getTransition(String transitionId) {
        var td = transitionsById.get(transitionId);
        if (td == null) {
            throw new TransfluxValidationException("Transition '" + transitionId + "' not found");
        }
        return td;
    }
}
