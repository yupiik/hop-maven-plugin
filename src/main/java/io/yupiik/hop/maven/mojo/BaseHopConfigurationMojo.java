/*
 * Copyright (c) 2026 - present - Yupiik SAS - https://www.yupiik.com
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *  https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package io.yupiik.hop.maven.mojo;

import io.yupiik.hop.maven.resolve.ArtifactResolver;
import io.yupiik.hop.maven.resolve.ArtifactResolver.RootDependency;
import io.yupiik.hop.maven.resolve.Coordinates;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.inject.Inject;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;

/** Maven project and artifact resolution shared by Hop goals. */
public abstract class BaseHopConfigurationMojo extends AbstractMojo {
    /**
     * The current Maven project (used to resolve defaults and provide the build output directory).
     */
    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    protected MavenProject project;

    /**
     * The repository system session configured by Maven.
     */
    @Parameter(defaultValue = "${repositorySystemSession}", readonly = true)
    protected RepositorySystemSession repositorySystemSession;

    /**
     * The resolver entry point, injected by Maven.
     */
    @Inject
    protected RepositorySystem repositorySystem;

    protected ArtifactResolver newResolver() {
        return new ArtifactResolver(
                repositorySystem,
                repositorySystemSession,
                project == null ? null : project.getRemoteProjectRepositories());
    }

    protected static String effectiveVersion(final String configuredVersion, final Supplier<String> fallback) {
        return configuredVersion == null || configuredVersion.isBlank() ? fallback.get() : configuredVersion.trim();
    }

    protected Map<Coordinates, Set<String>> selectProjectPlugins(
            final ArtifactResolver resolver, final List<String> dependencyScopes) {
        if (dependencyScopes == null || dependencyScopes.isEmpty() || project == null) {
            return Map.of();
        }
        final var scopes = dependencyScopes.stream()
                .filter(scope -> scope != null && !scope.isBlank())
                .map(String::trim)
                .collect(Collectors.toSet());
        if (scopes.isEmpty() || project.getDependencies() == null) {
            return Map.of();
        }
        final var roots = new ArrayList<RootDependency>();
        for (final var dependency : project.getDependencies()) {
            final var scope =
                    dependency.getScope() == null || dependency.getScope().isBlank()
                            ? "compile"
                            : dependency.getScope();
            if (!scopes.contains(scope)) {
                continue;
            }
            roots.add(new RootDependency(
                    new Coordinates(
                            dependency.getGroupId(),
                            dependency.getArtifactId(),
                            dependency.getVersion(),
                            dependency.getType(),
                            dependency.getClassifier()),
                    dependency.getExclusions().stream()
                            .map(exclusion -> exclusion.getGroupId() + ':' + exclusion.getArtifactId())
                            .collect(Collectors.toSet()),
                    scope));
        }
        final var selected = new LinkedHashMap<Coordinates, Set<String>>();
        for (final var root : resolver.collectDependencies(roots, scopes, Set.of())) {
            // Use the same representation as explicit plugin coordinates (notably a null classifier).
            final var coordinates = Coordinates.of(root.coordinates().coordinates());
            selected.merge(coordinates, root.exclusions(), (first, second) -> {
                final var merged = new LinkedHashSet<>(first);
                merged.addAll(second);
                return Set.copyOf(merged);
            });
        }
        return Collections.unmodifiableMap(selected);
    }

    protected Path toPath(final File file, final String name) throws MojoExecutionException {
        if (file == null) {
            throw new MojoExecutionException("Parameter '" + name + "' must be set");
        }
        return file.toPath().toAbsolutePath().normalize();
    }
}
