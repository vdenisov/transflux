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

import org.transflux.core.action.ActionPhase;
import org.transflux.core.exception.TransfluxValidationException;
import org.transflux.core.state.StatePhase;
import org.transflux.core.transition.TransitionPhase;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

import static org.transflux.core.impl.StateMachineDefImpl.GLOBAL_OWNER;
import static org.transflux.core.impl.StateMachineDefImpl.article;

/**
 * The definition-time checks one build runs before anything binds: transition endpoints, trigger and
 * listener attachments, references and their contexts, loops, and cycles between registrations.
 *
 * @param <T> the entity type the definition's state machine manages
 */
final class DefinitionValidator<T> {
    private static final Pattern EXPRESSION_LIKE = Pattern.compile("[\\s#@=<>!()'\"]");

    private final StateMachineDefImpl<T> def;

    /**
     * The context each action declared in place runs against, collected per build: it names none,
     * and the listener check needs the one it inherits.
     */
    private final Map<ActionDefImpl<?, ?, ?>, Class<?>> inPlaceDefContexts = new IdentityHashMap<>();

    private final Map<String, StateDefImpl<T>> states;
    private final Map<String, TransitionDefImpl<T, ?>> transitionsById;
    private final Map<String, ConditionDescriptor> conditionRegistrations;
    private final Map<String, ActionDefImpl<T, ?, ?>> declarativeRegistrations;
    private final Map<String, StateListenerDefImpl<T>> stateListenerRegistrations;
    private final Map<String, TransitionListenerDefImpl<T, ?>> transitionListenerRegistrations;
    private final Map<String, ActionListenerDefImpl<T, ?>> actionListenerRegistrations;
    private final Map<String, TriggerDefImpl<T, ?>> triggerRegistrations;
    private final GlobalListenerHooks<T> globalHooks;

    DefinitionValidator(StateMachineDefImpl<T> def) {
        this.def = def;
        this.states = def.getStates();
        this.transitionsById = def.getTransitionsById();
        this.conditionRegistrations = def.getConditionRegistrations();
        this.declarativeRegistrations = def.getDeclarativeRegistrations();
        this.stateListenerRegistrations = def.getStateListenerRegistrations();
        this.transitionListenerRegistrations = def.getTransitionListenerRegistrations();
        this.actionListenerRegistrations = def.getActionListenerRegistrations();
        this.triggerRegistrations = def.getTriggerRegistrations();
        this.globalHooks = def.getGlobalHooks();
    }

    /**
     * Runs every check, in the order a later check relies on.
     *
     * @throws TransfluxValidationException on the first check the definition fails
     */
    void validate() {
        checkTransitionEndpoints();
        checkTriggerAttachments();
        collectInPlaceMemberContexts();
        checkListenerAttachments();
        def.visitActionDefs(ad -> ad.checkLoop(actionContext(ad), this));
        for (TransitionDefImpl<T, ?> td : transitionsById.values()) {
            Class<?> transitionContext = td.getContextType();
            for (ActionDefImpl<T, ?, ?> op : td.getSequenceDefs()) {
                // The member lists name no context of their own, so the transition is what declares one.
                op.checkRefs(transitionContext, this);
            }
            OperationDefImpl<T, ?> asyncActions = td.getAsyncActionsDef();
            if (asyncActions != null) {
                asyncActions.sequenceSink().warnSharedAsyncContexts(transitionContext, td.getId());
            }
            checkConditionRefs(td);
            td.getDeclaredTriggers().forEach(trigger -> checkTriggerMapping(trigger, td));
        }
        checkRegisteredTriggerConditionRefs();
        for (Map.Entry<String, ActionDefImpl<T, ?, ?>> e : declarativeRegistrations.entrySet()) {
            Class<?> enclosingContext = def.getComponentContextType(e.getKey());
            e.getValue().checkRefs(enclosingContext, this);
        }
        detectRegistrationCycles();
    }

