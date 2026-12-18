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
package io.yupiik.hop.maven.mojo.configuration;

import io.yupiik.hop.maven.resolve.Coordinates;
import org.apache.maven.plugins.annotations.Parameter;

/** Maven coordinates of the dependency used for a distribution override. */
public class OverrideDependency {
    @Parameter
    public String groupId;

    @Parameter
    public String artifactId;

    @Parameter
    public String version;

    @Parameter(defaultValue = "jar")
    public String type;

    @Parameter
    public String classifier;

    public Coordinates toCoordinates() {
        final var coordinates = new Coordinates(
                valueOrUndefined(groupId), valueOrUndefined(artifactId), valueOrUndefined(version), type, classifier);
        return Coordinates.of(coordinates.coordinates());
    }

    private static String valueOrUndefined(final String value) {
        return value == null || value.isBlank() ? "undefined" : value;
    }
}
