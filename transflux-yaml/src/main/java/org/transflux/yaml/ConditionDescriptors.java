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

import org.transflux.core.condition.Condition;
import org.transflux.core.condition.Expression;
import org.transflux.yaml.TypeArguments.Expected;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.transflux.core.condition.Expression.spel;

/**
 * The condition descriptor grammar, at every position that takes a condition: a string references
 * a registered condition, a block declares one with exactly one of {@code class} - a
 * {@code Condition}, a {@code BiPredicate} or a {@code Predicate} - or {@code spel}.
 */
final class ConditionDescriptors {

    /**
     * Where the conditions a position declares go; each position maps these onto its own def's
     * verbs.
     */
    interface Target {

        void reference(String id);

        /**
         * @param id the condition id, or {@code null} for an inline expression named by its text
         * @param expression the expression's text
         */
        void expression(String id, String expression);

        void condition(String id, Condition<?, ?> condition);

        void predicate(String id, BiPredicate<?, ?> predicate);

        void predicate(String id, Predicate<?> predicate);

        /**
         * @return whether the position takes a two-argument predicate; a data trigger's gate, which
         *         runs before any context exists, does not
         */
        default boolean takesBiPredicate() {
            return true;
        }

        /**
         * A target made of one def verb per form, each passed as a method reference so it reaches
         * the overload its static type selects.
         *
         * @param reference attaches a registered condition by id
         * @param anonymous declares an expression named by its text
         * @param expression declares an expression under an id
         * @param condition declares a condition instance
         * @param bi declares a two-argument predicate, or {@code null} where the position takes none
         * @param mono declares a one-argument predicate
         *
         * @return the target
         */
        static Target of(Consumer<String> reference, Consumer<Expression> anonymous,
                         BiConsumer<String, Expression> expression,
                         BiConsumer<String, Condition<Object, Object>> condition,
                         BiConsumer<String, BiPredicate<Object, Object>> bi, BiConsumer<String, Predicate<Object>> mono) {
            return new Target() {
                @Override
                public void reference(String id) {
                    reference.accept(id);
                }

                @Override
                public void expression(String id, String text) {
                    if (id == null) {
                        anonymous.accept(spel(text));
                    } else {
                        expression.accept(id, spel(text));
                    }
                }

                @Override
                public void condition(String id, Condition<?, ?> instance) {
                    condition.accept(id, TypeArguments.overObjects(instance));
                }

                @Override
                public void predicate(String id, BiPredicate<?, ?> predicate) {
                    if (bi == null) {
                        // Callers ask takesBiPredicate() first; reaching here is a loader bug, not a document's.
                        throw new IllegalStateException(
                            "Condition '" + id + "' is a BiPredicate at a position taking none");
                    }
                    bi.accept(id, TypeArguments.overObjects(predicate));
                }

                @Override
                public void predicate(String id, Predicate<?> predicate) {
                    mono.accept(id, TypeArguments.overObjects(predicate));
                }

                @Override
                public boolean takesBiPredicate() {
                    return bi != null;
                }
            };
        }
    }

    private final Classes classes;
    private final Class<?> entityType;

    ConditionDescriptors(Classes classes, Class<?> entityType) {
        this.classes = classes;
        this.entityType = entityType;
    }

    /**
     * Reads a list of descriptors, such as {@code preConditions}.
     *
     * @param owner the mapping holding the list
     * @param key the list's key
     * @param context the context the conditions run against; {@code null} leaves it unchecked
     * @param target where the conditions go
     *
     * @throws DefinitionLoadException when an entry is not a descriptor
     */
    void list(NodeMap owner, String key, Class<?> context, Target target) {
        List<Node> entries = owner.optionalList(key);
        if (entries != null) {
            entries.forEach(entry -> descriptor(owner, entry, context, target));
        }
    }

    /**
     * Reads one descriptor.
     *
     * @param owner the mapping the descriptor sits in
     * @param node the descriptor
     * @param context the context the condition runs against; {@code null} leaves it unchecked
     * @param target where the condition goes
     *
     * @throws DefinitionLoadException when the node is not a descriptor
     */
    void descriptor(NodeMap owner, Node node, Class<?> context, Target target) {
        if (node instanceof ScalarNode) {
            String id = owner.referenceId(node,
                "a condition reference names a registered condition by its id; this one names none");
            owner.at(node, () -> {
                target.reference(id);
                return null;
            });
            return;
        }
        declaration(NodeMap.of(owner.document(), node, owner.declarationPath(), "a condition"), context, false, target);
    }

