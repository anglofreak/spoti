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
import java.time.Duration
import java.util.zip.ZipFile
import kotlin.math.ceil
import org.gradle.api.Action
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/**
 * Runs the unit tests of a project in a few small processes, and only those that a change can affect.
 *
 * An agent (`tools/test-records`) records which methods of the project each test class ran, which other classes
 * and which of its files it used. When a test class has passed, the record is kept with a hash of all of them,
 * and the test class runs again once one of them has changed, once a library has, or after a week. The hash
 * says nothing about the variant of the app: a test class that passed for the phone runs for the TV only when
 * something that it used differs there.
 *
 * For a variant such as `MobileQuick` the tasks are `selectMobileQuickTests`, `runMobileQuickTests1` to
 * `runMobileQuickTests4`, and `recordMobileQuickTests`, which stores the records and fails when a test did.
 * What runs is decided by `spotishit.tests` or the tasks asked for: see [Extent].
 */
class TestRunsPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val runs = project.extensions.create("testRuns", TestRunsExtension::class.java)
        val processes = testProcesses(project)
        val temp = TestTemp(project.gradle.gradleUserHomeDir.resolve(".tmp/spotishit-tests"))
        project.tasks.withType(Test::class.java).configureEach { task ->
            task.jvmArgumentProviders.add(temp)
            task.doFirst(temp)
        }
        project.afterEvaluate {
            for ((variant, folders) in runs.variants.get()) register(project, variant, folders, runs.like.get()[variant], processes)
        }
    }

    private fun register(
        project: Project,
        variant: String,
        folders: List<String>,
        like: String?,
        processes: org.gradle.api.provider.Provider<TestProcesses>,
    ) {
        val tasks = project.tasks
        val build = project.layout.buildDirectory
        val home = build.dir("test-records/$variant")
        val wholeName = "test${variant}UnitTest"
        val copy = "transform${variant}UnitTestClassesWithAsm"
        val extent = extent(project)

        // The Android Gradle plugin copies all test classes one by one for the bytecode change of Hilt, which
        // concerns only tests that Hilt injects into. There are none (SelectTests checks that), so the compiled
        // classes are read directly and the copy is left out.
        fun compiled(whole: Test): FileCollection = if (copy !in tasks.names) {
            whole.testClassesDirs
        } else {
            project.files(
                tasks.named("compile${variant}UnitTestKotlin", KotlinCompile::class.java).flatMap { it.destinationDirectory },
                tasks.named("compile${variant}UnitTestJavaWithJavac", JavaCompile::class.java).flatMap { it.destinationDirectory },
            )
        }
        fun whole() = tasks.named(wholeName, Test::class.java).get()
        val workspace = project.rootDir.parentFile
        fun isOwn(file: File) = file.startsWith(workspace) && "build" in file.relativeTo(workspace).invariantSeparatorsPath.split('/')

        val hash = tasks.register("hash${variant}Classes", HashClasses::class.java) { task ->
            val whole = whole()
            val all = compiled(whole) + whole.classpath.filter { copy !in it.path }
            task.tests.from(compiled(whole))
            task.classes.from(all.filter(::isOwn))
            task.libraries.from(all.filter { !isOwn(it) })
            task.folder.set(home.map { it.dir("classes") })
            task.memory.set(build.dir("test-records").map { it.file("libraries.txt").asFile.path })
        }
        val select = tasks.register("select${variant}Tests", SelectTests::class.java) { task ->
            task.dependsOn(hash)
            task.variant.set(variant)
            task.like.set(like.orEmpty())
            task.extent.set(extent)
            task.processes.set(processLimit(project))
            task.home.set(home)
            task.workspace.set(workspace)
            task.sources.from(folders.map { project.fileTree(project.file(it)) })
            task.mainSources.from(mainSources(project))
            if (like != null) task.mustRunAfter("record${like}Tests")
            // In the whole check the compiler and the test processes would otherwise need their memory at the same time.
            task.mustRunAfter(tasks.withType(KotlinCompile::class.java).named { "Release" in it || "UnitTest" in it })
            task.outputs.upToDateWhen { false }
        }
        val agent = project.configurations.maybeCreate("testRecords").apply {
            isCanBeConsumed = false
            isTransitive = false
        }
        if (agent.dependencies.isEmpty()) project.dependencies.add("testRecords", project.dependencies.project(mapOf("path" to ":test-records")))
        val parts = (1..TestPlan.PARTS).map { number ->
            tasks.register("run${variant}Tests$number", Test::class.java) { task ->
                val whole = whole()
                whole.copyTo(task)
                task.dependsOn(select)
                task.testClassesDirs = compiled(whole)
                task.classpath = compiled(whole) + whole.classpath.filter { copy !in it.path }
                task.inputs.files(agent)
                task.usesService(processes)
                val records = home.get().dir("part$number").asFile
                task.jvmArgumentProviders.add(Agent(agent, home.get().file("classes/classes.txt").asFile, records, workspace))
                task.jvmArgs(LIGHT)
                task.maxHeapSize = "800m"
                task.maxParallelForks = 1
                task.timeout.set(Duration.ofMinutes(15))
                // Failed tests are reported by the recording task; only a process that breaks off fails here.
                task.ignoreFailures = true
                task.reports.html.required.set(false)
                task.outputs.upToDateWhen { false }
                val part = TestPlan.Part(home.get().asFile, number)
                task.onlyIf("tests are selected for this part", part)
                task.doFirst(part)
            }
        }
        tasks.register("record${variant}Tests", RecordTests::class.java) { task ->
            task.dependsOn(parts)
            task.variant.set(variant)
            task.home.set(home)
            task.workspace.set(workspace)
            task.results.set(build.dir("test-results"))
            task.outputs.upToDateWhen { false }
        }
        tasks.named { it == copy }.configureEach { task ->
            val needed = project.gradle.startParameter.taskNames.any { wholeName in it }
            task.onlyIf("only $wholeName reads the changed test classes") { needed }
        }
    }

    /**
     * Gives the test processes a temporary folder of their own, outside the project, whose files count as what a test
     * has used. Windows cannot delete a library that a process has
     * loaded, so each process leaves its copy of one behind when it ends, and in the folder of the system these had
     * grown to 36 GB within a month. What is older than an hour belongs to a run that is over, and goes.
     */
    private class TestTemp(private val folder: File) : org.gradle.process.CommandLineArgumentProvider, Action<Task> {
        override fun asArguments() = listOf("-Djava.io.tmpdir=$folder")

        override fun execute(task: Task) {
            folder.mkdirs()
            val since = System.currentTimeMillis() - Duration.ofHours(1).toMillis()
            folder.listFiles { file -> file.lastModified() < since }?.forEach { it.deleteRecursively() }
        }
    }

    /** Hands the agent to the test process. The paths are no inputs: the tests run whenever they are selected. */
    private class Agent(
        private val agent: FileCollection,
        private val names: File,
        private val records: File,
        private val workspace: File,
    ) : org.gradle.process.CommandLineArgumentProvider {
        override fun asArguments() = listOf("-javaagent:${agent.singleFile}=$names|$records|$workspace")
    }

    companion object {
        /**
         * A short-lived test process needs no optimizing compiler and no parallel collector: both take more
         * processor time than they save there. Without the optimizing compiler Java reserves 48 MB for compiled
         * code, which ninety test classes fill; the process then stops answering. Softly held caches of the
         * pages that a test has left go after some seconds, which halves the heap.
         */
        val LIGHT = listOf(
            "-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC", "-XX:ReservedCodeCacheSize=200m", "-Xms128m", "-XX:MaxHeapFreeRatio=40",
            "-XX:SoftRefLRUPolicyMSPerMB=10",
        )

        /** The budget for test processes, shared by all projects of the build. */
        fun testProcesses(project: Project) =
            project.gradle.sharedServices.registerIfAbsent("testProcesses", TestProcesses::class.java) {
                it.maxParallelUsages.set(processLimit(project))
            }

        /** The processes for tests. Lint itself takes the place of another one while it runs, see [LightBuildsPlugin]. */
        private fun processLimit(project: Project): Int = if (LightBuildsPlugin.asksForLint(project)) minOf(TestPlan.PARTS, PARTS_WITH_LINT) else TestPlan.PARTS

        private const val PARTS_WITH_LINT = 3

        private fun extent(project: Project): Extent {
            val asked = project.gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
            return when {
                project.providers.gradleProperty("spotishit.tests").orNull == "all" -> Extent.ALL
                asked.any { it == "testChanged" } && asked.none { it.startsWith("testLocal") || it == "testTv" } -> Extent.RELATED
                else -> Extent.NEEDED
            }
        }

        private fun mainSources(project: Project): List<Any> = listOf(
            "app/src/main", "app/src/mobile", "wear/shared", "http/src/main", "spotify/src/main", "innertube/src/main",
            "../modules/plugin-host/src/main",
        ).map { project.rootProject.fileTree(it) }
    }
}

