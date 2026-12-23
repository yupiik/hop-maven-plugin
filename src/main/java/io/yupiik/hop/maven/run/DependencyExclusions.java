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
package io.yupiik.hop.maven.run;

import io.yupiik.hop.maven.resolve.ArtifactResolver;
import io.yupiik.hop.maven.resolve.Coordinates;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Plans shared runtime dependencies: exclusions scoped to Hop roots and plugin-provided additions. */
final class DependencyExclusions {
    private static final String HOP = "org.apache.hop";
    private static final Pattern SELECTOR_PATTERN = Pattern.compile("[A-Za-z0-9_.-]+(?::(?:[A-Za-z0-9_.-]+|\\*))?");
    private static final Set<String> ARROW_PROVIDED_GRPC = Set.of(
            "io.grpc:grpc-api",
            "io.grpc:grpc-core",
            "io.grpc:grpc-netty",
            "io.grpc:grpc-protobuf",
            "io.grpc:grpc-stub");
    private static final Set<String> JSON_PROVIDED = Set.of("com.jayway.jsonpath:json-path", "net.minidev:json-smart");
    // These older plugin POMs exclude gRPC from their own dependencies and rely on lib/core.
    private static final Set<String> BASE_GRPC_CONSUMERS =
            Set.of("hop-tech-arrow", "hop-tech-google", "hop-engines-beam", "hop-engine-beam");
    // Spark's assembly expects Jersey from the base, and Google can use a Jetty HTTP callback.
    private static final Set<String> SERVER_LIBRARY_CONSUMERS =
            Set.of("hop-engines-spark", "hop-engine-spark", "hop-engines-beam", "hop-engine-beam", "hop-tech-google");
    private static final Set<String> JETTY = Set.of(
            "org.eclipse.jetty:jetty-security",
            "org.eclipse.jetty:jetty-server",
            "org.eclipse.jetty:jetty-xml",
            "org.eclipse.jetty.ee11:*");
    private static final Set<String> JERSEY = Set.of(
            "org.glassfish.jersey.core:*",
            "org.glassfish.jersey.containers:*",
            "org.glassfish.jersey.inject:*",
            "org.glassfish.jersey.media:*");

    Plan plan(
            final ArtifactResolver resolver,
            final RunBuilder.Request request,
            final List<Coordinates> roots,
            final List<Coordinates> plugins,
            final List<HopDiagramScanner.Diagram> diagrams) {
        final var sharedRoots = new LinkedHashSet<>(roots);
        // hop-ui belongs on the shared classpath even when configured as a plugin.
        plugins.stream().filter(DependencyExclusions::isHopUi).forEach(sharedRoots::add);
        final var exclusions =
                new LinkedHashMap<>(byRoot(request.coreExclusions(), List.copyOf(sharedRoots), plugins, diagrams));
        for (final var plugin : plugins) {
            if (isHopUi(plugin) && request.pluginExclusions().containsKey(plugin)) {
                final var cuts = new LinkedHashSet<>(exclusions.getOrDefault(plugin, Set.of()));
                cuts.addAll(request.pluginExclusions().get(plugin));
                exclusions.put(plugin, cuts);
            }
            final var provided = providedArtifacts(plugin);
            if (!provided.isEmpty()) {
                sharedRoots.addAll(resolver.providedDependencies(plugin, provided));
            }
        }
        if (hasPlugin(plugins, RunPluginResolver.PROJECTS)
                && sharedRoots.stream().noneMatch(DependencyExclusions::isHopUi)
                && RunPluginResolver.projectsNeedUi(request.hopVersion())) {
            // Projects links HopNamespace and plugin discovery links SWT, even headless.
            final var ui = new Coordinates(HOP, "hop-ui", request.hopVersion(), "jar", null);
            sharedRoots.add(ui);
            exclusions.put(ui, Set.of("*:*"));
            for (final var swt : resolver.directRuntimeDependencies(ui, "org.eclipse.platform", "org.eclipse.swt.")) {
                if (sharedRoots.stream()
                        .noneMatch(root -> root.groupId().equals(swt.groupId())
                                && root.artifactId().equals(swt.artifactId()))) {
                    sharedRoots.add(swt);
                    exclusions.put(swt, Set.of("*:*"));
                }
            }
        }
        return new Plan(List.copyOf(sharedRoots), exclusions);
    }

    static boolean isHopUi(final Coordinates coordinates) {
        return HOP.equals(coordinates.groupId())
                && "hop-ui".equals(coordinates.artifactId())
                && (coordinates.type() == null || "jar".equals(coordinates.type()));
    }

