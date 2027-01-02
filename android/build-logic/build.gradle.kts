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

plugins {
    `java-gradle-plugin`
    id("org.jetbrains.kotlin.jvm") version "2.3.21"
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    // Provides AsmClassVisitorFactory and the variant instrumentation API. The Android
    // Gradle plugin supplies its implementation at build time.
    compileOnly("com.android.tools.build:gradle-api:8.10.1")
    // Its profile compiler, ZIP writer and APK signer finish the quick APKs (QuickApks). They
    // are loaded from the Android Gradle plugin as well.
    compileOnly("com.android.tools.build:gradle:8.10.1")
    // The Kotlin compile task, whose Java sources JavaOutlines replaces.
    compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.21")

    // ASM is loaded by the Android Gradle plugin while it runs the transform. Using the
    // same version keeps the visitor classes linkable from both class loaders.
    implementation("org.ow2.asm:asm:9.7.1")
    implementation("org.ow2.asm:asm-tree:9.7.1")
    implementation("org.ow2.asm:asm-commons:9.7.1")
    // Follows string constants through method bodies (LookupNames).
    implementation("org.ow2.asm:asm-analysis:9.7.1")

    // Writes the packed assets; the app reads them with the same library.
    implementation("org.tukaani:xz:1.13")
}

// The app compiles the classes in "shared" as well: it reads what they write during the build.
sourceSets.main {
    java.srcDir("shared")
}

gradlePlugin {
    plugins {
        create("libraryHooks") {
            id = "spotishit.library-hooks"
            implementationClass = "com.music.spotui.buildlogic.LibraryHooksPlugin"
        }
        create("lookupRules") {
            id = "spotishit.lookup-rules"
            implementationClass = "com.music.spotui.buildlogic.LookupRulesPlugin"
        }
        create("dexSplit") {
            id = "spotishit.dex-split"
            implementationClass = "com.music.spotui.buildlogic.DexSplitPlugin"
        }
        create("testRuns") {
            id = "spotishit.test-runs"
            implementationClass = "com.music.spotui.buildlogic.TestRunsPlugin"
        }
        create("lightBuilds") {
            id = "spotishit.light-builds"
            implementationClass = "com.music.spotui.buildlogic.LightBuildsPlugin"
        }
        create("quickApks") {
            id = "spotishit.quick-apks"
            implementationClass = "com.music.spotui.buildlogic.QuickApksPlugin"
        }
        create("classJars") {
            id = "spotishit.class-jars"
            implementationClass = "com.music.spotui.buildlogic.ClassJarsPlugin"
        }
        create("classChanges") {
            id = "spotishit.class-changes"
            implementationClass = "com.music.spotui.buildlogic.ClassChangesPlugin"
        }
        create("javaOutlines") {
            id = "spotishit.java-outlines"
            implementationClass = "com.music.spotui.buildlogic.JavaOutlinesPlugin"
        }
        create("languageTables") {
            id = "spotishit.language-tables"
            implementationClass = "com.music.spotui.buildlogic.LanguageTablesPlugin"
        }
        create("packedAssets") {
            id = "spotishit.packed-assets"
            implementationClass = "com.music.spotui.buildlogic.PackedAssetsPlugin"
        }
        create("languageResources") {
            id = "spotishit.language-resources"
            implementationClass = "com.music.spotui.buildlogic.LanguageResourcesPlugin"
        }
    }
}
