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

import org.slf4j.event.Level;
import org.transflux.core.StateMachineDef;
import org.transflux.core.action.AsyncRejectionPolicy;
import org.transflux.core.logging.ExecutionLogging;
import org.transflux.core.state.StateApplier;
import org.transflux.core.state.StateDef;
import org.transflux.core.state.StateResolver;
import org.transflux.core.transition.TransitionDef;
import org.transflux.yaml.ConditionDescriptors.Target;
import org.transflux.yaml.DeclarationSites.Namespace;
import org.transflux.yaml.ListenerEntries.Category;
import org.transflux.yaml.ListenerEntries.Hook;
import org.transflux.yaml.TypeArguments.Expected;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The {@code stateMachine:} section of the root document: the machine's own metadata, its state
 * accessors, its state-machine-wide listeners, its {@code config:}, and its states and transitions.
 */
final class StateMachineSection {

    private final Classes classes;
    private final Class<?> entityType;
    private final StateMachineDef<Object> machine;
    private final ConditionDescriptors conditions;
    private final ListenerEntries listeners;
    private final TriggerEntries triggers;
    private final ActionEntries actions;
    private final DeclarationSites sites;
    private final Expressions expressions;

    private StateMachineSection(Readers readers, StateMachineDef<?> def) {
        this.classes = readers.classes();
        this.entityType = readers.entityType();
        this.machine = TypeArguments.overObjects(def);
        this.sites = readers.sites();
        this.conditions = readers.conditions();
        this.listeners = readers.listeners();
        this.triggers = readers.triggers();
        this.actions = readers.actions();
        this.expressions = readers.expressions();
    }

    /**
     * Reads the state machine a root document declares onto the definition.
     *
     * @param section the {@code stateMachine:} mapping, with {@code entityType} already read
     * @param def the definition being built
     * @param readers the readers this load shares
     *
     * @throws DefinitionLoadException when an entry is not valid, or the definition refuses it
     */
    static void read(NodeMap section, StateMachineDef<?> def, Readers readers) {
        new StateMachineSection(readers, def).read(section);
    }

    private void read(NodeMap section) {
        metadata(section);
        accessor(section, "stateResolver");
        accessor(section, "stateApplier");
        listeners.hooks(section, null, globalHooks());
        config(section);

        int states = each(section, "states", "a state", this::state);
        int transitions = each(section, "transitions", "a transition", this::transition);
        section.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("State machine read, states={}, transitions={}", states, transitions);
    }

    private void metadata(NodeMap section) {
        apply(section, "id", machine::withId);
        apply(section, "version", machine::withVersion);
    }

    private void apply(NodeMap section, String key, Consumer<String> setter) {
        String value = section.optionalString(key);
        if (value != null) {
            section.at(section.requiredNode(key), () -> {
                setter.accept(value);
                return null;
            });
        }
    }

    /**
     * Reads {@code stateResolver:} or {@code stateApplier:}: a class, or the expression a Java host
     * writes as a lambda.
     *
     * @param section the {@code stateMachine:} mapping
     * @param key {@code stateResolver} or {@code stateApplier}
     *
     * @throws DefinitionLoadException when the block is not a valid accessor
     */
    private void accessor(NodeMap section, String key) {
        boolean resolver = key.equals("stateResolver");
        NodeMap block = section.optionalMap(key, resolver ? "state resolver" : "state applier");
        if (block == null) {
            return;
        }
        String form = block.exactlyOneOf("class", "expression");
        Object accessor;
        if (form.equals("class")) {
            accessor = resolver
                ? classes.instantiate(block, "class", StateResolver.class, Expected.superOf(entityType))
                : classes.instantiate(block, "class", StateApplier.class, Expected.superOf(entityType));
        } else {
            accessor = resolver ? expressions.resolver(block) : expressions.applier(block);
        }
        block.rejectUnknownKeys();

        section.at(section.requiredNode(key), () -> resolver
            ? machine.withStateResolver(TypeArguments.overObjects(accessor))
            : machine.withStateApplier(TypeArguments.overObjects(accessor)));
        Loggers.YAML_BINDING.debug("State accessor set, key={}, form={}", key, form);
    }

    /**
     * Reads {@code config:}: the executor under {@code async:}, the shipped execution trace under
     * {@code logging:}.
     *
     * @param section the {@code stateMachine:} mapping
     *
     * @throws DefinitionLoadException when the block is not valid
     */
    private void config(NodeMap section) {
        NodeMap config = section.optionalMap("config");
        if (config == null) {
            return;
        }
        async(config);
        logging(config);
        config.rejectUnknownKeys();
    }