    private void checkTransitionEndpoints() {
        for (TransitionDefImpl<T, ?> td : transitionsById.values()) {
            for (String source : td.getSourceStateIds()) {
                if (!states.containsKey(source)) {
                    throw new TransfluxValidationException("Transition '" + td.getId() + "' leaves state '"
                        + source + "', which is not declared");
                }
            }
            if (!states.containsKey(td.getTargetStateId())) {
                throw new TransfluxValidationException("Transition '" + td.getId() + "' targets state '"
                    + td.getTargetStateId() + "', which is not declared");
            }
        }
    }

    /**
     * Validates every one-argument listener hook: that the id names a registration of the hook's
     * own category, and that the listener's context accepts the owner attaching it. A listener
     * declared in place is referenced by nothing, so it is not looked for.
     *
     * @throws TransfluxValidationException on the first reference that breaks one of those
     */
    private void checkListenerAttachments() {
        for (StateDefImpl<T> sd : states.values()) {
            for (StatePhase phase : StatePhase.values()) {
                checkReferences(sd.defLabel(), Object.class, stateListenerRegistrations, "state",
                                sd.getListeners(phase));
            }
        }
        for (TransitionDefImpl<T, ?> td : transitionsById.values()) {
            for (TransitionPhase phase : TransitionPhase.values()) {
                checkReferences(td.defLabel(), td.getContextType(), transitionListenerRegistrations, "transition",
                                td.getListeners(phase));
            }
        }
        def.visitActionDefs(ad -> {
            String label = ad.positionLabel();
            Class<?> context = actionContext(ad);
            for (ActionPhase phase : ActionPhase.values()) {
                checkReferences(label, context, actionListenerRegistrations, "action", ad.getListeners(phase));
            }
        });

        checkGlobalReferences();
    }

    /**
     * The context an action actually runs against, which is not what {@code getContextType()}
     * reports: that answers with the {@code Object} sentinel for a declaration naming no context,
     * where an action declared in place inherits the enclosing one, which
     * {@code collectInPlaceMemberContexts} recorded. A registration naming none runs against
     * {@code Object}.
     *
     * @param ad the action def
     *
     * @return the context to check its listener attachments against
     */
    private Class<?> actionContext(ActionDefImpl<?, ?, ?> ad) {
        if (ad.declaredContext() != null) {
            return ad.declaredContext();
        }

        Class<?> inPlace = inPlaceDefContexts.get(ad);
        return inPlace != null ? inPlace : Object.class;
    }

    /**
     * Checks the references at one of an owner's hooks against the registrations of its category.
     *
     * @param ownerLabel names the owner in a rejection
     * @param ownerContext the context the owner runs against
     * @param registrations the registrations of this hook's category
     * @param category the category name, for the rejection
     * @param hook the hook's entries
     */
    private void checkReferences(String ownerLabel, Class<?> ownerContext,
                                 Map<String, ? extends ListenerDefImpl<?>> registrations, String category,
                                 List<? extends ListenerEntry<?>> hook) {
        for (ListenerEntry<?> entry : hook) {
            if (!entry.isReference()) {
                continue;
            }

            ListenerDefImpl<?> registered = registrations.get(entry.id());
            if (registered == null) {
                throw new TransfluxValidationException(unresolvedListener(ownerLabel, entry.id(), category));
            }

            checkListenerContext(ownerLabel, ownerContext, registered);
        }
    }

    /**
     * Builds the message for a reference that did not resolve, naming a registration of another
     * category when there is one.
     *
     * @param ownerLabel names the owner holding the reference
     * @param id the referenced listener id
     * @param category the category of the hook holding the reference
     *
     * @return the message
     */
    private String unresolvedListener(String ownerLabel, String id, String category) {
        String head = ownerLabel + " attaches listener '" + id + "', which ";
        ListenerDefImpl<?> registered = otherCategoryRegistrations(category).get(id);
        if (registered != null) {
            return head + "is registered as " + article(registered.category()) + " " + registered.category()
                + " listener; a hook only reaches listeners of its own category";
        }

        return head + "is not a registered " + category + " listener";
    }

