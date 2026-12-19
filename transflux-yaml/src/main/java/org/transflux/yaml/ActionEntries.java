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
import org.transflux.core.action.AsyncRejectionPolicy;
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
import org.yaml.snakeyaml.nodes.ScalarNode;

import java.util.List;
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
        Class<?> context = classes.optionalClass(within, "context", null);
        StateMachineDef<Object> machine = TypeArguments.overObjects(def);
        Consumer<StepDef<Object, Object>> configurer = step -> step(within, step, context);
        sites.declare(within, within.requiredNode("id"), Namespace.COMPONENT, id, () -> context == null
            ? machine.step(id, configurer)
            : machine.step(id, TypeArguments.<Class<Object>>overObjects(context), configurer));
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
        Class<Object> context = TypeArguments.overObjects(registeredContext(within));
        StateMachineDef<Object> machine = TypeArguments.overObjects(def);
        Consumer<OperationDef<Object, Object>> configurer = operation -> operation(within, operation, context);
        sites.declare(within, within.requiredNode("id"), Namespace.COMPONENT, id,
            () -> machine.operation(id, context, configurer));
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
        Class<Object> context = TypeArguments.overObjects(registeredContext(within));
        StateMachineDef<Object> machine = TypeArguments.overObjects(def);
        Consumer<ChoiceDef<Object, Object>> configurer = choice -> choice(within, id, choice, context);
        sites.declare(within, within.requiredNode("id"), Namespace.COMPONENT, id,
            () -> machine.choice(id, context, configurer));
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
     * Reads a mapper block - a class, or {@code mapTo} with an optional {@code mapFrom} - leaving
     * the block's other keys to its caller.
     *
     * @param block the block
     * @param parent what the class must declare as its parent type; {@code null} leaves it unchecked
     * @param child what the class must declare as its child type; {@code null} leaves it unchecked
     *
     * @return the mapper
     *
     * @throws DefinitionLoadException when the block holds neither or both forms, or either is
     *         not valid
     */
    ContextMapper<?, ?> mapper(NodeMap block, Expected parent, Expected child) {
        if (block.exactlyOneOf("class", "mapTo").equals("class")) {
            if (block.optionalNode("mapFrom") != null) {
                throw block.error(block.keyNode("mapFrom"), "'mapFrom' needs 'mapTo' beside it; a class maps back itself");
            }
            return classes.instantiate(block, "class", ContextMapper.class, parent, child);
        }
        return expressions.mapper(block);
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
            declaration(within, verb, typed, id, context, async);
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
        boolean forked = Boolean.TRUE.equals(within.optionalBoolean("fork"));
        Node mapper = within.optionalNode("mapper");
        Object resolved = mapper == null ? null
            : callSiteMapper(within, mapper, noWriteBack(forked, async), Expected.exactly(context), null);
        AsyncRejectionPolicy policy = within.optionalEnum("onRejection", AsyncRejectionPolicy.class);
        if (policy != null && !forked) {
            throw within.error(within.requiredNode("onRejection"),
                "'onRejection' applies to a forked reference; add 'fork: true'");
        }

        within.at(within.requiredNode("run"), () -> {
            if (!forked) {
                run(sequence, id, resolved);
            } else if (policy == null) {
                fork(sequence, id, resolved);
            } else {
                fork(sequence, id, resolved, policy);
            }
            return null;
        });
        Loggers.YAML_BINDING.debug("Action referenced, id={}, forked={}, mapper={}", id, forked, mapperLabel(resolved));
    }

    private void declaration(NodeMap within, String verb, ActionSequence<Object, Object, ?> sequence, String id,
                             Class<?> enclosing, boolean async) {
        Class<Object> declared = TypeArguments.overObjects(classes.optionalClass(within, "context", null));
        Node mapper = within.optionalNode("mapper");
        if (mapper != null && declared == null) {
            throw within.error(within.keyNode("mapper"),
                "'mapper' produces the context this declaration runs against; name it with 'context'");
        }
        boolean forked = Boolean.TRUE.equals(within.optionalBoolean("fork"));
        Object resolved = mapper == null ? null
            : callSiteMapper(within, mapper, noWriteBack(forked, async), Expected.exactly(enclosing),
                             Expected.exactly(declared));
        // A declaration naming no context of its own inherits the enclosing one.
        Class<?> context = declared == null ? enclosing : declared;

        within.at(within.requiredNode(verb), () -> {
            switch (verb) {
                case "step" -> declareStep(sequence, forked, id, declared, resolved,
                    step -> step(within, step, context));
                case "operation" -> declareOperation(sequence, forked, id, declared, resolved,
                    operation -> operation(within, operation, context));
                default -> declareChoice(sequence, forked, id, declared, resolved,
                    choice -> choice(within, id, choice, context));
            }
            return null;
        });
        if (Loggers.YAML_BINDING.isDebugEnabled()) {
            Loggers.YAML_BINDING.debug("Action declared, id={}, form={}, forked={}, context={}, mapper={}",
                id, verb, forked, declared == null ? "inherited" : declared.getName(), mapperLabel(resolved));
        }
    }

    /**
     * Says why a write-back written at a call site could never run there.
     *
     * @param forked whether the entry is forked
     * @param async whether the entry is a top-level member of a transition's async actions
     *
     * @return the reason, or {@code null} when a write-back can run
     */
    private static String noWriteBack(boolean forked, boolean async) {
        if (forked) {
            return "'mapFrom' never runs at a forked call site; a forked member cannot write back";
        }
        return async ? "'mapFrom' never runs for an async action; nothing waits to take its write-back" : null;
    }

    /**
     * Reads a call site's {@code mapper:} - a registered mapper's id, or a block declaring one.
     *
     * @param within the entry holding the key
     * @param mapper the key's value
     * @param noWriteBack why a written write-back could never run here; {@code null} when it can
     * @param parent what a mapper class must declare as its parent type; {@code null} leaves it unchecked
     * @param child what a mapper class must declare as its child type; {@code null} leaves it unchecked
     *
     * @return the registered mapper's id, or the mapper the block declares
     *
     * @throws DefinitionLoadException when the block is not a mapper, or writes back where nothing takes it
     */
    private Object callSiteMapper(NodeMap within, Node mapper, String noWriteBack, Expected parent, Expected child) {
        if (mapper instanceof ScalarNode) {
            return within.requiredString("mapper");
        }
        NodeMap block = within.requiredMap("mapper").within("mapper");
        // A registered or class mapper's write-back is invisible here; one written in the block is not.
        if (noWriteBack != null && block.optionalNode("mapFrom") != null) {
            throw block.error(block.keyNode("mapFrom"), noWriteBack);
        }
        ContextMapper<?, ?> instance = mapper(block, parent, child);
        block.rejectUnknownKeys();
        return instance;
    }

    /**
     * @param mapper a call site's mapper as {@link #callSiteMapper} resolved it; {@code null} for none
     *
     * @return how the log names it: {@code none}, the registered mapper's id, or {@code inline}
     */
    private static String mapperLabel(Object mapper) {
        if (mapper == null) {
            return "none";
        }
        return mapper instanceof String mapperId ? mapperId : "inline";
    }

    private void step(NodeMap within, StepDef<Object, Object> step, Class<?> context) {
        Step<Object, Object> instance = TypeArguments.overObjects(classes.instantiate(within, "class", Step.class,
            Expected.superOf(entityType), context == null ? null : Expected.exactly(context)));
        within.at(within.requiredNode("class"), () -> step.using(instance));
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
                    def::condition, def::conditionExpression, def::condition,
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
            within.at(within.requiredNode("onNoMatch"), () -> choice.onNoMatch(onNoMatch));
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

    private Class<?> registeredContext(NodeMap within) {
        Class<?> declared = classes.optionalClass(within, "context", null);
        // A registration naming no context is registered against Object, as the untyped Java one is.
        return declared == null ? Object.class : declared;
    }

    // One call per shape below, so each reaches the overload its static types select.

    private static void run(ActionSequence<Object, Object, ?> sequence, String id, Object mapper) {
        if (mapper == null) {
            sequence.run(id);
        } else if (mapper instanceof String mapperId) {
            sequence.run(id, mapperId);
        } else {
            sequence.run(id, TypeArguments.<ContextMapper<Object, ?>>overObjects(mapper));
        }
    }

    private static void fork(ActionSequence<Object, Object, ?> sequence, String id, Object mapper) {
        if (mapper == null) {
            sequence.fork(id);
        } else if (mapper instanceof String mapperId) {
            sequence.fork(id, mapperId);
        } else {
            sequence.fork(id, TypeArguments.<ContextMapper<Object, ?>>overObjects(mapper));
        }
    }

    private static void fork(ActionSequence<Object, Object, ?> sequence, String id, Object mapper,
                             AsyncRejectionPolicy policy) {
        if (mapper == null) {
            sequence.fork(id, policy);
        } else if (mapper instanceof String mapperId) {
            sequence.fork(id, mapperId, policy);
        } else {
            sequence.fork(id, TypeArguments.<ContextMapper<Object, ?>>overObjects(mapper), policy);
        }
    }

    private static void declareStep(ActionSequence<Object, Object, ?> sequence, boolean forked, String id,
                                    Class<Object> context, Object mapper, Consumer<StepDef<Object, Object>> body) {
        if (context == null) {
            if (forked) {
                sequence.forkStep(id, body);
            } else {
                sequence.step(id, body);
            }
        } else if (mapper == null) {
            if (forked) {
                sequence.forkStep(id, context, body);
            } else {
                sequence.step(id, context, body);
            }
        } else if (mapper instanceof String mapperId) {
            if (forked) {
                sequence.forkStep(id, context, mapperId, body);
            } else {
                sequence.step(id, context, mapperId, body);
            }
        } else if (forked) {
            sequence.forkStep(id, context, TypeArguments.<ContextMapper<Object, Object>>overObjects(mapper), body);
        } else {
            sequence.step(id, context, TypeArguments.<ContextMapper<Object, Object>>overObjects(mapper), body);
        }
    }

    private static void declareOperation(ActionSequence<Object, Object, ?> sequence, boolean forked, String id,
                                         Class<Object> context, Object mapper, Consumer<OperationDef<Object, Object>> body) {
        if (context == null) {
            if (forked) {
                sequence.forkOperation(id, body);
            } else {
                sequence.operation(id, body);
            }
        } else if (mapper == null) {
            if (forked) {
                sequence.forkOperation(id, context, body);
            } else {
                sequence.operation(id, context, body);
            }
        } else if (mapper instanceof String mapperId) {
            if (forked) {
                sequence.forkOperation(id, context, mapperId, body);
            } else {
                sequence.operation(id, context, mapperId, body);
            }
        } else if (forked) {
            sequence.forkOperation(id, context, TypeArguments.<ContextMapper<Object, Object>>overObjects(mapper), body);
        } else {
            sequence.operation(id, context, TypeArguments.<ContextMapper<Object, Object>>overObjects(mapper), body);
        }
    }

    private static void declareChoice(ActionSequence<Object, Object, ?> sequence, boolean forked, String id,
                                      Class<Object> context, Object mapper, Consumer<ChoiceDef<Object, Object>> body) {
        if (context == null) {
            if (forked) {
                sequence.forkChoice(id, body);
            } else {
                sequence.choice(id, body);
            }
        } else if (mapper == null) {
            if (forked) {
                sequence.forkChoice(id, context, body);
            } else {
                sequence.choice(id, context, body);
            }
        } else if (mapper instanceof String mapperId) {
            if (forked) {
                sequence.forkChoice(id, context, mapperId, body);
            } else {
                sequence.choice(id, context, mapperId, body);
            }
        } else if (forked) {
            sequence.forkChoice(id, context, TypeArguments.<ContextMapper<Object, Object>>overObjects(mapper), body);
        } else {
            sequence.choice(id, context, TypeArguments.<ContextMapper<Object, Object>>overObjects(mapper), body);
        }
    }

    private static String name(Class<?> type) {
        return type == null ? null : type.getName();
    }
}
