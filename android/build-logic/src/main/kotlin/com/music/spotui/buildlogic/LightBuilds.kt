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

import com.sun.management.HotSpotDiagnosticMXBean
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.build.event.BuildEventsListenerRegistry
import org.gradle.tooling.events.FinishEvent
import org.gradle.tooling.events.OperationCompletionListener
import org.gradle.tooling.events.task.TaskFinishEvent
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * Keeps builds from getting in the way of whoever uses the computer.
 *
 * Between two builds the daemons keep their compiled code, which makes the next build quick, but not the
 * memory of the last one: [Memory.afterBuild] collects what the build has left. Where the maintainer's
 * script `scripts/computer.py` exists, it runs beside the build and limits its processes further while a game
 * or a presentation runs.
 */
abstract class LightBuildsPlugin : Plugin<Project> {
    @get:Inject
    abstract val events: BuildEventsListenerRegistry

    override fun apply(project: Project) {
        val service = project.gradle.sharedServices.registerIfAbsent("lightBuild", LightBuild::class.java) {
            it.parameters.watcher.set(project.rootDir.resolveSibling("scripts/computer.py").path)
        }
        events.onTaskCompletion(service)

        val heavy = project.gradle.sharedServices.registerIfAbsent("heavyWork", HeavyWork::class.java) { it.maxParallelUsages.set(1) }
        project.tasks.named { HEAVY.matches(it) }.configureEach { task ->
            task.usesService(heavy)
            // The test processes and R8 together would take more than the 8 GB of a build. Lint, which runs in
            // the daemon with one thread for about two minutes, goes on beside both.
            task.mustRunAfter(project.tasks.withType(RecordTests::class.java), ":plugin-host:recordDebugTests")
        }
        // After a change of a library or a build file every variant is compiled as a whole, which takes the Kotlin
        // daemon two gigabytes each. Three at a time need more than its heap.
        val compilers = project.gradle.sharedServices.registerIfAbsent("compilers", Compilers::class.java) { it.maxParallelUsages.set(2) }
        project.tasks.withType(KotlinCompile::class.java).configureEach { it.usesService(compilers) }
        if (asksForLint(project)) {
            // Lint counts as one of the test processes, because it takes the memory of two.
            project.tasks.named { it.startsWith("lintAnalyze") }.configureEach { it.usesService(TestRunsPlugin.testProcesses(project)) }
        }
    }

    companion object {
        /** R8, and the test tasks of the Android Gradle plugin, which run every test. */
        private val HEAVY = Regex("minify\\w+WithR8|test\\w+UnitTest")

        /** Whether lint was asked for by its name, as in the whole check. */
        fun asksForLint(project: Project): Boolean = project.gradle.startParameter.taskNames.any { it.substringAfterLast(':').startsWith("lint") }
    }
}

/** An empty service: of the tasks that take several gigabytes, one runs at a time. */
abstract class HeavyWork : BuildService<BuildServiceParameters.None>

/** An empty service whose limit is the number of variants that are compiled at the same time. */
abstract class Compilers : BuildService<BuildServiceParameters.None>

/** Lives from the start of the first task to the end of the build. */
abstract class LightBuild : BuildService<LightBuild.Parameters>, OperationCompletionListener, AutoCloseable {
    interface Parameters : BuildServiceParameters {
        val watcher: Property<String>
    }

    init {
        Memory.keep()
    }

    /** The script ends when its input does, also when the daemon is stopped. */
    private val watcher: Process? = File(parameters.watcher.get())
        .takeIf { it.isFile && System.getenv("SPOTISHIT_WATCHED") == null }
        ?.let { script -> runCatching { ProcessBuilder("python", script.path, "watch").redirectErrorStream(true).start() }.getOrNull() }

    /** What lint took is given back at once where test processes still run after it. */
    override fun onFinish(event: FinishEvent) {
        val path = (event as? TaskFinishEvent)?.descriptor?.taskPath ?: return
        if ("lintAnalyze" in path.substringAfterLast(':')) Memory.lintIsDone()
    }

    override fun close() {
        watcher?.outputStream?.close()
        Memory.afterBuild()
    }
}

/** The memory of the Gradle daemon and the Kotlin daemon. */
internal object Memory {
    private const val THREAD = "memory after the build"
    private const val REST_SECONDS = 10L

    /** Percent of the heap that a collection leaves free: after a build, and the values of Java otherwise. */
    private const val TIGHT = "10"
    private const val LEAST_FREE = "40"
    private const val MOST_FREE = "70"

    /** Collects what the analysis has left, while other tasks go on. */
    fun lintIsDone() {
        Thread(::giveBackOwn).apply { isDaemon = true; name = "memory after lint" }.start()
    }

    /** Another build needs what the last one left in memory. An edit to the plugin loads this class again, so its thread is known by name. */
    fun keep() = Thread.getAllStackTraces().keys.filter { it.name == THREAD }.forEach(Thread::interrupt)

    /**
     * Collects in the Kotlin daemon now and in this one after some seconds, unless [keep] is called before.
     * Nothing may start another program later on: while the next build is being configured, Gradle would
     * take that for a part of its configuration and run without the configuration cache, one task at a time.
     */
    fun afterBuild() {
        kotlinDaemon()
        Thread {
            try {
                TimeUnit.SECONDS.sleep(REST_SECONDS)
                giveBackOwn()
            } catch (_: InterruptedException) {
                // Another build has begun.
            }
        }.apply { isDaemon = true; name = THREAD }.start()
    }

    /**
     * Collects before the test processes start. Lint reads parts of the project again after a collection in
     * this daemon, so while it runs only the Kotlin daemon collects.
     */
    fun giveBack(besideLint: Boolean) {
        val kotlin = kotlinDaemon()
        if (!besideLint) giveBackOwn()
        kotlin?.waitFor(20, TimeUnit.SECONDS)
    }

    /**
     * One full collection that leaves the heap hardly larger than what is in use. During a build it has the
     * usual room: a full heap makes the collector work all the time.
     */
    @Synchronized
    private fun giveBackOwn() {
        val own = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java)
        own.setVMOption("MinHeapFreeRatio", TIGHT)
        own.setVMOption("MaxHeapFreeRatio", TIGHT)
        System.gc()
        own.setVMOption("MaxHeapFreeRatio", MOST_FREE)
        own.setVMOption("MinHeapFreeRatio", LEAST_FREE)
    }

    /** The same collection in the Kotlin daemon, where one runs. */
    private fun kotlinDaemon(): Process? {
        val commands = listOf(
            "VM.set_flag MinHeapFreeRatio $TIGHT", "VM.set_flag MaxHeapFreeRatio $TIGHT", "GC.run",
            "VM.set_flag MaxHeapFreeRatio $MOST_FREE", "VM.set_flag MinHeapFreeRatio $LEAST_FREE",
        )
        val jcmd = File(System.getProperty("java.home"), "bin").listFiles().orEmpty().firstOrNull { it.nameWithoutExtension == "jcmd" } ?: return null
        return runCatching {
            ProcessBuilder(jcmd.path, "org.jetbrains.kotlin.daemon.KotlinCompileDaemon", commands.joinToString("\n"))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        }.getOrNull()
    }
}