/** An empty service whose limit is the number of test processes that run at the same time. */
abstract class TestProcesses : BuildService<BuildServiceParameters.None>

interface TestRunsExtension {
    /** The folders with the test sources of each variant. */
    val variants: org.gradle.api.provider.MapProperty<String, List<String>>

    /** For a variant the one whose records count for it as well. */
    val like: org.gradle.api.provider.MapProperty<String, String>
}

enum class Extent {
    /** The test classes without a valid record, those that name something from a changed file first, for [TestPlan.RELATED_SECONDS]. */
    RELATED,

    /** Every test class without a valid record. */
    NEEDED,

    /** Every test class. */
    ALL,
}

/** Writes the hashes of all classes and methods that a variant is tested with, the names of its test classes, and its libraries. */
abstract class HashClasses : DefaultTask() {
    @get:Classpath
    abstract val tests: ConfigurableFileCollection

    @get:Classpath
    abstract val classes: ConfigurableFileCollection

    @get:Classpath
    abstract val libraries: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val folder: DirectoryProperty

    @get:Internal
    abstract val memory: Property<String>

    @TaskAction
    fun write() {
        val target = folder.get().asFile
        val testFolders = tests.files
        val found = LinkedHashMap<String, String>()
        val candidates = mutableListOf<ClassFacts>()
        for (entry in classes.files.filter { it.exists() }) {
            for (facts in facts(entry)) {
                if (facts.name in found) continue
                found += facts.hashes
                if (entry in testFolders) candidates += facts
            }
        }
        val byName = candidates.associateBy { it.name }
        fun tested(facts: ClassFacts): Boolean = facts.hasTests || byName[facts.parent]?.let(::tested) == true
        val tests = candidates.filter { !it.isAbstract && tested(it) }.map { it.name.replace('/', '.') }

        val hashes = FileHashes(File(memory.get()))
        val jars = libraries.files.filter { it.isFile }.map { "${hashes[it]}\t${it.path}" }
        hashes.save()
        target.mkdirs()
        target.resolve("classes.txt").writeText(found.entries.joinToString("") { (name, hash) -> "$hash\t$name\n" })
        target.resolve("tests.txt").writeText(tests.sorted().joinToString("") { "$it\n" })
        target.resolve("entries.txt").writeText(classes.files.filter { it.exists() }.joinToString("") { "${it.path}\n" })
        target.resolve("libraries.txt").writeText(jars.sorted().joinToString("") { "$it\n" })
    }

