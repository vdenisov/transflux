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

package org.transflux.yaml;

import org.transflux.core.StateMachineDef;
import org.transflux.core.action.ActionSequence;
import org.transflux.core.action.BranchDef;
import org.transflux.core.action.ChoiceDef;
import org.transflux.core.action.ContextMapper;
import org.transflux.core.action.DefaultBranchDef;
import org.transflux.core.action.NoMatchBehavior;
import org.transflux.core.action.OperationDef;
import org.transflux.core.action.Step;
import org.transflux.core.action.StepDef;
import org.transflux.core.transition.TransitionDef;
import org.transflux.yaml.ConditionDescriptors.Target;
import org.transflux.yaml.DeclarationSites.Namespace;
import org.transflux.yaml.TypeArguments.Expected;
import org.yaml.snakeyaml.nodes.Node;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Actions as a document writes them: an entry in the {@code steps:}, {@code operations:} or
 * {@code choices:} pool, and an entry in an {@code actions:} list, which references an action with
 * {@code run:} or declares one in place with {@code step:}, {@code operation:} or {@code choice:}.
 */
final class ActionEntries {

    private static final List<String> VERBS = List.of("run", "step", "operation", "choice");

    private final Classes classes;
    private final Class<?> entityType;
    private final ConditionDescriptors conditions;
    private final ActionKeys actionKeys;
    private final DeclarationSites sites;
    private final Expressions expressions;

    // The context each registered action declared, null for none: what an input: block builds.
    private final Map<String, Class<?>> declaredContexts = new HashMap<>();
    // Call-site checks that need every registration, run once the load has read them all.
    private final List<Consumer<Map<String, Class<?>>>> deferred = new ArrayList<>();

    ActionEntries(Classes classes, Class<?> entityType, ConditionDescriptors conditions, ActionKeys actionKeys,
                  DeclarationSites sites, Expressions expressions) {
        this.classes = classes;
        this.entityType = entityType;
        this.conditions = conditions;
        this.actionKeys = actionKeys;
        this.sites = sites;
        this.expressions = expressions;
    }

    /**
     * Registers one entry of the {@code steps:} pool.
     *
     * @param entry the entry
     * @param def the definition it is registered on
     *
     * @throws DefinitionLoadException when the entry is not a step registration
     */
    void registerStep(NodeMap entry, StateMachineDef<?> def) {
        String id = entry.requiredId("step");
        NodeMap within = entry.within("step '" + id + "'");
        Class<?> declared = classes.optionalClass(within, "context", null);
        Class<Object> context = TypeArguments.overObjects(registeredContext(declared));
        Expected argument = declared == null ? Expected.unnamedContext() : Expected.superOf(declared);
        StateMachineDef<Object> machine = TypeArguments.overObjects(def);
        Consumer<StepDef<Object, Object>> configurer = step -> step(within, step, context, argument);
        sites.declare(within, within.requiredNode("id"), Namespace.COMPONENT, id,
            () -> machine.step(id, context, configurer));
        declaredContexts.put(id, declared);
        within.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("Step registered, id={}, context={}", id, name(context));
    }

    /**
     * Registers one entry of the {@code operations:} pool.
     *
     * @param entry the entry
     * @param def the definition it is registered on
     *
     * @throws DefinitionLoadException when the entry is not an operation registration
     */
    void registerOperation(NodeMap entry, StateMachineDef<?> def) {
        String id = entry.requiredId("operation");
        NodeMap within = entry.within("operation '" + id + "'");
        Class<?> declared = classes.optionalClass(within, "context", null);
        Class<Object> context = TypeArguments.overObjects(registeredContext(declared));
        StateMachineDef<Object> machine = TypeArguments.overObjects(def);
        Consumer<OperationDef<Object, Object>> configurer = operation -> operation(within, operation, context);
        sites.declare(within, within.requiredNode("id"), Namespace.COMPONENT, id,
            () -> machine.operation(id, context, configurer));
        declaredContexts.put(id, declared);
        within.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("Operation registered, id={}, context={}", id, context.getName());
    }

    /**
     * Registers one entry of the {@code choices:} pool.
     *
     * @param entry the entry
     * @param def the definition it is registered on
     *
     * @throws DefinitionLoadException when the entry is not a choice registration
     */
    void registerChoice(NodeMap entry, StateMachineDef<?> def) {
        String id = entry.requiredId("choice");
        NodeMap within = entry.within("choice '" + id + "'");
        Class<?> declared = classes.optionalClass(within, "context", null);
        Class<Object> context = TypeArguments.overObjects(registeredContext(declared));
        StateMachineDef<Object> machine = TypeArguments.overObjects(def);
        Consumer<ChoiceDef<Object, Object>> configurer = choice -> choice(within, id, choice, context);
        sites.declare(within, within.requiredNode("id"), Namespace.COMPONENT, id,
            () -> machine.choice(id, context, configurer));
        declaredContexts.put(id, declared);
        within.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("Choice registered, id={}, context={}", id, context.getName());
    }

