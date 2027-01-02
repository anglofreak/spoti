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

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.sun.source.tree.BlockTree
import com.sun.source.tree.ClassTree
import com.sun.source.tree.CompilationUnitTree
import com.sun.source.tree.MethodTree
import com.sun.source.tree.Tree
import com.sun.source.tree.VariableTree
import com.sun.source.util.JavacTask
import com.sun.source.util.Trees
import java.io.File
import java.net.URI
import javax.lang.model.element.Modifier
import javax.tools.Diagnostic
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.ToolProvider
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.ChangeType
import org.gradle.work.FileChange
import org.gradle.work.Incremental
import org.gradle.work.InputChanges
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * Lets the Kotlin compiler of the quick builds read outlines of the app's Java classes.
 *
 * Kotlin code that calls Java code is compiled from the Java sources, of which the compiler uses the
 * declarations only. With the Kotlin 2 compiler, however, any change to a Java source counts as a change
 * to all of its members: a new line in `Lang.t` recompiled the 209 Kotlin files that call it, once for the
 * phone and once for the TV app, which took 40 seconds. An outline is the same source without the parts
 * that no other class can see ([JavaOutline]), so it stays the same after such a change and Kotlin has
 * nothing to compile. The Java compiler always reads the sources themselves, and the release builds do
 * not use outlines.
 */
class JavaOutlinesPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val components = project.extensions.getByType(ApplicationAndroidComponentsExtension::class.java)
        val names = mutableListOf<String>()
        components.onVariants(components.selector().withBuildType("quick")) { variant ->
            names += variant.name.replaceFirstChar(Char::uppercaseChar)
        }
        project.afterEvaluate {
            for (name in names) useOutlines(project, name)
        }
    }

    private fun useOutlines(project: Project, variant: String) {
        val kotlin = project.tasks.named("compile${variant}Kotlin", KotlinCompile::class.java).get()
        // The task offers its Java sources for reading only.
        val read = KotlinCompile::class.java.getDeclaredField("javaSourceFiles")
            .apply { isAccessible = true }.get(kotlin) as ConfigurableFileCollection
        val java = project.files(read.from.toList()).asFileTree.matching { it.include("**/*.java") }
        val generated = project.layout.buildDirectory.get().asFile.path + File.separator
        val outlines = project.tasks.register("outlineJava$variant", JavaOutlinesTask::class.java) {
            it.sources.from(java.filter(InFolder(generated, false)))
            it.root.set(project.rootProject.layout.projectDirectory)
            it.outlines.set(project.layout.buildDirectory.dir("intermediates/java-outlines/$variant"))
        }
        read.setFrom(outlines.flatMap { it.outlines }, java.filter(InFolder(generated, true)))
    }

    private class InFolder(private val folder: String, private val wanted: Boolean) : Spec<File> {
        override fun isSatisfiedBy(file: File): Boolean = file.path.startsWith(folder) == wanted
    }
}

/** Writes the outline of each Java source; after the first run only for the sources that changed. */
abstract class JavaOutlinesTask : DefaultTask() {
    @get:Incremental
    @get:IgnoreEmptyDirectories
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.ABSOLUTE)
    abstract val sources: ConfigurableFileCollection

    /** The outline of a source has the same path in [outlines] as the source has in this folder. */
    @get:Internal
    abstract val root: DirectoryProperty

    @get:OutputDirectory
    abstract val outlines: DirectoryProperty

    @TaskAction
    fun write(changes: InputChanges) {
        val folder = outlines.get().asFile
        val from = root.get().asFile
        if (!changes.isIncremental) {
            folder.deleteRecursively()
            folder.mkdirs()
        }
        changes.getFileChanges(sources).toList().parallelStream().forEach { change: FileChange ->
            val target = folder.resolve(change.file.toRelativeString(from))
            if (change.changeType == ChangeType.REMOVED) {
                target.delete()
            } else {
                val outline = JavaOutline.of(change.file.readText())
                if (!target.isFile || target.readText() != outline) {
                    target.parentFile.mkdirs()
                    target.writeText(outline)
                }
            }
        }
    }
}

/**
 * The declarations of a Java source, as other classes see them.
 *
 * It leaves out the bodies of methods, constructors and initializers, the values of variables that are not
 * final, private methods and variables, comments and empty lines. Everything else is copied from the source,
 * such as annotations, the values of constants, enum constants and private constructors. A comment with
 * `@deprecated` stays, because the compiler reads it.
 */
