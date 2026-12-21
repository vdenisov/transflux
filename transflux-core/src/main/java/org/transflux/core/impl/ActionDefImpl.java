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

import org.transflux.core.action.ActionDef;
import org.transflux.core.action.ActionListener;
import org.transflux.core.action.ActionListenerDef;
import org.transflux.core.action.ActionPhase;
import org.transflux.core.action.Compensation;
import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.transflux.core.impl.ValidationUtils.warnIfSet;

/**
 * Sealed base for concrete {@link ActionDef} implementations.
 *
 * <p>The abstract dispatch methods ({@link #buildBound}, {@link #checkRefs}, {@link #bindMembers},
 * {@link #collectMemberContexts}, {@link #ownByIdReferenceIds}) let the state-machine build pipeline
 * drive every authoring form uniformly. {@link StepDefImpl} no-ops the ones that walk children,
 * since an imperative action declares none.
 *
 * @param <T> the entity type the surrounding state machine manages
 * @param <C> the host-supplied context type carried through transition execution
 * @param <SELF> the action's public def type, which every shared setter returns
 */
sealed abstract class ActionDefImpl<T, C, SELF extends ActionDef<T, C, SELF>>
    extends IdentifiedDefImpl implements ActionDef<T, C, SELF>
    permits StepDefImpl, OperationDefImpl, ChoiceDefImpl {

    private ListenerRegistrations<T> listenerBinder;

    private SpelConditionEvaluator conditionEvaluator;
    private final ActionListenerSink<T, C, SELF> listeners = new ActionListenerSink<>(this, self());

    private final CompensationSink<T, C, SELF> compensation = new CompensationSink<>(this, self());

    private final ConditionDescriptorSink<T, C, SELF> loopCondition =
        new ConditionDescriptorSink<>(this, self(), "repeatWhile", Loggers.BUILD_VALIDATION);

    private Integer maxIterations;

    /**
     * The build's registered conditions, seeded by {@link #setConditionRegistry} for the reason
     * {@link #setListenerBinder} is a field: a loop and a choice's branches resolve against them from
     * an argument-less {@code buildBound()}. {@code null} outside a build.
     */
    private Map<String, ? extends BoundCondition<T, ?>> conditionRegistry;

    /**
     * The context this action's registration declared, or {@code null} when it declared none or the
     * action is declared in place - which takes the enclosing position's.
     */
    private final Class<C> declaredContextType;

    /**
     * @param id the action id
     * @param label the authored form, used verbatim in diagnostics ({@code "step"} /
     *              {@code "operation"}) so a message names what the author wrote rather than
     *              flattening both forms to "action"
     * @param idLabel the label used when rejecting a blank id
     * @param declaredContextType the context declared at the declaration site, or {@code null}
     *                            when it declared none
     * @param parent the def whose sequence declares this action in place, or {@code null} for a root
     */
    protected ActionDefImpl(String id, String label, String idLabel, Class<C> declaredContextType,
                            ConfigurableDefImpl parent) {
        super(id, label, idLabel, parent);
        this.declaredContextType = declaredContextType;
    }

    @Override
    @SuppressWarnings("unchecked")
    public final Class<C> getContextType() {
        return declaredContextType != null ? declaredContextType : (Class<C>) Object.class;
    }

    /**
     * The context this action's declaration site named, or {@code null} when it named none.
     * Distinct from {@link #getContextType()}, which reports the {@code Object} sentinel in that
     * case - the build has to tell "declared as Object" from "not declared".
     *
     * @return the declared context, or {@code null}
     */
    final Class<C> declaredContext() {
        return declaredContextType;
    }

    @Override
    public SELF withCompensation(Compensation<? super T, ? super C> compensation) {
        return this.compensation.withCompensationInstance(compensation);
    }

    @Override
    public SELF forException(Class<? extends Throwable> exceptionType,
                             Compensation<? super T, ? super C> routed) {
        return compensation.forException(exceptionType, routed);
    }

    /**
     * Resolves the compensation table declared on this def: the fallback and every route, each
     * paired with the failure type it answers for.
     *
     * @return the declared table, or {@code null} when the def declared nothing
     */
    final BoundCompensationRouter<T, C> buildCompensationRouter() {
        return compensation.buildRouter();
    }

    @Override
    public SELF repeatWhile(String registeredConditionId) {
        return loopCondition.ref(registeredConditionId);
    }

    @Override
    public SELF repeatWhile(Expression expression) {
        return loopCondition.expression(expression);
    }

    @Override
    public SELF repeatWhile(String id, Condition<? super T, C> condition) {
        return loopCondition.instanceBased(id, condition);
    }

    @Override
    public SELF repeatWhile(String id, BiPredicate<? super T, C> predicate) {
        return loopCondition.predicate(id, predicate);
    }

    @Override
    public SELF repeatWhile(String id, Predicate<? super T> predicate) {
        return loopCondition.predicate(id, predicate);
    }

    @Override
    public SELF repeatWhile(String id, Expression expression) {
        return loopCondition.expression(id, expression);
    }

    @Override
    public SELF maxIterations(int limit) {
        requireConfigurerActive("maxIterations");
        if (limit < 1) {
            throw new TransfluxValidationException(
                "Iteration limit on " + positionLabel() + " must be at least 1; got " + limit);
        }
        warnIfSet(maxIterations, limit, "Iteration limit on " + positionLabel(), Loggers.BUILD_VALIDATION);
        maxIterations = limit;
        return self();
    }

    /**
     * Build-time check of this action's loop: that a referenced condition is registered and accepts
     * the context the action runs against, and that a limit has a loop to limit.
     *
     * @param runsAgainst the context this action runs against
     * @param validator the build's validator, which reads the registrations the check consults
     *
     * @throws TransfluxValidationException if either does not hold
     */
    final void checkLoop(Class<?> runsAgainst, DefinitionValidator<?> validator) {
        ConditionDescriptor descriptor = loopCondition.descriptor();
        if (descriptor == null) {
            if (maxIterations != null) {
                throw new TransfluxValidationException(positionLabel() + " declares maxIterations but no"
                    + " repeatWhile condition; a limit guards a loop, so declare one or drop the limit");
            }
            return;
        }
        validator.checkConditionRef(descriptor, runsAgainst, positionLabel(), "loop condition");
    }

    /**
     * Resolves this action's loop.
     *
     * @return the bound loop, or {@code null} when the action declares none
     */
    @SuppressWarnings("unchecked")
    final BoundLoop<T, C> buildLoop() {
        ConditionDescriptor descriptor = loopCondition.descriptor();
        if (descriptor == null) {
            return null;
        }
        BoundCondition<T, C> condition = ConditionResolver.resolve(descriptor,
            (Map<String, BoundCondition<T, C>>) conditionRegistry(), conditionEvaluator);
        return new BoundLoop<>(condition, maxIterations == null ? 0 : maxIterations);
    }

    /**
     * Seeds the build's registered conditions, before any action builds.
     *
     * @param registry the state machine's registered conditions
     */
    final void setConditionRegistry(Map<String, ? extends BoundCondition<T, ?>> registry) {
        this.conditionRegistry = registry;
    }

    /**
     * @return the build's registered conditions
     *
     * @throws TransfluxValidationException outside a build, when none was seeded
     */
    final Map<String, ? extends BoundCondition<T, ?>> conditionRegistry() {
        if (conditionRegistry == null) {
            throw new TransfluxValidationException(
                positionLabel() + " has no condition registry; state-machine construction did not seed it");
        }
        return conditionRegistry;
    }

    @Override
    public SELF onStart(String listenerId) {
        return listeners.reference(ActionPhase.START, listenerId);
    }

    @Override
    public SELF onStart(String listenerId, ActionListener<? super T, C> listener) {
        return listeners.instanceBased(ActionPhase.START, listenerId, listener);
    }

    @Override
    public SELF onStart(String listenerId, Consumer<ActionListenerDef<T, C>> configurer) {
        return listeners.configured(ActionPhase.START, listenerId, configurer);
    }

    @Override
    public SELF onComplete(String listenerId) {
        return listeners.reference(ActionPhase.COMPLETE, listenerId);
    }

    @Override
    public SELF onComplete(String listenerId, ActionListener<? super T, C> listener) {
        return listeners.instanceBased(ActionPhase.COMPLETE, listenerId, listener);
    }

    @Override
    public SELF onComplete(String listenerId, Consumer<ActionListenerDef<T, C>> configurer) {
        return listeners.configured(ActionPhase.COMPLETE, listenerId, configurer);
    }

    @Override
    public SELF onError(String listenerId) {
        return listeners.reference(ActionPhase.ERROR, listenerId);
    }

    @Override
    public SELF onError(String listenerId, ActionListener<? super T, C> listener) {
        return listeners.instanceBased(ActionPhase.ERROR, listenerId, listener);
    }

    @Override
    public SELF onError(String listenerId, Consumer<ActionListenerDef<T, C>> configurer) {
        return listeners.configured(ActionPhase.ERROR, listenerId, configurer);
    }

    /**
     * Returns the listener defs collected for one hook, in declaration order. Read by the build
     * when it checks and binds the references among them.
     *
     * @param phase the hook to read
     *
     * @return that hook's listener defs
     */
    final List<ListenerEntry<ActionListenerDefImpl<T, C>>> getListeners(ActionPhase phase) {
        return listeners.forPhase(phase);
    }

    /**
     * Resolves this def's own listeners into their bound form.
     *
     * @return the three hook lists, in declaration order
     */
    final BoundActionListeners<T, C> buildBoundListeners() {
        return listeners.buildBound(
            listenerBinder == null ? ListenerRegistrations.standalone() : listenerBinder);
    }

    /**
     * Seeds the resolver this def's listener references bind through.
     * <p>
     * A field rather than a {@code buildBound} parameter: {@code buildBound()} takes no arguments
     * and is reached through three def-specific wrappers, so threading it would widen five
     * signatures. One walk over every action def sets it before any of them builds, and clears it
     * once the build ends.
     *
     * @param binder the build's listener resolver
     */
    final void setListenerBinder(ListenerRegistrations<T> binder) {
        this.listenerBinder = binder;
    }

    /**
     * Seeds the evaluator this def's expressions bind through, for the reason
     * {@link #setListenerBinder} is a field: a loop and a choice read it, from an argument-less {@code buildBound()}.
     *
     * @param evaluator the build's evaluator
     */
    final void setConditionEvaluator(SpelConditionEvaluator evaluator) {
        this.conditionEvaluator = evaluator;
    }

    /**
     * @return the build's evaluator; {@code null} outside a build
     */
    final SpelConditionEvaluator conditionEvaluator() {
        return conditionEvaluator;
    }

    /**
     * Build-time hook: visits this action and, for the declarative forms, every action declared
     * beneath it - a container's members, a choice's branch members, at any depth. Inline
     * declarations are reached; by-id references are not, since the def they name is visited where
     * it was declared.
     * <p>
     * One walk serves every per-def build check, so a check added later cannot reach a position the
     * others miss.
     *
     * @param visitor receives each def in the subtree, this one included
     */
    void visitDefs(Consumer<ActionDefImpl<?, ?, ?>> visitor) {
        visitor.accept(this);
    }

    /**
     * Resolves this action into a runtime {@link BoundAction}. A composite's members are not
     * resolved here - {@link #bindMembers} installs them afterwards, once every registration is
     * built - so what comes back may still be waiting for them.
     *
     * @return the bound action
     */
    abstract BoundAction<T, C> buildBound();

    /**
     * Build-time hook: validates this action's member references (if any) against the supplied
     * context and the state machine's registrations. A step no-ops.
     *
     * @param scopeContext the context type this action's members run against
     * @param validator the build's validator, which reads the registrations the check consults
     */
    abstract void checkRefs(Class<?> scopeContext, DefinitionValidator<T> validator);

    /**
     * Build-time hook: binds every member this action declares - its own, and those inside any
     * choice or container declared among them - and installs them on the executors that will
     * iterate them. Runs once every registered container's bound action is in the registry, which
     * is why it is separate from {@link #buildBound}: a member may name a registration declared
     * after it. A step no-ops.
     *
     * @param registered the state machine's registrations, which a by-id member binds against
     */
    abstract void bindMembers(Registry<T> registered);

    /**
     * Records the context every action declared in place beneath this one runs against. A
     * registration declares its context; a declaration takes the enclosing one, which only the walk
     * from a root knows, and the listener check reads it.
     *
     * @param scopeContext the context type this action's own members run against; {@code null} is
     *                     read as {@code Object}
     * @param sink receives each declared def with its context
     */
    abstract void collectMemberContexts(Class<?> scopeContext, BiConsumer<ActionDefImpl<?, ?, ?>, Class<?>> sink);

    /**
     * Returns the ids this action reaches by reference, across its whole subtree - its outgoing
     * edges for cycle detection. A reference to an imperative action cannot close a cycle, so the
     * caller narrows this to ids that name a node before walking it.
     *
     * @return the referenced ids in declaration order
     */
    abstract List<String> ownByIdReferenceIds();

    @SuppressWarnings("unchecked")
    protected final SELF self() {
        return (SELF) this;
    }
}