    /**
     * Reads a condition declared as a block, inline or registered.
     *
     * @param block the block
     * @param context the context the condition runs against; {@code null} leaves it unchecked
     * @param idRequired whether an expression needs an id too, as a registration does
     * @param target where the condition goes
     *
     * @throws DefinitionLoadException when the block does not declare a condition
     */
    void declaration(NodeMap block, Class<?> context, boolean idRequired, Target target) {
        // Asked here too, so the labelled copy below allows the key; read under the label, so a bad id is reported there.
        block.optionalNode("id");
        String id = block.within("condition").optionalString("id");
        NodeMap within = block.within(id == null ? "condition" : "condition '" + id + "'");
        String form = within.exactlyOneOf("class", "spel");
        if (id == null && (idRequired || !form.equals("spel"))) {
            if (within.holds("id")) {
                throw within.error(within.keyNode("id"), "'id' requires a value");
            }
            throw within.error(within.node(), idRequired
                ? "'id' is required"
                : "'id' is required; only a condition written as 'spel' may omit it");
        }
        Node at = within.requiredNode(form);

        switch (form) {
            case "class" -> {
                List<Form> forms = new ArrayList<>();
                forms.add(Form.of(Condition.class, instance -> target.condition(id, (Condition<?, ?>) instance),
                    Expected.superOf(entityType), superOfOrUnchecked(context)));
                if (target.takesBiPredicate()) {
                    forms.add(Form.of(BiPredicate.class,
                        instance -> target.predicate(id, (BiPredicate<?, ?>) instance),
                        Expected.superOf(entityType), superOfOrUnchecked(context)));
                }
                forms.add(Form.of(Predicate.class, instance -> target.predicate(id, (Predicate<?>) instance),
                    Expected.superOf(entityType)));
                Runnable declare = oneForm(within, form, forms.toArray(Form[]::new));
                within.at(at, () -> {
                    declare.run();
                    return null;
                });
            }
            default -> {
                String expression = within.requiredString(form);
                within.at(at, () -> {
                    target.expression(id, expression);
                    return null;
                });
            }
        }
        within.rejectUnknownKeys();
        Loggers.YAML_BINDING.debug("Condition declared, id={}, form={}", id, form);
    }

    /**
     * One shape a class at a key may have: the interface it implements, the type arguments it must
     * declare on it, and what to do with the instance.
     *
     * @param type the interface
     * @param apply what to do with an instance of a class implementing it
     * @param expected the type arguments the class must declare on {@code type}, one per parameter
     */
    record Form(Class<?> type, Consumer<Object> apply, Expected[] expected) {

        static Form of(Class<?> type, Consumer<Object> apply, Expected... expected) {
            return new Form(type, apply, expected);
        }
    }

    /**
     * Instantiates the class a key names as the one of {@code forms} it implements. A class
     * implementing several could be passed to no single Java overload, so it is refused.
     *
     * @param map the mapping holding the key
     * @param key the key naming the class
     * @param forms the shapes the class may have
     *
     * @return what applies the instance as its form, to run where a def call's rejection is
     *         attributed to the document
     *
     * @throws DefinitionLoadException when the class implements none or several of the forms, or
     *         cannot be instantiated
     */
    Runnable oneForm(NodeMap map, String key, Form... forms) {
        Class<?> type = classes.requiredClass(map, key, null);
        List<Form> matching = Stream.of(forms).filter(form -> form.type().isAssignableFrom(type)).toList();
        if (matching.size() != 1) {
            throw map.error(map.requiredNode(key), "class " + type.getName() + (matching.isEmpty()
                ? " is not " + list(Stream.of(forms).map(form -> "a " + form.type().getSimpleName()).toList(), " or ")
                : " implements " + (matching.size() == 2 ? "both " : "")
                    + list(matching.stream().map(form -> form.type().getSimpleName()).toList(), " and ")
                    + "; implement one"));
        }
        Form form = matching.get(0);
        Object instance = classes.instantiate(map, key, type, form.type(), form.expected());
        return () -> form.apply().accept(instance);
    }

    private static String list(List<String> items, String last) {
        int end = items.size() - 1;
        return end == 0 ? items.get(0) : String.join(", ", items.subList(0, end)) + last + items.get(end);
    }

    private static Expected superOfOrUnchecked(Class<?> context) {
        return context == null ? null : Expected.superOf(context);
    }
}