object JavaOutline {
    fun of(source: String): String {
        val unit = parse(source) ?: return source
        val cuts = Cuts(source, unit)
        unit.typeDecls.filterIsInstance<ClassTree>().forEach(cuts::visit)
        val kept = StringBuilder()
        var at = 0
        for ((start, end, instead) in (cuts.found + comments(source)).sortedWith(compareBy({ it.start }, { -it.end }))) {
            if (start < at) continue
            kept.append(source, at, start).append(instead)
            at = end
        }
        kept.append(source, at, source.length)
        // A text block keeps its lines, which belong to its value.
        if ("\"\"\"" in kept) return kept.toString()
        return kept.lines().map(String::trim).filter(String::isNotEmpty).joinToString("\n", postfix = "\n")
    }

    /** Null for a source with a syntax error, which the Java compiler then reports. */
    private fun parse(source: String): Parsed? {
        val file = object : SimpleJavaFileObject(URI.create("string:///Outline.java"), JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors: Boolean): CharSequence = source
        }
        var failed = false
        val task = ToolProvider.getSystemJavaCompiler()
            .getTask(null, null, { failed = failed || it.kind == Diagnostic.Kind.ERROR }, listOf("-proc:none"), null, listOf(file)) as JavacTask
        val unit = task.parse().single()
        return if (failed) null else Parsed(unit, Trees.instance(task))
    }

    private class Parsed(private val unit: CompilationUnitTree, trees: Trees) {
        private val positions = trees.sourcePositions
        val typeDecls: List<Tree> get() = unit.typeDecls
        fun start(tree: Tree): Int = positions.getStartPosition(unit, tree).toInt()
        fun end(tree: Tree): Int = positions.getEndPosition(unit, tree).toInt()
    }

    private data class Cut(val start: Int, val end: Int, val instead: String)

    private class Cuts(private val source: String, private val unit: Parsed) {
        val found = mutableListOf<Cut>()

        fun visit(type: ClassTree) {
            val hasFields = type.kind == Tree.Kind.CLASS || type.kind == Tree.Kind.ENUM
            for (member in type.members) {
                when (member) {
                    is ClassTree -> visit(member)
                    is BlockTree -> cut(member, "")
                    is MethodTree -> when {
                        unit.start(member) < 0 -> Unit
                        // A private constructor stays: without any, the class would have a public one.
                        Modifier.PRIVATE in member.modifiers.flags && member.returnType != null -> cut(member, "")
                        member.body != null -> cut(member.body, "{ throw null; }")
                    }
                    // The variables of an interface are constants, and those of a record are in its header.
                    is VariableTree -> if (hasFields) visit(member)
                }
            }
        }

        private fun visit(field: VariableTree) {
            if (Modifier.PRIVATE in field.modifiers.flags) return cut(field, "")
            val value = field.initializer ?: return
            // The constants of an enum count as final variables too.
            if (Modifier.FINAL in field.modifiers.flags) return
            val equals = source.lastIndexOf('=', unit.start(value) - 1)
            if (equals > unit.start(field) && source.substring(equals + 1, unit.start(value)).isBlank()) {
                found += Cut(equals, unit.end(value), "")
            }
        }

        private fun cut(tree: Tree, instead: String) {
            found += Cut(unit.start(tree), unit.end(tree), instead)
        }
    }

    /** Every comment without `@deprecated`, found outside of texts and characters. */
    private fun comments(source: String): List<Cut> {
        val found = mutableListOf<Cut>()
        var at = 0
        while (at < source.length) {
            val end = when {
                source.startsWith("//", at) -> source.indexOf('\n', at).takeIf { it >= 0 } ?: source.length
                source.startsWith("/*", at) -> source.indexOf("*/", at + 2) + 2
                source.startsWith("\"\"\"", at) -> closing(source, at + 3, "\"\"\"")
                source[at] == '"' -> closing(source, at + 1, "\"")
                source[at] == '\'' -> closing(source, at + 1, "'")
                else -> at + 1
            }
            val comment = source[at] == '/' && end > at + 1
            if (comment && "@deprecated" !in source.substring(at, end)) found += Cut(at, end, " ")
            at = end
        }
        return found
    }

    private fun closing(source: String, from: Int, mark: String): Int {
        var at = from
        while (!source.startsWith(mark, at)) at += if (source[at] == '\\') 2 else 1
        return at + mark.length
    }
}