    private static String capitalize(String label) {
        return Character.toUpperCase(label.charAt(0)) + label.substring(1);
    }

    private Map<String, ? extends ListenerDefImpl<?>> otherCategoryRegistrations(String category) {
        Map<String, ListenerDefImpl<?>> others = new HashMap<>();
        if (!"state".equals(category)) {
            others.putAll(stateListenerRegistrations);
        }
        if (!"transition".equals(category)) {
            others.putAll(transitionListenerRegistrations);
        }
        if (!"action".equals(category)) {
            others.putAll(actionListenerRegistrations);
        }

        return others;
    }

    private void checkListenerContext(String ownerLabel, Class<?> ownerContext,
                                      ListenerDefImpl<?> registered) {
        Class<?> declared = registered.getContextType();
        Class<?> owner = ownerContext == null ? Object.class : ownerContext;
        if (declared == Object.class || declared.isAssignableFrom(owner)) {
            return;
        }

        throw new TransfluxValidationException(
            "Context type mismatch: " + ownerLabel + " (context " + owner.getName() + ") attaches "
                + registered.defLabel() + " declared for context " + declared.getName());
    }

    /**
     * The nine state-machine-wide hooks take {@code Object}: a hook spanning every transition, or
     * every action, cannot promise one context, so a registration typed to anything narrower is
     * refused here rather than at whichever owner it would break on.
     *
     * @throws TransfluxValidationException on the first reference at a global hook that breaks a rule
     */
    private void checkGlobalReferences() {
        for (StatePhase phase : StatePhase.values()) {
            checkReferences(GLOBAL_OWNER, Object.class, stateListenerRegistrations, "state",
                            globalHooks.stateSink.forPhase(phase));
        }
        for (TransitionPhase phase : TransitionPhase.values()) {
            checkReferences(GLOBAL_OWNER, Object.class, transitionListenerRegistrations, "transition",
                            globalHooks.transitionSink.forPhase(phase));
        }
        for (ActionPhase phase : ActionPhase.values()) {
            checkReferences(GLOBAL_OWNER, Object.class, actionListenerRegistrations, "action",
                            globalHooks.actionSink.forPhase(phase));
        }
    }

    /**
     * Validates every {@code trigger(id)} attachment: that the id names a registration, that
     * the registration fits the attaching transition's context, and that no trigger, whatever
     * its kind, ends up on two transitions leaving one state.
     * <p>
     * A trigger declared in place gets its own message rather than "unknown": it exists, it is
     * simply visible to the transition that declared it and to nothing else.
     *
     * @throws TransfluxValidationException on the first attachment that breaks one of those
     */
    private void checkTriggerAttachments() {
        Map<String, String> declaredInPlace = new HashMap<>();
        for (TransitionDefImpl<T, ?> td : transitionsById.values()) {
            td.getDeclaredTriggers().forEach(t -> declaredInPlace.put(t.getId(), td.getId()));
        }

        Map<String, Map<String, String>> attachedBySource = new HashMap<>();
        for (TransitionDefImpl<T, ?> td : transitionsById.values()) {
            Set<String> attachedHere = new HashSet<>();
            for (String ref : td.getTriggerRefs()) {
                if (!attachedHere.add(ref)) {
                    throw new TransfluxValidationException(
                        "Transition '" + td.getId() + "' attaches trigger '" + ref
                            + "' more than once; attaching is not additive");
                }

                TriggerDefImpl<T, ?> registered = triggerRegistrations.get(ref);
                if (registered == null) {
                    String owner = declaredInPlace.get(ref);
                    throw new TransfluxValidationException(owner == null
                        ? "Transition '" + td.getId() + "' attaches trigger '" + ref
                            + "', which is not registered on this state machine"
                        : "Transition '" + td.getId() + "' attaches trigger '" + ref
                            + "', which is declared in place on transition '" + owner
                            + "'; register it under its own id to attach it elsewhere");
                }

                checkTriggerMapping(registered, td);
                checkTriggerContext(registered, td);

                // Any kind: nothing at two attachments of one trigger could choose between them.
                for (String source : td.getSourceStateIds()) {
                    String clash = attachedBySource
                        .computeIfAbsent(ref, k -> new HashMap<>())
                        .putIfAbsent(source, td.getId());
                    if (clash != null) {
                        throw new TransfluxValidationException(
                            capitalize(registered.defLabel()) + " is attached to transitions '" + clash
                                + "' and '" + td.getId() + "', which both leave state '"
                                + source + "'; dispatch could not choose between them");
                    }
                }
            }
        }
    }

