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

import io.yupiik.hop.maven.distribution.ArchivePackager.Format;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.apache.maven.project.MavenProjectHelper;

/** Archive configuration and lifecycle shared by both build goals. */
record Packaging(boolean enabled, List<String> types, File zipFile, boolean attach, String classifier) {
    void build(
            final String description,
            final Log log,
            final MavenProjectHelper helper,
            final MavenProject project,
            final BuildAction action)
            throws MojoExecutionException, IOException {
        final var outputs = outputs();
        action.build(outputs);
        reportAndAttach(outputs, description, log, helper, project);
    }

    private Map<Format, Path> outputs() throws MojoExecutionException {
        if (!enabled) {
            return Map.of();
        }
        final var outputs = new LinkedHashMap<Format, Path>();
        final var zip = zipFile.toPath().toAbsolutePath().normalize();
        if (zip.getFileName() == null) {
            throw new MojoExecutionException("zipFile must name an archive file: " + zip);
        }
        final var name = zip.getFileName().toString();
        final var stem = name.endsWith(".zip") ? name.substring(0, name.length() - 4) : name;
        for (final var type : types == null || types.isEmpty() ? List.of("zip") : types) {
            switch (type.trim()) {
                case "zip" -> outputs.put(Format.ZIP, zip);
                case "tar.gz" -> outputs.put(Format.TAR_GZ, zip.resolveSibling(stem + ".tar.gz"));
                default ->
                    throw new MojoExecutionException(
                            "Unsupported packagingTypes entry '" + type + "'; expected zip or tar.gz");
            }
        }
        return outputs;
    }

    private void reportAndAttach(
            final Map<Format, Path> outputs,
            final String description,
            final Log log,
            final MavenProjectHelper helper,
            final MavenProject project)
            throws MojoExecutionException {
        for (final var output : outputs.entrySet()) {
            final var archive = output.getValue();
            log.info("Packaged the " + description + " into " + archive);
            if (attach) {
                attach(helper, project, output.getKey(), archive);
                log.info("Attached the " + description + " (" + archive + ")");
            }
        }
    }

    private void attach(
            final MavenProjectHelper helper, final MavenProject project, final Format format, final Path archive)
            throws MojoExecutionException {
        try {
            if (classifier != null && !classifier.isBlank()) {
                helper.attachArtifact(project, format.extension(), classifier, archive.toFile());
            } else {
                helper.attachArtifact(project, format.extension(), archive.toFile());
            }
        } catch (final RuntimeException e) {
            throw new MojoExecutionException("Unable to attach the Hop artifact " + archive, e);
        }
    }

    @FunctionalInterface
    interface BuildAction {
        void build(Map<Format, Path> outputs) throws MojoExecutionException, IOException;
    }
}
