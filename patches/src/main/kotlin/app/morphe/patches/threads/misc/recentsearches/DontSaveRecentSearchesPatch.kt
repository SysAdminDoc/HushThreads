/*
 * Forked from https://github.com/SysAdminDoc/HushGram at da5815b6 (GPL-3.0),
 * modified for HushThreads (Threads), 2026.
 *
 * Copyright 2026 HushGram contributors
 * https://github.com/SysAdminDoc/HushGram
 *
 * Found by reading 457 and 458 (2026-12-08).
 */
package app.morphe.patches.threads.misc.recentsearches

import app.morphe.patcher.StringComparisonType
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.smali.ExternalLabel
import app.morphe.patches.shared.compat.AppCompatibilities
import app.morphe.patches.threads.feed.reaching
import app.morphe.patches.threads.misc.extension.EXTENSION_PACKAGE
import app.morphe.patches.threads.misc.extension.enableStatus
import app.morphe.patches.threads.misc.extension.freeLocalsAt
import app.morphe.patches.threads.misc.extension.requireFreeAt
import app.morphe.patches.threads.misc.extension.requireLocals
import app.morphe.patches.threads.misc.extension.requireStatusMethod
import app.morphe.patches.threads.misc.extension.threadsExtensionPatch
import app.morphe.patches.threads.misc.screenshot.holdsString
import app.morphe.patches.threads.misc.settings.settingsPatch
import app.morphe.util.addInstructionsAtControlFlowLabel
import app.morphe.util.getReference
import app.morphe.util.namedRegisters
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val PATCH = "Don't save recent searches"
internal const val RECENT_SEARCHES = "$EXTENSION_PACKAGE/search/RecentSearches;"
internal const val KEEP = "$RECENT_SEARCHES->keep()Z"

private const val USER_SESSION = "Lcom/instagram/common/session/UserSession;"
private const val OBJECT = "Ljava/lang/Object;"
private const val FUNCTION1 = "Lkotlin/jvm/functions/Function1;"

/** The endpoint Search tells about each result you open, which keeps Recent on Meta's side. */
internal const val REGISTER_RECENT = "fbsearch/register_recent_search_click/"

/** What the method sending [REGISTER_RECENT] takes first: the session, the result's id and name, and its type. */
internal val REGISTER_PARAMETERS = listOf(USER_SESSION, "Ljava/lang/String;", "Ljava/lang/String;", "I")

/** Two lines the recent searches cache logs when it can't write its list, which find its class. */
internal const val RECENT_CACHE = "RecentSearchCache"
internal const val RECENT_CACHE_FAILED = "Error saving recent searches. Clearing results."

/** The cache's add puts the new entry at the top of its list, which its remove doesn't. */
internal const val LIST_ADD_AT = "Ljava/util/List;->add(ILjava/lang/Object;)V"

/** The messages search's own Recent list. Threads keeps this class's name. */
internal const val MESSAGES_SEARCH = "Lcom/instagram/barcelona/messaging/search/data/BcnSlideSearchRepository;"

/** The messages search's add puts the new entry at the top of its list the same way. */
internal const val ABSTRACT_LIST_ADD_AT = "Ljava/util/AbstractList;->add(ILjava/lang/Object;)V"

/**
 * Keeps new searches out of Search's Recent list.
 *
 * Threads remembers a search in three places, all from Instagram's search code. Opening a result
 * calls one method that tells Meta's servers about it, which keep Recent for the account. The
 * recent searches cache's add puts the result or word at the top of the list on the phone, which
 * Search's Recent shows. The messages search keeps a Recent list of its own in its repository, and
 * its add does the same there. The extension is asked first thing in all three, and on a no each
 * returns before it does anything. All three return nothing, so leaving early needs no answer.
 *
 * 460 adds a fourth: a lambda that goes through the searches saved on the phone and tells Meta's
 * servers about each. It has its own way out for an entry with nothing to send, which reports it
 * done, so on a no the lambda takes that instead of starting the request ([SavedSearchUpload]).
 *
 * The cache's remove and clear, and the sync that fills it from the servers, aren't touched, so
 * what's already in Recent stays and clearing it works as before. Searching itself never goes
 * through these methods.
 *
 * Each anchor is a string, a kept class name or a framework call, and the patch refuses rather than
 * guessing when one of them isn't there exactly once.
 */