    /**
     * Checks that a trigger which builds its transition's context can: a transition declaring a
     * context other than {@code Object} or {@code Void} needs a mapping, and a {@code Void} one
     * refuses one. A manual trigger is handed its context by the host and is not checked.
     *
     * @param trigger the trigger, declared in place or attached
     * @param td the transition it fires
     *
     * @throws TransfluxValidationException if the mapping is missing or refused
     */
    private void checkTriggerMapping(TriggerDefImpl<T, ?> trigger, TransitionDefImpl<T, ?> td) {
        if (!trigger.suppliesContext()) {
            return;
        }
        Class<?> context = td.getContextType();
        boolean mapped = trigger.mapping() != null;
        if (context == Void.class && mapped) {
            throw new TransfluxValidationException(
                "Transition '" + td.getId() + "' (context Void) fires " + trigger.defLabel()
                    + ", which declares a mapping; a Void transition runs with no context");
        }
        if (context != Void.class && context != Object.class && !mapped) {
            throw new TransfluxValidationException(
                "Transition '" + td.getId() + "' (context " + context.getName() + ") fires " + trigger.defLabel()
                    + ", which declares no mapping; the trigger builds the context of the transition it fires");
        }
    }

    /**
     * Checks a registered trigger's declared context against a transition attaching it. A manual
     * trigger runs against what the host hands the transition, so it follows the rule a by-id
     * component reference does: a registration typed to {@code Object} attaches anywhere, and any
     * other must accept what the transition carries. An event or data trigger builds that context,
     * so where the transition declares one its registration must be for it or a subtype.
     *
     * @param registered the trigger registration
     * @param td the transition attaching it
     */
    private void checkTriggerContext(TriggerDefImpl<T, ?> registered, TransitionDefImpl<T, ?> td) {
        Class<?> declared = registered.getContextType();
        Class<?> transitionContext = td.getContextType();
        if (registered.suppliesContext()) {
            // A Void transition runs with no context, so whatever the registration declares builds nothing there.
            if (transitionContext == Object.class || transitionContext == Void.class
                    || transitionContext.isAssignableFrom(declared)) {
                return;
            }
            throw new TransfluxValidationException(
                "Context type mismatch: transition '" + td.getId() + "' (context "
                    + transitionContext.getName() + ") attaches " + registered.defLabel()
                    + " declared for context " + declared.getName()
                    + "; the trigger builds the context of the transition it fires, so it is registered"
                    + " for that context or a subtype of it");
        }
        if (declared == Object.class || declared.isAssignableFrom(transitionContext)) {
            return;
        }

        throw new TransfluxValidationException(
            "Context type mismatch: transition '" + td.getId() + "' (context "
                + transitionContext.getName() + ") attaches " + registered.defLabel()
                + " declared for context " + declared.getName()
                + "; a trigger runs against the context of the transition it fires");
    }

