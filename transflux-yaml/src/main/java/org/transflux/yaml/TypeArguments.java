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

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Checks a class named by a document against the type arguments javac would have checked for a
 * Java host. Only what the class declares is visible: a type argument left as a type variable, a
 * generic class named raw, is not checked here and falls to the framework's runtime checks.
 */
final class TypeArguments {

    /**
     * What one type parameter of the position's interface must resolve to.
     *
     * @param type the expected class
     * @param variance which classes besides {@code type} are accepted
     * @param hint what a refusal appends, naming the fix; {@code null} for nothing
     */
    record Expected(Class<?> type, Variance variance, String hint) {

        /** A supertype of {@code type} is accepted too: an entity argument, a context. */
        static Expected superOf(Class<?> type) {
            return new Expected(type, Variance.SUPER, null);
        }

        /** A subtype of {@code type} is accepted too: what a mapping produces for a callee. */
        static Expected subOf(Class<?> type) {
            return new Expected(type, Variance.SUB, null);
        }

        /** {@code Object}, the context of a registration naming none; a refusal says to name it. */
        static Expected unnamedContext() {
            return new Expected(Object.class, Variance.SUPER,
                "; a class written against a context is registered with 'context:' naming it");
        }
    }

    /** Which classes besides the expected one a type parameter may resolve to. */
    enum Variance { SUPER, SUB }

    private TypeArguments() {
    }

    /**
     * Finds the first type argument that contradicts the position.
     *
     * @param type the class a document named, already known to implement {@code position}
     * @param position the generic interface the position takes
     * @param expected one entry per type parameter of {@code position}, in declaration order;
     *        {@code null} leaves that parameter unchecked, as a wildcard would in Java
     *
     * @return what is wrong, or {@code null} when nothing visible is
     */
    static String mismatch(Class<?> type, Class<?> position, Expected... expected) {
        TypeVariable<?>[] parameters = position.getTypeParameters();
        if (parameters.length != expected.length) {
            throw new IllegalArgumentException(position.getName() + " takes " + parameters.length
                + " type arguments, " + expected.length + " expected");
        }
        Map<TypeVariable<?>, Type> arguments = typeArguments(type, position, Map.of());
        for (int i = 0; i < parameters.length; i++) {
            if (expected[i] == null) {
                continue;
            }
            Class<?> declared = declaredClass(arguments == null ? null : arguments.get(parameters[i]));
            if (declared == null) {
                Loggers.YAML_BINDING.trace("Type argument left to the runtime check, class={}, parameter={}",
                    type.getName(), parameters[i].getName());
                continue;
            }
            Expected want = expected[i];
            boolean fits = switch (want.variance()) {
                case SUPER -> declared.isAssignableFrom(want.type());
                case SUB -> want.type().isAssignableFrom(declared);
            };
            if (!fits) {
                return "class " + type.getName() + " declares " + position.getSimpleName() + "'s "
                    + parameters[i].getName() + " as " + declared.getName() + ", where this position needs "
                    + want.type().getName() + switch (want.variance()) {
                        // Nothing is a supertype of Object, so saying so would only add noise.
                        case SUPER -> want.type() == Object.class ? "" : " or a supertype of it";
                        case SUB -> " or a subtype of it";
                    } + (want.hint() == null ? "" : want.hint());
            }
        }
        return null;
    }

    /**
     * Retypes a def, or a value handed to one, over {@code Object}, checking nothing: the loader
     * learns its entity and context types only at run time, so it drives every def as
     * {@code Object}-typed, and javac still checks which overload each call reaches. What makes
     * the cast safe is elsewhere - every def is built over the one entity type, and a class is
     * checked against its position by {@link #mismatch} when it is instantiated.
     *
     * @param typed the value
     * @param <X> the value's type with its type arguments replaced by {@code Object}
     *
     * @return the value, unchanged
     */
    @SuppressWarnings("unchecked")
    static <X> X overObjects(Object typed) {
        return (X) typed;
    }

    /**
     * Walks {@code current}'s supertypes up to {@code position}, substituting what each level binds.
     *
     * @param current the class, or a parameterized supertype, being walked
     * @param position the generic interface whose type arguments are wanted
     * @param bound what the level below bound {@code current}'s type variables to
     *
     * @return {@code position}'s type parameters mapped to what {@code current} binds them to - a
     *         parameter left unbound is absent - or {@code null} when {@code current} does not reach it
     */
    private static Map<TypeVariable<?>, Type> typeArguments(Type current, Class<?> position,
                                                            Map<TypeVariable<?>, Type> bound) {
        Map<TypeVariable<?>, Type> here = new HashMap<>();
        Class<?> raw;
        if (current instanceof ParameterizedType parameterized) {
            raw = (Class<?>) parameterized.getRawType();
            TypeVariable<?>[] variables = raw.getTypeParameters();
            Type[] arguments = parameterized.getActualTypeArguments();
            for (int i = 0; i < variables.length; i++) {
                Type argument = arguments[i];
                here.put(variables[i], argument instanceof TypeVariable<?> variable && bound.containsKey(variable)
                    ? bound.get(variable) : argument);
            }
        } else if (current instanceof Class<?> type) {
            raw = type;
        } else {
            return null;
        }
        if (raw == position) {
            return here;
        }
        if (!position.isAssignableFrom(raw)) {
            return null;
        }
        List<Type> supertypes = new ArrayList<>(List.of(raw.getGenericInterfaces()));
        if (raw.getGenericSuperclass() != null) {
            supertypes.add(raw.getGenericSuperclass());
        }
        for (Type supertype : supertypes) {
            Map<TypeVariable<?>, Type> found = typeArguments(supertype, position, here);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Class<?> declaredClass(Type argument) {
        if (argument instanceof Class<?> declared) {
            return declared;
        }
        if (argument instanceof ParameterizedType parameterized) {
            return (Class<?>) parameterized.getRawType();
        }
        return null;
    }
}
