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

import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TypeInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.Frame
import org.objectweb.asm.tree.analysis.Interpreter
import org.objectweb.asm.tree.analysis.Value

/** The string constants in the code of a class. */
internal fun ClassNode.constants(): List<String> = methods.flatMap { method ->
    method.instructions.mapNotNull { (it as? LdcInsnNode)?.cst as? String }
}

/**
 * Finds the member names that compiled app code looks up by reflection.
 *
 * App classes reach many members through helpers such as `PlaybackReflect.call(target, "name")`.
 * This class follows string constants through parameters, fields, arrays, return values and
 * captured lambda arguments into the name argument of `Class.getMethod`, `getField` and their
 * `Declared` forms, and into comparisons with `Method.getName()`. The constant part of a joined
 * string such as `kind + "Route"` is followed as a pattern. A name with no constant part cannot
 * be followed, and the method that uses it is listed in [unfollowed].
 */
internal class LookupNames(classes: Collection<ClassNode>) {
    /**
     * Names passed to a lookup. A `*` stands for the part of a joined string that is known only
     * at run time.
     */
    val names = sortedSetOf<String>()

    /** Methods that look up a name known only at run time, as `package.Class#method`. */
    val unfollowed = sortedSetOf<String>()

    private val appClasses = classes.mapTo(HashSet()) { it.name }

    private val bodies = classes.parallelStream()
        .flatMap { owner -> owner.methods.stream().filter { it.instructions.size() > 0 }.map { Body(owner, it) } }
        .toList()

    /** Helper methods: the parameter slots that reach a lookup, by method, and by name for virtual calls. */
    private val nameSlots = HashMap<String, MutableSet<Int>>()
    private val nameSlotsOfOverrides = HashMap<String, MutableSet<Int>>()
    private val nameFields = HashSet<String>()
    private val nameResults = HashSet<String>()

    /** Helper methods that some app code calls. */
    private val called = HashSet<String>()
    private var changed = true

    init {
        // A helper is recognised only once the methods it calls are, so the pass repeats until
        // nothing new is found (about ten passes).
        while (changed) {
            changed = false
            // The values of a method are followed when a pass needs them for the first time, which few
            // methods ever do.
            bodies.parallelStream().filter(::needsFrames).forEach { it.frames }
            bodies.forEach(::read)
        }
        // The names given to a helper are not known when it is itself called by name, or when no
        // app code calls it. A private helper is called only from its own class.
        bodies.filter { it.key in nameSlots && it.method.access and Opcodes.ACC_PRIVATE == 0 }
            .filter { it.method.name in names || it.key !in called && it.name !in called }
            .forEach(::isUnknown)
    }

    private inner class Body(val owner: ClassNode, val method: MethodNode) {
        /** The method without its class, which is what a virtual call and an override have in common. */
        val name = method.name + method.desc
        val key = "${owner.name}.$name"

        /** Where the values before each instruction come from; null for an instruction that is never reached. */
        val frames: Array<Frame<Traced>?> by lazy { trace(owner, method) }

        /** The instructions that can pass a name on, with their positions. */
        val steps: List<Step> = method.instructions.mapIndexedNotNull { index, insn -> step(index, insn) }

        /** `Method.getName()` gives a value to compare with only in the method that calls it. */
        val readsMemberNames = method.instructions.any { it is MethodInsnNode && "${it.owner}.${it.name}" in MEMBER_NAMES }
    }

    /** One instruction of a method, with the keys under which the helpers it reaches are recorded. */
    private class Step(val index: Int, val insn: AbstractInsnNode, val target: String, val name: String)

    private fun step(index: Int, insn: AbstractInsnNode): Step? = when (insn) {
        is MethodInsnNode -> {
            val target = "${insn.owner}.${insn.name}"
            when {
                target in LOOKUPS || target in COMPARISONS -> Step(index, insn, target, insn.name)
                insn.owner in appClasses -> Step(index, insn, target + insn.desc, insn.name + insn.desc)
                else -> null
            }
        }
        is FieldInsnNode -> Step(index, insn, "${insn.owner}.${insn.name}", insn.name)
            .takeIf { insn.opcode == Opcodes.PUTFIELD || insn.opcode == Opcodes.PUTSTATIC }
        is InvokeDynamicInsnNode -> (insn.bsmArgs.getOrNull(1) as? Handle)?.let {
            Step(index, insn, "${it.owner}.${it.name}${it.desc}", it.name)
        }
        else -> if (insn.opcode == Opcodes.ARETURN) Step(index, insn, "", "") else null
    }

