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

import org.transflux.core.ComponentFactory;
import org.transflux.core.exception.TransfluxValidationException;
import org.yaml.snakeyaml.nodes.Node;

import java.lang.reflect.MalformedParameterizedTypeException;
import java.util.function.Function;

/**
 * The one way a document's class and bean names become classes and instances: through the host's
 * class loader, component factory and bean resolver, with every failure reported at the line that
 * named the component.
 */
final class Classes {

    /**
     * A component as a document named it: a class under {@code class}, or a bean under {@code bean}.
     *
     * @param at the key's value
     * @param type the class, or the bean's own class
     * @param name the bean's name; {@code null} for a class
     * @param bean the bean; {@code null} for a class
     */
    record Named(Node at, Class<?> type, String name, Object bean) {

        /**
         * @return how a refusal names the component
         */
        String label() {
            return bean == null ? "class " + type.getName() : "bean '" + name + "' of class " + type.getName();
        }
    }

    private final ClassLoader classLoader;
    private final ComponentFactory componentFactory;
    private final Function<? super String, ?> beanResolver;

    /**
     * @param classLoader what class names are loaded through
     * @param componentFactory what a class is instantiated through
     * @param beanResolver what a bean name resolves through, or {@code null} for none
     */
    Classes(ClassLoader classLoader, ComponentFactory componentFactory, Function<? super String, ?> beanResolver) {
        this.classLoader = classLoader;
        this.componentFactory = componentFactory;
        this.beanResolver = beanResolver;
    }

    /**
     * @return the class loader class names are loaded through
     */
    ClassLoader classLoader() {
        return classLoader;
    }

    /**
     * Loads the class a key names.
     *
     * @param map the mapping holding the key
     * @param key the key whose value is a class name
     * @param position what the class must be assignable to at this position; {@code null} for any
     *
     * @return the class, not initialised
     *
     * @throws DefinitionLoadException when the key is absent, the class cannot be loaded, or it is
     *         not a {@code position}
     */
    Class<?> requiredClass(NodeMap map, String key, Class<?> position) {
        String name = map.requiredString(key);
        Node at = map.requiredNode(key);
        String candidate = name;
        ClassNotFoundException miss = null;
        Class<?> type = null;
        while (type == null) {
            try {
                type = Class.forName(candidate, false, classLoader);
            } catch (ClassNotFoundException e) {
                miss = miss == null ? e : miss;
                // Java source spells a nested class with dots, where its binary name has $; turn them from the right.
                int dot = candidate.lastIndexOf('.');
                if (dot < 0) {
                    throw map.error(at, "class " + name + " cannot be loaded", miss);
                }
                candidate = candidate.substring(0, dot) + '$' + candidate.substring(dot + 1);
            } catch (LinkageError e) {
                throw map.error(at, "class " + name + " cannot be loaded", e);
            }
        }
        if (!candidate.equals(name)) {
            Loggers.YAML_BINDING.debug("Class resolved as nested, name={}, binaryName={}", name, candidate);
        }

        if (position != null && !position.isAssignableFrom(type)) {
            throw map.error(at, "class " + name + " is not a subtype of " + position.getName());
        }

        return type;
    }

    /**
     * Loads the class a key names, when the key is present.
     *
     * @param map the mapping holding the key
     * @param key the key whose value is a class name
     * @param position what the class must be assignable to at this position; {@code null} for any
     *
     * @return the class, or {@code null} when the key is absent
     *
     * @throws DefinitionLoadException when the class cannot be loaded or is not a {@code position}
     */
    Class<?> optionalClass(NodeMap map, String key, Class<?> position) {
        return map.optionalNode(key) == null ? null : requiredClass(map, key, position);
    }

    /**
     * @return what a bean name resolves through, or {@code null} for none
     */
    Function<? super String, ?> beanResolver() {
        return beanResolver;
    }

    /**
     * @param map a mapping naming a component by its defining key
     *
     * @return {@code class} or {@code bean}, whichever the mapping holds
     *
     * @throws DefinitionLoadException when it holds neither or both
     */
    static String componentKey(NodeMap map) {
        return map.exactlyOneOf("class", "bean");
    }