    private void async(NodeMap config) {
        NodeMap async = block(config, "async", "the default pool");
        if (async == null) {
            return;
        }
        Integer threadPoolSize = async.optionalInt("threadPoolSize");
        Integer queueCapacity = async.optionalInt("queueCapacity");
        if ((threadPoolSize == null) != (queueCapacity == null)) {
            throw async.error(async.keyNode(threadPoolSize == null ? "queueCapacity" : "threadPoolSize"),
                "'threadPoolSize' and 'queueCapacity' are given together or not at all; omit both for the default"
                    + " sizing");
        }
        // A block that sizes nothing still asks for a pool: a fork written in a Java body is invisible to the build.
        config.at(config.requiredNode("async"), () -> threadPoolSize == null
            ? machine.withAsyncPool()
            : machine.withAsyncPool(threadPoolSize, queueCapacity));
        AsyncRejectionPolicy onRejection = async.optionalEnum("onRejection", AsyncRejectionPolicy.class);
        if (onRejection != null) {
            async.at(async.requiredNode("onRejection"), () -> machine.withAsyncRejectionPolicy(onRejection));
        }
        async.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("Async pool declared, threadPoolSize={}, queueCapacity={}, onRejection={}",
            threadPoolSize, queueCapacity, onRejection);
    }

    private void logging(NodeMap config) {
        NodeMap block = block(config, "logging", "the default trace");
        if (block == null) {
            return;
        }
        Level level = block.optionalEnum("level", Level.class);
        boolean includeContext = Boolean.TRUE.equals(block.optionalBoolean("includeContext"));
        boolean includeTimings = Boolean.TRUE.equals(block.optionalBoolean("includeTimings"));
        ExecutionLogging<Object> logging = level == null
            ? ExecutionLogging.defaults()
            : ExecutionLogging.atLevel(level);
        if (includeContext) {
            logging = logging.withContext();
        }
        if (includeTimings) {
            logging = logging.withTimings();
        }
        block.rejectUnknownKeys();

        ExecutionLogging<Object> configured = logging;
        config.at(config.requiredNode("logging"), () -> machine.withExecutionLogging(configured));
        // A null level is the default one, which ExecutionLogging owns.
        Loggers.YAML_BINDING.debug("Execution logging attached, level={}, includeContext={}, includeTimings={}",
            level, includeContext, includeTimings);
    }

    /**
     * Reads a {@code config:} block whose presence is itself the statement, so a key written with
     * no value is refused rather than read as absent.
     *
     * @param config the {@code config:} mapping
     * @param key the block's key
     * @param empty what {@code key: {}} stands for, for the refusal of an empty value
     *
     * @return the block, or {@code null} when the key is not written
     *
     * @throws DefinitionLoadException when the key is written with no value, or not as a mapping
     */
    private static NodeMap block(NodeMap config, String key, String empty) {
        // Asked before holds() is, so an unknown-key error lists the key whether or not it is written.
        Node value = config.optionalNode(key);
        if (!config.holds(key)) {
            return null;
        }
        if (value == null) {
            throw config.error(config.keyNode(key), "'" + key + "' requires a value; write '" + key + ": {}' for "
                + empty);
        }
        return config.requiredMap(key);
    }

    private List<Hook> globalHooks() {
        return List.of(
            new Hook("onAnyStateEntry", Category.STATE, machine::onAnyStateEntry,
                     (id, cfg) -> machine.onAnyStateEntry(id, cfg::accept)),
            new Hook("onAnyStateExit", Category.STATE, machine::onAnyStateExit,
                     (id, cfg) -> machine.onAnyStateExit(id, cfg::accept)),
            new Hook("onAnyTransitionStart", Category.TRANSITION, machine::onAnyTransitionStart,
                     (id, cfg) -> machine.onAnyTransitionStart(id, cfg::accept)),
            new Hook("onAnyTransitionComplete", Category.TRANSITION, machine::onAnyTransitionComplete,
                     (id, cfg) -> machine.onAnyTransitionComplete(id, cfg::accept)),
            new Hook("onAnyTransitionError", Category.TRANSITION, machine::onAnyTransitionError,
                     (id, cfg) -> machine.onAnyTransitionError(id, cfg::accept)),
            new Hook("onAnyActionStart", Category.ACTION, machine::onAnyActionStart,
                     (id, cfg) -> machine.onAnyActionStart(id, cfg::accept)),
            new Hook("onAnyActionComplete", Category.ACTION, machine::onAnyActionComplete,
                     (id, cfg) -> machine.onAnyActionComplete(id, cfg::accept)),
            new Hook("onAnyActionError", Category.ACTION, machine::onAnyActionError,
                     (id, cfg) -> machine.onAnyActionError(id, cfg::accept)));
    }

