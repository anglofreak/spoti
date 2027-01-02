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

// Root build: plugin versions shared by every module and the aggregate test tasks.
plugins {
    id("com.android.application") version "8.10.1" apply false
    id("com.android.library") version "8.10.1" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.21" apply false
    id("com.google.devtools.ksp") version "2.3.4" apply false
    id("com.google.dagger.hilt.android") version "2.57.1" apply false
}

// Robolectric looks up its Android runtime jars in the local Maven repository each time a test JVM
// starts, guarded by a lock file in the home directory, and parallel test JVMs on Windows
// sometimes fail to create that lock ("Couldn't create lock file"). Once the jars that
// Robolectric 4.14.1 uses here have been downloaded (API 34 for the tests, API 26 and 28 for those of
// older versions, API 35 for reading the app package), they are linked into one folder and the tests read them directly in offline mode,
// which avoids both the lock and the lookup. Without the jars, Robolectric downloads them as
// before. The versions change with the Robolectric version in app/ and modules/plugin-host.
val robolectricRuntimeJars = listOf(
    "8.0.0_r4-robolectric-r1-i7",
    "9-robolectric-4913185-2-i7",
    "14-robolectric-10818077-i7",
    "15-robolectric-12650502-i7",
).map {
    File(
        System.getProperty("user.home"),
        ".m2/repository/org/robolectric/android-all-instrumented/$it/android-all-instrumented-$it.jar",
    )
}
if (robolectricRuntimeJars.all { it.isFile }) {
    val linkRobolectricJars = tasks.register<LinkFiles>("linkRobolectricJars") {
        files.from(robolectricRuntimeJars)
        directory.set(layout.buildDirectory.dir("robolectric-jars"))
    }
    val jarDirectory = layout.buildDirectory.dir("robolectric-jars").get().asFile.path
    subprojects {
        tasks.withType<Test>().configureEach {
            dependsOn(linkRobolectricJars)
            systemProperty("robolectric.offline", "true")
            systemProperty("robolectric.dependency.dir", jarDirectory)
        }
    }
}

/** Places hard links to the given files in one directory, or copies where a link is not possible. */
abstract class LinkFiles : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val files: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val directory: DirectoryProperty

    @TaskAction
    fun link() {
        val target = directory.get().asFile
        target.deleteRecursively()
        target.mkdirs()
        files.forEach { source ->
            val link = target.resolve(source.name)
            try {
                java.nio.file.Files.createLink(link.toPath(), source.toPath())
            } catch (e: Exception) {
                source.copyTo(link)
            }
        }
    }
}

// The unit tests of the app and the plugin host run in up to four small processes, and a test class runs
// only when something that it used has changed since it passed (build-logic, TestRuns.kt). With
// -Pspotishit.tests=all every test runs.
tasks.register("testChanged") {
    group = "verification"
    description = "Runs the unit tests closest to the sources changed since the last run, for a few seconds."
    dependsOn(":app:recordMobileQuickTests", ":plugin-host:recordDebugTests", ":http:test", ":spotify:test")
}

tasks.register("testLocal") {
    group = "verification"
    description = "Runs the unit tests of the phone app and the catalog that a change since their last run can affect."
    dependsOn(":app:recordMobileQuickTests", ":http:test", ":spotify:test")
}

tasks.register("testLocalFull") {
    group = "verification"
    description = "Runs testLocal and the unit tests of the plugin host."
    dependsOn("testLocal", ":plugin-host:recordDebugTests")
}

tasks.register("testTv") {
    group = "verification"
    description = "Runs the unit tests of the TV app that use something in which it differs from the phone app."
    dependsOn(":app:recordTvQuickTests")
}