@Suppress("unused")
val dontSaveRecentSearchesPatch = bytecodePatch(
    name = PATCH,
    description = "Accounts and words you search for stay out of your Recent list, in Search and in messages. " +
        "Searches already there stay until you clear them. Starts off. Turn it on in HushThreads settings > Privacy.",
) {
    category("Privacy")
    dependsOn(settingsPatch)
    dependsOn(threadsExtensionPatch)
    compatibleWith(*AppCompatibilities.threads())

    execute {
        requireStatusMethod("dontSaveRecentSearches")
        // Everything is found before anything changes, so a refusal leaves the app as it was.
        val writes = listOf(registerRecentSearch(), recentSearchAdd(), messagesRecentSearchAdd())
        val upload = savedSearchUpload()
        writes.forEach { it.requireAskable() }
        val borrowed = upload.method.freeLocalsAt(PATCH, upload.request, 1, listOf(upload.exit)).single()
        writes.forEach { it.askFirst() }
        upload.askBeforeRequest(borrowed)
        enableStatus("dontSaveRecentSearches")
    }
}

private fun refuse(detail: String): Nothing = throw PatchException("$PATCH: $detail")

private fun Method.signature() = "$definingClass->$name(${parameterTypes.joinToString("")})$returnType"

private fun Method.calls(reference: String): Boolean = implementation?.instructions?.any {
    it.getReference<MethodReference>()?.toString() == reference
} == true

/** Every method that sends [REGISTER_RECENT]. */
private fun BytecodePatchContext.recentSenders(): List<MutableMethod> =
    classDefByStrings(REGISTER_RECENT, StringComparisonType.EQUALS)
        .distinctBy { it.type }
        .flatMap { classDef -> mutableClassDefBy(classDef.type).methods.filter { it.holdsString(REGISTER_RECENT) } }

/** Whether [this] takes [REGISTER_PARAMETERS] first and returns nothing: the sender for one result you open. */
internal fun Method.sendsOneResult(): Boolean =
    returnType == "V" && parameterTypes.take(REGISTER_PARAMETERS.size).map { it.toString() } == REGISTER_PARAMETERS

/** The one method that sends [REGISTER_RECENT] for a result you open, taking [REGISTER_PARAMETERS] first and returning nothing. */
internal fun BytecodePatchContext.registerRecentSearch(): MutableMethod {
    val senders = recentSenders()
    val single = senders.filter { it.sendsOneResult() }
    return single.singleOrNull()
        ?: refuse("expected one method sending \"$REGISTER_RECENT\" for a result you open, found ${single.size} of ${senders.size}")
}

/**
 * Where 460's lambda sends a search saved on the phone to Meta's servers: the [request] it starts
 * for the session it's in, and the [exit] it takes with nothing to send, which hands the function it
 * was given a done.
 */
internal class SavedSearchUpload(val method: MutableMethod, val request: Int, val exit: Int)

/**
 * The one other method sending [REGISTER_RECENT]: a function taking two objects. Redex merges it
 * with other lambdas, so its way out is told apart by what it's handed: the same boolean and the
 * same function, written in the same place, that the request's path carries.
 */
internal fun BytecodePatchContext.savedSearchUpload(): SavedSearchUpload {
    val senders = recentSenders().filterNot { it.sendsOneResult() }
    val method = senders.singleOrNull()
        ?: refuse("expected one method sending \"$REGISTER_RECENT\" for the searches saved on the phone, found ${senders.size}")
    val shape = method.parameterTypes.map { it.toString() }
    if (AccessFlags.STATIC.isSet(method.accessFlags) || method.returnType != OBJECT || shape != listOf(OBJECT, OBJECT)) {
        refuse("${method.signature()} sends \"$REGISTER_RECENT\" but has another shape")
    }
    val body = method.implementation!!.instructions.toList()
    // The request is made two instructions ahead of the endpoint it's given: the call, then its result.
    val request = body.indices.singleOrNull { body[it].getReference<StringReference>()?.string == REGISTER_RECENT }?.minus(2)
    if (request == null || request < 0 || !body[request].isStaticCall(listOf(USER_SESSION)) || body[request + 1].opcode != Opcode.MOVE_RESULT_OBJECT) {
        refuse("${method.signature()} doesn't start its request for \"$REGISTER_RECENT\" from the session just before naming it")
    }
    fun written(at: Int, register: Int) = method.reaching(at, setOf(register))
        .takeIf { it.writes.isNotEmpty() && !it.fromEntry }?.writes
    val exits = body.indices.filter { at ->
        body[at].isStaticCall(listOf("Z", FUNCTION1), "V") && body[at].namedRegisters().all { register ->
            written(at, register).let { it != null && it == written(request, register) }
        }
    }
    val exit = exits.singleOrNull() ?: refuse("${method.signature()} has ${exits.size} ways out with nothing to send, not one")
    return SavedSearchUpload(method, request, exit)
}

