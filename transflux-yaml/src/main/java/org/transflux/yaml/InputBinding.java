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

import org.springframework.expression.Expression;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.transflux.core.exception.TransfluxContextException;
import org.transflux.core.exception.TransfluxValidationException;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * How a callee's context is built from an {@code input:} block: a record through its canonical
 * constructor, any other class through its no-argument constructor and then its writable properties.
 * Every name is checked when the document is loaded. The class is instantiated reflectively, not
 * through the {@code ComponentFactory}: a context is data, not a component.
 */
final class InputBinding {

    private final Class<?> type;
    private final Constructor<?> constructor;
    private final List<String> components;
    private final List<Property> properties;

    private InputBinding(Class<?> type, Constructor<?> constructor, List<String> components,
                         List<Property> properties) {
        this.type = type;
        this.constructor = constructor;
        this.components = components;
        this.properties = properties;
    }

    /**
     * Plans how {@code type} is built from a block's values.
     *
     * @param type the callee's context type
     * @param block the {@code input:} block, for attributing a refusal
     * @param values the block's values by key; a {@code null} value is one written as null
     *
     * @return the plan
     *
     * @throws DefinitionLoadException when the type cannot be built, or a key does not fit it
     */
    static InputBinding of(Class<?> type, NodeMap block, Map<String, Expression> values) {
        try {
            return plan(type, block, values);
        } catch (LinkageError e) {
            throw unloadable(type, block, e);
        }
    }

