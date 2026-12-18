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
package io.yupiik.hop.maven.distribution;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;

/** Packages a folder tree, preserving Unix file permissions for compatible extractors. */
public final class ArchivePackager {
    private ArchivePackager() {
        // utility class
    }

    public static void packAll(final Path source, final String rootFolderName, final Map<Format, Path> outputs)
            throws IOException {
        for (final var output : outputs.entrySet()) {
            pack(source, output.getValue(), rootFolderName, output.getKey());
        }
    }

    /** Archives the source tree, optionally nesting it under the supplied root folder name. */
    public static void pack(final Path source, final Path target, final String rootFolderName, final Format format)
            throws IOException {
        final var base = source.toRealPath();
        if (!Files.isDirectory(base)) {
            throw new IOException("Not a directory to archive: " + source);
        }
        final var output = target.toAbsolutePath().normalize();
        if (output.startsWith(source.toAbsolutePath().normalize()) || output.getParent() == null) {
            throw new IOException("Archive must be a file outside the source directory: " + output);
        }
        final var parent = Files.createDirectories(output.getParent()).toRealPath();
        if (parent.startsWith(base)) {
            throw new IOException("Archive must be a file outside the source directory: " + output);
        }
        final var temporary = Files.createTempFile(parent, ".hop-archive-", "." + format.extension());
        try {
            write(base, temporary, rootFolderName, format);
            Files.move(temporary, parent.resolve(output.getFileName()), REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void write(final Path base, final Path output, final String rootFolderName, final Format format)
            throws IOException {
        final var root = rootFolderName == null || rootFolderName.isBlank() ? "" : rootFolderName + '/';
        switch (format) {
            case ZIP -> {
                try (final var zip = new ZipArchiveOutputStream(output)) {
                    writeTree(base, root, zip, (path, name, directory) -> {
                        final var entry = new ZipArchiveEntry(name);
                        if (!directory) {
                            entry.setUnixMode(0100000 | filePermissions(path));
                        }
                        return entry;
                    });
                }
            }
            case TAR_GZ -> {
                try (final var raw = Files.newOutputStream(output);
                        final var gzip = new GZIPOutputStream(new BufferedOutputStream(raw));
                        final var tar = new TarArchiveOutputStream(gzip)) {
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
                    tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
                    tar.setAddPaxHeadersForNonAsciiNames(true);
                    writeTree(base, root, tar, (path, name, directory) -> {
                        final var entry = new TarArchiveEntry(name);
                        entry.setLastModifiedTime(Files.getLastModifiedTime(path));
                        if (!directory) {
                            entry.setSize(Files.size(path));
                            entry.setMode(filePermissions(path));
                        }
                        return entry;
                    });
                }
            }
        }
    }

    private static <E extends ArchiveEntry> void writeTree(
            final Path base, final String root, final ArchiveOutputStream<E> archive, final EntryFactory<E> entries)
            throws IOException {
        if (!root.isEmpty()) {
            archive.putArchiveEntry(entries.create(base, root, true));
            archive.closeArchiveEntry();
        }
        Files.walkFileTree(base, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(final Path dir, final BasicFileAttributes attrs)
                    throws IOException {
                if (!dir.equals(base)) {
                    archive.putArchiveEntry(entries.create(dir, entryName(base, dir, root) + '/', true));
                    archive.closeArchiveEntry();
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) throws IOException {
                archive.putArchiveEntry(entries.create(file, entryName(base, file, root), false));
                Files.copy(file, archive);
                archive.closeArchiveEntry();
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static String entryName(final Path base, final Path path, final String root) {
        return root
                + base.relativize(path).toString().replace(path.getFileSystem().getSeparator(), "/");
    }

    private static int filePermissions(final Path file) throws IOException {
        final var view = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (view == null) {
            // Bundles built on non-POSIX filesystems still need runnable launchers on Unix.
            return ShellScripts.isShellScript(file) ? 0755 : 0644;
        }
        int mode = 0;
        for (final var permission : view.readAttributes().permissions()) {
            mode |= switch (permission) {
                case OWNER_READ -> 0400;
                case OWNER_WRITE -> 0200;
                case OWNER_EXECUTE -> 0100;
                case GROUP_READ -> 0040;
                case GROUP_WRITE -> 0020;
                case GROUP_EXECUTE -> 0010;
                case OTHERS_READ -> 0004;
                case OTHERS_WRITE -> 0002;
                case OTHERS_EXECUTE -> 0001;
            };
        }
        return mode;
    }

    @FunctionalInterface
    private interface EntryFactory<E extends ArchiveEntry> {
        E create(Path path, String name, boolean directory) throws IOException;
    }

    public enum Format {
        ZIP("zip"),
        TAR_GZ("tar.gz");

        private final String extension;

        Format(final String extension) {
            this.extension = extension;
        }

        public String extension() {
            return extension;
        }
    }
}