    /**
     * Reads an optional {@code actions:} list onto a sequence, such as a transition's body.
     *
     * @param owner the mapping holding the list
     * @param sequence the sequence's def, inside its configurer
     * @param context the context the sequence's members run against
     *
     * @throws DefinitionLoadException when an entry is neither a reference nor a declaration
     */
    void list(NodeMap owner, ActionSequence<?, ?, ?> sequence, Class<?> context) {
        List<Node> entries = owner.optionalList("actions");
        if (entries != null) {
            entries.forEach(entry -> member(owner, entry, sequence, context, false));
        }
    }

    /**
     * Reads a transition's optional {@code asyncActions:} list onto its async actions.
     *
     * @param owner the transition's mapping
     * @param transition the transition's def, inside its configurer
     * @param context the transition's context
     *
     * @throws DefinitionLoadException when an entry is not valid, or writes back
     */
    void asyncActions(NodeMap owner, TransitionDef<?, ?> transition, Class<?> context) {
        List<Node> entries = owner.optionalList("asyncActions");
        if (entries == null || entries.isEmpty()) {
            return;
        }
        NodeMap tail = owner.within("async actions");
        TransitionDef<Object, Object> typed = TypeArguments.overObjects(transition);
        typed.asyncActions(def -> entries.forEach(entry -> member(tail, entry, def, context, true)));
    }

    /**
     * Checks every call site this load read against its callee's registered context, now that every
     * document's registrations are known: an {@code input:} block is bound to it, and a {@code mapper:}
     * class's callee type is checked against it where a document registers the callee.
     *
     * @throws DefinitionLoadException when a callee's context type is unknown to an {@code input:} block,
     *         or a call site does not fit it
     */
    void bindCallSites() {
        deferred.forEach(check -> check.accept(declaredContexts));
        deferred.clear();
    }

    /**
     * Reads one entry of an {@code actions:} list.
     *
     * @param owner the mapping the entry's declaration path is taken from
     * @param node the entry
     * @param sequence the sequence's def, inside its configurer
     * @param context the context the sequence's members run against
     * @param async whether the entry is a top-level member of a transition's async actions, which
     *              never writes back
     *
     * @throws DefinitionLoadException when the entry is neither a reference nor a declaration
     */
    private void member(NodeMap owner, Node node, ActionSequence<?, ?, ?> sequence, Class<?> context, boolean async) {
        NodeMap entry = NodeMap.of(owner.document(), node, owner.declarationPath(), "an action entry");
        String verb = entry.exactlyOneOf(VERBS.toArray(String[]::new));
        String id = entry.requiredString(verb);
        NodeMap within = entry.within(verb + " '" + id + "'");
        ActionSequence<Object, Object, ?> typed = TypeArguments.overObjects(sequence);
        if (verb.equals("run")) {
            reference(within, typed, id, context, async);
        } else {
            declaration(within, verb, typed, id, context);
        }
        within.rejectUnknownKeys();
    }

    private void reference(NodeMap within, ActionSequence<Object, Object, ?> sequence, String id, Class<?> context,
                           boolean async) {
        // A reference carries its callee's listeners, so the key belongs on the callee's declaration.
        if (within.holds("listeners")) {
            throw within.error(within.keyNode("listeners"), "'listeners' belongs on the declaration of action '" + id
                + "'; a run: entry carries its callee's listeners with it");
        }
        Node mapper = within.optionalNode("mapper");
        NodeMap input = within.optionalMap("input", "input");
        NodeMap output = within.optionalMap("output", "output");
        if (mapper != null && (input != null || output != null)) {
            throw within.error(within.keyNode("mapper"),
                "'mapper' builds the callee's context itself; it cannot stand beside 'input' or 'output'");
        }
        if (output != null && async) {
            throw within.error(within.keyNode("output"),
                "'output' never runs for an async action; nothing waits to take its write-back");
        }
        if (output != null && input == null) {
            throw within.error(within.keyNode("output"),
                "'output' needs 'input' beside it; a write-back reads the context built for the callee");
        }

        ContextMapper<?, ?, ?> mapping = null;
        String label = "none";
        if (mapper != null) {
            // The class the document named, not the instance: a host's factory may hand out a proxy.
            Classes.Named named = classes.named(within, "mapper", ContextMapper.class);
            Class<?> type = named.type();
            mapping = classes.instantiate(within, named, ContextMapper.class, Expected.superOf(entityType),
                Expected.superOf(context), null);
            deferred.add(registered -> {
                Class<?> callee = registered.get(id);
                // A callee registered in Java, or without a context, leaves the class to the dispatch check.
                String mismatch = callee == null ? null
                    : TypeArguments.mismatch(type, ContextMapper.class, null, null, Expected.subOf(callee));
                if (mismatch != null) {
                    throw within.error(within.requiredNode("mapper"), mismatch);
                }
            });
            label = type.getName();
        } else if (input != null) {
            CallSiteMapping declared = new CallSiteMapping(expressions, within, id, context, input, output);
            deferred.add(declared::bind);
            mapping = declared;
            label = "input";
        }

        ContextMapper<?, ?, ?> resolved = mapping;
        within.at(within.requiredNode("run"), () -> {
            run(sequence, id, resolved);
            return null;
        });
        Loggers.YAML_BINDING.debug("Action referenced, id={}, mapping={}", id, label);
    }