    /**
     * Resolves the properties an {@code output:} block writes into the caller's context.
     *
     * @param type the caller's context type
     * @param block the {@code output:} block, for attributing a refusal
     * @param values the block's values by key
     *
     * @return the properties by key
     *
     * @throws DefinitionLoadException when a key names no writable property of {@code type}
     */
    static Map<String, Property> writable(Class<?> type, NodeMap block, Map<String, Expression> values) {
        Map<String, Property> properties = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, Expression> value : values.entrySet()) {
                properties.put(value.getKey(),
                    requireProperty(type, block, value.getKey(), value.getValue(), ", the caller's context"));
            }
        } catch (LinkageError e) {
            throw unloadable(type, block, e);
        }
        return properties;
    }

    /**
     * @return the type each key's value is written into, in the block's order
     */
    Map<String, Class<?>> targets() {
        Map<String, Class<?>> targets = new LinkedHashMap<>();
        if (components != null) {
            Class<?>[] types = constructor.getParameterTypes();
            for (int i = 0; i < types.length; i++) {
                targets.put(components.get(i), types[i]);
            }
        } else {
            properties.forEach(property -> targets.put(property.name(), property.type()));
        }
        return targets;
    }

    /**
     * Converts the block's literal values at load, each to the type its target takes, so a misspelt
     * one is refused at its line.
     *
     * @param expressions converts the values
     * @param block the {@code input:} block
     * @param values the block's values by key
     *
     * @throws DefinitionLoadException when a literal cannot be read as its target's type
     */
    void checkLiterals(Expressions expressions, NodeMap block, Map<String, Expression> values) {
        targets().forEach((key, target) -> expressions.checkLiteral(block, key, values.get(key), target));
    }

    /**
     * Builds the context from the block's values, evaluated in {@code evaluation}.
     *
     * @param expressions evaluates and converts the values
     * @param values the block's values by key
     * @param evaluation what the values are evaluated in
     * @param subjectId the id of what the block belongs to, for a refusal
     * @param subject names what the block belongs to in a refusal, such as {@code action 'charge'}
     *
     * @return the built context
     *
     * @throws TransfluxContextException when a value is {@code null} for a primitive
     * @throws TransfluxValidationException when a value cannot be evaluated or converted
     */
    Object build(Expressions expressions, Map<String, Expression> values, StandardEvaluationContext evaluation,
                 String subjectId, String subject) {
        return build((key, type) -> {
            Object value = expressions.evaluate(values.get(key), key, evaluation, type);
            if (value == null && type.isPrimitive()) {
                throw new TransfluxContextException(subjectId, "'input' of " + subject + " gives '" + key
                    + "' null, whose type is the primitive " + type.getName());
            }
            return value;
        });
    }

    /**
     * Builds the context.
     *
     * @param values produces the value of a key, converted to the type given
     *
     * @return the built context
     *
     * @throws TransfluxValidationException when the constructor throws a checked exception; an unchecked
     *         one is the host's and propagates as it is
     */
    Object build(BiFunction<String, Class<?>, Object> values) {
        if (components != null) {
            Class<?>[] types = constructor.getParameterTypes();
            Object[] arguments = new Object[types.length];
            for (int i = 0; i < types.length; i++) {
                arguments[i] = values.apply(components.get(i), types[i]);
            }
            return construct(arguments);
        }
        Object built = construct();
        for (Property property : properties) {
            property.write(built, values.apply(property.name(), property.type()));
        }
        return built;
    }

    private static InputBinding plan(Class<?> type, NodeMap block, Map<String, Expression> values) {
        if (type.isInterface() || Modifier.isAbstract(type.getModifiers()) || type.isPrimitive() || type.isArray()) {
            throw block.error(block.node(), type.getName() + " is not a class 'input' can build; name a 'mapper' class");
        }
        if (type.isRecord()) {
            return ofRecord(type, block, values);
        }

        Constructor<?> constructor = accessible(type, block, () -> type.getDeclaredConstructor());
        List<Property> properties = new ArrayList<>();
        for (Map.Entry<String, Expression> value : values.entrySet()) {
            properties.add(requireProperty(type, block, value.getKey(), value.getValue(), ""));
        }
        return new InputBinding(type, constructor, null, List.copyOf(properties));
    }

    private static InputBinding ofRecord(Class<?> type, NodeMap block, Map<String, Expression> values) {
        RecordComponent[] recordComponents = type.getRecordComponents();
        List<String> names = Arrays.stream(recordComponents).map(RecordComponent::getName).toList();
        for (String key : values.keySet()) {
            if (!names.contains(key)) {
                throw block.error(block.keyNode(key), "'" + key + "' is not a component of record " + type.getName()
                    + "; its components are " + String.join(", ", names));
            }
        }
        for (RecordComponent component : recordComponents) {
            if (!values.containsKey(component.getName())) {
                throw block.error(block.node(), "'" + component.getName() + "' is required: record " + type.getName()
                    + " is built through its canonical constructor, which takes every component");
            }
            requireNonNullForPrimitive(block, component.getName(), values.get(component.getName()), component.getType());
        }
        Class<?>[] types = Arrays.stream(recordComponents).map(RecordComponent::getType).toArray(Class<?>[]::new);
        Constructor<?> constructor = accessible(type, block, () -> type.getDeclaredConstructor(types));
        return new InputBinding(type, constructor, names, null);
    }

    private static DefinitionLoadException unloadable(Class<?> type, NodeMap block, LinkageError e) {
        // Reflection resolves every member's signature, so a class an absent dependency provides fails here.
        return block.error(block.node(), type.getName() + " mentions a class that cannot be loaded (" + e.getMessage() + ")", e);
    }

    private static Property requireProperty(Class<?> type, NodeMap block, String key, Expression value, String role) {
        Property.Lookup lookup = Property.lookup(type, key, role);
        Property property = lookup.property();
        if (property == null) {
            throw block.error(block.keyNode(key), "'" + key + "' " + lookup.problem());
        }
        requireNonNullForPrimitive(block, key, value, property.type());
        return property;
    }

    private static void requireNonNullForPrimitive(NodeMap block, String key, Expression value, Class<?> target) {
        if (value == null && target.isPrimitive()) {
            throw block.error(block.valueNode(key), "'" + key + "' cannot be null: its type is the primitive " + target.getName());
        }
    }

    private static Constructor<?> accessible(Class<?> type, NodeMap block, ConstructorLookup lookup) {
        Constructor<?> constructor;
        try {
            constructor = lookup.find();
        } catch (NoSuchMethodException e) {
            throw block.error(block.node(), type.getName() + " declares no no-argument constructor for 'input' to build it with;"
                + " make it a record, or name a 'mapper' class");
        }
        if (!constructor.canAccess(null)) {
            throw block.error(block.node(), "the constructor 'input' builds " + type.getName()
                + " with is not accessible; make the class and the constructor public");
        }
        return constructor;
    }

    private Object construct(Object... arguments) {
        try {
            return constructor.newInstance(arguments);
        } catch (InvocationTargetException e) {
            throw hostFailure(e, "Failed to build " + type.getName() + " from 'input': its constructor threw ");
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw new TransfluxValidationException("Failed to build " + type.getName() + " from 'input': "
                + e.getClass().getName(), e);
        }
    }

    /**
     * Rethrows what host code threw: an unchecked exception or an error as it is, so a compensation route
     * matches its type, and a checked one wrapped.
     *
     * @param e what the reflective call threw
     * @param message the wrapping exception's message, to which the checked exception's type is appended
     *
     * @return the wrapped checked exception, for the caller to throw
     */
    private static RuntimeException hostFailure(InvocationTargetException e, String message) {
        Throwable cause = e.getCause();
        if (cause instanceof RuntimeException unchecked) {
            throw unchecked;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        // The type alone: a failure's message may carry the host values it was given.
        return new TransfluxValidationException(message + cause.getClass().getName(), cause);
    }

    @FunctionalInterface
    private interface ConstructorLookup {
        Constructor<?> find() throws NoSuchMethodException;
    }

    /**
     * One writable property: a public one-argument setter, else a public non-final instance field,
     * declared on a public class so it can be written from here.
     *
     * @param name the property's name
     * @param type the type a value is converted to before it is written
     * @param setter the setter, or {@code null} for a field
     * @param field the field, or {@code null} for a setter
     */
    record Property(String name, Class<?> type, Method setter, Field field) {

        /**
         * What {@link #lookup} found.
         *
         * @param property the property, or {@code null}
         * @param problem why there is none, or {@code null}
         */
        record Lookup(Property property, String problem) {

            static Lookup missing(String problem) {
                return new Lookup(null, problem);
            }
        }

        /**
         * Finds a writable property, or says why there is none.
         *
         * @param owner the class holding the property
         * @param name the property's name
         * @param role what {@code owner} is to the reader, appended to its name in the problem; empty for nothing
         *
         * @return the property, or the problem: no such name, more than one setter for it, or one declared
         *         on a class this code cannot reach
         */
        static Lookup lookup(Class<?> owner, String name, String role) {
            String described = owner.getName() + role;
            List<Method> setters = setters(owner, name);
            if (setters.size() > 1) {
                return Lookup.missing("names " + setters.size() + " setters of " + described
                    + ", which an untyped value cannot choose between; name a 'mapper' class");
            }
            Member member = setters.isEmpty() ? field(owner, name) : setters.get(0);
            if (member == null) {
                return Lookup.missing("names no writable property of " + described
                    + "; a public setter or a public non-final field is one");
            }
            if (!Modifier.isPublic(member.getDeclaringClass().getModifiers())) {
                // Reflection reads a nested class's own modifiers, not its enclosing class's, as canAccess does.
                return Lookup.missing("names a property of " + described + " declared on "
                    + member.getDeclaringClass().getName() + ", which is not public; make it public");
            }
            return member instanceof Method setter
                ? new Lookup(new Property(name, setter.getParameterTypes()[0], setter, null), null)
                : new Lookup(new Property(name, ((Field) member).getType(), null, (Field) member), null);
        }

        /**
         * @param target the object written into
         * @param value the value, already converted to {@link #type()}
         *
         * @throws TransfluxValidationException when the setter throws a checked exception; an unchecked one is
         *         the host's and propagates as it is
         */
        void write(Object target, Object value) {
            try {
                if (setter != null) {
                    setter.invoke(target, value);
                } else {
                    field.set(target, value);
                }
            } catch (InvocationTargetException e) {
                throw hostFailure(e, "Failed to write '" + name + "' into " + target.getClass().getName()
                    + ": its setter threw ");
            } catch (ReflectiveOperationException | IllegalArgumentException e) {
                throw new TransfluxValidationException("Failed to write '" + name + "' into " + target.getClass().getName()
                    + ": " + e.getClass().getName(), e);
            }
        }

        private static List<Method> setters(Class<?> owner, String name) {
            if (name.isEmpty()) {
                return List.of();
            }
            String setterName = "set" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
            List<Method> setters = Arrays.stream(owner.getMethods())
                .filter(method -> method.getName().equals(setterName) && method.getParameterCount() == 1
                    && !Modifier.isStatic(method.getModifiers()))
                .toList();
            // A generic override also has the compiler's bridge to the erased signature, which is the same setter.
            List<Method> declared = setters.stream().filter(method -> !method.isBridge()).toList();
            return declared.isEmpty() ? setters : declared;
        }

        private static Field field(Class<?> owner, String name) {
            try {
                Field field = owner.getField(name);
                int modifiers = field.getModifiers();
                return Modifier.isStatic(modifiers) || Modifier.isFinal(modifiers) ? null : field;
            } catch (NoSuchFieldException e) {
                return null;
            }
        }
    }
}