    /**
     * Reads the component a key names: under {@code bean} the bean is resolved, once, here; under
     * any other key the class it names is loaded.
     *
     * @param map the mapping holding the key
     * @param key {@code bean}, or a key whose value is a class name
     * @param position what the component must be at this position; {@code null} for any
     *
     * @return the component, not yet instantiated when it is a class
     *
     * @throws DefinitionLoadException when the class cannot be loaded, the loader has no bean
     *         resolver, the bean cannot be resolved, or the component is not a {@code position}
     */
    Named named(NodeMap map, String key, Class<?> position) {
        if (!key.equals("bean")) {
            return new Named(map.requiredNode(key), requiredClass(map, key, position), null, null);
        }
        String name = map.requiredString(key);
        Node at = map.requiredNode(key);
        if (name.isBlank()) {
            throw map.error(at, "'bean' names a bean by its name; this one names none");
        }
        if (beanResolver == null) {
            throw map.error(at, "'bean' names a bean, and the loader has no bean resolver; give it one with"
                + " withBeanResolver(...)");
        }
        Object bean;
        try {
            bean = beanResolver.apply(name);
        } catch (RuntimeException | LinkageError e) {
            // A container creates a bean on demand, so its initialiser or a missing dependency fails here.
            throw map.error(at, "bean '" + name + "' could not be resolved: " + e, e);
        }
        if (bean == null) {
            throw map.error(at, "no bean named '" + name + "'");
        }
        Named named = new Named(at, bean.getClass(), name, bean);
        if (position != null && !position.isInstance(bean)) {
            throw map.error(at, named.label() + " is not a subtype of " + position.getName());
        }
        Loggers.YAML_BINDING.trace("Component resolved, bean={}, class={}", name, named.type().getName());
        return named;
    }

    /**
     * Reads the component a key names and creates its instance, or hands back its bean.
     *
     * @param map the mapping holding the key
     * @param key {@code bean}, or a key whose value is a class name
     * @param position the interface the instance is used as
     * @param expected what the component's type arguments on {@code position} must be, one per
     *        type parameter; none to leave them unchecked
     * @param <X> the position's type
     *
     * @return the bean, or the instance the component factory created
     *
     * @throws DefinitionLoadException as {@link #named} and {@link #instantiate} do
     */
    <X> X component(NodeMap map, String key, Class<X> position, TypeArguments.Expected... expected) {
        return instantiate(map, named(map, key, position), position, expected);
    }

    /**
     * Creates the instance of a component read by {@link #named}, or hands back its bean.
     *
     * @param map the mapping that named it
     * @param named the component, already known to be a {@code position}
     * @param position the interface the instance is used as
     * @param expected what the component's type arguments on {@code position} must be, one per
     *        type parameter; none to leave them unchecked
     * @param <X> the position's type
     *
     * @return the bean, or the instance the component factory created
     *
     * @throws DefinitionLoadException when the component declares type arguments the position
     *         refuses, refers to a class that cannot be loaded, or the factory fails or returns
     *         something unusable at the position
     */
    <X> X instantiate(NodeMap map, Named named, Class<X> position, TypeArguments.Expected... expected) {
        Node at = named.at();
        Class<?> type = named.type();
        if (expected.length > 0) {
            String mismatch;
            try {
                mismatch = TypeArguments.mismatch(type, position, expected);
            } catch (TypeNotPresentException | MalformedParameterizedTypeException | LinkageError e) {
                throw unloadable(map, at, named, e);
            }
            if (mismatch != null) {
                throw map.error(at, named.bean() == null ? mismatch : "bean '" + named.name() + "': " + mismatch);
            }
        }

        if (named.bean() != null) {
            return position.cast(named.bean());
        }

        Object instance;
        try {
            instance = componentFactory.create(type);
        } catch (TransfluxValidationException e) {
            throw map.error(at, e.getMessage(), e);
        } catch (RuntimeException | LinkageError e) {
            // A container's factory fails as a bean resolver does, in a constructor or an initialiser.
            throw map.error(at, "the component factory failed for class " + type.getName() + ": " + e, e);
        }

        // The position, not the class: a container may hand back a proxy implementing the same interfaces.
        if (!position.isInstance(instance)) {
            throw map.error(at, "the component factory returned "
                + (instance == null ? "null" : "a " + instance.getClass().getName()) + " for class " + type.getName());
        }

        Loggers.YAML_BINDING.trace("Component instantiated, class={}", type.getName());

        return position.cast(instance);
    }

    /**
     * @param map the mapping holding the key
     * @param at the key's value
     * @param named the component it named
     * @param failure what reflection threw resolving a type argument the component's class declares
     *
     * @return the failure, at the line that named the component
     */
    private static DefinitionLoadException unloadable(NodeMap map, Node at, Named named, Throwable failure) {
        // Reflection resolves a type argument lazily, so an absent optional dependency surfaces here.
        return map.error(at, named.label() + " refers to a class that cannot be loaded (" + failure + ")", failure);
    }
}
