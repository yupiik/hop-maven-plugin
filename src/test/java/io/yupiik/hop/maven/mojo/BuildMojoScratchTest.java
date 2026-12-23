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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.yupiik.hop.maven.mojo.configuration.DistributionOverride;
import io.yupiik.hop.maven.mojo.configuration.OverrideDependency;
import io.yupiik.hop.maven.resolve.ArtifactResolver;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.maven.model.Build;
import org.apache.maven.model.Dependency;
import org.apache.maven.model.Exclusion;
import org.apache.maven.model.Model;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.apache.maven.project.MavenProjectHelper;
import org.apache.maven.repository.internal.MavenRepositorySystemUtils;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.connector.basic.BasicRepositoryConnectorFactory;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.spi.connector.RepositoryConnectorFactory;
import org.eclipse.aether.spi.connector.transport.TransporterFactory;
import org.eclipse.aether.transport.file.FileTransporterFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildMojoScratchTest {

    private static final String GROUP = "org.apache.hop";
    private static final String VERSION = "1.0.0";

    @TempDir
    Path tmp;

    @Test
    void scratchBuildsOnlyTheCustomContentWithoutAnyBase() throws Exception {
        final var repoDir = tmp.resolve("repo");
        buildPluginJar(repoDir, "hop-transform-custom");
        buildPluginJar(repoDir, "hop-driver-custom");

        final var system = newSystem();
        final var session = MavenRepositorySystemUtils.newSession();
        session.setLocalRepositoryManager(
                system.newLocalRepositoryManager(session, new LocalRepository(repoDir.toFile())));
        final var remote =
                new RemoteRepository.Builder("local", "default", repoDir.toUri().toString()).build();
        final var resolver = new ArtifactResolver(system, session, List.of(remote));

        // the custom application content (config) the distribution will layer
        final var baseDir = tmp.resolve("src/main/hop/distribution");
        Files.createDirectories(baseDir.resolve("config/projects/sample"));
        Files.writeString(
                baseDir.resolve("config/projects/sample/project-config.json"),
                "{\"name\":\"sample\"}",
                StandardCharsets.UTF_8);

        // a minimal project so workdirPath()/defaults resolve
        final var model = new Model();
        model.setGroupId("io.yupiik.example");
        model.setArtifactId("sample");
        model.setVersion("1.0.0");
        final var build = new Build();
        build.setDirectory(tmp.resolve("target").toString());
        model.setBuild(build);
        final var project = new MavenProject(model);

        final var hop = tmp.resolve("target/hop-build/hop");
        final var hopFolder = new java.io.File(hop.toString());

        final var mojo = new BuildMojo() {
            @java.lang.Override
            protected ArtifactResolver newResolver() {
                return resolver;
            }
        };
        mojo.project = project;
        mojo.hopFolder = hopFolder;
        mojo.baseDirectory = baseDir.toFile();
        mojo.versionUrl = "scratch";
        mojo.drivers = List.of(GROUP + ":hop-driver-custom:" + VERSION);
        mojo.transforms = List.of(GROUP + ":hop-transform-custom:" + VERSION);
        final var override = new DistributionOverride();
        override.path = "lib/override.jar";
        override.dependency = new OverrideDependency();
        override.dependency.groupId = GROUP;
        override.dependency.artifactId = "hop-driver-custom";
        override.dependency.version = VERSION;
        override.dependency.classifier = " ";
        mojo.overrides = List.of(new DistributionOverride(), override);

        final var assembled = mojo.assembleDistribution();

        assertNotNull(assembled, "assembleDistribution must return the hop root");
        // the base distribution folder is created
        assertTrue(Files.isDirectory(hop), "hop/ must exist");
        // custom content present
        assertTrue(
                Files.isRegularFile(hop.resolve("lib/jdbc/hop-driver-custom-" + VERSION + ".jar")),
                "custom jdbc driver -> lib/jdbc");
        assertEquals(
                -1,
                Files.mismatch(
                        hop.resolve("lib/jdbc/hop-driver-custom-" + VERSION + ".jar"), hop.resolve("lib/override.jar")),
                "an override with no type or classifier resolves the unclassified JAR");
        assertTrue(
                Files.isRegularFile(hop.resolve(
                        "plugins/transforms/hop-transform-custom/hop-transform-custom-" + VERSION + ".jar")),
                "custom transform -> plugins/transforms");
        assertTrue(
                Files.isRegularFile(hop.resolve("config/projects/sample/project-config.json")),
                "baseDirectory config merged");
        // NO base distribution content was produced
        assertFalse(Files.exists(hop.resolve("hop-run.sh")), "no base launcher must exist in scratch mode");
        assertFalse(Files.isDirectory(hop.resolve("lib/core")), "no base lib/core must exist in scratch mode");
        assertFalse(Files.isDirectory(hop.resolve("licenses")), "no base licenses must exist in scratch mode");

        Files.writeString(baseDir.resolve("hop-run.sh"), "#!/bin/sh\nexit 0\n");
        final var zip = tmp.resolve("archives/distribution.zip");
        final var tar = zip.resolveSibling("distribution.tar.gz");
        final var attachments = new ArrayList<List<Object>>();
        mojo.projectHelper = recordingProjectHelper(attachments);
        mojo.zipFile = zip.toFile();
        mojo.packageDistribution = true;
        mojo.attach = true;
        mojo.packagingTypes = List.of("tar.gz");
        mojo.execute();
        assertFalse(Files.exists(zip), "tar.gz-only builds must not write a ZIP");
        assertEquals(0111, tarModes(tar).get("hop/hop-run.sh") & 0111);
        assertTrue(tarModes(tar).containsKey("hop/config/projects/sample/project-config.json"));
        assertEquals(List.of(List.of(project, "tar.gz", tar.toFile())), attachments);
        mojo.packagingTypes = List.of("zip", "tgz");
        assertTrue(assertThrows(MojoExecutionException.class, mojo::execute)
                .getMessage()
                .contains("'tgz'"));
        assertFalse(Files.exists(zip), "invalid formats must fail before producing any archives");
    }

    @Test
    void importsSelectedProjectPluginsAndKeepsPomExclusions() throws Exception {
        final var repoDir = tmp.resolve("repo");
        final var direct = "hop-transform-direct";
        final var catalogued = "hop-transform-catalogued";
        buildPluginJar(repoDir, direct);
        buildPluginJar(repoDir, catalogued, "kept", "excluded");
        buildPluginJar(repoDir, "kept");
        buildPluginJar(repoDir, "excluded");
        writePom(repoDir, "catalogue", "pom", catalogued);

        final var catalog = projectDependency("catalogue", "pom", "runtime");
        final var exclusion = new Exclusion();
        exclusion.setGroupId(GROUP);
        exclusion.setArtifactId("excluded");
        catalog.addExclusion(exclusion);
        final var model = new Model();
        model.addDependency(projectDependency(direct, "jar", null));
        model.addDependency(catalog);
        model.addDependency(projectDependency("not-in-repository", "jar", "test"));
        final var resolver = newResolver(repoDir);
        final var mojo = new BuildMojo() {
            @java.lang.Override
            protected ArtifactResolver newResolver() {
                return resolver;
            }
        };
        mojo.project = new MavenProject(model);
        mojo.workdir = tmp.toFile();
        mojo.versionUrl = "scratch";
        mojo.hopFolder = tmp.resolve("without-imports").toFile();
        assertFalse(Files.exists(mojo.assembleDistribution().resolve("plugins")), "imports must be opt-in");

        mojo.hopFolder = tmp.resolve("with-imports").toFile();
        mojo.projectDependencyScopes = List.of("compile", "runtime");
        mojo.plugins = List.of(GROUP + ':' + catalogued + ':' + VERSION + "?output=custom/plugin.jar");
        final var hop = mojo.assembleDistribution();
        assertTrue(Files.isRegularFile(
                hop.resolve("plugins/transforms/" + direct + '/' + direct + '-' + VERSION + ".jar")));
        assertTrue(Files.isRegularFile(hop.resolve("custom/plugin.jar")));
        assertTrue(Files.isRegularFile(hop.resolve("custom/lib/kept-" + VERSION + ".jar")));
        assertFalse(Files.exists(hop.resolve("custom/lib/excluded-" + VERSION + ".jar")));
        assertFalse(Files.exists(hop.resolve("plugins/transforms/" + catalogued)), "do not install the plugin twice");
    }

    private static Dependency projectDependency(final String artifactId, final String type, final String scope) {
        final var dependency = new Dependency();
        dependency.setGroupId(GROUP);
        dependency.setArtifactId(artifactId);
        dependency.setVersion(VERSION);
        dependency.setType(type);
        dependency.setScope(scope);
        return dependency;
    }

    @Test
    void packagesProjectsWithoutUiOrSwtAfterHop220() throws Exception {
        final var version = "2.21.0";
        final var repo = tmp.resolve("repo");
        final var group = repo.resolve("org/apache/hop");
        for (final var module : List.of("hop-core", "hop-engine", "hop-misc-projects")) {
            final var directory = Files.createDirectories(group.resolve(module).resolve(version));
            final var projects = "hop-misc-projects".equals(module);
            final var artifact = directory.resolve(module + "-" + version + (projects ? ".zip" : ".jar"));
            try (final var out = new ZipOutputStream(Files.newOutputStream(artifact))) {
                out.putNextEntry(new ZipEntry(projects ? "plugins/misc/projects/marker.txt" : "content.txt"));
                out.closeEntry();
            }
        }
        final var resolver = newResolver(repo);
        final var mojo = new BuildRunMojo() {
            @Override
            protected ArtifactResolver newResolver() {
                return resolver;
            }
        };
        mojo.project = new MavenProject(new Model());
        final var output = tmp.resolve("runner");
        setRunnerParameter(mojo, "outputDirectory", output.toFile());
        setRunnerParameter(mojo, "hopVersion", version);
        mojo.execute();

        assertTrue(Files.isRegularFile(output.resolve("lib/plugins/misc/projects/marker.txt")));
        try (final var tree = Files.walk(output)) {
            assertFalse(tree.map(path -> path.getFileName().toString())
                    .anyMatch(name -> name.startsWith("hop-ui") || name.contains("swt")));
        }
    }

    @Test
    void packagesAndAttachesTheRunnerOnlyWhenEnabled() throws Exception {
        final var repoDir = tmp.resolve("repo");
        buildPluginJar(repoDir, "hop-core");
        buildPluginJar(repoDir, "hop-engine");
        final var resolver = newResolver(repoDir);
        final var mojo = new BuildRunMojo() {
            @Override
            protected ArtifactResolver newResolver() {
                return resolver;
            }
        };
        mojo.project = new MavenProject(new Model());
        final var output = Files.createDirectories(tmp.resolve("runner"));
        final var zip = tmp.resolve("archives/runner.zip");
        final var tar = zip.resolveSibling("runner.tar.gz");
        final var foreign = Files.writeString(output.resolve("local-notes.txt"), "not part of the runner");
        final var attachments = new ArrayList<List<Object>>();
        setRunnerParameter(mojo, "projectHelper", recordingProjectHelper(attachments));
        setRunnerParameter(mojo, "outputDirectory", output.toFile());
        setRunnerParameter(mojo, "hopVersion", " " + VERSION + " ");
        setRunnerParameter(mojo, "zipFile", zip.toFile());
        setRunnerParameter(mojo, "classifier", "headless");
        setRunnerParameter(mojo, "attach", true);

        mojo.execute();
        final var launcher = output.resolve("bin/launch.sh");
        assertTrue(Files.isRegularFile(launcher));
        if (Files.getFileStore(launcher).supportsFileAttributeView("posix")) {
            assertTrue(Files.isExecutable(launcher));
        }
        assertFalse(Files.exists(zip));
        assertFalse(Files.exists(tar));
        assertTrue(attachments.isEmpty());

        setRunnerParameter(mojo, "packageDistribution", true);
        setRunnerParameter(mojo, "attach", false);
        mojo.execute();
        try (final var archive = ZipFile.builder().setPath(zip).get()) {
            assertEquals(0111, archive.getEntry("bin/launch.sh").getUnixMode() & 0111);
            assertNotNull(archive.getEntry("conf/hop-config.json"));
            assertNotNull(archive.getEntry("lib/core/hop-engine-" + VERSION + ".jar"));
            assertFalse(archive.stream().anyMatch(entry -> entry.getName().endsWith("local-notes.txt")));
        }
        assertFalse(Files.exists(tar), "ZIP is the only default format");
        assertTrue(Files.exists(foreign));
        assertTrue(attachments.isEmpty());

        setRunnerParameter(mojo, "attach", true);
        setRunnerParameter(mojo, "packagingTypes", List.of("zip", "tar.gz", "zip"));
        mojo.execute();
        final var modes = tarModes(tar);
        assertEquals(0111, modes.get("bin/launch.sh") & 0111);
        assertTrue(modes.containsKey("conf/hop-config.json"));
        assertTrue(modes.containsKey("lib/core/hop-engine-" + VERSION + ".jar"));
        assertFalse(modes.containsKey("local-notes.txt"));
        assertEquals(
                List.of(
                        List.of(mojo.project, "zip", "headless", zip.toFile()),
                        List.of(mojo.project, "tar.gz", "headless", tar.toFile())),
                attachments);
    }

    private static MavenProjectHelper recordingProjectHelper(final List<List<Object>> attachments) {
        return (MavenProjectHelper) Proxy.newProxyInstance(
                MavenProjectHelper.class.getClassLoader(),
                new Class<?>[] {MavenProjectHelper.class},
                (proxy, method, args) -> {
                    assertEquals("attachArtifact", method.getName());
                    attachments.add(List.of(args));
                    return null;
                });
    }

    private static Map<String, Integer> tarModes(final Path path) throws Exception {
        final var modes = new HashMap<String, Integer>();
        try (final var file = Files.newInputStream(path);
                final var gzip = new GZIPInputStream(file);
                final var archive = new TarArchiveInputStream(gzip)) {
            for (var entry = archive.getNextEntry(); entry != null; entry = archive.getNextEntry()) {
                modes.put(entry.getName(), entry.getMode());
            }
        }
        return modes;
    }

    private static void setRunnerParameter(final BuildRunMojo mojo, final String name, final Object value)
            throws ReflectiveOperationException {
        final var field = BaseHopRunnerMojo.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(mojo, value);
    }

    @Test
    void isScratchRecognizesTheSentinelAndBlankValues() {
        final var mojo = new BuildMojo();
        assertTrue(mojo.isScratch(), "null versionUrl must be scratch");
        mojo.versionUrl = "   ";
        assertTrue(mojo.isScratch(), "blank versionUrl must be scratch");
        mojo.versionUrl = "SCRATCH";
        assertTrue(mojo.isScratch(), "'SCRATCH' must be scratch (case-insensitive)");
        mojo.versionUrl = "https://downloads.apache.org/hop/${hop.version}/apache-hop-client-${hop.version}.zip";
        assertFalse(mojo.isScratch(), "a URL must not be scratch");
        mojo.versionUrl = "io.yupiik:distribution:1.0.0";
        assertFalse(mojo.isScratch(), "a Maven coordinate must not be scratch");
    }

    @Test
    void runFamilyScratchWarnsSkipsUnzipAndFakesTheDistribution() throws Exception {
        final var repoDir = tmp.resolve("repo");
        buildPluginJar(repoDir, "hop-transform-custom");

        final var system = newSystem();
        final var session = MavenRepositorySystemUtils.newSession();
        session.setLocalRepositoryManager(
                system.newLocalRepositoryManager(session, new LocalRepository(repoDir.toFile())));
        final var remote =
                new RemoteRepository.Builder("local", "default", repoDir.toUri().toString()).build();
        final var resolver = new ArtifactResolver(system, session, List.of(remote));

        // the user "fakes" a tiny distribution: a launcher + some config via baseDirectory
        final var baseDir = tmp.resolve("src/main/hop/distribution");
        Files.createDirectories(baseDir.resolve("config"));
        Files.writeString(baseDir.resolve("config/hop-config.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(baseDir.resolve("hop-run.sh"), "#!/bin/sh\necho fake-hop\n", StandardCharsets.UTF_8);

        final var model = new Model();
        model.setGroupId("io.yupiik.example");
        model.setArtifactId("sample");
        model.setVersion("1.0.0");
        final var build = new Build();
        build.setDirectory(tmp.resolve("target").toString());
        model.setBuild(build);

        final var mojo = new BaseDistributionExecuteCommand() {
            @java.lang.Override
            protected String scriptBaseName() {
                return "hop-run";
            }

            @java.lang.Override
            protected ArtifactResolver newResolver() {
                return resolver;
            }
        };
        mojo.project = new MavenProject(model);
        mojo.versionUrl = "scratch";
        mojo.baseDirectory = baseDir.toFile();
        mojo.transforms = List.of(GROUP + ":hop-transform-custom:" + VERSION);
        mojo.waitFor = true;
        mojo.failOnError = true;
        final var logLines = new ArrayList<String>();
        mojo.setLog(capturingLog(logLines));

        // must not throw: scratch is handled with a warning, the enrichment builds the fake distro
        // and the provided hop-run.sh (made executable) is run.
        mojo.execute();

        final var exploded = tmp.resolve("target/hop/run/exploded");
        assertTrue(
                logLines.stream().anyMatch(line -> line.contains("[hop] fake-hop")),
                "the launcher output must be captured through the Maven log, got: " + logLines);
        assertTrue(Files.isRegularFile(exploded.resolve("hop-run.sh")), "fake hop-run.sh must exist");
        assertTrue(exploded.resolve("hop-run.sh").toFile().canExecute(), "fake hop-run.sh must be executable");
        assertTrue(Files.isRegularFile(exploded.resolve("config/hop-config.json")), "baseDirectory config merged");
        assertTrue(
                Files.isRegularFile(exploded.resolve(
                        "plugins/transforms/hop-transform-custom/hop-transform-custom-" + VERSION + ".jar")),
                "custom transform installed by the enrichment");
    }

    @Test
    void guiRegistersTheDefaultProjectHomeAndActivatesItWithJArgument() throws Exception {
        final var projectDir = tmp.resolve("project");
        final var repositories = projectDir.resolve("src/main/repositories");
        Files.createDirectories(repositories.resolve("metadata"));
        Files.writeString(repositories.resolve("project-config.json"), """
                {
                  "name": "DEMO_INVENTORY",
                  "metadataBaseFolder": "${PROJECT_HOME}/metadata",
                  "config": {"variables": []}
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(repositories.resolve("my-pipeline.hpl"), "<pipeline></pipeline>", StandardCharsets.UTF_8);

        // fake stock distribution content: launcher + a hop-config.json with unrelated keys
        final var baseDir = projectDir.resolve("src/main/hop/distribution");
        Files.createDirectories(baseDir.resolve("config"));
        Files.writeString(baseDir.resolve("config/hop-config.json"), """
                {
                  "keepMe": "yes",
                  "projectsConfig": {
                    "enabled": true,
                    "defaultProject": "default",
                    "projectConfigurations": [
                      {"projectName": "default", "projectHome": "config/projects/default", "configFilename": "project-config.json"}
                    ]
                  }
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(baseDir.resolve("hop-gui.sh"), "#!/bin/sh\necho gui-ok\n", StandardCharsets.UTF_8);

        final var model = new Model();
        model.setGroupId("io.yupiik.example");
        model.setArtifactId("gui-sample");
        model.setVersion("1.0.0");
        final var build = new Build();
        build.setDirectory(projectDir.resolve("target").toString());
        model.setBuild(build);

        final var logLines = new ArrayList<String>();
        final var resolver = newResolver(tmp.resolve("local-repo"));
        final var mojo = new GuiMojo() {
            @java.lang.Override
            protected ArtifactResolver newResolver() {
                return resolver;
            }
        };
        mojo.project = new MavenProject(model);
        mojo.project.setFile(projectDir.resolve("pom.xml").toFile()); // basedir resolution
        mojo.versionUrl = "scratch";
        mojo.baseDirectory = baseDir.toFile();
        mojo.waitFor = true;
        mojo.failOnError = true;
        mojo.setLog(capturingLog(logLines));
        mojo.execute();

        final var exploded = projectDir.resolve("target/hop/gui/exploded");
        // the project home was merged (default repository) into the canonical Hop project layout
        // and the source was not modified
        final var projectHome = exploded.resolve("config/projects/DEMO_INVENTORY");
        assertTrue(Files.isRegularFile(projectHome.resolve("project-config.json")), "project-config.json merged");
        assertTrue(Files.isRegularFile(projectHome.resolve("my-pipeline.hpl")), "pipeline merged");
        assertTrue(Files.isRegularFile(repositories.resolve("project-config.json")), "source project-config.json kept");
        // the exploded hop-config.json registered the project and kept the unrelated key
        final var config = com.google.gson.JsonParser.parseString(
                        Files.readString(exploded.resolve("config/hop-config.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals("yes", config.get("keepMe").getAsString(), "unrelated hop-config.json keys preserved");
        final var projectsConfig = config.getAsJsonObject("projectsConfig");
        assertEquals("DEMO_INVENTORY", projectsConfig.get("defaultProject").getAsString(), "defaultProject set");
        final var configurations = projectsConfig.getAsJsonArray("projectConfigurations");
        assertEquals(
                "DEMO_INVENTORY",
                configurations
                        .get(configurations.size() - 1)
                        .getAsJsonObject()
                        .get("projectName")
                        .getAsString(),
                "project registered");
        assertEquals(
                projectHome.toAbsolutePath().normalize().toString(),
                configurations
                        .get(configurations.size() - 1)
                        .getAsJsonObject()
                        .get("projectHome")
                        .getAsString(),
                "project home is the canonical config/projects/<name> folder");
        // the GUI was launched with -j <name> so HopGuiStartProjectLoad enables the project
        assertTrue(
                logLines.stream().anyMatch(line -> line.contains("-j DEMO_INVENTORY")),
                "the GUI launcher must receive -j DEMO_INVENTORY, got: " + logLines);
        assertTrue(
                logLines.stream().anyMatch(line -> line.contains("[hop] gui-ok")),
                "the fake GUI must have run, got: " + logLines);
    }

    @Test
    void defaultRepositoryMergeIsSkippedWhenTheFolderDoesNotExist() throws Exception {
        final var projectDir = tmp.resolve("empty-project");
        final var baseDir = projectDir.resolve("src/main/hop/distribution");
        Files.createDirectories(baseDir);
        Files.writeString(baseDir.resolve("hop-run.sh"), "#!/bin/sh\necho fake-hop\n", StandardCharsets.UTF_8);

        final var model = new Model();
        model.setGroupId("io.yupiik.example");
        model.setArtifactId("empty");
        model.setVersion("1.0.0");
        final var build = new Build();
        build.setDirectory(projectDir.resolve("target").toString());
        model.setBuild(build);

        final var logLines = new ArrayList<String>();
        final var resolver = newResolver(tmp.resolve("local-repo"));
        final var mojo = new BaseDistributionExecuteCommand() {
            @java.lang.Override
            protected String scriptBaseName() {
                return "hop-run";
            }

            @java.lang.Override
            protected ArtifactResolver newResolver() {
                return resolver;
            }
        };
        mojo.project = new MavenProject(model);
        mojo.project.setFile(projectDir.resolve("pom.xml").toFile());
        mojo.versionUrl = "scratch";
        mojo.baseDirectory = baseDir.toFile();
        mojo.waitFor = true;
        mojo.failOnError = true;
        mojo.setLog(capturingLog(logLines));
        mojo.execute();

        final var exploded = projectDir.resolve("target/hop/run/exploded");
        assertTrue(
                logLines.stream().anyMatch(line -> line.contains("skipping the merge")),
                "the missing default repository must be skipped without failing, got: " + logLines);
        assertFalse(Files.exists(exploded.resolve("project-config.json")), "nothing merged");
        assertTrue(Files.isRegularFile(exploded.resolve("hop-run.sh")), "the fake launcher still runs");
    }

    @Test
    void mergeRepositorySkipsVcsAndBuildDirectoriesAndNeverWritesBack() throws Exception {
        final var projectDir = tmp.resolve("with-junk");
        final var repositories = projectDir.resolve("src/main/repositories");
        Files.createDirectories(repositories);
        Files.writeString(repositories.resolve("project-config.json"), "{\"name\":\"sample\"}", StandardCharsets.UTF_8);
        // junk that must never be copied: VCS folder, Maven build dir (with a stale exploded distro)
        final var git = projectDir.resolve(".git");
        Files.createDirectories(git);
        Files.writeString(git.resolve("config"), "[core]", StandardCharsets.UTF_8);
        final var buildDir = projectDir.resolve("target");
        Files.createDirectories(buildDir);
        Files.writeString(buildDir.resolve("junk.txt"), "junk", StandardCharsets.UTF_8);
        final var stale = buildDir.resolve("stale-distro/exploded");
        Files.createDirectories(stale);
        Files.writeString(stale.resolve("stale.txt"), "stale", StandardCharsets.UTF_8);

        final var baseDir = projectDir.resolve("src/main/hop/distribution");
        Files.createDirectories(baseDir);
        Files.writeString(baseDir.resolve("hop-run.sh"), "#!/bin/sh\necho fake-hop\n", StandardCharsets.UTF_8);

        final var model = new Model();
        model.setGroupId("io.yupiik.example");
        model.setArtifactId("junk");
        model.setVersion("1.0.0");
        final var build = new Build();
        build.setDirectory(buildDir.toString());
        model.setBuild(build);

        final var logLines = new ArrayList<String>();
        final var resolver = newResolver(tmp.resolve("local-repo"));
        final var mojo = new BaseDistributionExecuteCommand() {
            @java.lang.Override
            protected String scriptBaseName() {
                return "hop-run";
            }

            @java.lang.Override
            protected ArtifactResolver newResolver() {
                return resolver;
            }
        };
        mojo.project = new MavenProject(model);
        mojo.project.setFile(projectDir.resolve("pom.xml").toFile());
        mojo.versionUrl = "scratch";
        mojo.baseDirectory = baseDir.toFile();
        mojo.repository = projectDir.toFile(); // explicit repository = whole project root
        mojo.waitFor = true;
        mojo.failOnError = true;
        mojo.setLog(capturingLog(logLines));
        mojo.execute();

        final var exploded = projectDir.resolve("target/hop/run/exploded");
        assertTrue(
                Files.isRegularFile(exploded.resolve("src/main/repositories/project-config.json")),
                "repository content must be merged");
        assertFalse(Files.exists(exploded.resolve(".git/config")), "VCS folder must be excluded");
        assertFalse(Files.exists(exploded.resolve("junk.txt")), "build directory content must be excluded");
        assertFalse(
                Files.exists(exploded.resolve("target/stale-distro/exploded/stale.txt")),
                "a stale exploded distro must not be copied");
        // the source tree is untouched (only reads happened)
        assertTrue(Files.isRegularFile(git.resolve("config")), ".git/config still in the source");
        assertTrue(Files.isRegularFile(buildDir.resolve("junk.txt")), "target/junk.txt still in the source");
        assertEquals("{\"name\":\"sample\"}", Files.readString(repositories.resolve("project-config.json")));
    }

    private static void buildPluginJar(final Path repoDir, final String artifactId, final String... dependencies)
            throws Exception {
        final var versionedDir = writePom(repoDir, artifactId, "jar", dependencies);
        final var jarFile = versionedDir.resolve(artifactId + "-" + VERSION + ".jar");
        try (final var out = new java.util.zip.ZipOutputStream(Files.newOutputStream(jarFile))) {
            out.putNextEntry(new java.util.zip.ZipEntry("META-INF/MANIFEST.MF"));
            out.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new java.util.zip.ZipEntry("content.txt"));
            out.write(("content-" + artifactId).getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    private static Path writePom(
            final Path repoDir, final String artifactId, final String packaging, final String... dependencies)
            throws Exception {
        final var versionedDir =
                repoDir.resolve(GROUP.replace('.', '/')).resolve(artifactId).resolve(VERSION);
        Files.createDirectories(versionedDir);
        final var entries = new StringBuilder();
        for (final var dependency : dependencies) {
            entries.append("""
                    <dependency><groupId>%s</groupId><artifactId>%s</artifactId><version>%s</version></dependency>
                    """.formatted(GROUP, dependency, VERSION));
        }
        Files.writeString(
                versionedDir.resolve(artifactId + "-" + VERSION + ".pom"),
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>%s</groupId>
                  <artifactId>%s</artifactId>
                  <version>%s</version>
                  <packaging>%s</packaging>
                  <dependencies>%s</dependencies>
                </project>
                """.formatted(GROUP, artifactId, VERSION, packaging, entries),
                StandardCharsets.UTF_8);
        return versionedDir;
    }

    private static RepositorySystem newSystem() {
        final var locator = MavenRepositorySystemUtils.newServiceLocator();
        locator.addService(RepositoryConnectorFactory.class, BasicRepositoryConnectorFactory.class);
        locator.addService(TransporterFactory.class, FileTransporterFactory.class);
        return locator.getService(RepositorySystem.class);
    }

    private static ArtifactResolver newResolver(final Path repoDir) throws Exception {
        final var system = newSystem();
        final var session = MavenRepositorySystemUtils.newSession();
        session.setLocalRepositoryManager(
                system.newLocalRepositoryManager(session, new LocalRepository(repoDir.toFile())));
        final var remote =
                new RemoteRepository.Builder("local", "default", repoDir.toUri().toString()).build();
        return new ArtifactResolver(system, session, List.of(remote));
    }

    private static Log capturingLog(final List<String> lines) {
        return new Log() {
            @Override
            public boolean isDebugEnabled() {
                return false;
            }

            @Override
            public void debug(final CharSequence content) {
                lines.add("debug: " + content);
            }

            @Override
            public void debug(final CharSequence content, final Throwable error) {
                lines.add("debug: " + content);
            }

            @Override
            public void debug(final Throwable error) {
                lines.add("debug: " + error.getMessage());
            }

            @Override
            public boolean isInfoEnabled() {
                return true;
            }

            @Override
            public void info(final CharSequence content) {
                lines.add("info: " + content);
            }

            @Override
            public void info(final CharSequence content, final Throwable error) {
                lines.add("info: " + content);
            }

            @Override
            public void info(final Throwable error) {
                lines.add("info: " + error.getMessage());
            }

            @Override
            public boolean isWarnEnabled() {
                return true;
            }

            @Override
            public void warn(final CharSequence content) {
                lines.add("warn: " + content);
            }

            @Override
            public void warn(final CharSequence content, final Throwable error) {
                lines.add("warn: " + content);
            }

            @Override
            public void warn(final Throwable error) {
                lines.add("warn: " + error.getMessage());
            }

            @Override
            public boolean isErrorEnabled() {
                return true;
            }

            @Override
            public void error(final CharSequence content) {
                lines.add("error: " + content);
            }

            @Override
            public void error(final CharSequence content, final Throwable error) {
                lines.add("error: " + content);
            }

            @Override
            public void error(final Throwable error) {
                lines.add("error: " + error.getMessage());
            }
        };
    }
}
