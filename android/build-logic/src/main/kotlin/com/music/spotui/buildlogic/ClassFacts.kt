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

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper

/**
 * Hashes of what a class file does, and what the choice of the tests needs to know about it.
 *
 * One hash stands for the shape of the class: its supertypes, fields, annotations, and the signatures of the
 * methods that other classes can call. Every method has a hash of its own, so a change inside a method
 * concerns only the tests that ran it. The hashes leave out what no test can tell apart: line numbers, the
 * tables of the debugger, Kotlin's metadata, which only its reflection library reads, and the name of the build
 * variant that Kotlin puts into the names of internal functions. A comment, a moved function or the other
 * variant of the app therefore give the same hashes.
 */
internal class ClassFacts(private val content: ByteArray) {
    private val reader = ClassReader(content)
    val name: String = reader.className
    val parent: String? = reader.superName
    val isAbstract: Boolean = reader.access and Opcodes.ACC_ABSTRACT != 0

    /** Whether a method of the class itself is a test of JUnit 4. */
    val hasTests: Boolean = texts().any { it == "Lorg/junit/Test;" }

    /** The hash of the shape under the name of the class, and that of each method under `class#method(types)`. */
    val hashes: Map<String, String> = LinkedHashMap<String, String>().also { hashes ->
        // The numbers of resources change whenever one is added, and the compiler checks the names.
        if (RESOURCES.containsMatchIn(name)) {
            hashes[name] = "resources"
            return@also
        }
        val shape = ClassWriter(0)
        reader.accept(Shape(ClassRemapper(shape, Plain)), ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG)
        hashes[name] = hash(shape)
        reader.accept(
            object : ClassVisitor(API) {
                override fun visitMethod(access: Int, name: String, type: String, signature: String?, exceptions: Array<String>?): MethodVisitor? {
                    if (access and (Opcodes.ACC_ABSTRACT or Opcodes.ACC_NATIVE) != 0) return null
                    // Written into a class of its own, a method does not depend on the constants of the others.
                    val alone = ClassWriter(0)
                    val plain = ClassRemapper(alone, Plain)
                    plain.visit(Opcodes.V17, 0, "a", null, "java/lang/Object", null)
                    return object : MethodVisitor(API, plain.visitMethod(access, name, type, null, null)) {
                        override fun visitEnd() {
                            super.visitEnd()
                            hashes["${this@ClassFacts.name}#${plain(name)}$type"] = hash(alone)
                        }
                    }
                }
            },
            ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
    }

    /** Whether the class names something in one of the [packages], written with slashes or dots. */
    fun mentions(packages: Collection<String>): Boolean =
        texts().any { text -> packages.any { it in text || it.replace('/', '.') in text } }

    /** The texts among the constants. The offset of a constant is one byte after its kind; 1 is text. */
    private fun texts(): Sequence<String> = (1 until reader.itemCount).asSequence().map(reader::getItem)
        .filter { it > 0 && reader.readByte(it - 1) == 1 }
        .map { String(content, it + 2, reader.readUnsignedShort(it), Charsets.ISO_8859_1) }

    /** What another class can see of this one. Methods it cannot call count only where they are called. */
    private class Shape(next: ClassVisitor) : ClassVisitor(API, next) {
        override fun visitMethod(access: Int, name: String, type: String, signature: String?, exceptions: Array<String>?): MethodVisitor? =
            if (access and Opcodes.ACC_PRIVATE != 0 || LAMBDA in name) null else super.visitMethod(access, name, type, signature, exceptions)

        override fun visitAnnotation(type: String, visible: Boolean): AnnotationVisitor? =
            if (type == "Lkotlin/Metadata;") null else super.visitAnnotation(type, visible)
    }

    /** Leaves the variant out of names, and the lines out of the texts that Compose adds for its tools. */
    private object Plain : Remapper() {
        override fun mapMethodName(owner: String, name: String, type: String): String = plain(name)

        override fun mapInvokeDynamicMethodName(name: String, type: String): String = plain(name)

        override fun mapFieldName(owner: String, name: String, type: String): String = plain(name)

        override fun mapValue(value: Any?): Any? = if (value is String) plain(value) else super.mapValue(value)
    }

    private companion object {
        const val API = Opcodes.ASM9
        const val LAMBDA = "\$lambda\$"
        val LINE = Regex("""\.kt:\d+""")
        val RESOURCES = Regex("""/R(?:\$(?!styleable)\w+)?$""")
        val VARIANT = Regex("""app_(?:mobile|tv)[A-Z][a-z]+""")

        fun plain(text: String): String = when {
            ".kt:" in text -> LINE.replace(text, ".kt")
            "app_" in text -> VARIANT.replace(text, "app")
            else -> text
        }

        fun hash(written: ClassWriter): String =
            MessageDigest.getInstance("SHA-1").digest(written.toByteArray()).joinToString("", limit = 10, truncated = "") { "%02x".format(it) }
    }
}

/**
 * The content of files as short hashes, remembered with their size and date in the file [memory]. The hash of a
 * library stands for its entries: the Android Gradle plugin sometimes writes the same library again with other dates.
 */
internal class FileHashes(private val memory: File) {
    private val known = if (memory.isFile) {
        memory.readLines().map { it.split('\t') }.filter { it.size == 4 }.associateTo(java.util.concurrent.ConcurrentHashMap()) { it[3] to it }
    } else {
        java.util.concurrent.ConcurrentHashMap()
    }

    operator fun get(file: File): String {
        val size = file.length().toString()
        val date = file.lastModified().toString()
        known[file.path]?.let { (hash, knownSize, knownDate) -> if (knownSize == size && knownDate == date) return hash }
        val digest = MessageDigest.getInstance("SHA-1")
        if (file.extension == "jar") {
            ZipFile(file).use { zip ->
                zip.entries().asSequence().map { "${it.name} ${it.crc} ${it.size}\n" }.sorted().forEach { digest.update(it.toByteArray()) }
            }
        } else file.inputStream().use { input ->
            val room = ByteArray(1 shl 16)
            while (true) {
                val count = input.read(room)
                if (count < 0) break
                digest.update(room, 0, count)
            }
        }
        val hash = digest.digest().joinToString("", limit = 10, truncated = "") { "%02x".format(it) }
        known[file.path] = listOf(hash, size, date, file.path)
        return hash
    }

    fun save() {
        memory.parentFile.mkdirs()
        memory.writeText(known.values.joinToString("") { it.joinToString("\t", postfix = "\n") })
    }
}
