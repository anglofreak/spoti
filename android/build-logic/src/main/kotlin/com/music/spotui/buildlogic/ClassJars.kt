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

import com.android.build.gradle.internal.feature.BundleAllClasses
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.Action
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.EmptyFileVisitor
import org.gradle.api.file.FileVisitDetails

/**
 * Packs the classes of the app for the unit tests with several threads.
 *
 * The unit tests are compiled against one JAR of the app's classes and run with another. The Android
 * Gradle plugin reads the 8,000 class files for each of them one after the other, which takes two to
 * three seconds after every change. This plugin replaces only the work of those tasks; their inputs and
 * their output stay as declared, and the JAR has the same entries with the same content.
 */
class ClassJarsPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.tasks.withType(BundleAllClasses::class.java).configureEach { task ->
            task.actions = emptyList<Action<in Task>>()
            task.doLast(PackClasses())
        }
    }

    private class PackClasses : Action<Task> {
        override fun execute(task: Task) {
            task as BundleAllClasses
            // As in the task itself, a class of a later folder replaces one with the same path.
            val files = sortedMapOf<String, File>()
            task.inputDirs.asFileTree.visit(object : EmptyFileVisitor() {
                override fun visitFile(details: FileVisitDetails) {
                    files[details.relativePath.pathString] = details.file
                }
            })
            val classes = files.entries.toList().parallelStream()
                .map { (path, file) -> Entry(path, file.readBytes()) }
                .toList()
            val libraries = task.inputJars.files.flatMap { jar ->
                ZipFile(jar).use { zip ->
                    zip.entries().asSequence().filter { !it.isDirectory }
                        .map { Entry(it.name, zip.getInputStream(it).use { input -> input.readBytes() }) }
                        .toList()
                }
            }
            val target = task.outputJar.get().asFile
            target.parentFile.mkdirs()
            ZipOutputStream(target.outputStream().buffered(BUFFER)).use { output ->
                output.setMethod(ZipOutputStream.STORED)
                for (entry in classes + libraries) entry.write(output)
            }
        }
    }

    /** One uncompressed entry. The fixed time keeps the JAR of unchanged classes identical. */
    private class Entry(private val path: String, private val content: ByteArray) {
        private val checksum = CRC32().apply { update(content) }.value

        fun write(output: ZipOutputStream) {
            val header = ZipEntry(path)
            header.time = 0
            header.size = content.size.toLong()
            header.compressedSize = content.size.toLong()
            header.crc = checksum
            output.putNextEntry(header)
            output.write(content)
            output.closeEntry()
        }
    }

    private companion object {
        const val BUFFER = 1 shl 20
    }
}
