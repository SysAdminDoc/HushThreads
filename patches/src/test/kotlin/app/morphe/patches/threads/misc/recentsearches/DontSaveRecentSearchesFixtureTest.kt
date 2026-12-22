/*
 * Copyright 2026 HushThreads contributors
 * https://github.com/SysAdminDoc/HushThreads
 */
package app.morphe.patches.threads.misc.recentsearches

import app.morphe.ExtensionDex
import app.morphe.FixtureDex
import app.morphe.Fixtures
import app.morphe.PatchContexts
import app.morphe.PerBuild
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.removeInstruction
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patches.threads.misc.extension.SETTINGS_STATUS
import app.morphe.patches.threads.misc.screenshot.holdsString
import app.morphe.util.ControlFlow
import app.morphe.util.RegisterLiveness
import app.morphe.util.addInstructionsAtControlFlowLabel
import app.morphe.util.getReference
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.BuilderOffsetInstruction
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Don't save recent searches on each declared build: the call that tells Meta's servers about a
 * search, the recent searches cache's add and the messages search's add, each found the way the
 * patch finds them, and each asking the extension first with everything else left as Threads
 * wrote it. The lambda that sends the searches saved on the phone asks where its request starts. A
 * wrong or missing anchor is refused before anything changes.
 */
class DontSaveRecentSearchesFixtureTest {
    @Test
    fun `each declared build asks the extension first wherever a search is saved`() {
        val keep = ExtensionDex.classDef(RECENT_SEARCHES).methods.single { it.name == "keep" }
        assertTrue(AccessFlags.STATIC.isSet(keep.accessFlags) && AccessFlags.PUBLIC.isSet(keep.accessFlags))
        assertEquals("", keep.parameterTypes.joinToString(""))
        assertEquals("Z", keep.returnType)

        for (build in Fixtures.declaredBuilds()) {
            val where = build.name
            val classes = classes(build)
            val methods = classes.flatMap { it.methods }
            // Read apart from the patch: two methods send the endpoint. One takes the session, the
            // result's id and name and its type, and the other is a lambda. One class logs both of
            // the cache's lines, and one of its methods puts a new entry at the top of its list. The
            // messages search's one add does the same to its own list.
            val (uploads, registers) = methods.filter { it.holdsString(REGISTER_RECENT) }.partition { it.name == "invoke" }
            assertEquals("$where: methods sending $REGISTER_RECENT", 1, registers.size)
            assertEquals("$where: lambdas sending $REGISTER_RECENT", 1, uploads.size)
            val register = registers.single()
            assertEquals(where, "V", register.returnType)
            assertEquals(where, REGISTER_PARAMETERS, register.parameterTypes.take(REGISTER_PARAMETERS.size).map { it.toString() })
            val caches = classes.filter { cache ->
                cache.methods.any { it.holdsString(RECENT_CACHE) } && cache.methods.any { it.holdsString(RECENT_CACHE_FAILED) }
            }
            assertEquals("$where: recent searches caches", 1, caches.size)
            val adds = caches.single().methods.filter { it.isCacheAdd() }
            assertEquals("$where: the cache's adds", 1, adds.size)
            val messageAdds = classes.single { it.type == MESSAGES_SEARCH }.methods.filter { it.isMessagesAdd() }
            assertEquals("$where: the messages search's adds", 1, messageAdds.size)
            val writes = listOf(register, adds.single(), messageAdds.single())

            val context = context(build)
            assertEquals(where, 0, status(context))
            assertEquals(
                where,
                writes.map { it.signature() },
                listOf(context.registerRecentSearch(), context.recentSearchAdd(), context.messagesRecentSearchAdd()).map { it.signature() },
            )
            dontSaveRecentSearchesPatch.execute(context)

            for (stock in writes) {
                val label = "$where ${stock.signature()}"
                // v0, which the check borrows, holds nothing Threads reads at the method's start.
                assertFalse(label, 0 in RegisterLiveness.of(stock).liveInto(0))
                val patched = context.mutable(stock)
                val body = patched.implementation!!.instructions.toList()
                assertEquals(label, stock.implementation!!.registerCount, patched.implementation!!.registerCount)
                assertEquals(label, Opcode.INVOKE_STATIC, body[0].opcode)
                assertEquals(label, KEEP, body[0].getReference<MethodReference>().toString())
                assertEquals(label, Opcode.MOVE_RESULT, body[1].opcode)
                assertEquals(label, 0, (body[1] as OneRegisterInstruction).registerA)
                // A yes goes on to Threads' own first instruction; a no returns before it.
                assertEquals(label, Opcode.IF_NEZ, body[2].opcode)
                assertEquals(label, 0, (body[2] as OneRegisterInstruction).registerA)
                assertSame(label, body[4], (body[2] as BuilderOffsetInstruction).target.location.instruction)
                assertEquals(label, Opcode.RETURN_VOID, body[3].opcode)
                assertEquals(label, stock.body().codeKinds(), body.drop(4).codeKinds())
            }
            assertLambdaAsks(where, uploads.single(), context.mutable(uploads.single()).body())
            assertEquals(where, 1, status(context))
        }
    }

