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
import org.transflux.core.action.ContextMapper;
import org.transflux.core.transition.TransitionDef;
import org.transflux.core.trigger.DataTriggerDef;
import org.transflux.core.trigger.EventTriggerDef;
import org.transflux.core.trigger.ManualTriggerDef;
import org.transflux.yaml.TypeArguments.Expected;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;

import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.transflux.core.condition.Expression.spel;

/**
 * Triggers as a document writes them: an entry in the {@code triggers:} pool, and an entry in a
 * transition's {@code triggers:} list, which references one or declares one in place.
 */
final class TriggerEntries {

    /**
     * One trigger kind's two declarations, each taking the configurer the entry's keys became.
     *
     * @param register registers the trigger on the state machine, under an id
     * @param declare declares the trigger in place on a transition, under an id
     */
    private record Kind(BiFunction<StateMachineDef<Object>, String, ?> register,
                        BiFunction<TransitionDef<Object, Object>, String, ?> declare) {
    }

    private final Classes classes;
    private final Class<?> entityType;
    private final ConditionDescriptors conditions;
    private final DeclarationSites sites;
    private final Expressions expressions;

    TriggerEntries(Classes classes, Class<?> entityType, ConditionDescriptors conditions, DeclarationSites sites,
                   Expressions expressions) {
        this.classes = classes;
        this.entityType = entityType;
        this.conditions = conditions;
        this.sites = sites;
        this.expressions = expressions;
    }

    /**
     * Registers one entry of the {@code triggers:} pool.
     *
     * @param entry the entry
     * @param def the definition it is registered on
     *
     * @throws DefinitionLoadException when the entry is not a trigger registration
     */
    void register(NodeMap entry, StateMachineDef<?> def) {
        String id = entry.requiredId("trigger");
        NodeMap within = entry.within("trigger '" + id + "'");
        String type = within.requiredString("type");
        Class<?> context = classes.optionalClass(within, "context", null);
        Kind kind = kind(within, id, type, context == null ? Object.class : context, "the registration declares none");

        sites.declare(within, within.requiredNode("id"), DeclarationSites.Namespace.TRIGGER, id,
            () -> kind.register().apply(TypeArguments.overObjects(def), id));
        within.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("Trigger registered, id={}, type={}", id, type);
    }

    /**
     * Reads one entry of a transition's {@code triggers:} list: a string attaches a registered
     * trigger, a block declares one in place against the transition's context.
     *
     * @param owner the transition's mapping
     * @param entry the entry
     * @param def the transition's def, inside its configurer
     * @param context the transition's context
     *
     * @throws DefinitionLoadException when the entry is neither
     */
    void attach(NodeMap owner, Node entry, TransitionDef<?, ?> def, Class<?> context) {
        if (entry instanceof ScalarNode) {
            String id = owner.referenceId(entry, "a reference names a trigger by its id; this entry names none");
            owner.at(entry, () -> def.trigger(id));
            return;
        }
        NodeMap declaration = NodeMap.of(owner.document(), entry, owner.declarationPath(), "a trigger");
        String id = declaration.requiredId("trigger");
        NodeMap within = declaration.within("trigger '" + id + "'");
        String type = within.requiredString("type");
        Kind kind = kind(within, id, type, context, "its transition declares none");

        within.at(within.requiredNode("id"), () -> kind.declare().apply(TypeArguments.overObjects(def), id));
        within.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("Trigger declared, id={}, type={}", id, type);
    }

    /**
     * Resolves a trigger entry's {@code type} into its kind, whose configurer reads the entry's keys.
     *
     * @param within the trigger's mapping
     * @param triggerId the trigger's id
     * @param type the type the entry names
     * @param context the trigger's context: what its conditions are typed against, and what its
     *                mapping builds
     * @param noContext says why {@code context} is {@code Object}, should an {@code input:} need more
     *
     * @return the kind
     *
     * @throws DefinitionLoadException when the type is not a trigger kind
     */
    private Kind kind(NodeMap within, String triggerId, String type, Class<?> context, String noContext) {
        Class<Object> typed = TypeArguments.overObjects(context);
        switch (type) {
            case "manual" -> {
                Consumer<ManualTriggerDef<Object, Object>> configurer = trigger -> {
                    conditions.list(within, "preConditions", context, ConditionDescriptors.Target.of(
                        trigger::preCondition, trigger::preCondition, trigger::preCondition,
                        trigger::preCondition, trigger::preCondition, trigger::preCondition));
                };
                return new Kind((def, id) -> def.manualTrigger(id, typed, configurer),
                    (def, id) -> def.manualTrigger(id, configurer));
            }
            case "event" -> {
                Consumer<EventTriggerDef<Object, Object>> configurer = trigger -> {
                    String event = within.requiredString("event");
                    within.at(within.requiredNode("event"), () -> trigger.withEventId(event));
                    filter(within, trigger);
                    mapping(within, triggerId, true, context, noContext, trigger::mapping);
                };
                return new Kind((def, id) -> def.eventTrigger(id, typed, configurer),
                    (def, id) -> def.eventTrigger(id, configurer));
            }
            case "data" -> {
                // The gate runs before any context exists, so it is read against none.
                Consumer<DataTriggerDef<Object, Object>> configurer = trigger -> {
                    conditions.descriptor(within, within.requiredNode("condition"), Object.class,
                        ConditionDescriptors.Target.of(trigger::condition, trigger::condition,
                            trigger::condition, trigger::condition, null, trigger::condition));
                    mapping(within, triggerId, false, context, noContext, trigger::mapping);
                };
                return new Kind((def, id) -> def.dataTrigger(id, typed, configurer),
                    (def, id) -> def.dataTrigger(id, configurer));
            }
            default -> throw within.error(within.requiredNode("type"),
                "'type' must be one of manual, event, data, not '" + type + "'");
        }
    }