    /**
     * Validates every by-id condition reference a transition carries — its own pre- and
     * post-conditions plus those of the triggers attached to it — against the context the
     * referencing site runs under.
     *
     * @param td the transition to walk
     *
     * @throws TransfluxValidationException if a referenced condition is not registered, or
     *         declares an incompatible context type
     */
    private void checkConditionRefs(TransitionDefImpl<T, ?> td) {
        Class<?> context = td.getContextType();
        String label = "transition '" + td.getId() + "'";

        checkConditionRefs(td.getPreConditionDescriptors(), context, label, "pre-condition");
        checkConditionRefs(td.getPostConditionDescriptors(), context, label, "post-condition");

        for (TriggerDefImpl<T, ?> trigger : td.getDeclaredTriggers()) {
            checkConditionRefs(trigger.conditionDescriptors(), trigger.conditionContext(context),
                               label + " > " + trigger.defLabel(), trigger.conditionRole());
        }
    }

    /**
     * Validates the by-id condition references a registered trigger carries, against the context
     * the registration itself declared.
     * <p>
     * A registration has no transition of its own, and the one it attaches to is checked
     * separately: what has to hold here is that the trigger's own gate can run against the context
     * the trigger says it runs against.
     *
     * @throws TransfluxValidationException if a referenced condition is not registered, or
     *         declares an incompatible context type
     */
    private void checkRegisteredTriggerConditionRefs() {
        for (TriggerDefImpl<T, ?> registered : triggerRegistrations.values()) {
            checkConditionRefs(registered.conditionDescriptors(),
                               registered.conditionContext(registered.getContextType()),
                               registered.defLabel(), registered.conditionRole());
        }
    }

    private void checkConditionRefs(List<ConditionDescriptor> descriptors, Class<?> enclosingContext,
                                    String siteLabel, String kind) {
        for (ConditionDescriptor descriptor : descriptors) {
            checkConditionRef(descriptor, enclosingContext, siteLabel, kind);
        }
    }

    /**
     * Rejects a reference to no registered condition, and one to a registered condition whose
     * declared context type cannot accept the referencing site's context. Only the reference form is
     * checkable — the forms declared in place are typed against the referencing def's own context by the
     * compiler, and expressions are dynamic. Conditions registered through the untyped overloads
     * are registered against {@code Object}, which fits every site.
     * <p>
     * A choice's branch calls this too, which is not merely for symmetry: a choice may
     * declare a context of its own, so a branch's gate can sit on the far side of a boundary its
     * own choice crossed, and a condition takes no mapper to get back.
     *
     * @param descriptor the condition as declared at the referencing site
     * @param enclosingContext the context the referencing site runs against, or {@code null} for one
     *                         that runs before any context exists - a data trigger's gate
     * @param siteLabel names the referencing site in a rejection
     * @param kind names the condition's role in a rejection, such as {@code "branch condition"}
     *
     * @throws TransfluxValidationException if the referenced condition is not registered, or declares
     *         a context the referencing site's does not satisfy
     */
    void checkConditionRef(ConditionDescriptor descriptor, Class<?> enclosingContext,
                           String siteLabel, String kind) {
        if (!(descriptor instanceof ConditionDescriptor.Reference ref)) {
            return;
        }
        if (!conditionRegistrations.containsKey(ref.id())) {
            // An id shaped like an expression is most likely one written without spel(...).
            String hint = EXPRESSION_LIKE.matcher(ref.id()).find()
                ? "; a String names a registered condition, and an expression is written spel(\"" + ref.id() + "\")"
                : "";
            throw new TransfluxValidationException(
                siteLabel + " references " + kind + " '" + ref.id() + "', which is not a registered condition" + hint);
        }
        Class<?> componentContext = def.getComponentContextType(ref.id());
        if (componentContext == Object.class
                || enclosingContext != null && componentContext.isAssignableFrom(enclosingContext)) {
            return;
        }
        if (enclosingContext == null) {
            throw new TransfluxValidationException(
                "Context type mismatch: " + siteLabel + " references " + kind + " '" + ref.id() + "' declared for context "
                    + componentContext.getName() + "; a gate runs before any context exists, so it references a"
                    + " condition registered against Object, or declares one in place");
        }
        throw new TransfluxValidationException(
            "Context type mismatch: " + siteLabel + " (context " + enclosingContext.getName()
                + ") references " + kind + " '" + ref.id() + "' declared for context "
                + componentContext.getName() + "; conditions take no mapper — register the condition"
                + " against a compatible context or declare it in place on " + siteLabel);
    }

