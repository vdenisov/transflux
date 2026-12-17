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

package org.transflux.yaml.source;

import static org.transflux.core.Preconditions.requireNotBlank;
import static org.transflux.core.Preconditions.requireNotNull;

import java.util.List;
import java.util.Optional;
import org.transflux.core.exception.TransfluxValidationException;

/**
 * An ordered list of sources, each asked for the identifier as given; the first to find the document
 * wins.
 *
 * <p>The order is a trust decision: an earlier source shadows a later one, so a writable directory
 * listed ahead of the classpath overrides what the application ships.
 */
public final class CompositeDefinitionSource implements DefinitionSource {

    private final List<DefinitionSource> sources;

    private CompositeDefinitionSource(List<DefinitionSource> sources) {
        this.sources = sources;
    }

    /**
     * Combines sources in the order they are asked.
     *
     * @param sources the sources, in the order they are asked
     *
     * @return the combined source
     *
     * @throws TransfluxValidationException if no source is given, or one is {@code null}
     */
    public static CompositeDefinitionSource of(DefinitionSource... sources) {
        if (requireNotNull(sources, "sources").length == 0) {
            throw new TransfluxValidationException("A composite definition source needs at least one source");
        }
        for (DefinitionSource source : sources) {
            requireNotNull(source, "source");
        }
        return new CompositeDefinitionSource(List.of(sources));
    }

    /**
     * Opens the identifier through each source in turn. A source that throws ends the search, since a
     * failure is not a miss.
     *
     * @param identifier the identifier
     *
     * @return the first resource found, with the answering source's location
     *
     * @throws TransfluxValidationException if {@code identifier} is blank
     */
    @Override
    public Optional<DefinitionResource> open(String identifier) {
        requireNotBlank(identifier, "identifier");
        for (DefinitionSource source : sources) {
            Optional<DefinitionResource> resource = source.open(identifier);
            if (resource.isPresent()) {
                Loggers.YAML_SOURCE.debug("Definition found, identifier={}, location={}", identifier,
                    resource.get().location());
                return resource;
            }
        }
        Loggers.YAML_SOURCE.debug("Definition not found in any source, identifier={}", identifier);
        return Optional.empty();
    }
}
