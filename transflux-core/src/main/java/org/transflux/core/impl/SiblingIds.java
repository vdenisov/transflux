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

import java.util.HashSet;
import java.util.Set;

/**
 * The action ids that share one parent path, which is what names an action declared in place. One
 * instance serves every member list reporting under that parent: an operation's, all the branches
 * of one choice, and a transition's body together with its async actions.
 */
final class SiblingIds {

    private final String parentLabel;
    private final Set<String> declared = new HashSet<>();
    private final Set<String> referenced = new HashSet<>();

    /**
     * @param parentLabel names the parent in a rejection, such as {@code choice 'route'}
     */
    SiblingIds(String parentLabel) {
        this.parentLabel = parentLabel;
    }

    /**
     * Claims an id declared in place.
     *
     * @param id the id
     * @param kind the declaring form, capitalised as it leads the message
     *
     * @throws TransfluxValidationException if the id is already declared or run under this parent
     */
    void declare(String id, String kind) {
        if (referenced.contains(id)) {
            throw bothForms(id);
        }
        if (!declared.add(id)) {
            throw new TransfluxValidationException(kind + " id '" + id + "' is already declared in place in "
                + parentLabel + "; an action declared in place is named by its path, so its id is unique"
                + " among the actions under its parent - give one of them another id");
        }
    }

    /**
     * Records an id a {@code run} names.
     *
     * @param id the id
     *
     * @throws TransfluxValidationException if an action under this parent is declared in place with it
     */
    void reference(String id) {
        if (declared.contains(id)) {
            throw bothForms(id);
        }
        referenced.add(id);
    }

    private TransfluxValidationException bothForms(String id) {
        return new TransfluxValidationException(parentLabel + " runs '" + id
            + "' by reference and declares an action '" + id + "' in place; both would report the same path,"
            + " so give the one declared in place another id");
    }
}