    /** The parameter slots that a called helper uses as names: of the exact method, or else of its overrides. */
    private fun slots(step: Step, call: MethodInsnNode): Set<Int> = nameSlots[step.target]
        ?: nameSlotsOfOverrides[step.name].takeIf { call.isVirtual }.orEmpty()

    private val MethodInsnNode.isVirtual get() = opcode == Opcodes.INVOKEVIRTUAL || opcode == Opcodes.INVOKEINTERFACE

    /** True when the values at [step] matter with what is known so far. */
    private fun matters(body: Body, step: Step): Boolean = when (val insn = step.insn) {
        is MethodInsnNode -> when (step.target) {
            in LOOKUPS -> true
            in COMPARISONS -> body.readsMemberNames
            else -> slots(step, insn).isNotEmpty()
        }
        is FieldInsnNode -> step.target in nameFields
        is InvokeDynamicInsnNode -> !nameSlots[step.target].isNullOrEmpty()
        else -> body.key in nameResults
    }

    private fun needsFrames(body: Body) = body.steps.any { matters(body, it) }

    private fun trace(owner: ClassNode, method: MethodNode): Array<Frame<Traced>?> {
        val tracer = Tracer { it in appClasses }
        val first = Analyzer(tracer).analyze(owner.name, method)
        // Array contents are complete only after one pass over the whole method.
        return if (tracer.arrays.isEmpty()) first else Analyzer(tracer).analyze(owner.name, method)
    }

    private fun read(body: Body) {
        for (step in body.steps) {
            val insn = step.insn
            if (insn is InvokeDynamicInsnNode) called += step.target
            if (insn is MethodInsnNode && insn.owner in appClasses) {
                called += if (step.target !in nameSlots && insn.isVirtual) step.name else step.target
            }
            if (!matters(body, step)) continue
            val frame = body.frames[step.index] ?: continue
            when (insn) {
                is MethodInsnNode -> readCall(body, step, insn, frame)
                is InvokeDynamicInsnNode -> {
                    val captured = Type.getArgumentTypes(insn.desc).size
                    val arguments = (frame.stackSize - captured until frame.stackSize).map(frame::getStack)
                    val slots = nameSlots.getValue(step.target).toSet()
                    passNames(body, slots, arguments)
                    // The remaining parameters come from the caller of the lambda, which is not known.
                    if (slots.any { it >= arguments.sumOf(Traced::getSize) }) isUnknown(body)
                }
                // The value stored in a field that holds names, or returned by a method that gives them.
                else -> isName(body, frame.getStack(frame.stackSize - 1))
            }
        }
    }

    private fun readCall(body: Body, step: Step, call: MethodInsnNode, frame: Frame<Traced>) {
        val count = Type.getArgumentTypes(call.desc).size + if (call.opcode == Opcodes.INVOKESTATIC) 0 else 1
        val arguments = (frame.stackSize - count until frame.stackSize).map(frame::getStack)
        when (step.target) {
            in LOOKUPS -> isName(body, arguments[1])
            in COMPARISONS -> {
                if (MemberName in arguments[0].origins) isName(body, arguments[1])
                if (MemberName in arguments[1].origins) isName(body, arguments[0])
            }
            else -> passNames(body, slots(step, call).toSet(), arguments)
        }
    }

    /** Marks the arguments that a called helper uses as names. */
    private fun passNames(body: Body, slots: Set<Int>, arguments: List<Traced>) {
        var slot = 0
        for (argument in arguments) {
            if (slot in slots) isName(body, argument)
            slot += argument.size
        }
    }

