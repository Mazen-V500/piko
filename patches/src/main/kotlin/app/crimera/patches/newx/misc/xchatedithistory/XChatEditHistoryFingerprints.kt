/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.xchatedithistory

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.string
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

internal const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
internal const val STRING_DESCRIPTOR = "Ljava/lang/String;"
internal const val LIST_DESCRIPTOR = "Ljava/util/List;"
internal const val CONTEXT_DESCRIPTOR = "Landroid/content/Context;"
internal const val KOTLIN_INSTANT_DESCRIPTOR = "Lkotlin/time/Instant;"
internal const val NEWX_UTILS_DESCRIPTOR = "Lapp/morphe/extension/newx/utils/NewXUtils;"

private const val ANDROID_APP_RES_ID_MIN = 0x7f000000
private const val ANDROID_APP_RES_ID_MAX = 0x7fffffff

internal val EDIT_HISTORY_ICON_CANDIDATES =
    listOf("ic_vector_history", "ic_vector_clock", "ic_vector_information_circle")

internal fun String.isAppModelDescriptor(): Boolean =
    startsWith("L") && !startsWith("Ljava/") && !startsWith("Lkotlin/") && !startsWith("Landroid/")

/** Matches NewX's X Chat `MessageActionClick` dispatcher via `"Opening message details "`. */
internal object MessageActionClickHandlerFingerprint : Fingerprint(
    returnType = "V",
    filters = listOf(string("Opening message details ")),
    custom = { method, classDef ->
        !AccessFlags.STATIC.isSet(method.accessFlags) &&
            !AccessFlags.ABSTRACT.isSet(method.accessFlags) &&
            !AccessFlags.CONSTRUCTOR.isSet(method.accessFlags) &&
            !AccessFlags.INTERFACE.isSet(classDef.accessFlags) &&
            method.parameterTypes.size == 1 &&
            method.parameterTypes[0].toString().isAppModelDescriptor()
    },
)

// R8 often outlines Kotlin data-class toString() into static StringBuilder helpers, hoisting
// const-string loads out of source order; anchor on the class prefix and match extras unordered.
private fun dmModelToStringFingerprint(
    anchor: String,
    vararg extraLiterals: String,
): Fingerprint =
    Fingerprint(
        name = "toString",
        returnType = STRING_DESCRIPTOR,
        parameters = emptyList(),
        filters = listOf(string(anchor)),
        custom = { method, _ ->
            extraLiterals.isEmpty() || method.containsStringLiterals(*extraLiterals)
        },
    )

internal val LongPressMenuToStringFingerprint = dmModelToStringFingerprint("LongPress(message=", ", canEdit=")
internal val EditItemToStringFingerprint = dmModelToStringFingerprint("EditItem(editId=", ", previousText=", ", timestamp=")
internal val MessageInfoToStringFingerprint = dmModelToStringFingerprint("MessageInfo(readStatus=", ", showTimestamp=")
internal val TextAndAttachmentToStringFingerprint = dmModelToStringFingerprint("TextAndAttachment(id=", ", messageInfo=")
internal val CopyTextActionToStringFingerprint = dmModelToStringFingerprint("CopyText(text=")

private fun staticActionMapperFingerprint(
    messageActionType: String,
    returnType: String,
    classLookup: (String) -> ClassDef?,
    extraPredicate: (Method) -> Boolean = { true },
): Fingerprint =
    Fingerprint(
        parameters = listOf(messageActionType),
        returnType = returnType,
        custom = { method, _ ->
            AccessFlags.STATIC.isSet(method.accessFlags) &&
                method.hasInstanceOfCheckForSubclassOf(messageActionType, classLookup) &&
                extraPredicate(method)
        },
    )

internal fun messageActionSortOrderFingerprint(
    messageActionType: String,
    classLookup: (String) -> ClassDef?,
): Fingerprint =
    staticActionMapperFingerprint(messageActionType, "I", classLookup) { !it.hasAndroidResourceIdConst() }

internal fun messageActionIconFingerprint(
    messageActionType: String,
    iconDescriptor: String,
    classLookup: (String) -> ClassDef?,
): Fingerprint =
    staticActionMapperFingerprint(messageActionType, iconDescriptor, classLookup)

internal fun messageActionDestructiveFingerprint(
    messageActionType: String,
    classLookup: (String) -> ClassDef?,
): Fingerprint =
    staticActionMapperFingerprint(messageActionType, "Z", classLookup)

internal fun messageActionLabelResFingerprint(
    messageActionType: String,
    classLookup: (String) -> ClassDef?,
): Fingerprint =
    staticActionMapperFingerprint(messageActionType, "I", classLookup) { it.hasAndroidResourceIdConst() }

private fun Method.hasInstanceOfCheckForSubclassOf(
    baseType: String,
    classLookup: (String) -> ClassDef?,
): Boolean =
    implementation?.instructions?.any { insn ->
        if (insn.opcode != Opcode.INSTANCE_OF) return@any false
        val target = ((insn as? ReferenceInstruction)?.reference as? TypeReference)?.type ?: return@any false
        classLookup(target)?.superclass == baseType
    } == true

private fun Method.hasAndroidResourceIdConst(): Boolean =
    implementation?.instructions?.any { insn ->
        val lit = (insn as? NarrowLiteralInstruction)?.narrowLiteral ?: return@any false
        lit in ANDROID_APP_RES_ID_MIN..ANDROID_APP_RES_ID_MAX
    } == true

/**
 * Proves statically that this method tests `instance-of` on [typeDescriptor] and never casts,
 * reads fields from, or invokes methods on it — ensuring synthetic dismissal carries zero side
 * effects (such as touching Android's clipboard).
 */
internal fun Method.referencesTypeOnlyViaInstanceOf(typeDescriptor: String): Boolean {
    val insns = implementation?.instructions ?: return false
    var sawInstanceOf = false
    for (insn in insns) {
        val ref = (insn as? ReferenceInstruction)?.reference ?: continue
        val mentionsType =
            when (ref) {
                is TypeReference -> ref.type == typeDescriptor
                is FieldReference -> ref.definingClass == typeDescriptor || ref.type == typeDescriptor
                is MethodReference ->
                    ref.definingClass == typeDescriptor ||
                        ref.returnType == typeDescriptor ||
                        ref.parameterTypes.any { it.toString() == typeDescriptor }
                else -> false
            }
        if (!mentionsType) continue
        if (insn.opcode == Opcode.INSTANCE_OF) sawInstanceOf = true else return false
    }
    return sawInstanceOf
}

internal fun Method.containsStringLiterals(vararg literals: String): Boolean {
    val loaded =
        implementation?.instructions?.mapNotNullTo(hashSetOf()) { insn ->
            if (insn.opcode == Opcode.CONST_STRING || insn.opcode == Opcode.CONST_STRING_JUMBO) {
                ((insn as? ReferenceInstruction)?.reference as? StringReference)?.string
            } else {
                null
            }
        } ?: return false
    return literals.all { it in loaded }
}