    /**
     * The lambda asks where its request starts, two ahead of the endpoint, and on a no goes to the
     * call it makes for an entry with nothing to send: the next static call after the request's path
     * taking a boolean and a function. Every way to the request goes through the question.
     */
    private fun assertLambdaAsks(where: String, stock: Method, body: List<Instruction>) {
        val before = stock.body()
        val request = before.indexOfFirst { it.getReference<StringReference>()?.string == REGISTER_RECENT } - 2
        val exit = before.indices.first { at ->
            at > request && before[at].opcode == Opcode.INVOKE_STATIC && before[at].getReference<MethodReference>()?.let {
                it.returnType == "V" && it.parameterTypes.map(CharSequence::toString) == listOf("Z", "Lkotlin/jvm/functions/Function1;")
            } == true
        }
        BY_HAND_UPLOAD[where.substringAfterLast('-').substringBefore('.')]?.let { assertEquals(where, it, request to exit) }
        assertEquals(where, KEEP, body[request].getReference<MethodReference>()?.toString())
        assertEquals(where, Opcode.MOVE_RESULT, body[request + 1].opcode)
        val borrowed = (body[request + 1] as OneRegisterInstruction).registerA
        assertEquals(where, Opcode.IF_EQZ, body[request + 2].opcode)
        assertEquals(where, borrowed, (body[request + 2] as OneRegisterInstruction).registerA)
        assertSame(where, body[exit + 3], (body[request + 2] as BuilderOffsetInstruction).target.location.instruction)
        val live = RegisterLiveness.of(stock)
        assertFalse(where, borrowed in live.liveInto(request) || borrowed in live.liveInto(exit))
        assertEquals(where, before.codeKinds(), (body.take(request) + body.drop(request + 3)).codeKinds())
        // A keyword's path jumps back to the request, and it lands on the question.
        val stockFlow = ControlFlow.of(stock)
        val jumps = before.indices.filter { it != request - 1 && request in stockFlow.normal[it] }
        assertTrue("$where: nothing jumps to the request", jumps.isNotEmpty())
        for (jump in jumps) {
            val moved = if (jump < request) jump else jump + 3
            assertSame("$where: the jump at $jump", body[request], (body[moved] as BuilderOffsetInstruction).target.location.instruction)
        }
    }