    /**
     * Reads what builds the context of the transition an event or data trigger fires: a
     * {@code mapper:} class, or an {@code input:} block over the entity and, for an event trigger,
     * {@code #event}. Neither may stand beside the other, and nothing is written back.
     *
     * @param within the trigger's mapping
     * @param id the trigger's id
     * @param event whether the trigger is an event trigger
     * @param context the context the mapping builds
     * @param noContext says why {@code context} is {@code Object}
     * @param declare hands the mapping to the trigger's def
     *
     * @throws DefinitionLoadException when the keys do not declare a mapping this trigger can take
     */
    private void mapping(NodeMap within, String id, boolean event, Class<?> context, String noContext,
                         Consumer<ContextMapper<Object, Object, Object>> declare) {
        if (within.holds("output")) {
            throw within.error(within.keyNode("output"),
                "'output' never runs for a trigger; nothing waits to take its write-back");
        }
        Node mapper = within.optionalNode("mapper");
        NodeMap input = within.optionalMap("input", "input");
        if (mapper != null && input != null) {
            throw within.error(within.keyNode("mapper"),
                "'mapper' builds the transition's context itself; it cannot stand beside 'input'");
        }
        if (context == Void.class && (mapper != null || input != null)) {
            String key = mapper != null ? "mapper" : "input";
            throw within.error(within.keyNode(key),
                "'" + key + "' builds a context, and a Void transition runs with none; drop it");
        }
        ContextMapper<?, ?, ?> mapping;
        Node at;
        if (mapper != null) {
            Class<?> type = classes.requiredClass(within, "mapper", ContextMapper.class);
            mapping = classes.instantiate(within, "mapper", type, ContextMapper.class, Expected.superOf(entityType),
                Expected.exactly(Object.class), Expected.subOf(context));
            at = mapper;
        } else if (input != null) {
            if (context == Object.class) {
                throw within.error(within.keyNode("input"), "'input' builds the context of the transition the trigger"
                    + " fires, and " + noContext + "; declare it, or name a 'mapper' class");
            }
            mapping = new TriggerMapping(expressions, id, event, context, input);
            at = within.keyNode("input");
        } else {
            return;
        }
        ContextMapper<Object, Object, Object> typed = TypeArguments.overObjects(mapping);
        within.at(at, () -> {
            declare.accept(typed);
            return null;
        });
        Loggers.YAML_BINDING.debug("Trigger mapping declared, id={}, form={}", id, mapper != null ? "mapper" : "input");
    }

    private void filter(NodeMap trigger, EventTriggerDef<Object, Object> def) {
        NodeMap filter = trigger.optionalMap("filter", "filter");
        if (filter == null) {
            return;
        }
        Node at = trigger.requiredNode("filter");
        String form = filter.exactlyOneOf("class", "spel");
        if (form.equals("class")) {
            Runnable declare = conditions.oneForm(filter, "class",
                ConditionDescriptors.Form.of(BiPredicate.class,
                    instance -> def.filter(TypeArguments.<BiPredicate<Object, Object>>overObjects(instance)),
                    Expected.superOf(entityType), Expected.exactly(Object.class)),
                ConditionDescriptors.Form.of(Predicate.class,
                    instance -> def.filter(TypeArguments.<Predicate<Object>>overObjects(instance)),
                    Expected.exactly(Object.class)));
            filter.at(at, () -> {
                declare.run();
                return null;
            });
        } else {
            String expression = filter.requiredString(form);
            filter.at(filter.requiredNode(form), () -> def.filter(spel(expression)));
        }
        filter.rejectUnknownKeys();
    }
}
