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

import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.transition.AsyncActionsDef;
import org.transflux.core.transition.Transition;
import org.transflux.core.transition.TransitionDef;
import org.transflux.core.transition.TransitionListener;
import org.transflux.core.transition.TransitionListenerDef;
import org.transflux.core.trigger.DataTriggerDef;
import org.transflux.core.trigger.EventTriggerDef;
import org.transflux.core.trigger.ManualTriggerDef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * Definition implementation class for transitions between states in a state machine.
 * <p>
 * {@link TransitionDef} represents the configuration and metadata for a transition,
 * including the unique identifier, source state, and target state. This class
 * is used internally during state machine construction to store transition
 * definitions before they are converted into concrete {@link Transition} instances.
 *
 * <p>{@code TransitionDef} instances are created internally by the framework when
 * transitions are registered through the fluent API and should not be
 * instantiated directly by client code.
 *
 * @param <T> the entity type managed by the enclosing state machine
 * @param <C> the host-supplied context type carried through transition execution
 */
class TransitionDefImpl<T, C> extends IdentifiedDefImpl
    implements TransitionDef<T, C>, ActionSequenceDelegate<T, C, TransitionDef<T, C>> {
    private final List<String> sourceStateIds;
    private final String targetStateId;

    /**
     * The ordered member list this transition runs. Every member form is delegated to it, and it
     * answers every build hook the enclosing passes drive, so a transition's body is a container
     * in all but name - the name being the point, since it reports itself as the transition.
     */
    private final OperationDefImpl<T, C> body;

    /** The members run once the transition has committed; built and checked as the body is. */
    private final OperationDefImpl<T, C> asyncActions;

    private final Class<C> contextType;

    private final ConditionDescriptorSink<T, C, TransitionDef<T, C>> preConditions =
        new ConditionDescriptorSink<>(this, this, "preCondition");
    private final ConditionDescriptorSink<T, C, TransitionDef<T, C>> postConditions =
        new ConditionDescriptorSink<>(this, this, "postCondition");
    private final List<String> triggerRefs = new ArrayList<>();
    private final List<TriggerDefImpl<T, C>> declaredTriggers = new ArrayList<>();
    private final List<ListenerEntry<TransitionListenerDefImpl<T, C>>> startListeners = new ArrayList<>();
    private final List<ListenerEntry<TransitionListenerDefImpl<T, C>>> completeListeners = new ArrayList<>();
    private final List<ListenerEntry<TransitionListenerDefImpl<T, C>>> errorListeners = new ArrayList<>();
    private final List<ListenerEntry<TransitionListenerDefImpl<T, C>>> rejectedListeners = new ArrayList<>();

    /**
     * Constructs a transition.
     *
     * @param id the unique identifier for this transition
     * @param sourceStateIds the states the transition may leave
     * @param targetStateId the ID of the target state
     * @param contextType the transition's context class
     *
     * @throws TransfluxValidationException if any parameter is null or blank, or the source list is
     *         empty or names a state twice
     */
    TransitionDefImpl(String id, List<String> sourceStateIds, String targetStateId, Class<C> contextType) {
        super(id, "transition", "Transition ID");
        requireNotNull(sourceStateIds, "Source state IDs");
        if (sourceStateIds.isEmpty()) {
            throw new TransfluxValidationException("Transition '" + id + "' leaves no state");
        }
        Set<String> seen = new HashSet<>();
        for (String source : sourceStateIds) {
            requireNotBlank(source, "Source state ID");
            if (!seen.add(source)) {
                throw new TransfluxValidationException("Transition '" + id + "' leaves state '" + source + "' twice");
            }
        }
        requireNotBlank(targetStateId, "Target state ID");
        requireNotNull(contextType, "Transition context type");

        this.sourceStateIds = List.copyOf(sourceStateIds);
        this.targetStateId = targetStateId;
        this.contextType = contextType;
        // One set: the paths of the body's members and the async actions' both start at the root.
        SiblingIds siblings = new SiblingIds(defLabel());
        this.body = OperationDefImpl.transitionBody(id, siblings);
        this.asyncActions = OperationDefImpl.transitionAsyncActions(id, siblings);
    }

    /**
     * Opens the body's configurer alongside this def's, because the member grammar's guard is the
     * body's: {@code t.step(...)} reaches {@code ActionSequenceSink}, which asks the def that owns
     * the sink whether its configurer is running. Flipping both keeps one rule - a def is inert
     * once its lambda returns - covering the transition and the members declared on it alike.
     */
    @Override
    void beginConfigurer() {
        super.beginConfigurer();
        body.beginConfigurer();
    }

    @Override
    void endConfigurer() {
        body.endConfigurer();
        super.endConfigurer();
    }

    /**
     * Returns the context class this transition declared, {@code Object} when it named none.
     *
     * @return the context type; never {@code null}
     */
    public Class<C> getContextType() {
        return contextType;
    }

    /**
     * Returns the states this transition may leave, in declaration order.
     *
     * @return the source state IDs; at least one
     */
    public List<String> getSourceStateIds() {
        return sourceStateIds;
    }

    /**
     * Returns the identifier of the target state for this transition.
     *
     * @return the target state ID
     */
    public String getTargetStateId() {
        return targetStateId;
    }

    /**
     * Package-private hook used by {@link BoundTransition} to materialize the runtime executable
     * for this transition's body, or {@code null} when nothing was declared on it.
     *
     * @param build the build in progress
     *
     * @return the bound body, or {@code null}
     */
    BoundAction<T, C> buildBoundAction(BuildContext<T> build) {
        return body.hasMembers() ? body.buildBound(build) : null;
    }

    /**
     * Returns the body as the def the build passes walk, or {@code null} when it holds no members.
     * <p>
     * Reporting {@code null} for an empty body is what lets every one of those passes keep the
     * shape it had when a transition carried at most one action: each skips a transition that
     * declared none, and a body with nothing in it is that case. The members are settled by the
     * time any of them runs, since all of them run after the configurer has returned.
     *
     * @return the body, or {@code null}
     */
    ActionDefImpl<T, C, ?> getActionDef() {
        return body.hasMembers() ? body : null;
    }

    /**
     * Package-private hook used by {@link BoundTransition} to materialize this transition's async
     * actions, or {@code null} when none were declared.
     *
     * @param build the build in progress
     *
     * @return the bound async actions, or {@code null}
     */
    BoundAction<T, C> buildBoundAsyncActions(BuildContext<T> build) {
        return asyncActions.hasMembers() ? asyncActions.buildBound(build) : null;
    }

    /**
     * Returns the member lists the build passes walk: the body and the async actions, each only
     * when it holds members. Both are roots against the transition's context, and each passes
     * every check the other does.
     *
     * @return the non-empty member lists, body first
     */
    List<ActionDefImpl<T, C, ?>> getSequenceDefs() {
        List<ActionDefImpl<T, C, ?>> sequences = new ArrayList<>(2);
        if (body.hasMembers()) {
            sequences.add(body);
        }
        if (asyncActions.hasMembers()) {
            sequences.add(asyncActions);
        }
        return sequences;
    }

    /**
     * Returns the async actions' member list when it holds members.
     *
     * @return the async actions, or {@code null}
     */
    OperationDefImpl<T, C> getAsyncActionsDef() {
        return asyncActions.hasMembers() ? asyncActions : null;
    }

    /**
     * Returns the appended pre-condition descriptors in declaration order.
     *
     * @return an unmodifiable view of the pre-condition descriptor list
     */
    List<ConditionDescriptor> getPreConditionDescriptors() {
        return preConditions.descriptors();
    }

    /**
     * Returns the appended post-condition descriptors in declaration order.
     *
     * @return an unmodifiable view of the post-condition descriptor list
     */
    List<ConditionDescriptor> getPostConditionDescriptors() {
        return postConditions.descriptors();
    }

    /**
     * Resolves this transition's pre-condition descriptors into {@link BoundCondition}
     * instances against the supplied registry.
     *
     * @param registry the state machine's resolved condition registry, keyed by id
     * @param evaluator the evaluator expression conditions bind through
     *
     * @return an unmodifiable list of resolved bound pre-conditions, in declaration order
     *
     * @throws TransfluxValidationException if any descriptor cannot be resolved
     */
    List<BoundCondition<T, C>> buildBoundPreConditions(Map<String, BoundCondition<T, C>> registry,
                                                       SpelConditionEvaluator evaluator) {
        return buildBoundConditionList(preConditions.descriptors(), registry, evaluator);
    }

    /**
     * Resolves this transition's post-condition descriptors into {@link BoundCondition}
     * instances against the supplied registry.
     *
     * @param registry the state machine's resolved condition registry, keyed by id
     * @param evaluator the evaluator expression conditions bind through
     *
     * @return an unmodifiable list of resolved bound post-conditions, in declaration order
     *
     * @throws TransfluxValidationException if any descriptor cannot be resolved
     */
    List<BoundCondition<T, C>> buildBoundPostConditions(Map<String, BoundCondition<T, C>> registry,
                                                        SpelConditionEvaluator evaluator) {
        return buildBoundConditionList(postConditions.descriptors(), registry, evaluator);
    }

    /**
     * Returns every trigger declared on this transition, in declaration order - the order dispatch
     * scans those of one kind in.
     *
     * @return the trigger defs
     */
    List<TriggerDefImpl<T, C>> getDeclaredTriggers() {
        return Collections.unmodifiableList(declaredTriggers);
    }

    /**
     * Returns the ids of the registered triggers this transition attaches, in declaration order.
     * Dispatch scans a transition's own declarations before these.
     *
     * @return the attached trigger ids; never {@code null}
     */
    List<String> getTriggerRefs() {
        return triggerRefs;
    }

    @Override
    public String toString() {
        return "TransitionDefImpl{" +
            "id='" + getId() + '\'' +
            ", sourceStateIds=" + sourceStateIds +
            ", targetStateId='" + targetStateId + '\'' +
            '}';
    }

    @Override
    public ActionSequenceSink<T, C> sequenceSink() {
        return body.sequenceSink();
    }

    @Override
    public TransitionDef<T, C> sequenceSelf() {
        return this;
    }

    @Override
    public TransitionDef<T, C> asyncActions(Consumer<AsyncActionsDef<T, C>> configurer) {
        requireConfigurerActive("asyncActions");
        requireNotNull(configurer, "Async actions configurer");
        // Its own guard, open for this lambda alone: a tail held past it is inert, as any def is.
        asyncActions.beginConfigurer();
        try {
            configurer.accept(new AsyncActionsDefImpl<>(asyncActions));
        } finally {
            asyncActions.endConfigurer();
        }
        return this;
    }

    @Override
    public TransitionDef<T, C> preCondition(String registeredConditionId) {
        return preConditions.ref(registeredConditionId);
    }

    @Override
    public TransitionDef<T, C> preCondition(Expression expression) {
        return preConditions.expression(expression);
    }

    @Override
    public TransitionDef<T, C> preCondition(String id, Condition<? super T, ? super C> condition) {
        return preConditions.instanceBased(id, condition);
    }

    @Override
    public TransitionDef<T, C> preCondition(String id, BiPredicate<? super T, ? super C> predicate) {
        return preConditions.predicate(id, predicate);
    }

    @Override
    public TransitionDef<T, C> preCondition(String id, Predicate<? super T> predicate) {
        return preConditions.predicate(id, predicate);
    }

    @Override
    public TransitionDef<T, C> preCondition(String id, Expression expression) {
        return preConditions.expression(id, expression);
    }

    @Override
    public TransitionDef<T, C> postCondition(String registeredConditionId) {
        return postConditions.ref(registeredConditionId);
    }

    @Override
    public TransitionDef<T, C> postCondition(Expression expression) {
        return postConditions.expression(expression);
    }

    @Override
    public TransitionDef<T, C> postCondition(String id, Condition<? super T, ? super C> condition) {
        return postConditions.instanceBased(id, condition);
    }

    @Override
    public TransitionDef<T, C> postCondition(String id, BiPredicate<? super T, ? super C> predicate) {
        return postConditions.predicate(id, predicate);
    }

    @Override
    public TransitionDef<T, C> postCondition(String id, Predicate<? super T> predicate) {
        return postConditions.predicate(id, predicate);
    }

    @Override
    public TransitionDef<T, C> postCondition(String id, Expression expression) {
        return postConditions.expression(id, expression);
    }

    @Override
    public TransitionDef<T, C> trigger(String triggerId) {
        requireConfigurerActive("trigger");
        requireNotBlank(triggerId, "Trigger ID");
        triggerRefs.add(triggerId);
        return this;
    }

    @Override
    public TransitionDef<T, C> manualTrigger(String id) {
        requireConfigurerActive("manualTrigger");
        requireNotBlank(id, "Trigger ID");
        declaredTriggers.add(new ManualTriggerDefImpl<>(id, this));
        return this;
    }

    @Override
    public TransitionDef<T, C> manualTrigger(String id, Consumer<ManualTriggerDef<T, C>> configurer) {
        requireConfigurerActive("manualTrigger");
        requireNotBlank(id, "Trigger ID");
        requireNotNull(configurer, "Manual trigger configurer");
        ManualTriggerDefImpl<T, C> trigger = new ManualTriggerDefImpl<>(id, this);
        ConfigurableDefImpl.runConfigurer(trigger, configurer);
        declaredTriggers.add(trigger);
        return this;
    }

    @Override
    public TransitionDef<T, C> eventTrigger(String id, Consumer<EventTriggerDef<T, C>> configurer) {
        requireConfigurerActive("eventTrigger");
        requireNotBlank(id, "Trigger ID");
        requireNotNull(configurer, "Event trigger configurer");
        EventTriggerDefImpl<T, C> trigger = new EventTriggerDefImpl<>(id, this);
        ConfigurableDefImpl.runConfigurer(trigger, configurer);
        declaredTriggers.add(trigger);
        return this;
    }

    @Override
    public TransitionDef<T, C> dataTrigger(String id, Consumer<DataTriggerDef<T, C>> configurer) {
        requireConfigurerActive("dataTrigger");
        requireNotBlank(id, "Trigger ID");
        requireNotNull(configurer, "Data trigger configurer");
        DataTriggerDefImpl<T, C> trigger = new DataTriggerDefImpl<>(id, this);
        ConfigurableDefImpl.runConfigurer(trigger, configurer);
        declaredTriggers.add(trigger);
        return this;
    }

    @Override
    public TransitionDef<T, C> onStart(String listenerId) {
        requireConfigurerActive("onStart");
        requireNotBlank(listenerId, "Transition listener ID");
        ListenerEntry.attach(startListeners, ListenerEntry.reference(listenerId), defLabel(), "onStart");
        return this;
    }

    @Override
    public TransitionDef<T, C> onComplete(String listenerId) {
        requireConfigurerActive("onComplete");
        requireNotBlank(listenerId, "Transition listener ID");
        ListenerEntry.attach(completeListeners, ListenerEntry.reference(listenerId), defLabel(), "onComplete");
        return this;
    }

    @Override
    public TransitionDef<T, C> onError(String listenerId) {
        requireConfigurerActive("onError");
        requireNotBlank(listenerId, "Transition listener ID");
        ListenerEntry.attach(errorListeners, ListenerEntry.reference(listenerId), defLabel(), "onError");
        return this;
    }

    @Override
    public TransitionDef<T, C> onRejected(String listenerId) {
        requireConfigurerActive("onRejected");
        requireNotBlank(listenerId, "Transition listener ID");
        ListenerEntry.attach(rejectedListeners, ListenerEntry.reference(listenerId), defLabel(), "onRejected");
        return this;
    }

    @Override
    public TransitionDef<T, C> onStart(String listenerId, TransitionListener<? super T, ? super C> listener) {
        requireConfigurerActive("onStart");
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(listener, "Transition listener");
        declare(startListeners, listenerId, "onStart", l -> l.using(listener));
        return this;
    }

    @Override
    public TransitionDef<T, C> onStart(String listenerId, Consumer<TransitionListenerDef<T, C>> configurer) {
        requireConfigurerActive("onStart");
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(configurer, "Transition listener configurer");
        declare(startListeners, listenerId, "onStart", configurer);
        return this;
    }

    @Override
    public TransitionDef<T, C> onComplete(String listenerId, TransitionListener<? super T, ? super C> listener) {
        requireConfigurerActive("onComplete");
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(listener, "Transition listener");
        declare(completeListeners, listenerId, "onComplete", l -> l.using(listener));
        return this;
    }

    @Override
    public TransitionDef<T, C> onComplete(String listenerId, Consumer<TransitionListenerDef<T, C>> configurer) {
        requireConfigurerActive("onComplete");
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(configurer, "Transition listener configurer");
        declare(completeListeners, listenerId, "onComplete", configurer);
        return this;
    }

    @Override
    public TransitionDef<T, C> onError(String listenerId, TransitionListener<? super T, ? super C> listener) {
        requireConfigurerActive("onError");
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(listener, "Transition listener");
        declare(errorListeners, listenerId, "onError", l -> l.using(listener));
        return this;
    }

    @Override
    public TransitionDef<T, C> onError(String listenerId, Consumer<TransitionListenerDef<T, C>> configurer) {
        requireConfigurerActive("onError");
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(configurer, "Transition listener configurer");
        declare(errorListeners, listenerId, "onError", configurer);
        return this;
    }

    @Override
    public TransitionDef<T, C> onRejected(String listenerId, TransitionListener<? super T, ? super C> listener) {
        requireConfigurerActive("onRejected");
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(listener, "Transition listener");
        declare(rejectedListeners, listenerId, "onRejected", l -> l.using(listener));
        return this;
    }

    @Override
    public TransitionDef<T, C> onRejected(String listenerId, Consumer<TransitionListenerDef<T, C>> configurer) {
        requireConfigurerActive("onRejected");
        requireNotBlank(listenerId, "Transition listener ID");
        requireNotNull(configurer, "Transition listener configurer");
        declare(rejectedListeners, listenerId, "onRejected", configurer);
        return this;
    }

    /**
     * Returns this transition's start listeners in declaration order.
     *
     * @return the live start-listener list
     */
    List<ListenerEntry<TransitionListenerDefImpl<T, C>>> getStartListeners() {
        return startListeners;
    }

    /**
     * Returns this transition's completion listeners in declaration order.
     *
     * @return the live completion-listener list
     */
    List<ListenerEntry<TransitionListenerDefImpl<T, C>>> getCompleteListeners() {
        return completeListeners;
    }

    /**
     * Returns this transition's error listeners in declaration order.
     *
     * @return the live error-listener list
     */
    List<ListenerEntry<TransitionListenerDefImpl<T, C>>> getErrorListeners() {
        return errorListeners;
    }

    /**
     * Returns this transition's rejection listeners in declaration order.
     *
     * @return the live rejection-listener list
     */
    List<ListenerEntry<TransitionListenerDefImpl<T, C>>> getRejectedListeners() {
        return rejectedListeners;
    }

    /**
     * Declares a listener in place at one of this transition's hooks.
     *
     * @param listeners the hook's entries
     * @param listenerId the listener's id
     * @param hook the hook's DSL method, such as {@code onStart}
     * @param configurer what declares the listener
     *
     * @throws TransfluxValidationException if the hook already holds the id
     */
    private void declare(List<ListenerEntry<TransitionListenerDefImpl<T, C>>> listeners, String listenerId,
                         String hook, Consumer<TransitionListenerDef<T, C>> configurer) {
        TransitionListenerDefImpl<T, C> listenerDef = TransitionListenerDefImpl.inPlace(listenerId, this);
        ConfigurableDefImpl.runConfigurer(listenerDef, configurer);
        ListenerEntry.attach(listeners, ListenerEntry.declared(listenerId, listenerDef), defLabel(), hook);
    }

    private List<BoundCondition<T, C>> buildBoundConditionList(List<ConditionDescriptor> descriptors,
                                                               Map<String, BoundCondition<T, C>> registry,
                                                               SpelConditionEvaluator evaluator) {
        requireNotNull(registry, "Condition registry");
        if (descriptors.isEmpty()) {
            return Collections.emptyList();
        }
        List<BoundCondition<T, C>> bound = new ArrayList<>(descriptors.size());
        for (ConditionDescriptor descriptor : descriptors) {
            bound.add(ConditionResolver.resolve(descriptor, registry, evaluator));
        }
        return Collections.unmodifiableList(bound);
    }
}
