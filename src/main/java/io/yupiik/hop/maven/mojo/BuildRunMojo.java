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
import io.yupiik.hop.maven.run.RunBuilder;
import io.yupiik.hop.maven.run.RunLauncher;
import io.yupiik.hop.maven.run.RunOutput;
import io.yupiik.hop.maven.run.RunPluginArchive;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.hop.core.Const;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

/** Assembles a standalone, headless runtime for Apache Hop's command-line runner. */
@Mojo(name = "build-run", requiresProject = true, requiresDependencyResolution = ResolutionScope.RUNTIME)
public class BuildRunMojo extends BaseHopFileMojo {
    /** Bundle root; only files owned by this goal are replaced on rebuild. */
    @Parameter(
            property = "hop.build-run.outputDirectory",
            defaultValue = "${project.build.directory}/hop/run",
            required = true)
    private File outputDirectory;

    /** Hop runtime version; defaults to the Hop version bundled with this Maven plugin. */
    @Parameter(property = "hop.build-run.hopVersion")
    private String hopVersion;

    /** Optional directory copied over the generated contents of {@code conf/}. */
    @Parameter(property = "hop.build-run.configDirectory")
    private File configDirectory;

    /** Selected Hop plugin JAR or ZIP coordinates. Use {@code groupId:artifactId[:extension[:classifier]]:version}. */
    @Parameter
    private List<String> plugins = List.of();

    /** Maven project dependency scopes to import as selected Hop plugins. Empty disables project dependency import. */
    @Parameter(property = "hop.build-run.projectDependencyScopes")
    private List<String> projectDependencyScopes = List.of();

    /** Additional shared JAR coordinates, including supplements for plugin libraries declared as provided. */
    @Parameter
    private List<String> libraries = List.of();

    /** JDBC driver JAR coordinates, with their runtime dependencies. */
    @Parameter
    private List<String> jdbcDrivers = List.of();

    /** Optional pipeline or workflow files to scan for transform and action plugins. Files are not copied. */
    @Parameter
    private List<File> hopFiles = List.of();

    /** Optional Hop project home used to resolve ${PROJECT_HOME} references during plugin inference. */
    @Parameter(property = "hop.build-run.projectHome")
    private File projectHome;

    /**
     * Exclusions on hop-core and hop-engine dependency paths, with dedicated selectors for hop-ui. Accepts artifact ID prefixes,
     * groupId:artifactId, groupId:*, named policies grpc, jetty and jersey, and none to keep all base dependencies.
     * The same rules apply to defaults and custom selectors, including retention for known consumers.
     */
    @Parameter(
            property = "hop.build-run.coreExclusions",
            defaultValue =
                    "grpc,jetty,jersey,batik-,xml-apis-ext,commonmark,commons-vfs2-jackrabbit,maven-,picocli-codegen,rhino,jakarta.xml.ws-api,jediterm-,pty4j,xmlgraphics-commons")
    private List<String> coreExclusions;

    private RunBuilder.Request runRequest(final Path output, final ArtifactResolver resolver)
            throws MojoExecutionException {
        final var version = hopVersion == null || hopVersion.isBlank() ? Const.getHopVersion() : hopVersion.trim();
        final var selectedPlugins = selectedPlugins(resolver);
        return new RunBuilder.Request(
                output,
                version,
                configDirectory == null ? null : configDirectory.toPath(),
                selectedPlugins.coordinates(),
                selectedPlugins.exclusions(),
                Coordinates.parseAll(libraries),
                Coordinates.parseAll(jdbcDrivers),
                filesForInference(),
                transform2ArtifactMapping,
                action2ArtifactMapping,
                projectHome == null ? null : toPath(projectHome, "projectHome"),
                coreExclusions);
    }

    private PluginSelection selectedPlugins(final ArtifactResolver resolver) {
        final var selected = new ArrayList<>(Coordinates.parseAll(plugins));
        final var exclusions = new LinkedHashMap<Coordinates, Set<String>>();
        final var scopes = projectDependencyScopes == null
                ? Set.<String>of()
                : projectDependencyScopes.stream()
                        .filter(scope -> scope != null && !scope.isBlank())
                        .map(String::trim)
                        .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (!scopes.isEmpty() && project != null && project.getDependencies() != null) {
            final var roots = new ArrayList<RootDependency>();
            for (final var dependency : project.getDependencies()) {
                final var scope =
                        dependency.getScope() == null || dependency.getScope().isBlank()
                                ? "compile"
                                : dependency.getScope();
                if (!scopes.contains(scope)) {
                    continue;
                }
                final var type =
                        dependency.getType() == null || dependency.getType().isBlank() ? "jar" : dependency.getType();
                roots.add(new RootDependency(
                        new Coordinates(
                                dependency.getGroupId(),
                                dependency.getArtifactId(),
                                dependency.getVersion(),
                                type,
                                dependency.getClassifier()),
                        dependency.getExclusions().stream()
                                .map(exclusion -> exclusion.getGroupId() + ':' + exclusion.getArtifactId())
                                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new)),
                        scope));
            }
            for (final var root : resolver.collectDependencies(roots, scopes, Set.of())) {
                selected.add(root.coordinates());
                if (!root.exclusions().isEmpty()) {
                    exclusions.merge(root.coordinates(), root.exclusions(), (first, second) -> {
                        final var merged = new LinkedHashSet<String>();
                        merged.addAll(first);
                        merged.addAll(second);
                        return Set.copyOf(merged);
                    });
                }
            }
        }
        return new PluginSelection(List.copyOf(new LinkedHashSet<>(selected)), Map.copyOf(exclusions));
    }

    private record PluginSelection(List<Coordinates> coordinates, Map<Coordinates, Set<String>> exclusions) {}

    List<Path> filesForInference() throws MojoExecutionException {
        final var files = new LinkedHashSet<Path>();
        if (hopFiles != null) {
            for (final var file : hopFiles) {
                files.add(toPath(file, "hopFiles"));
            }
        }
        if (sourceFolder != null
                || (includes != null && !includes.isEmpty())
                || (excludes != null && !excludes.isEmpty())) {
            final var source = toPath(sourceFolder == null ? project.getBasedir() : sourceFolder, "sourceFolder");
            files.addAll(collectDiagramFiles(source));
        }
        return List.copyOf(files);
    }

    private RunBuilder newRunBuilder(final ArtifactResolver resolver) {
        return new RunBuilder(
                resolver, new RunPluginArchive(), new RunLauncher(), new RunOutput(), getLog()::debug, getLog()::warn);
    }

    @Override
    public void execute() throws MojoExecutionException {
        try {
            final var resolver = newResolver();
            final var request = runRequest(outputDirectory.toPath(), resolver);
            newRunBuilder(resolver).build(request);
            getLog().info("Built Hop " + request.hopVersion() + " runtime in " + outputDirectory);
        } catch (final IOException | RuntimeException e) {
            throw new MojoExecutionException("Unable to build Hop runtime: " + e.getMessage(), e);
        }
    }
}