    /** Records that [value], seen in [body], is used as a member name. */
    private fun isName(body: Body, value: Traced) {
        for (origin in value.origins) when (origin) {
            is Text -> if (origin.value.count { it != '*' } >= SHORTEST_PATTERN || '*' !in origin.value) {
                names += origin.value
            } else {
                isUnknown(body)
            }
            is Content -> isName(body, Traced(1, origin.items.toSet()))
            is Parameter -> {
                if (nameSlots.getOrPut(body.key, ::HashSet).add(origin.slot)) changed = true
                nameSlotsOfOverrides.getOrPut(body.name, ::HashSet).add(origin.slot)
            }
            is FieldValue -> if (nameFields.add(origin.key)) changed = true
            is Result -> if (nameResults.add(origin.key)) changed = true
            MemberName -> Unit
            is Joining, Unknown -> isUnknown(body)
        }
    }

    private fun isUnknown(body: Body) {
        unfollowed += "${body.owner.name.replace('/', '.')}#${body.method.name}"
    }

    /** Where a value on the stack or in a local variable comes from. */
    private sealed interface Origin

    /** A string constant, or a joined string whose unknown parts are written as `*`. */
    private data class Text(val value: String) : Origin

    /** A `StringBuilder` that the compiler made for a `+` expression, with the parts added so far. */
    private data class Joining(val parts: String) : Origin
    private data class Parameter(val slot: Int) : Origin
    private data class FieldValue(val key: String) : Origin
    private data class Result(val key: String) : Origin

    /** An array, whose stored values are collected while the method is read. */
    private class Content : Origin {
        val items = HashSet<Origin>()
    }

    /** The result of `Method.getName()` or `Field.getName()`. */
    private data object MemberName : Origin
    private data object Unknown : Origin

    private data class Traced(private val slots: Int, val origins: Set<Origin>) : Value {
        override fun getSize() = slots
    }

    /** Computes the [Traced] origins of every value in a method body. */
    private class Tracer(private val isApp: (String) -> Boolean) : Interpreter<Traced>(Opcodes.ASM9) {
        val arrays = HashMap<AbstractInsnNode, Content>()

        private fun unknown(size: Int) = Traced(size, setOf(Unknown))

        /** A value with a declared type. An app object or a primitive value is never a name. */
        private fun declared(type: Type, origin: Origin): Traced {
            val item = if (type.sort == Type.ARRAY) type.elementType else type
            val canBeName = item.sort == Type.OBJECT && !isApp(item.internalName)
            return Traced(type.size, if (canBeName) setOf(origin) else emptySet())
        }

        private fun field(insn: FieldInsnNode) =
            declared(Type.getType(insn.desc), FieldValue("${insn.owner}.${insn.name}"))

        override fun newValue(type: Type?): Traced? = if (type == Type.VOID_TYPE) null else unknown(type?.size ?: 1)

        override fun newParameterValue(isInstanceMethod: Boolean, local: Int, type: Type) =
            declared(type, Parameter(local))

        override fun newOperation(insn: AbstractInsnNode): Traced = when {
            insn is LdcInsnNode && insn.cst is String -> Traced(1, setOf(Text(insn.cst as String)))
            insn is LdcInsnNode -> unknown(if (insn.cst is Long || insn.cst is Double) 2 else 1)
            insn is FieldInsnNode -> field(insn)
            insn is TypeInsnNode && insn.desc == BUILDER -> Traced(1, setOf(Joining("")))
            else -> unknown(if (insn.opcode in WIDE_CONSTANTS) 2 else 1)
        }

        /** A builder in a local variable is changed by later calls, which this class does not follow. */
        override fun copyOperation(insn: AbstractInsnNode, value: Traced) =
            if (insn.opcode == Opcodes.ASTORE && value.origins.any { it is Joining }) unknown(1) else value

        override fun unaryOperation(insn: AbstractInsnNode, value: Traced): Traced = when (insn.opcode) {
            Opcodes.CHECKCAST -> value
            Opcodes.GETFIELD -> field(insn as FieldInsnNode)
            Opcodes.ANEWARRAY -> Traced(1, setOf(arrays.getOrPut(insn, ::Content)))
            in WIDE_CONVERSIONS -> unknown(2)
            else -> unknown(1)
        }