    private void detectRegistrationCycles() {
        Map<String, List<String>> nodes = collectCycleNodes();
        Set<String> visited = new HashSet<>();
        Deque<String> stack = new ArrayDeque<>();
        for (String id : nodes.keySet()) {
            if (!visited.contains(id)) {
                dfsRegistration(id, nodes, visited, stack);
            }
        }
    }

    /**
     * Collects every registered container and choice, keyed by its id, with the ids its whole
     * subtree reaches by reference as its outgoing edges. Only a registration can be named, so
     * nothing else can lie on a cycle; one closed through a container declared in place inside a
     * registration is found through that registration's edges.
     * <p>
     * The edge lists are over-approximate: the walk does not reason about which branch of a choice
     * is selectable, just as it does not reason about whether a container is ever reached. A cycle
     * closed from a nested position is therefore attributed to the registration holding it, which
     * changes which message a rejected definition gets, never whether a sound one is accepted.
     *
     * @return each node's outgoing ids, in declaration order
     */
    private Map<String, List<String>> collectCycleNodes() {
        Map<String, List<String>> nodes = new LinkedHashMap<>();
        for (Map.Entry<String, ActionDefImpl<T, ?, ?>> e : declarativeRegistrations.entrySet()) {
            nodes.put(e.getKey(), e.getValue().ownByIdReferenceIds());
        }
        return nodes;
    }

    private void dfsRegistration(String id, Map<String, List<String>> nodes, Set<String> visited,
                                 Deque<String> stack) {
        if (stack.contains(id)) {
            // The stack is LIFO, so it iterates most-recent-first; reverse it to walk the path the
            // way the definition reads, then keep everything from the repeated id onwards.
            List<String> path = new ArrayList<>(stack);
            Collections.reverse(path);
            path.add(id);
            throw new TransfluxValidationException(
                "Action cycle detected: "
                    + String.join(" -> ", path.subList(path.indexOf(id), path.size())));
        }
        if (visited.contains(id)) {
            return;
        }
        List<String> edges = nodes.get(id);
        if (edges == null) {
            return;
        }
        stack.push(id);
        for (String refId : edges) {
            if (nodes.containsKey(refId)) {
                dfsRegistration(refId, nodes, visited, stack);
            }
        }
        stack.pop();
        visited.add(id);
    }

    /**
     * Records the context every action declared in place runs against, over the whole definition,
     * for the listener check: such a declaration names none and takes the enclosing one, which only
     * a walk from a root knows. The roots are those {@link ActionDefImpl#checkRefs} walks - a
     * transition's member lists and a registration - each seeding the walk with the context that
     * position runs against.
     */
    private void collectInPlaceMemberContexts() {
        BiConsumer<ActionDefImpl<?, ?, ?>, Class<?>> sink = inPlaceDefContexts::put;

        for (TransitionDefImpl<T, ?> td : transitionsById.values()) {
            for (ActionDefImpl<T, ?, ?> op : td.getSequenceDefs()) {
                op.collectMemberContexts(td.getContextType(), sink);
            }
        }

        for (Map.Entry<String, ActionDefImpl<T, ?, ?>> e : declarativeRegistrations.entrySet()) {
            e.getValue().collectMemberContexts(def.getComponentContextType(e.getKey()), sink);
        }
    }

    /**
     * Reports the context a by-id reference's callee was registered against.
     *
     * @param id the referenced id
     *
     * @return the callee's context, or {@code Object} for an untyped registration or an id nothing
     *         registered, which binding reports
     */
    Class<?> componentContextTypeOrDefault(String id) {
        Class<?> registered = def.getComponentContextType(id);
        return registered != null ? registered : Object.class;
    }
}