    private fun facts(entry: File): List<ClassFacts> = if (entry.isDirectory) {
        entry.walk().filter { it.extension == "class" }.toList().parallelStream().map { ClassFacts(it.readBytes()) }.toList()
    } else {
        ZipFile(entry).use { zip ->
            zip.entries().asSequence().filter { it.name.endsWith(".class") && !it.name.startsWith("META-INF/") }
                .map { zip.getInputStream(it).use { input -> input.readBytes() } }.toList()
        }.parallelStream().map(::ClassFacts).toList()
    }
}

/** Decides which test classes run, and divides them between the test processes. */
abstract class SelectTests : DefaultTask() {
    @get:Input
    abstract val variant: Property<String>

    @get:Input
    abstract val like: Property<String>

    @get:Input
    abstract val extent: Property<Extent>

    /** The number of test processes to divide the tests between. */
    @get:Input
    abstract val processes: Property<Int>

    @get:Internal
    abstract val home: DirectoryProperty

    @get:Internal
    abstract val workspace: Property<File>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.ABSOLUTE)
    abstract val sources: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.ABSOLUTE)
    abstract val mainSources: ConfigurableFileCollection

    @TaskAction
    fun select() {
        val records = TestRecordStore(home.get().asFile, workspace.get())
        val sources = TestSources(sources.files, mainSources.files, home.get().asFile)
        val tests = records.tests
        val injected = sources.texts.filterValues { HILT.containsMatchIn(it) }.keys
        check(injected.isEmpty()) { "Hilt changes the bytecode of $injected, but the tests run with the compiled classes." }

        val twin = like.get().takeIf { it.isNotEmpty() }?.let { TestRecordStore(home.get().asFile.resolveSibling(it), workspace.get()) }
        val needed = if (extent.get() == Extent.ALL) tests else tests.filterNot { records.isValid(it) || twin != null && records.isValid(it, twin) }
        val plan = TestPlan(home.get().asFile, sources)
        val chosen = if (extent.get() == Extent.RELATED) {
            sources.related(needed.toSet(), records.failed()).let { close -> close + (needed - close.toSet()).sortedBy(plan::seconds) }
        } else {
            needed
        }
        val run = if (extent.get() == Extent.RELATED) plan.shortened(chosen) else chosen
        // Lint takes the place of one process for a minute and a half, so a third part would only start late.
        val besideLint = processes.get() < TestPlan.PARTS
        plan.write(run, if (besideLint && plan.seconds(run) < LONG_BESIDE_LINT) processes.get() - 1 else processes.get())
        sources.savePending()

        val names = run.take(LISTED).joinToString { it.substringAfterLast('.') } + if (run.size > LISTED) ", ..." else ""
        val left = when {
            extent.get() != Extent.RELATED -> ", ${tests.size - run.size} have nothing new since they passed"
            needed.size > run.size -> ", ${needed.size - run.size} more in the whole check"
            else -> ""
        }
        // The classes are compiled by now, and what that took is better given to the test processes.
        if (plan.seconds(run) > LONG_SECONDS || besideLint) Memory.giveBack(besideLint)
        logger.lifecycle("Tests of ${variant.get()}: ${run.size} of ${tests.size} classes run$left${if (names.isEmpty()) "" else ": $names"}")
    }

    private companion object {
        const val LISTED = 8
        const val LONG_SECONDS = 60.0
        const val LONG_BESIDE_LINT = 400.0
        val HILT = Regex("""(?m)^import dagger\.hilt""")
    }
}