/** Whether [this] calls a static method taking [parameters] and, when it's given, answering [answer]. */
private fun Instruction.isStaticCall(parameters: List<String>, answer: String? = null): Boolean {
    if (opcode != Opcode.INVOKE_STATIC && opcode != Opcode.INVOKE_STATIC_RANGE) return false
    val called = getReference<MethodReference>() ?: return false
    return called.parameterTypes.map { it.toString() } == parameters && (answer == null || called.returnType == answer)
}

/** Whether [this] is the recent searches cache's add: an instance method taking an object, returning nothing, that calls [LIST_ADD_AT]. */
internal fun Method.isCacheAdd(): Boolean =
    !AccessFlags.STATIC.isSet(accessFlags) && returnType == "V" &&
        parameterTypes.map { it.toString() } == listOf("Ljava/lang/Object;") && calls(LIST_ADD_AT)

/** The recent searches cache's add, in the one class holding [RECENT_CACHE] and [RECENT_CACHE_FAILED]. */
internal fun BytecodePatchContext.recentSearchAdd(): MutableMethod {
    val caches = classDefByStrings(RECENT_CACHE_FAILED, StringComparisonType.EQUALS)
        .distinctBy { it.type }
        .map { mutableClassDefBy(it.type) }
        .filter { cache -> cache.methods.any { it.holdsString(RECENT_CACHE) } && cache.methods.any { it.holdsString(RECENT_CACHE_FAILED) } }
    val cache = caches.singleOrNull() ?: refuse("expected one class holding \"$RECENT_CACHE\", found ${caches.size}")
    val adds = cache.methods.filter { it.isCacheAdd() }
    return adds.singleOrNull() ?: refuse("expected one add in ${cache.type}, found ${adds.size}")
}

/** Whether [this] is the messages search's add: the instance method returning nothing that calls [ABSTRACT_LIST_ADD_AT]. */
internal fun Method.isMessagesAdd(): Boolean =
    !AccessFlags.STATIC.isSet(accessFlags) && returnType == "V" && calls(ABSTRACT_LIST_ADD_AT)

/** The messages search's add: the one method of [MESSAGES_SEARCH] that [isMessagesAdd]. */
internal fun BytecodePatchContext.messagesRecentSearchAdd(): MutableMethod {
    if (classDefByOrNull(MESSAGES_SEARCH) == null) refuse("$MESSAGES_SEARCH isn't in this build")
    // Read through the mutable copy, so what's checked is what the patch changes.
    val adds = mutableClassDefBy(MESSAGES_SEARCH).methods.filter { it.isMessagesAdd() }
    return adds.singleOrNull() ?: refuse("expected one add in $MESSAGES_SEARCH, found ${adds.size}")
}

/** Throws unless v0, which [askFirst] borrows, is a local nothing reads before the method writes it. */
private fun MutableMethod.requireAskable() {
    requireLocals(PATCH, 1)
    requireFreeAt(PATCH, 0, listOf(0))
    if (returnType != "V") refuse("${signature()} returns $returnType, not void")
}

/**
 * Puts [KEEP] first: on a false the method returns before doing anything, so nothing is saved or
 * sent. It borrows v0, which holds nothing before the method's own first instruction runs.
 */
private fun MutableMethod.askFirst() {
    addInstructionsWithLabels(
        0,
        """
            invoke-static { }, $KEEP
            move-result v0
            if-nez v0, :keep
            return-void
        """,
        ExternalLabel("keep", getInstruction(0)),
    )
}

/**
 * Asks [KEEP] where the request starts, on every way there, and on a false goes to the lambda's own
 * way out for an entry with nothing to send. It borrows v[borrowed], which neither path reads.
 */
private fun SavedSearchUpload.askBeforeRequest(borrowed: Int) {
    method.addInstructionsAtControlFlowLabel(
        request,
        """
            invoke-static { }, $KEEP
            move-result v$borrowed
            if-eqz v$borrowed, :nothing
        """,
        ExternalLabel("nothing", method.getInstruction(exit)),
    )
}