        override fun binaryOperation(insn: AbstractInsnNode, first: Traced, second: Traced): Traced {
            if (insn.opcode != Opcodes.AALOAD) return unknown(if (insn.opcode in WIDE_ARITHMETIC) 2 else 1)
            val items = first.origins.flatMap {
                when (it) {
                    is Content -> it.items
                    is FieldValue, is Parameter, is Result -> setOf(it)
                    else -> setOf(Unknown)
                }
            }
            return Traced(1, items.toSet().ifEmpty { setOf(Unknown) })
        }

        override fun ternaryOperation(insn: AbstractInsnNode, first: Traced, second: Traced, third: Traced): Traced? {
            if (insn.opcode == Opcodes.AASTORE) {
                first.origins.filterIsInstance<Content>().forEach { array -> array.items += third.origins - array }
            }
            return null
        }

        override fun naryOperation(insn: AbstractInsnNode, values: List<Traced>): Traced? {
            if (insn is InvokeDynamicInsnNode && insn.name == "makeConcatWithConstants") {
                var next = 0
                val recipe = insn.bsmArgs[0] as String
                val parts = recipe.map { if (it == '\u0001') values[next++].text() else it.toString() }
                return Traced(1, setOf(Text(parts.joinToString(""))))
            }
            if (insn !is MethodInsnNode) return unknown(1)
            val type = Type.getReturnType(insn.desc)
            return when {
                type == Type.VOID_TYPE -> null
                insn.owner == BUILDER && insn.name == "append" -> joined(values[0]) { Joining(it.parts + values[1].text()) }
                insn.owner == BUILDER && insn.name == "toString" -> joined(values[0]) { Text(it.parts) }
                "${insn.owner}.${insn.name}" in MEMBER_NAMES -> Traced(1, setOf(MemberName))
                isApp(insn.owner) -> declared(type, Result("${insn.owner}.${insn.name}${insn.desc}"))
                else -> unknown(type.size)
            }
        }

        private fun joined(builder: Traced, change: (Joining) -> Origin) =
            Traced(1, builder.origins.mapTo(HashSet()) { if (it is Joining) change(it) else Unknown })

        /** The value as a part of a joined string. */
        private fun Traced.text() = (origins.singleOrNull() as? Text)?.value ?: "*"

        override fun returnOperation(insn: AbstractInsnNode, value: Traced, expected: Traced) = Unit

        override fun merge(first: Traced, second: Traced): Traced =
            if (first.size <= second.size && first.origins.containsAll(second.origins)) first
            else Traced(minOf(first.size, second.size), first.origins + second.origins)
    }

    private companion object {
        const val BUILDER = "java/lang/StringBuilder"

        /** A pattern with fewer known characters, such as `get*`, matches too many names to be useful. */
        const val SHORTEST_PATTERN = 4
        val LOOKUPS = setOf("getMethod", "getDeclaredMethod", "getField", "getDeclaredField")
            .mapTo(HashSet()) { "java/lang/Class.$it" }
        val MEMBER_NAMES = setOf("java/lang/reflect/Method.getName", "java/lang/reflect/Field.getName")
        val COMPARISONS = setOf(
            "java/lang/String.equals", "java/lang/String.startsWith", "java/lang/Object.equals",
            "kotlin/jvm/internal/Intrinsics.areEqual",
        )
        val WIDE_CONSTANTS = setOf(Opcodes.LCONST_0, Opcodes.LCONST_1, Opcodes.DCONST_0, Opcodes.DCONST_1)
        val WIDE_CONVERSIONS = setOf(
            Opcodes.LNEG, Opcodes.DNEG, Opcodes.I2L, Opcodes.I2D, Opcodes.F2L, Opcodes.F2D, Opcodes.L2D, Opcodes.D2L,
        )
        val WIDE_ARITHMETIC = setOf(
            Opcodes.LALOAD, Opcodes.DALOAD, Opcodes.LADD, Opcodes.DADD, Opcodes.LSUB, Opcodes.DSUB, Opcodes.LMUL,
            Opcodes.DMUL, Opcodes.LDIV, Opcodes.DDIV, Opcodes.LREM, Opcodes.DREM, Opcodes.LSHL, Opcodes.LSHR,
            Opcodes.LUSHR, Opcodes.LAND, Opcodes.LOR, Opcodes.LXOR,
        )
    }
}