/** Keeps the records of the test classes that passed, and fails when a test did not. */
abstract class RecordTests : DefaultTask() {
    @get:Internal
    abstract val variant: Property<String>

    @get:Internal
    abstract val home: DirectoryProperty

    @get:Internal
    abstract val workspace: Property<File>

    @get:Internal
    abstract val results: DirectoryProperty

    @TaskAction
    fun record() {
        val folder = home.get().asFile
        val plan = folder.resolve(TestPlan.FILE)
        val since = plan.lastModified()
        val planned = plan.readLines().map { it.substringAfter('\t') }.filter { it.startsWith("+") }.map { it.drop(1) }
        val folders = (1..TestPlan.PARTS).map { results.get().asFile.resolve("run${variant.get()}Tests$it") }
        val suites = folders.map { part ->
            part.listFiles().orEmpty().filter { it.extension == "xml" && it.lastModified() >= since }.map { it.readText() }
                .sortedBy { START.find(it)?.groupValues?.get(1).orEmpty() }
        }
        val passed = mutableSetOf<String>()
        val failed = sortedSetOf<String>()
        var count = 0
        for (suite in suites.flatten()) {
            val name = NAME.find(suite)?.groupValues?.get(1)?.substringBefore('$') ?: continue
            count += TEST.findAll(suite).count()
            if (FAILURE.containsMatchIn(suite)) failed += name else passed += name
        }
        val records = TestRecordStore(folder, workspace.get())
        val all = records.tests.toSet()
        // A class that is divided between the processes stands in the plan with its methods.
        val run = planned.map { if (it in all) it else it.substringBeforeLast('.') }.toSet()
        records.store(run, passed - failed, (1..TestPlan.PARTS).map { folder.resolve("part$it") }, since)
        TestTimes(folder).add(suites)
        TestSources.confirm(folder)
        logger.lifecycle("Tests of ${variant.get()}: $count tests in ${passed.size + failed.size} classes, ${failed.size} classes failed")
        if (failed.isNotEmpty()) throw GradleException("Tests failed in ${failed.joinToString()}. They run again the next time.")
    }