    private int each(NodeMap section, String key, String what, Consumer<NodeMap> entry) {
        List<Node> entries = section.optionalList(key);
        if (entries == null) {
            return 0;
        }
        entries.forEach(node -> entry.accept(NodeMap.of(section.document(), node, section.declarationPath(), what)));
        return entries.size();
    }

    private void state(NodeMap entry) {
        String id = entry.requiredId("state");
        NodeMap within = entry.within("state '" + id + "'");
        Consumer<StateDef<Object>> configurer = state -> {
            // A state listener is handed whichever context the transition carries, so it has none of its own.
            listeners.hooks(within, null, List.of(
                new Hook("onEntry", Category.STATE, state::onEntry, (lid, cfg) -> state.onEntry(lid, cfg::accept)),
                new Hook("onExit", Category.STATE, state::onExit, (lid, cfg) -> state.onExit(lid, cfg::accept))));
            ListenerEntries.disables(within, state::disableAllGlobalListeners, state::disableGlobalListeners);
        };
        sites.declare(within, within.requiredNode("id"), Namespace.STATE, id, () -> machine.state(id, configurer));
        within.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("State declared, id={}", id);
    }

    private void transition(NodeMap entry) {
        String id = entry.requiredId("transition");
        NodeMap within = entry.within("transition '" + id + "'");
        List<String> from = sources(within);
        String to = within.requiredString("to");
        Class<?> declared = classes.optionalClass(within, "context", null);
        // What a transition declares runs against its context, which is Object when it declared none.
        Class<?> context = declared == null ? Object.class : declared;

        Consumer<TransitionDef<Object, Object>> configurer = transition -> {
            actions.list(within, transition, context);
            conditions.list(within, "preConditions", context, Target.of(
                transition::preCondition, transition::preConditionExpression, transition::preCondition,
                transition::preCondition, transition::preCondition, transition::preCondition));
            conditions.list(within, "postConditions", context, Target.of(
                transition::postCondition, transition::postConditionExpression, transition::postCondition,
                transition::postCondition, transition::postCondition, transition::postCondition));
            List<Node> attached = within.optionalList("triggers");
            if (attached != null) {
                attached.forEach(node -> triggers.attach(within, node, transition, context));
            }
            listeners.hooks(within, declared, List.of(
                new Hook("onStart", Category.TRANSITION, transition::onStart,
                         (lid, cfg) -> transition.onStart(lid, cfg::accept)),
                new Hook("onComplete", Category.TRANSITION, transition::onComplete,
                         (lid, cfg) -> transition.onComplete(lid, cfg::accept)),
                new Hook("onError", Category.TRANSITION, transition::onError,
                         (lid, cfg) -> transition.onError(lid, cfg::accept))));
            ListenerEntries.disables(within, transition::disableAllGlobalListeners,
                                     transition::disableGlobalListeners);
        };
        sites.declare(within, within.requiredNode("id"), Namespace.TRANSITION, id, () -> declared == null
            ? machine.transition(id, from, to, configurer)
            : machine.transition(id, from, to, TypeArguments.<Class<Object>>overObjects(declared), configurer));
        within.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("Transition declared, id={}, from={}, context={}", id, from, context.getName());
    }

    /**
     * Reads a transition's {@code from:}: one state's id, or a list of them.
     *
     * @param within the transition's mapping
     *
     * @return the source state ids, in the order written
     *
     * @throws DefinitionLoadException when the list is empty, or an entry names no state or one
     *         named before it
     */
    private static List<String> sources(NodeMap within) {
        if (!(within.requiredNode("from") instanceof SequenceNode)) {
            return List.of(within.requiredString("from"));
        }
        List<String> sources = new ArrayList<>();
        for (Node item : within.requiredNonEmptyList("from", "state")) {
            String source = within.referenceId(item, "'from' names a state by its id; this entry names none");
            if (sources.contains(source)) {
                throw within.error(item, "'from' names state '" + source + "' twice");
            }
            sources.add(source);
        }
        return sources;
    }
}
