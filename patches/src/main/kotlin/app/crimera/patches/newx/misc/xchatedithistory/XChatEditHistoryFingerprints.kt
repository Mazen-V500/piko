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
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

internal const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
internal const val STRING_DESCRIPTOR = "Ljava/lang/String;"
internal const val LIST_DESCRIPTOR = "Ljava/util/List;"
internal const val CONTEXT_DESCRIPTOR = "Landroid/content/Context;"
internal const val KOTLIN_INSTANT_DESCRIPTOR = "Lkotlin/time/Instant;"
internal const val NEWX_UTILS_DESCRIPTOR = "Lapp/morphe/extension/newx/utils/NewXUtils;"

internal const val DM_MODEL_PACKAGE_SCOPE = "Lcom/x/dm/api/model/"
internal const val DM_COMPOSABLES_PACKAGE_SCOPE = "Lcom/x/dm/chat/composables/"
internal const val DM_CHAT_COMPONENT_PACKAGE_SCOPE = "Lcom/x/dms/components/chat/"
internal const val ICON_PACKAGE_PREFIX = "Lcom/x/icons/"

internal const val HISTORY_ICON_DRAWABLE = "ic_vector_history"
internal const val CLOCK_ICON_DRAWABLE = "ic_vector_clock"
internal const val INFO_ICON_DRAWABLE = "ic_vector_information_circle"

/**
 * Matches NewX's X Chat `MessageActionClick` dispatcher (`q1.i(MessageAction)` /
 * `e1.i(MessageAction)`) via its stable debug log literal `"Opening message details "`.
 */
internal object MessageActionClickHandlerFingerprint : Fingerprint(
    definingClass = DM_CHAT_COMPONENT_PACKAGE_SCOPE,
    returnType = "V",
    filters = listOf(string("Opening message details ")),
    custom = { method, classDef ->
        !AccessFlags.STATIC.isSet(method.accessFlags) &&
            !AccessFlags.ABSTRACT.isSet(method.accessFlags) &&
            !AccessFlags.CONSTRUCTOR.isSet(method.accessFlags) &&
            !AccessFlags.INTERFACE.isSet(classDef.accessFlags) &&
            method.parameterTypes.size == 1 &&
            method.parameterTypes[0].toString().startsWith(DM_MODEL_PACKAGE_SCOPE)
    },
)

/*
 * Kotlin data-class `toString()` bodies are frequently outlined by R8 into shared static
 * `StringBuilder` helpers, which hoists `const-string` instructions out of source order (for
 * example `EditItem.toString` loads `", previousText="` before `"EditItem(editId="`). The
 * fingerprints below therefore anchor on the single leading class-name literal and verify the
 * remaining field labels order-independently via [containsStringLiterals].
 */

/**
 * Matches the X Chat `LongPress` message-action menu builder class (`g4` / `f4`) via its data-class
 * `toString()` literals.
 */
internal object LongPressMenuToStringFingerprint : Fingerprint(
    definingClass = DM_MODEL_PACKAGE_SCOPE,
    name = "toString",
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    filters = listOf(string("LongPress(message=")),
    custom = { method, _ -> method.containsStringLiterals(", canEdit=") },
)

/**
 * Matches the X Chat `EditItem` data class (`t1`) representing a single historical revision.
 */
internal object EditItemToStringFingerprint : Fingerprint(
    definingClass = DM_MODEL_PACKAGE_SCOPE,
    name = "toString",
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    filters = listOf(string("EditItem(editId=")),
    custom = { method, _ -> method.containsStringLiterals(", previousText=", ", timestamp=") },
)

/**
 * Matches the X Chat `MessageInfo` data class (`s4` / `r4`), whose `showTimestamp` holds the
 * latest edit timestamp for edited messages.
 */
internal object MessageInfoToStringFingerprint : Fingerprint(
    definingClass = DM_MODEL_PACKAGE_SCOPE,
    name = "toString",
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    filters = listOf(string("MessageInfo(readStatus=")),
    custom = { method, _ -> method.containsStringLiterals(", showTimestamp=") },
)