    internal companion object {
        val START = Regex("""<testsuite [^>]*timestamp="([^"]*)"""")
        val NAME = Regex("""<testsuite name="([^"]*)"""")
        val FAILURE = Regex("""<(?:failure|error)[ >]""")
        val TEST = Regex("""<testcase name="([^"]*)" classname="([^"]*)" time="([^"]*)"""")
    }
}

/** The records of one variant: for each test class what it used, and a hash of that from when it last passed. */
internal class TestRecordStore(private val home: File, private val workspace: File) {
    private val classes = home.resolve("classes")
    private val records = home.resolve("records")
    private val hashes: Map<String, String> by lazy {
        classes.resolve("classes.txt").readLines().associate { it.substringAfter('\t') to it.substringBefore('\t') }
    }
    private val libraries: Map<String, String> by lazy {
        classes.resolve("libraries.txt").readLines().associate { it.substringAfter('\t') to it.substringBefore('\t') }
    }
    private val libraryHash by lazy { libraries.values.sorted().joinToString("").hashCode().toString() }
    private val fileHashes = mutableMapOf<String, String>()

    val tests: List<String> by lazy { classes.resolve("tests.txt").readLines() }

    /** What a test class [used]: files after a `>`, and classes, each with the methods that ran after tabs. */
    private class Record(val date: Long, val libraries: String, val hash: String, val used: List<String>)

    private fun read(test: String): Record? {
        val file = records.resolve("$test.txt").takeIf { it.isFile } ?: return null
        val lines = file.readLines()
        return Record(lines[0].toLong(), lines[1], lines[2], lines.drop(3))
    }

    /** Whether the test passed with the classes and files of now. Records of [other] count when nothing it used differs here. */
    fun isValid(test: String, other: TestRecordStore = this): Boolean {
        val record = other.read(test) ?: return false
        if (record.libraries != other.libraryHash || System.currentTimeMillis() - record.date > MOST_AGE) return false
        if (other !== this && record.used.any { it.substringBefore('\t') in packagesOnlyIn(other) }) return false
        return record.hash == hash(record.used)
    }

    private var missing: Set<String>? = null

    /** The classes of [other] that name something from a library that this variant does not have. */
    private fun packagesOnlyIn(other: TestRecordStore): Set<String> = missing ?: run {
        val own = libraries.values.toSet()
        val packages = other.libraries.filterValues { it !in own }.keys.flatMap { jar ->
            ZipFile(jar).use { zip ->
                zip.entries().asSequence().map { it.name }.filter { it.endsWith(".class") && !it.startsWith("META-INF/") }
                    .map { it.substringBeforeLast('/', "") }.filter { '/' in it }.toSet()
            }
        }.toSet()
        val here = libraries.keys.filter { it.endsWith(".jar") }.flatMap { jar ->
            ZipFile(jar).use { zip -> zip.entries().asSequence().map { it.name.substringBeforeLast('/', "") }.toSet() }
        }.toSet()
        other.mentioning(packages - here).also { missing = it }
    }

    private fun mentioning(packages: Set<String>): Set<String> {
        if (packages.isEmpty()) return emptySet()
        val roots = packages.map { it.split('/').take(5).joinToString("/") }.toSet()
        val entries = classes.resolve("entries.txt").takeIf { it.isFile }?.readLines().orEmpty().map(::File)
        return entries.flatMap { entry ->
            val all = if (entry.isDirectory) {
                entry.walk().filter { it.extension == "class" }.map { it.readBytes() }.toList()
            } else {
                ZipFile(entry).use { zip ->
                    zip.entries().asSequence().filter { it.name.endsWith(".class") }.map { zip.getInputStream(it).use { input -> input.readBytes() } }.toList()
                }
            }
            all.parallelStream().map(::ClassFacts).filter { it.mentions(roots) }.map { it.name }.toList()
        }.toSet()
    }

    private fun hash(used: List<String>): String {
        val digest = java.security.MessageDigest.getInstance("SHA-1")
        for (one in used) {
            if (one.startsWith(">")) {
                digest.update(fileHash(one.drop(1)).toByteArray())
                continue
            }
            val parts = one.split('\t')
            parts.forEachIndexed { index, part ->
                digest.update((hashes[if (index == 0) part else "${parts[0]}#$part"] ?: "none").toByteArray())
            }
        }
        return digest.digest().joinToString("", limit = 10, truncated = "") { "%02x".format(it) }
    }

    private fun fileHash(path: String): String = fileHashes.getOrPut(path) {
        val file = workspace.resolve(path)
        when {
            file.isDirectory -> file.list().orEmpty().sorted().joinToString("/")
            file.isFile -> java.security.MessageDigest.getInstance("SHA-1").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            else -> "none"
        }
    }

    /** Writes the records of the test classes that [passed] and takes those of the others that ran away. */
    fun store(run: Set<String>, passed: Set<String>, parts: List<File>, since: Long) {
        records.mkdirs()
        val failed = failed().toMutableSet()
        for (test in run) {
            val target = records.resolve("$test.txt")
            val seen = parts.map { it.resolve("$test.txt") }.filter { it.isFile && it.lastModified() >= since }
            if (test in passed) failed -= test else failed += test
            if (test !in passed || seen.isEmpty()) {
                target.delete()
                continue
            }
            // The parts of a divided class each have a record.
            val lines = seen.flatMap { it.readLines() }.groupBy({ it.substringBefore('\t') }, { it.split('\t').drop(1) })
            val used = lines.toSortedMap().map { (name, methods) -> (listOf(name) + methods.flatten().toSortedSet()).joinToString("\t") }
            target.writeText((listOf(System.currentTimeMillis().toString(), libraryHash, hash(used)) + used).joinToString("\n"))
        }
        home.resolve(FAILED).writeText(failed.filter { it in tests }.sorted().joinToString("") { "$it\n" })
    }

    /** The test classes that did not pass when they last ran. */
    fun failed(): Set<String> = home.resolve(FAILED).takeIf { it.isFile }?.readLines()?.toSet().orEmpty()

    private companion object {
        const val FAILED = "failed.txt"

        /** A test can depend on the date, so it runs at least once a week. */
        const val MOST_AGE = 7 * 24 * 3600 * 1000L
    }
}

/** How long each test method took when it last passed. */
internal class TestTimes(home: File) {
    // The variants of a project run the same tests in the same time.
    private val file = home.resolveSibling("times.txt")
    private val times: MutableMap<String, MutableMap<String, Double>> = mutableMapOf<String, MutableMap<String, Double>>().also { times ->
        if (file.isFile) {
            for (line in file.readLines()) {
                val (seconds, test, method) = line.split('\t', limit = 3)
                times.getOrPut(test) { mutableMapOf() }[method] = seconds.toDouble()
            }
        }
    }

    fun methods(test: String): Map<String, Double> = times[test].orEmpty()

    fun seconds(test: String): Double = times[test]?.values?.sum() ?: UNKNOWN_SECONDS

    /** Takes the times from the results of each test process, in the order in which the classes ran there. */
    fun add(processes: List<List<String>>) {
        for (suites in processes) {
            suites.flatMap { RecordTests.TEST.findAll(it) }.forEachIndexed { index, found ->
                val (method, test, time) = found.destructured
                val known = times.getOrPut(test) { mutableMapOf() }
                // The first test of a process also waits for the start of Robolectric, which is not its own time.
                if (index > 0) known[method] = time.toDouble() else known.putIfAbsent(method, UNKNOWN_SECONDS)
            }
        }
        file.parentFile.mkdirs()
        file.writeText(times.toSortedMap().flatMap { (test, methods) -> methods.map { (method, time) -> "$time\t$test\t$method\n" } }.joinToString(""))
    }

    private companion object {
        const val UNKNOWN_SECONDS = 0.5
    }
}

/** Divides the selected tests between the test processes, by their last measured times. */
internal class TestPlan(private val home: File, private val sources: TestSources) {
    private val times = TestTimes(home)

    /** As many of the [tests] as a change should wait for, the most related and then the shortest first. */
    fun shortened(tests: List<String>): List<String> {
        var sum = 0.0
        return tests.takeWhile { test -> sources.isChanged(test) || sum < RELATED_SECONDS.also { sum += times.seconds(test) } }
    }

    fun seconds(test: String): Double = times.seconds(test)

    fun seconds(tests: List<String>): Double = tests.sumOf(times::seconds)

    fun write(tests: List<String>, processes: Int) {
        val total = seconds(tests)
        val parts = ceil(total / PART_SECONDS).toInt().coerceIn(1, maxOf(1, processes))
        val share = maxOf(PART_SECONDS, total / parts)
        val seconds = DoubleArray(parts)
        val lines = List(parts) { mutableListOf<String>() }
        val places = mutableMapOf<String, MutableSet<Int>>()
        // Each version of Android that Robolectric prepares takes seconds and 200 MB in every process, so the
        // tests of the older ones stay together, in the first processes. Then the longest first, each to the
        // process that has the least so far.
        val pieces = tests.flatMap { divide(it, share, parts) }.sortedWith(compareBy({ !sources.needsOtherAndroid(it.test) }, { -it.seconds }))
        for (piece in pieces) {
            // Two pieces of a class never meet in one process: the first one leaves the methods of the others out.
            val taken = places.getOrPut(piece.test) { mutableSetOf() }
            val free = seconds.indices.filter { it !in taken }
            val together = if (sources.needsOtherAndroid(piece.test)) free.firstOrNull { seconds[it] + piece.seconds <= share * 1.1 } else null
            val part = together ?: free.minBy { seconds[it] }
            taken += part
            seconds[part] += piece.seconds
            lines[part] += piece.patterns
        }
        home.mkdirs()
        home.resolve(FILE).writeText(lines.flatMapIndexed { index, patterns -> patterns.map { "${index + 1}\t$it\n" } }.joinToString(""))
    }

    private class Piece(val test: String, val seconds: Double, val patterns: List<String>)

    /**
     * A class as one piece, or as several with some of its methods each when it takes longer than the [share]
     * of a process. Shorter classes stay whole: every process prepares the pages that a class tests for itself,
     * so the pieces of a class together take longer than the class.
     */
    private fun divide(test: String, share: Double, parts: Int): List<Piece> {
        val seconds = times.seconds(test)
        val methods = times.methods(test)
        val count = ceil(seconds / share).toInt().coerceAtMost(minOf(parts, methods.size))
        // The names of parameterized tests hold more than the method, which a pattern cannot name.
        if (count < 2 || !methods.keys.all(METHOD::matches)) return listOf(Piece(test, seconds, listOf("+$test")))
        val shares = List(count) { mutableListOf<Map.Entry<String, Double>>() }
        for (method in methods.entries.sortedByDescending { it.value }) shares.minBy { one -> one.sumOf { it.value } } += method
        // The first piece is the class without the methods of the others, so a new method always runs.
        val others = shares.drop(1).flatten().map { "-$test.${it.key}" }
        return shares.mapIndexed { index, one ->
            Piece(test, one.sumOf { it.value }, if (index == 0) listOf("+$test") + others else one.map { "+$test.${it.key}" })
        }
    }

    /** `onlyIf` condition and `doFirst` action of the task that runs the tests of process [number]. */
    class Part(private val home: File, private val number: Int) : Action<Task>, Spec<Task> {
        private fun lines() = home.resolve(FILE).readLines().filter { it.startsWith("$number\t") }.map { it.substringAfter('\t') }

        override fun isSatisfiedBy(task: Task): Boolean = lines().isNotEmpty()

        override fun execute(task: Task) {
            val filter = (task as Test).filter
            for (line in lines()) {
                if (line.startsWith("+")) filter.includeTestsMatching(line.drop(1)) else filter.excludeTestsMatching(line.drop(1))
            }
            filter.isFailOnNoMatchingTests = false
        }
    }

    companion object {
        const val FILE = "plan.txt"

        /** The most test processes at a time. Each takes up to 1 GB and two processors. */
        val PARTS = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 4)

        /** Tests that take less than this together are not worth another process, which needs four seconds to start. */
        const val PART_SECONDS = 5.0

        /** After a change the related tests run for about this long, counted over all processes. */
        const val RELATED_SECONDS = 32.0
        val METHOD = Regex("[A-Za-z_]\\w*")
    }
}

/** The sources of the tests and of the app: which test classes name something from a changed file. */
internal class TestSources(tests: Collection<File>, private val main: Collection<File>, private val home: File) {
    val texts: Map<File, String> = tests.filter(::isSource).parallelStream().map { it to it.readText() }.toList().toMap()
    private val fileOf: Map<String, File> = texts.flatMap { (file, text) -> classNames(file, text).map { it to file } }.toMap()
    private val hashes: Map<String, String> by lazy {
        val memory = FileHashes(home.resolveSibling("sources.txt"))
        (main + texts.keys).filter { it.isFile }.parallelStream().map { it.path to memory[it] }.toList().toMap().also { memory.save() }
    }
    private val changed: Set<String> by lazy {
        val before = home.resolve(STAMP).takeIf { it.isFile }?.readLines()?.associate { it.substringAfter('\t') to it.substringBefore('\t') }.orEmpty()
        hashes.filter { (path, hash) -> before[path] != hash }.keys
    }

    fun isChanged(test: String): Boolean = fileOf[test]?.path in changed

    fun needsOtherAndroid(test: String): Boolean =
        OTHER_ANDROID.findAll(texts[fileOf[test]].orEmpty()).any { found -> found.groupValues[1].split(',').any { it.trim() != "34" } }

    /** The [needed] test classes that a change in the sources concerns most, the closest first, and those that [failed]. */
    fun related(needed: Set<String>, failed: Set<String>): List<String> {
        val times = TestTimes(home)
        val (sources, resources) = changed.map(::File).filter { it.path !in texts.keys.map(File::getPath).toSet() }.partition(::isSource)
        val names = sources.flatMap { declaredNames(it.readText()) }.toSet()
        val words = if (names.isEmpty()) null else Regex("\\b(" + names.joinToString("|") { Regex.escape(it) } + ")\\b")
        val places = resources.flatMap(::namesInTests).toSet()
        return needed.filter { test ->
            val text = texts[fileOf[test]] ?: return@filter true
            test in failed || isChanged(test) || words?.containsMatchIn(text) == true || places.any { it in text }
        }.sortedWith(compareBy({ !isChanged(it) }, { it !in failed }, times::seconds))
    }

    /** Keeps the hashes until the tests have run ([confirm]). */
    fun savePending() = home.resolve(PENDING).writeText(hashes.entries.sortedBy { it.key }.joinToString("") { "${it.value}\t${it.key}\n" })

    companion object {
        private const val STAMP = "sources-tested.txt"
        private const val PENDING = "sources-pending.txt"

        /** The sources that the tests were selected for are those that later changes are compared with. */
        fun confirm(home: File) {
            home.resolve(PENDING).copyTo(home.resolve(STAMP), overwrite = true)
        }

        private val OTHER_ANDROID = Regex("""\bsdk = \[([^\]]*)]""")

        /** Types and top-level functions a test can name; short function names match too widely. */
        private val TYPE = Regex("""(?m)^\s*(?:[a-z]+\s+)*(?:class|object|interface|enum|record|@interface)\s+([A-Z]\w*)""")
        private val TOP_LEVEL_FUNCTION = Regex("""(?m)^(?:(?:internal|public|inline|suspend)\s+)*fun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w{8,})\s*\(""")
        private val PACKAGE = Regex("""(?m)^\s*package\s+([\w.]+)""")
        private val CLASS = Regex("""(?m)^\s*(?:[a-z]+\s+)*class\s+([A-Z]\w*)""")

        private fun isSource(file: File): Boolean = file.extension == "kt" || file.extension == "java"

        /** How a test that reads an asset or a resource can name it: by its file name or its folder. */
        private fun namesInTests(file: File): List<String> {
            val folder = file.parentFile
            return listOfNotNull(file.name, "${folder.parentFile.name}/${folder.name}".takeIf { folder.parentFile.name != "main" })
        }

        private fun declaredNames(text: String): List<String> =
            TYPE.findAll(text).map { it.groupValues[1] }.toList() + TOP_LEVEL_FUNCTION.findAll(text).map { it.groupValues[1] }.toList()

        private fun classNames(file: File, text: String): List<String> {
            val place = PACKAGE.find(text)?.groupValues?.get(1)?.let { "$it." }.orEmpty()
            return (CLASS.findAll(text).map { it.groupValues[1] } + file.nameWithoutExtension).map { place + it }.toList().distinct()
        }
    }
}