    @Test
    fun `a lambda with no way out of its own is refused`() {
        for (build in Fixtures.declaredBuilds()) {
            val context = context(build)
            val upload = context.savedSearchUpload()
            // Another boolean goes to the call, so it's no longer the one the request's path carries.
            val handed = (upload.method.body()[upload.exit] as FiveRegisterInstruction).registerC
            upload.method.addInstructionsAtControlFlowLabel(upload.exit, "const/4 v$handed, 0x0")
            val error = assertThrows(build.name, PatchException::class.java) { dontSaveRecentSearchesPatch.execute(context) }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("has 0 ways out with nothing to send"))
            assertNothingChanged(build.name, context)
        }
    }

    @Test
    fun `a lambda that no longer names the endpoint is refused`() {
        for (build in Fixtures.declaredBuilds()) {
            val context = context(build)
            val upload = context.savedSearchUpload()
            val named = (upload.method.body()[upload.request + 2] as OneRegisterInstruction).registerA
            upload.method.replaceInstruction(upload.request + 2, "const-string v$named, \"fbsearch/other/\"")
            val error = assertThrows(build.name, PatchException::class.java) { dontSaveRecentSearchesPatch.execute(context) }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("for the searches saved on the phone, found 0"))
            assertNothingChanged(build.name, context)
        }
    }

    @Test
    fun `a sender that no longer names the endpoint is refused`() {
        for (build in Fixtures.declaredBuilds()) {
            val context = context(build)
            val register = context.mutable(context.registerRecentSearch())
            val at = register.body().indexOfFirst { it.getReference<StringReference>()?.string == REGISTER_RECENT }
            assertTrue(build.name, at >= 0)
            val kept = (register.body()[at] as OneRegisterInstruction).registerA
            register.replaceInstruction(at, "const-string v$kept, \"fbsearch/other/\"")
            val error = assertThrows(build.name, PatchException::class.java) { dontSaveRecentSearchesPatch.execute(context) }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("expected one method sending"))
            assertNothingChanged(build.name, context)
        }
    }

    @Test
    fun `a cache with no add of its own is refused`() {
        for (build in Fixtures.declaredBuilds()) {
            val context = context(build)
            val add = context.mutable(context.recentSearchAdd())
            val at = add.implementation!!.instructions.indexOfFirst { it.getReference<MethodReference>()?.toString() == LIST_ADD_AT }
            assertTrue(build.name, at >= 0)
            add.removeInstruction(at)
            val error = assertThrows(build.name, PatchException::class.java) { dontSaveRecentSearchesPatch.execute(context) }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("expected one add"))
            assertNothingChanged(build.name, context)
        }
    }

    @Test
    fun `a messages search with a second add is refused`() {
        for (build in Fixtures.declaredBuilds()) {
            val context = context(build)
            val remove = context.mutableClassDefBy(MESSAGES_SEARCH).methods.first {
                !AccessFlags.STATIC.isSet(it.accessFlags) && it.returnType == "V" && !it.isMessagesAdd() && it.implementation != null
            }
            remove.addInstructions(0, "invoke-virtual { v0, v0, v0 }, $ABSTRACT_LIST_ADD_AT")
            val error = assertThrows(build.name, PatchException::class.java) { dontSaveRecentSearchesPatch.execute(context) }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("expected one add"))
            assertNothingChanged(build.name, context)
        }
    }

    /** Nothing asks the extension and the status stays off. */
    private fun assertNothingChanged(where: String, context: BytecodePatchContext) {
        assertEquals(where, 0, status(context))
        val asked = context.classDefsForTests().flatMap { it.methods }.filter { method ->
            method.implementation?.instructions?.any { it.getReference<MethodReference>()?.toString() == KEEP } == true
        }
        assertEquals(where, emptyList<String>(), asked.map { it.signature() })
    }

    private fun BytecodePatchContext.classDefsForTests(): List<ClassDef> =
        fixtureTypes.map { mutableClassDefBy(it) }

    private fun Method.body(): List<Instruction> = implementation!!.instructions.toList()

    /** Opcodes without the alignment nops a payload carries, and a widened goto read as a goto. */
    private fun List<Instruction>.codeKinds(): List<Opcode> = filter { it.opcode != Opcode.NOP }.map {
        when (it.opcode) {
            Opcode.GOTO_16, Opcode.GOTO_32 -> Opcode.GOTO
            else -> it.opcode
        }
    }

    private fun Method.signature() = "$definingClass->$name(${parameterTypes.joinToString("")})$returnType"

    private fun BytecodePatchContext.mutable(method: Method) = mutableClassDefBy(method.definingClass).methods.single {
        it.name == method.name && it.parameterTypes == method.parameterTypes && it.returnType == method.returnType
    }

    private fun context(build: File) = PatchContexts.of(ExtensionDex.classes() + classes(build)).also {
        fixtureTypes = classes(build).map { classDef -> classDef.type }
    }

    private var fixtureTypes: List<String> = emptyList()

    private fun classes(build: File): List<ClassDef> = fixtures.getOrPut(build) {
        FixtureDex.classesWhere(build, { true }) { method ->
            method.definingClass == MESSAGES_SEARCH || method.holdsString(REGISTER_RECENT) ||
                method.holdsString(RECENT_CACHE) || method.holdsString(RECENT_CACHE_FAILED)
        }
    }

    private fun status(context: BytecodePatchContext) = (context.mutableClassDefBy(SETTINGS_STATUS).methods
        .single { it.name == "dontSaveRecentSearches" }.implementation!!.instructions.first() as NarrowLiteralInstruction).narrowLiteral

    private companion object {
        /** Where the lambda starts its request and where it leaves with nothing to send, read by hand off each build's dump. */
        val BY_HAND_UPLOAD = mapOf("513008701" to (266 to 300), "513008705" to (262 to 296), "513008725" to (165 to 200))

        /** One read of each build serves every test; each test patches its own copy. */
        val fixtures = PerBuild<List<ClassDef>>()
    }
}