/**
 * Matches the concrete X Chat `TextAndAttachment` `MessageItem` implementations (`l5`/`q5`/`u5`
 * on 12.55, `k5`/`p5`/`t5` on 12.53), used to resolve the obfuscated `MessageItem` interface
 * getters (`editHistory`, `fullText`, `messageInfo`).
 */
internal object TextAndAttachmentToStringFingerprint : Fingerprint(
    definingClass = DM_MODEL_PACKAGE_SCOPE,
    name = "toString",
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    filters = listOf(string("TextAndAttachment(id=")),
    custom = { method, _ -> method.containsStringLiterals(", messageInfo=") },
)

/**
 * Matches the `CopyText` `MessageAction` subclass (`m0`), whose sole effect inside
 * `MessageActionClick` handler (`q1.i` / `e1.i`) is dismissing the open action menu state.
 */
internal object CopyTextActionToStringFingerprint : Fingerprint(
    definingClass = DM_MODEL_PACKAGE_SCOPE,
    name = "toString",
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    filters = listOf(string("CopyText(text=")),
)

/**
 * Matches the static `MessageAction -> Int` sort-order mapper (`q4.a` / `p4.a`) used by the XDS
 * message action tray when ordering menu items.
 */
internal fun messageActionSortOrderFingerprint(messageActionType: String): Fingerprint =
    Fingerprint(
        definingClass = DM_MODEL_PACKAGE_SCOPE,
        parameters = listOf(messageActionType),
        returnType = "I",
        custom = { method, _ ->
            AccessFlags.STATIC.isSet(method.accessFlags) &&
                method.hasInstanceOfCheckInPackage(DM_MODEL_PACKAGE_SCOPE)
        },
    )

/**
 * Matches the static `MessageAction -> com.x.icons.b` icon mapper (`j5.b0` / `b3.b0`).
 */
internal fun messageActionIconFingerprint(messageActionType: String): Fingerprint =
    Fingerprint(
        definingClass = DM_COMPOSABLES_PACKAGE_SCOPE,
        parameters = listOf(messageActionType),
        custom = { method, _ ->
            AccessFlags.STATIC.isSet(method.accessFlags) &&
                method.returnType.startsWith(ICON_PACKAGE_PREFIX) &&
                method.hasInstanceOfCheckInPackage(DM_MODEL_PACKAGE_SCOPE)
        },
    )

/**
 * Matches the static `MessageAction -> Boolean` destructive-style mapper (`j5.c0` / `b3.c0`).
 */
internal fun messageActionDestructiveFingerprint(messageActionType: String): Fingerprint =
    Fingerprint(
        definingClass = DM_COMPOSABLES_PACKAGE_SCOPE,
        parameters = listOf(messageActionType),
        returnType = "Z",
        custom = { method, _ ->
            AccessFlags.STATIC.isSet(method.accessFlags) &&
                method.hasInstanceOfCheckInPackage(DM_MODEL_PACKAGE_SCOPE)
        },
    )

/**
 * Matches the static `MessageAction -> Int` string-resource label mapper (`j5.d0` / `b3.d0`).
 */
internal fun messageActionLabelResFingerprint(messageActionType: String): Fingerprint =
    Fingerprint(
        definingClass = DM_COMPOSABLES_PACKAGE_SCOPE,
        parameters = listOf(messageActionType),
        returnType = "I",
        custom = { method, _ ->
            AccessFlags.STATIC.isSet(method.accessFlags) &&
                method.hasInstanceOfCheckInPackage(DM_MODEL_PACKAGE_SCOPE)
        },
    )

internal fun Method.hasInstanceOfCheckInPackage(packagePrefix: String): Boolean =
    implementation?.instructions?.any { insn ->
        insn.opcode == Opcode.INSTANCE_OF &&
            ((insn as? ReferenceInstruction)?.reference as? TypeReference)
                ?.type
                ?.startsWith(packagePrefix) == true
    } == true

internal fun Method.hasInstanceOfCheckForType(typeDescriptor: String): Boolean =
    implementation?.instructions?.any { insn ->
        insn.opcode == Opcode.INSTANCE_OF &&
            ((insn as? ReferenceInstruction)?.reference as? TypeReference)?.type == typeDescriptor
    } == true

/**
 * Returns true when every [literals] entry is loaded by a `const-string` in this method,
 * regardless of instruction order.
 */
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
