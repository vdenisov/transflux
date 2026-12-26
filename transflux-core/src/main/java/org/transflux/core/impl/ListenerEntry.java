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

import org.transflux.core.exception.TransfluxValidationException;

import java.util.List;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

/**
 * One attachment at a listener hook: a listener declared in place, or the id of a registered one.
 * <p>
 * Both shapes share a list so that a hook notifies in declaration order however each of its
 * listeners was written - a reference declared between two listeners declared in place is delivered between
 * them. A reference carries the id alone and resolves at build, so it may name a registration
 * made further down.
 *
 * @param id the listener's id - its own when declared here, the registration's when a reference
 * @param declared the listener declared at this hook, or {@code null} when this is a reference
 * @param <D> the def type of the category this hook belongs to
 */
record ListenerEntry<D>(String id, D declared) {

    ListenerEntry {
        requireNotBlank(id, "Listener ID");
    }

    static <D> ListenerEntry<D> declared(String id, D def) {
        requireNotNull(def, "Listener def");
        return new ListenerEntry<>(id, def);
    }

    static <D> ListenerEntry<D> reference(String id) {
        return new ListenerEntry<>(id, null);
    }

    boolean isReference() {
        return declared == null;
    }

    /**
     * Adds an entry to a hook, which holds one id once: an id names the listener in a WARN, and
     * attaching is not additive.
     *
     * @param hook the hook's entries
     * @param entry the entry to add
     * @param owner names the owner in a rejection by its position, such as {@code transition 't' > step 'a'}
     * @param hookName the hook's DSL method, such as {@code onStart}
     * @param <D> the category's def type
     *
     * @throws TransfluxValidationException if the hook already holds the entry's id, or the entry
     *         declares a listener whose configurer supplied none
     */
    static <D> void attach(List<ListenerEntry<D>> hook, ListenerEntry<D> entry, String owner, String hookName) {
        for (ListenerEntry<D> attached : hook) {
            if (attached.id().equals(entry.id())) {
                throw new TransfluxValidationException(owner + " attaches listener '" + entry.id()
                    + "' more than once at " + hookName + "; attaching is not additive");
            }
        }
        // Here rather than at build: an id declared in place repeats across owners, and only the hook knows which.
        if (entry.declared() instanceof ListenerDefImpl<?> def && !def.hasListener()) {
            throw new TransfluxValidationException(owner + " declares listener '" + entry.id() + "' at "
                + hookName + " without a listener; call using(...) in its configurer");
        }
        hook.add(entry);
    }
}
