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

import com.android.build.gradle.internal.tasks.DexArchiveBuilderTask
import com.android.build.gradle.internal.tasks.NewIncrementalTask
import com.android.build.gradle.tasks.TransformClassesWithAsmTask
import java.io.File
import java.lang.reflect.Method
import org.gradle.api.Action
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.FileCollection
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.internal.project.taskfactory.IncrementalTaskAction
import org.gradle.api.logging.Logging
import org.gradle.api.provider.Provider
import org.gradle.internal.execution.history.changes.IncrementalInputProperties
import org.gradle.internal.execution.history.changes.InputChangesInternal
import org.gradle.internal.fingerprint.FileCollectionFingerprint
import org.gradle.internal.fingerprint.FileSystemLocationFingerprint
import org.gradle.work.ChangeType
import org.gradle.work.FileChange

/**
 * Tells the bytecode change and the dexing of the quick builds which classes really changed.
 *
 * The inputs of these two tasks count as a classpath, and Gradle compares a classpath by position: from
 * the first class that was added or taken out, it reports every following class as removed and added
 * again. One new lambda in a source therefore had half of the app changed and dexed once more, which took
 * 14 seconds instead of one. The order of the classes in a folder means nothing to these tasks, so this
 * plugin leaves out each pair of such reports whose class has the same content as before. Libraries,
 * whose order does matter, are reported as Gradle found them.
 */
class ClassChangesPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.tasks.withType(NewIncrementalTask::class.java).configureEach { task ->
            if ((task is TransformClassesWithAsmTask || task is DexArchiveBuilderTask) && "Quick" in task.name) {
                val action = task.actions.single() as IncrementalTaskAction
                check(action.displayName == "Execute ${TASK_ACTION.name}") { "$task has an unknown action: ${action.displayName}" }
                task.actions = listOf<Action<in Task>>(WithClassChanges(NewIncrementalTask::class.java, TASK_ACTION))
            }
        }
    }

    /** The task's own action, called with [ClassChanges]. */
    private class WithClassChanges(type: Class<out Task>, method: Method) : IncrementalTaskAction(type, method) {
        override fun setInputChanges(changes: InputChangesInternal) =
            super.setInputChanges(if (changes.isIncremental) ClassChanges(changes) else changes)
    }

    private companion object {
        val TASK_ACTION: Method = NewIncrementalTask::class.java.declaredMethods
            .single { it.name == "taskAction" && !it.isSynthetic }
    }
}

private class ClassChanges(private val found: InputChangesInternal) : InputChangesInternal by found {
    override fun getFileChanges(parameter: FileCollection): Iterable<FileChange> =
        withoutUnchanged(parameter, found.getFileChanges(parameter))

    override fun getFileChanges(parameter: Provider<out FileSystemLocation>): Iterable<FileChange> =
        withoutUnchanged(parameter, found.getFileChanges(parameter))

    private fun withoutUnchanged(parameter: Any, changes: Iterable<FileChange>): Iterable<FileChange> {
        // Only a file of a folder has a path of its own here; a library has an empty one.
        fun files(type: ChangeType) = changes.filter { it.changeType == type && it.normalizedPath.isNotEmpty() }
            .mapTo(HashSet<File>()) { it.file }
        val both = files(ChangeType.REMOVED).apply { retainAll(files(ChangeType.ADDED)) }
        if (both.isEmpty()) return changes
        val (previous, current) = fingerprints(parameter) ?: return changes
        val unchanged = both.filterTo(HashSet()) { file ->
            val before = previous[file.path]
            val now = current[file.path]
            before != null && now != null && before.normalizedPath == now.normalizedPath &&
                before.normalizedContentHash == now.normalizedContentHash
        }
        return changes.filter { it.file !in unchanged }
    }

    /**
     * The files of an input at the last run and now. Gradle keeps them in private fields; if another
     * version of Gradle has others, the changes are used as Gradle reports them.
     */
    private fun fingerprints(parameter: Any): Pair<Files, Files>? = try {
        val name = (found.field("incrementalInputProperties") as IncrementalInputProperties).getPropertyNameFor(parameter)
        var changes = found.field("changes")
        while (changes.javaClass.simpleName == "InputFileChangesWrapper") changes = changes.field("inputFileChangesDelegate")
        fun files(field: String) = ((changes.field(field) as Map<*, *>)[name] as FileCollectionFingerprint).fingerprints
        files("previous") to files("current")
    } catch (e: ReflectiveOperationException) {
        Logging.getLogger(ClassChangesPlugin::class.java)
            .warn("Every class after an added or removed one is dexed again: Gradle's input changes could not be read ($e).")
        null
    }

    private fun Any.field(name: String): Any =
        generateSequence<Class<*>>(javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
            .firstOrNull { it.name == name }?.apply { isAccessible = true }?.get(this)
            ?: throw NoSuchFieldException("$name in $javaClass")
}

private typealias Files = Map<String, FileSystemLocationFingerprint>
