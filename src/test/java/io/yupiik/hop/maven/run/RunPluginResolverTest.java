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

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RunPluginResolverTest {
    @ParameterizedTest
    @CsvSource({
        "2.17.0, false",
        "2.20, true",
        "2.20.0, true",
        "2.20.0-rc1, true",
        "2.20.1, true",
        "2.20.1+build.42, true",
        "2.21.1+build.42, false",
        "2.21.0-SNAPSHOT, false",
        "2.200.0, false",
        "3.0.0, false",
        "2-custom, true"
    })
    void limitsImplicitProjectsUiToHop220(final String version, final boolean expected) {
        assertEquals(expected, RunPluginResolver.projectsNeedUi(version));
    }
}
