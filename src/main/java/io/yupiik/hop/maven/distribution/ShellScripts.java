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

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE;
import static java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE;
import static java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.EnumSet;

/** Permission handling shared by exploded distributions and standalone runners. */
public final class ShellScripts {
    private ShellScripts() {
        // utility class
    }

    static boolean isShellScript(final Path file) {
        return file.getFileName().toString().endsWith(".sh");
    }

    /** Adds execute bits to .sh files without changing read/write bits; a no-op on non-POSIX filesystems. */
    public static void makeExecutable(final Path file) throws IOException {
        if (!isShellScript(file)) {
            return;
        }
        final var view = Files.getFileAttributeView(file, PosixFileAttributeView.class, NOFOLLOW_LINKS);
        if (view == null || !Files.getFileStore(file).supportsFileAttributeView(PosixFileAttributeView.class)) {
            return;
        }
        final var attrs = view.readAttributes();
        if (!attrs.isRegularFile()) {
            throw new IOException("Not a regular shell script: " + file);
        }
        final var permissions = EnumSet.of(OWNER_EXECUTE, GROUP_EXECUTE, OTHERS_EXECUTE);
        if (!attrs.permissions().containsAll(permissions)) {
            permissions.addAll(attrs.permissions());
            view.setPermissions(permissions);
        }
    }
}
