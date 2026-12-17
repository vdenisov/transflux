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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;
import org.transflux.core.exception.TransfluxValidationException;

/**
 * Reads definitions as files under a root directory, the identifier being a relative path
 * ({@code components/shared.yml}). An identifier that would leave the root - absolute, drive-rooted,
 * or carrying a {@code ..} segment - is refused rather than treated as missing, and so is one that
 * resolves through a symbolic link to a file outside the root. The root itself may be a link.
 * Reports the file's path as its location.
 */
public final class FileSystemDefinitionSource implements DefinitionSource {

    private final Path root;

    /**
     * Creates a source under {@code root}.
     *
     * @param root the directory identifiers are resolved against
     *
     * @throws TransfluxValidationException if {@code root} is {@code null}
     */
    public FileSystemDefinitionSource(Path root) {
        this.root = requireNotNull(root, "root").toAbsolutePath().normalize();
    }

    /**
     * Opens the file the identifier names under the root.
     *
     * @param identifier a path relative to the root
     *
     * @return the file, or empty when nothing exists at that path, it is no regular file, or the
     *         identifier is no path this platform can spell
     *
     * @throws TransfluxValidationException if the identifier is blank, is not a relative path
     *         staying under the root, or resolves through a link to outside it
     * @throws UncheckedIOException if the path cannot be examined - a name too long for the
     *         filesystem included - or the file cannot be read
     */
    @Override
    public Optional<DefinitionResource> open(String identifier) {
        Path relative = toRelativePath(requireNotBlank(identifier, "identifier"));
        if (relative == null) {
            // A name no file can have is no document here, and a composite goes on to its next source.
            Loggers.YAML_SOURCE.debug("File definition not found, identifier={}, reason={}", identifier,
                "not a path on this platform");
            return Optional.empty();
        }
        Path resolved = root.resolve(relative).normalize();
        try {
            BasicFileAttributes attributes = attributesOrNull(resolved);
            if (attributes == null || !attributes.isRegularFile()) {
                Loggers.YAML_SOURCE.debug("File definition not found, identifier={}, path={}, reason={}",
                    identifier, resolved, attributes == null ? "missing" : "not a regular file");
                return Optional.empty();
            }
            // ponytail: checked, then opened - a link swapped in between slips past; the filesystem is the host's
            // trust boundary, and closing the window needs a NOFOLLOW_LINKS open per path element
            Path target = requireWithinRoot(identifier, resolved);
            return Optional.of(new DefinitionResource(identifier, Files.newInputStream(target), target.toString()));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read definition '" + identifier + "' at " + resolved, e);
        }
    }

    /**
     * Reads a path's attributes, telling a path that names nothing from one that cannot be examined.
     *
     * @param target the path
     *
     * @return the attributes, or {@code null} when nothing exists at the path
     *
     * @throws IOException when the path exists, or may exist, but cannot be examined
     */
    private BasicFileAttributes attributesOrNull(Path target) throws IOException {
        try {
            return Files.readAttributes(target, BasicFileAttributes.class);
        } catch (NoSuchFileException e) {
            return null;
        } catch (AccessDeniedException e) {
            throw e;
        } catch (FileSystemException e) {
            // A path through a regular file names nothing; POSIX reports it as ENOTDIR, Windows as missing.
            for (Path ancestor = target.getParent(); ancestor != null && ancestor.startsWith(root);
                 ancestor = ancestor.getParent()) {
                if (Files.isRegularFile(ancestor)) {
                    return null;
                }
            }
            throw e;
        }
    }

    /**
     * Reads an identifier as a path under the root.
     *
     * @param identifier the identifier
     *
     * @return the relative path, or {@code null} when the platform cannot spell the identifier as one
     *
     * @throws TransfluxValidationException if the path is absolute, drive-rooted or has a {@code ..} segment
     */
    private Path toRelativePath(String identifier) {
        Path path;
        try {
            path = root.getFileSystem().getPath(identifier);
        } catch (InvalidPathException e) {
            return null;
        }
        if (path.isAbsolute() || path.getRoot() != null) {
            throw new TransfluxValidationException(
                "Definition identifier '" + identifier + "' must be a path relative to the source root");
        }
        for (Path element : path) {
            if (element.toString().equals("..")) {
                throw new TransfluxValidationException(
                    "Definition identifier '" + identifier + "' must not contain '..' segments");
            }
        }
        return path;
    }

    private Path requireWithinRoot(String identifier, Path resolved) throws IOException {
        Path real = resolved.toRealPath();
        if (!real.startsWith(root.toRealPath())) {
            throw new TransfluxValidationException(
                "Definition identifier '" + identifier + "' resolves through a symbolic link outside the source root");
        }
        return real;
    }
}
