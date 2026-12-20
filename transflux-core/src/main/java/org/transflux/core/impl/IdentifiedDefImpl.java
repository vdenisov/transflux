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

import static org.transflux.core.Preconditions.requireNotBlank;

/**
 * Abstract base for id-bearing definition impls: adds the {@code id} to {@link ConfigurableDefImpl}
 * and a {@code kind} that {@link #defLabel()} names the def by in guard messages.
 */
abstract class IdentifiedDefImpl extends ConfigurableDefImpl {

    private final String id;
    private final String kind;

    /**
     * Constructs the base with the supplied id, kind, and id-label. The id is validated against
     * {@code idLabel} via {@link org.transflux.core.Preconditions#requireNotBlank(String, String)}.
     *
     * @param id the def id; must be non-blank
     * @param kind the human-readable kind name (e.g. {@code "state"}), embedded in
     *             {@link #defLabel()}
     * @param idLabel the label used by the blank-id check, e.g. {@code "State ID"}
     */
    protected IdentifiedDefImpl(String id, String kind, String idLabel) {
        this(id, kind, idLabel, null);
    }

    /**
     * @param id the def id; must be non-blank
     * @param kind the human-readable kind name, embedded in {@link #defLabel()}
     * @param idLabel the label used by the blank-id check
     * @param parent the def this one is declared in, or {@code null} for a root
     */
    protected IdentifiedDefImpl(String id, String kind, String idLabel, ConfigurableDefImpl parent) {
        super(parent);
        requireNotBlank(id, idLabel);
        this.id = id;
        this.kind = kind;
    }

    /**
     * Returns this def's id.
     *
     * @return the id; never {@code null}
     */
    public final String getId() {
        return id;
    }

    @Override
    protected final String defLabel() {
        return kind + " '" + id + "'";
    }

    @Override
    final String pathSegment() {
        return kind + ":" + id;
    }
}
