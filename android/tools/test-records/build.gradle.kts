/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

// A Java agent for the unit tests: it records which classes of this project and which files each test
// class uses, so a test class runs again only when one of them has changed (spotishit.test-runs).
plugins {
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // Robolectric brings ASM to the class path of the tests, where the agent finds it.
    compileOnly("org.ow2.asm:asm-commons:9.7.1")
}

tasks.jar {
    manifest {
        attributes(
            "Premain-Class" to "com.music.spotui.testrecords.TestRecords",
            "Can-Retransform-Classes" to "true",
            "Can-Redefine-Classes" to "true",
        )
    }
}