    private void declaration(NodeMap within, String verb, ActionSequence<Object, Object, ?> sequence, String id,
                             Class<?> context) {
        within.at(within.requiredNode(verb), () -> {
            switch (verb) {
                case "step" -> sequence.step(id, step -> step(within, step, context, Expected.superOf(context)));
                case "operation" -> sequence.operation(id, operation -> operation(within, operation, context));
                default -> sequence.choice(id, choice -> choice(within, id, choice, context));
            }
            return null;
        });
        if (Loggers.YAML_BINDING.isDebugEnabled()) {
            Loggers.YAML_BINDING.debug("Action declared, id={}, form={}, context={}", id, verb, name(context));
        }
    }

    private void step(NodeMap within, StepDef<Object, Object> step, Class<?> context, Expected argument) {
        String key = Classes.componentKey(within);
        Step<Object, Object> instance = TypeArguments.overObjects(classes.component(within, key, Step.class,
            Expected.superOf(entityType), argument));
        within.at(within.requiredNode(key), () -> step.using(instance));
        actionKeys.apply(within, step, context);
    }

    private void operation(NodeMap within, OperationDef<Object, Object> operation, Class<?> context) {
        actionKeys.apply(within, operation, context);
        members(within, operation, context);
    }

    private void choice(NodeMap within, String choiceId, ChoiceDef<Object, Object> choice, Class<?> context) {
        actionKeys.apply(within, choice, context);
        for (Node node : within.requiredNonEmptyList("branches", "branch")) {
            NodeMap entry = NodeMap.of(within.document(), node, within.declarationPath(), "a branch");
            String id = entry.requiredId("branch");
            NodeMap branch = entry.within("branch '" + id + "'");
            Consumer<BranchDef<Object, Object>> configurer = def -> {
                conditions.descriptor(branch, branch.requiredNode("condition"), context, Target.of(
                    def::condition, def::condition, def::condition,
                    def::condition, def::condition, def::condition));
                members(branch, def, context);
            };
            branch.at(branch.requiredNode("id"), () -> choice.branch(id, configurer));
            branch.rejectUnknownKeys();
            Loggers.YAML_BINDING.debug("Branch declared, choiceId={}, branchId={}", choiceId, id);
        }

        NodeMap fallback = within.optionalMap("default");
        if (fallback != null) {
            NodeMap branch = fallback.within("default branch");
            Consumer<DefaultBranchDef<Object, Object>> configurer = def -> members(branch, def, context);
            within.at(within.requiredNode("default"), () -> choice.defaultBranch(configurer));
            branch.rejectUnknownKeys();
            Loggers.YAML_BINDING.debug("Default branch declared, choiceId={}", choiceId);
        }

        NoMatchBehavior onNoMatch = within.optionalEnum("onNoMatch", NoMatchBehavior.class);
        if (onNoMatch != null) {
            within.at(within.requiredNode("onNoMatch"), () -> choice.withNoMatchBehavior(onNoMatch));
        }
    }

    /**
     * Reads the {@code actions:} list a container or a branch must carry.
     *
     * @param owner the mapping holding the list
     * @param sequence the container's or branch's def, inside its configurer
     * @param context the context the members run against
     *
     * @throws DefinitionLoadException when the list is absent or empty, or an entry is not valid
     */
    private void members(NodeMap owner, ActionSequence<?, ?, ?> sequence, Class<?> context) {
        owner.requiredNonEmptyList("actions", "action").forEach(entry -> member(owner, entry, sequence, context, false));
    }

    private static Class<?> registeredContext(Class<?> declared) {
        // A registration naming no context is registered against Object, as the untyped Java one is.
        return declared == null ? Object.class : declared;
    }

    // One call per shape below, so each reaches the overload its static types select.

    private static void run(ActionSequence<Object, Object, ?> sequence, String id, ContextMapper<?, ?, ?> mapping) {
        if (mapping == null) {
            sequence.run(id);
        } else {
            sequence.run(id, TypeArguments.<ContextMapper<Object, Object, ?>>overObjects(mapping));
        }
    }

    private static String name(Class<?> type) {
        return type == null ? null : type.getName();
    }
}
