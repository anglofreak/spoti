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

package com.music.spotui.buildlogic

import com.android.apksig.ApkSigner
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.BuiltArtifactsLoader
import com.android.build.api.variant.FilterConfiguration
import com.android.tools.profgen.Apk
import com.android.tools.profgen.ArtProfile
import com.android.tools.profgen.ArtProfileSerializer
import com.android.tools.profgen.Diagnostics
import com.android.tools.profgen.HumanReadableProfile
import com.android.tools.profgen.ObfuscationMap
import com.android.zipflinger.BytesSource
import com.android.zipflinger.ZipArchive
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.attributes.Attribute
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/** The quick APKs that `:app:phone` and `:app:deploy` leave outside the build directory. */
interface QuickApks {
    /** Folder that receives the APKs and their `.dm` files. */
    val folder: DirectoryProperty

    /** Key store with the signing key; the password of the store and of the key is `android`. */
    val keystore: RegularFileProperty

    /** File name without extension for each APK, by `<flavor>-<ABI>`. */
    val names: MapProperty<String, String>
}

/**
 * Finishes the APKs of the `quick` build type.
 *
 * The Android Gradle plugin packages no baseline profile in a build that it regards as debuggable,
 * and code without a profile runs interpreted until the phone is idle and charging. For each quick
 * variant this plugin registers `finish<Variant>Apks`, which adds the profile, made for the dex files
 * of that APK, in the two places where a release build has it, and signs the result.
 */
class QuickApksPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val settings = project.extensions.create("quickApks", QuickApks::class.java)
        val components = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().withBuildType("quick")) { variant ->
            val flavor = variant.flavorName.orEmpty()
            val name = variant.name.replaceFirstChar(Char::uppercaseChar)
            project.tasks.register("finish${name}Apks", FinishQuickApksTask::class.java) { task ->
                task.apks.set(variant.artifacts.get(SingleArtifact.APK))
                task.loader.set(variant.artifacts.getBuiltArtifactsLoader())
                task.keystore.set(settings.keystore)
                task.names.set(settings.names.map { all ->
                    all.filterKeys { it.startsWith("$flavor-") }.mapKeys { (key, _) -> key.removePrefix("$flavor-") }
                })
                task.folder.set(settings.folder)
                // The rules of the app and those that libraries bring along.
                task.profiles.from(
                    project.file("src/main/baseline-prof.txt"),
                    project.fileTree("src/$flavor/baselineProfiles") { it.include("*.txt") },
                    variant.runtimeConfiguration.incoming.artifactView { view ->
                        view.attributes { it.attribute(Attribute.of("artifactType", String::class.java), "android-art-profile") }
                    }.files,
                )
            }
        }
    }
}

/** Adds the baseline profile to the quick APKs, signs them and writes their dex metadata files. */
abstract class FinishQuickApksTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apks: DirectoryProperty

    @get:Internal
    abstract val loader: Property<BuiltArtifactsLoader>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val profiles: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val keystore: RegularFileProperty

    /** File name of the finished APK for each ABI; an ABI without a name is left out. */
    @get:Input
    abstract val names: MapProperty<String, String>

    @get:Internal
    abstract val folder: DirectoryProperty

    @get:OutputFiles
    val results: List<File>
        get() = names.get().values.flatMap { listOf(result(it, "apk"), result(it, "dm")) }

    private fun result(name: String, extension: String) = folder.get().asFile.resolve("$name.$extension")

    @TaskAction
    fun finish() {
        val built = loader.get().load(apks.get())?.elements.orEmpty()
        val wanted = names.get().map { (abi, name) ->
            val apk = built.single { it.filters.any { filter -> filter.filterType == FilterConfiguration.FilterType.ABI && filter.identifier == abi } }
            File(apk.outputFile) to name
        }
        // The APKs of a flavor differ in their native libraries only, so one profile fits all of them.
        val profile = BaselineProfile.of(profiles.files.filter { it.isFile }, wanted.first().first)
        wanted.parallelStream().forEach { (apk, name) ->
            val unsigned = temporaryDir.resolve("$name.apk")
            Files.copy(apk.toPath(), unsigned.toPath(), StandardCopyOption.REPLACE_EXISTING)
            ZipArchive(unsigned.toPath()).use { archive ->
                archive.add(BytesSource(profile.android12, "assets/art-profile/baseline.prof", Deflater.BEST_SPEED))
                // The profile installer opens these two in place, which works for stored entries only.
                archive.add(BytesSource(profile.android9, "assets/dexopt/baseline.prof", Deflater.NO_COMPRESSION))
                archive.add(BytesSource(profile.classNames, "assets/dexopt/baseline.profm", Deflater.NO_COMPRESSION))
            }
            sign(unsigned, result(name, "apk"))
            unsigned.delete()
            writeDexMetadata(profile, result(name, "dm"))
        }
    }

    /** Aligns [unsigned] and signs it with schemes v2 (Android 8) and v3, as the release script does. */
    private fun sign(unsigned: File, signed: File) {
        val password = PASSWORD.toCharArray()
        val store = KeyStore.getInstance(keystore.get().asFile, password)
        val alias = store.aliases().toList().single(store::isKeyEntry)
        val certificates = store.getCertificateChain(alias).map { it as X509Certificate }
        val signer = ApkSigner.SignerConfig.Builder(alias, store.getKey(alias, password) as PrivateKey, certificates).build()
        ApkSigner.Builder(listOf(signer))
            .setInputApk(unsigned)
            .setOutputApk(signed)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setV4SigningEnabled(false)
            .setLibraryPageAlignmentBytes(PAGE_BYTES)
            .build()
            .sign()
    }

    /** Writes the `.dm` for Android 9 to 11, as `scripts/dex_metadata.py` does for a release build. */
    private fun writeDexMetadata(profile: BaselineProfile, target: File) {
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            zip.stored("primary.prof", profile.android9)
            zip.stored("primary.profm", profile.classNames)
        }
    }

    private fun ZipOutputStream.stored(name: String, content: ByteArray) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = content.size.toLong()
            crc = CRC32().also { it.update(content) }.value
        }
        putNextEntry(entry)
        write(content)
        closeEntry()
    }

    private companion object {
        const val PASSWORD = "android"
        const val PAGE_BYTES = 16 * 1024
    }
}

/** A baseline profile in the forms that the versions of Android read. */
private class BaselineProfile(
    /** For Android 12 and later. */
    val android12: ByteArray,
    /** For Android 9 to 11. */
    val android9: ByteArray,
    /** The names of the classes in the profile, from which the profile installer makes other forms. */
    val classNames: ByteArray,
) {
    companion object {
        /** Translates the rules in [files] for the dex files of [apk]. */
        fun of(files: List<File>, apk: File): BaselineProfile {
            val text = files.joinToString("\n") { it.readText() }
            val merged = File.createTempFile("baseline", ".txt")
            val rules = try {
                merged.writeText(text)
                HumanReadableProfile(merged, Diagnostics { error("The baseline profile has a mistake: $it") })
            } finally {
                merged.delete()
            }
            val profile = ArtProfile(checkNotNull(rules) { "The baseline profile cannot be read." }, ObfuscationMap.Empty, Apk(apk, ""))
            fun saved(form: ArtProfileSerializer) = ByteArrayOutputStream().also { profile.save(it, form) }.toByteArray()
            return BaselineProfile(
                saved(ArtProfileSerializer.V0_1_5_S),
                saved(ArtProfileSerializer.V0_1_0_P),
                saved(ArtProfileSerializer.METADATA_0_0_2),
            )
        }
    }
}