    // Plugin ZIPs already contain these provided dependencies in lib/core.
    Set<String> providedArtifacts(final Coordinates plugin) {
        if (!HOP.equals(plugin.groupId()) || (plugin.type() != null && !"jar".equals(plugin.type()))) {
            return Set.of();
        }
        return switch (plugin.artifactId()) {
            case "hop-tech-arrow" -> ARROW_PROVIDED_GRPC;
            case "hop-transform-json" -> JSON_PROVIDED;
            default -> Set.of();
        };
    }

    Map<Coordinates, Set<String>> byRoot(
            final List<String> configured,
            final List<Coordinates> roots,
            final List<Coordinates> plugins,
            final List<HopDiagramScanner.Diagram> diagrams) {
        if (configured == null || configured.isEmpty()) {
            return Map.of();
        }
        final var selectors = configured.stream().map(String::trim).toList();
        if (selectors.equals(List.of("none"))) {
            return Map.of();
        }
        final var preserveServerLibraries = hasPlugin(plugins, SERVER_LIBRARY_CONSUMERS);
        final var documentation = hasPlugin(plugins, "hop-misc-documentation")
                || uses(diagrams, HopDiagramScanner.Kind.WORKFLOW, "DOCUMENTATION");
        // These plugins also render or parse Markdown using the engine's shared dependency.
        final var markdown = documentation || hasPlugin(plugins, "hop-transform-textfile", "hop-tech-ai");
        final var javascript = hasPlugin(plugins, "hop-transform-javascript", "hop-action-eval")
                || uses(diagrams, HopDiagramScanner.Kind.PIPELINE, "ScriptValueMod")
                || uses(diagrams, HopDiagramScanner.Kind.WORKFLOW, "EVAL");
        final var webdav = hasPlugin(plugins, "hop-tech-webdav");
        final var exclusions = new LinkedHashSet<String>();
        final var uiExclusions = new LinkedHashSet<String>();
        for (final var selector : selectors) {
            switch (selector) {
                case "grpc" -> {
                    if (!hasPlugin(plugins, BASE_GRPC_CONSUMERS)) {
                        exclusions.add("io.grpc:*");
                    }
                }
                case "jetty" -> {
                    if (!preserveServerLibraries) {
                        exclusions.addAll(JETTY);
                    }
                }
                case "jersey" -> {
                    if (!preserveServerLibraries) {
                        exclusions.addAll(JERSEY);
                    }
                }
                case "batik-", "xml-apis-ext" -> {
                    if (!documentation) {
                        exclusions.add(selector);
                    }
                }
                case "xmlgraphics-commons" -> {
                    if (!documentation) {
                        uiExclusions.add(selector);
                    }
                }
                case "jediterm-", "pty4j" -> uiExclusions.add(selector);
                case "commonmark" -> {
                    if (!markdown) {
                        exclusions.add(selector);
                    }
                }
                case "rhino" -> {
                    if (!javascript) {
                        exclusions.add(selector);
                    }
                }
                case "commons-vfs2-jackrabbit" -> {
                    if (!webdav) {
                        exclusions.add(selector);
                    }
                }
                default -> {
                    if (!SELECTOR_PATTERN.matcher(selector).matches()) {
                        throw new IllegalArgumentException("Invalid coreExclusions entry: " + selector
                                + " (expected an artifact ID prefix, groupId:artifactId or groupId:*)");
                    }
                    exclusions.add(selector);
                }
            }
        }
        final var result = new LinkedHashMap<Coordinates, Set<String>>();
        for (final var root : roots) {
            if (!HOP.equals(root.groupId())) {
                continue;
            }
            final Set<String> cuts =
                    switch (root.artifactId()) {
                        case "hop-core", "hop-engine" -> exclusions;
                        case "hop-ui" -> uiExclusions;
                        default -> Set.of();
                    };
            if (!cuts.isEmpty()) {
                result.put(root, Set.copyOf(cuts));
            }
        }
        return result;
    }

    record Plan(List<Coordinates> roots, Map<Coordinates, Set<String>> exclusions) {}

    private static boolean hasPlugin(final List<Coordinates> plugins, final String... artifactIds) {
        return hasPlugin(plugins, Set.of(artifactIds));
    }

    private static boolean hasPlugin(final List<Coordinates> plugins, final Set<String> artifactIds) {
        return plugins.stream()
                .anyMatch(plugin -> HOP.equals(plugin.groupId()) && artifactIds.contains(plugin.artifactId()));
    }

    private static boolean uses(
            final List<HopDiagramScanner.Diagram> diagrams, final HopDiagramScanner.Kind kind, final String pluginId) {
        return diagrams.stream()
                .filter(diagram -> diagram.kind() == kind)
                .flatMap(diagram -> diagram.pluginIds().stream())
                .anyMatch(pluginId::equalsIgnoreCase);
    }
}
