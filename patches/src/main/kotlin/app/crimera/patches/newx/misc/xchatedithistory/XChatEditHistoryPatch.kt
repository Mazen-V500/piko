/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.xchatedithistory

import app.crimera.bytecode.Block
import app.crimera.bytecode.RegisterLimit
import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.misc.extension.newXInitHook
import app.crimera.patches.newx.models.resolveNewXIconDescriptor
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXToggle
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.Constants.XCHAT_EDIT_HISTORY_ACTION_DESCRIPTOR
import app.crimera.patches.newx.utils.Constants.XCHAT_EDIT_HISTORY_HELPER_DESCRIPTOR
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.Match
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.util.cloneMutable
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val APPEND_ACTION_METHOD =
    "$XCHAT_EDIT_HISTORY_HELPER_DESCRIPTOR->appendEditHistoryAction($OBJECT_DESCRIPTOR$LIST_DESCRIPTOR)$LIST_DESCRIPTOR"
private const val MENU_LABEL_RES_METHOD =
    "$XCHAT_EDIT_HISTORY_HELPER_DESCRIPTOR->getMenuActionLabelResId()I"
private const val ON_ACTION_CLICKED_METHOD =
    "$XCHAT_EDIT_HISTORY_HELPER_DESCRIPTOR->onEditHistoryActionClicked($OBJECT_DESCRIPTOR)V"
private const val NEWX_UTILS_INIT_METHOD =
    "$NEWX_UTILS_DESCRIPTOR->initialize($CONTEXT_DESCRIPTOR)V"

// Matches MessageDetails's sort-order bucket (14) so "View edit history" appears immediately
// after "Message details" in the XDS tray and before destructive actions.
private const val EDIT_HISTORY_SORT_ORDER = 14
private const val NOT_EDIT_HISTORY_LABEL = "piko_not_xchat_edit_history"

/**
 * Restores X Chat (Direct Messages) edit history visibility on Android by adding a
 * "View edit history" option to the long-press action menu of edited messages, rendering every
 * prior version and the current version with exact timestamps in chronological order.
 */
@Suppress("unused")
val newXShowXChatEditHistoryPatch =
    patch(
        name = "NewX: Show X Chat edit history",
        description =
            "Adds a View edit history option to the long-press menu of edited X Chat messages showing previous versions and timestamps.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        dependsOn(newXExtensionPatch)

        newXToggle(
            id = "newx.content.xchat_edit_history",
            category = Categories.CONTENT,
            strings = settingStrings("piko_newx_xchat_edit_history_title", summary = "piko_newx_xchat_edit_history_summary"),
            order = 370,
            defaultValue = true,
        )

        execute {
            val classLookup: (String) -> ClassDef? = { descriptor -> classDefByOrNull(descriptor) }

            val actionHandlerMatch = requireSingleMethod("MessageActionClick handler", MessageActionClickHandlerFingerprint)
            val messageActionType = actionHandlerMatch.originalMethod.parameterTypes[0].toString()
            val iconDescriptor = resolveNewXIconDescriptor()

            val sortOrderMatch = requireSingleMethod("MessageAction sort-order mapper", messageActionSortOrderFingerprint(messageActionType, classLookup))
            val iconMatch = requireSingleMethod("MessageAction icon mapper", messageActionIconFingerprint(messageActionType, iconDescriptor, classLookup))
            val destructiveMatch = requireSingleMethod("MessageAction destructive mapper", messageActionDestructiveFingerprint(messageActionType, classLookup))
            val labelResMatch = requireSingleMethod("MessageAction label resource mapper", messageActionLabelResFingerprint(messageActionType, classLookup))

            val longPressMenu = resolveLongPressMenu()
            val editItemModel = resolveEditItemModel()
            val messageInfoModel = resolveOptionalMessageInfoModel()
            val messageItemGetters = resolveMessageItemGetters(longPressMenu.messageItemInterfaceType, messageInfoModel?.type, classLookup)
            val instantEpochMillisMethod = resolveInstantEpochMillisMethod(classLookup)
            val historyIconField = resolveEditHistoryIconField(iconDescriptor)
            val copyTextDismissCtor = resolveOptionalCopyTextDismissCtor(messageActionType, actionHandlerMatch.originalMethod)

            wireNewXUtilsInitIfNeeded()
            attachMessageActionSuperclass(messageActionType)

            patchHelperBridges(
                helperClass = mutableClassDefBy(XCHAT_EDIT_HISTORY_HELPER_DESCRIPTOR),
                longPress = longPressMenu,
                messageGetters = messageItemGetters,
                editItem = editItemModel,
                messageInfo = messageInfoModel,
                instantEpochMillisMethod = instantEpochMillisMethod,
            )

            // 1. Append XChatEditHistoryAction in LongPress.buildActions() for edited messages only.
            hookLongPressBuildActions(mutableClassDefBy(longPressMenu.type), longPressMenu.buildActionsMethod)

            // 2. Handle XChatEditHistoryAction in sort-order, icon, destructive, and label mappers.
            hookStaticMessageActionMapper(sortOrderMatch) { reg ->
                constInt(reg, EDIT_HISTORY_SORT_ORDER)
                returnValue(reg)
            }
            hookStaticMessageActionMapper(iconMatch) { reg ->
                sget(reg, historyIconField)
                returnObject(reg)
            }
            hookStaticMessageActionMapper(destructiveMatch) { reg ->
                constInt(reg, 0)
                returnValue(reg)
            }
            val labelResRef = methodReference(MENU_LABEL_RES_METHOD)
            hookStaticMessageActionMapper(labelResMatch) { reg ->
                invokeStatic(labelResRef)
                moveResult(reg, "I")
                returnValue(reg)
            }

            // 3. Intercept XChatEditHistoryAction in MessageActionClick handler and dismiss menu.
            hookActionClickHandler(actionHandlerMatch.classDef, actionHandlerMatch.method, copyTextDismissCtor)
        }
    }

private fun requireSingleMethod(label: String, fingerprint: Fingerprint): Match =
    requireExactlyOne("NewX X Chat $label", fingerprint.matchAllOrNull().orEmpty()) {
        "${it.originalClassDef.type}->${it.originalMethod.name}"
    }

private fun MutableClass.expandRegisters(method: MutableMethod, extra: Int): MutableMethod =
    if (extra <= 0) {
        method
    } else {
        method.cloneMutable(additionalRegisters = extra).also { expanded ->
            methods.remove(method)
            methods.add(expanded)
        }
    }

private fun wireNewXUtilsInitIfNeeded() {
    val applicationOnCreate = newXInitHook.fingerprint.method
    val alreadyInitialized =
        applicationOnCreate.instructions.any { insn ->
            insn.opcode == Opcode.INVOKE_STATIC &&
                insn.getReference<MethodReference>()?.toString() == NEWX_UTILS_INIT_METHOD
        }
    if (!alreadyInitialized) {
        applicationOnCreate.insertHook(0, relocateBranchTargets = false) {
            invokeStatic(methodReference(NEWX_UTILS_INIT_METHOD), applicationOnCreate.p0Register)
        }
    }
}

/**
 * Hooks every `return-object` of `LongPress.buildActions()` to append `XChatEditHistoryAction`.
 *
 * R8 reuses `p0` (`this`) mid-method for `pendingMessage` (null on sent messages), so expanding
 * the frame by at least 1 register via [cloneMutable] leaves the shifted `p0` untouched across
 * the method body while guaranteeing at least 3 low registers for return-site scratch use.
 */
private fun hookLongPressBuildActions(
    ownerClass: MutableClass,
    originalMethod: MutableMethod,
) {
    val buildActionsMethod = ownerClass.expandRegisters(originalMethod, maxOf(1, 3 - originalMethod.p0Register))
    val returnIndices = buildActionsMethod.instructions.indices.filter {
        buildActionsMethod.instructions[it].opcode == Opcode.RETURN_OBJECT
    }
    if (returnIndices.isEmpty()) {
        throw PatchException("NewX LongPress.buildActions() has no return-object instructions")
    }
    val preservedThisReg = buildActionsMethod.p0Register
    val appendRef = methodReference(APPEND_ACTION_METHOD)

    for (returnIndex in returnIndices.asReversed()) {
        val retReg = (buildActionsMethod.instructions[returnIndex] as OneRegisterInstruction).registerA
        buildActionsMethod.insertHook(
            index = returnIndex,
            excludedRegisters = listOf(preservedThisReg, retReg),
            relocateBranchTargets = true,
        ) {
            val selfLow = scratchRegister(RegisterLimit.FOUR_BIT)
            val listLow = scratchRegister(RegisterLimit.FOUR_BIT)
            move(selfLow, preservedThisReg, OBJECT_DESCRIPTOR)
            move(listLow, retReg, OBJECT_DESCRIPTOR)
            invokeStatic(appendRef, selfLow, listLow)
            moveResult(listLow, LIST_DESCRIPTOR)
            move(retReg, listLow, OBJECT_DESCRIPTOR)
        }
    }
}

/** Prepends an `instance-of XChatEditHistoryAction` guard to a static `(MessageAction) -> R` mapper. */
private fun hookStaticMessageActionMapper(
    match: Match,
    emitMatchedReturn: Block.(resultReg: Int) -> Unit,
) {
    val method = match.classDef.expandRegisters(match.method, if (match.method.p0Register == 0) 1 else 0)
    val actionReg = method.p0Register
    method.insertHook(index = 0, excludedRegisters = listOf(actionReg), relocateBranchTargets = false) {
        val action4Bit =
            if (actionReg < 16) actionReg
            else scratchRegister(RegisterLimit.FOUR_BIT).also { move(it, actionReg, OBJECT_DESCRIPTOR) }
        val matchReg = scratchRegister(RegisterLimit.FOUR_BIT)
        instanceOf(matchReg, action4Bit, XCHAT_EDIT_HISTORY_ACTION_DESCRIPTOR)
        ifEqz(matchReg, Target.Local(NOT_EDIT_HISTORY_LABEL))
        emitMatchedReturn(matchReg)
        label(NOT_EDIT_HISTORY_LABEL)
    }
}

private fun hookActionClickHandler(
    ownerClass: MutableClass,
    originalMethod: MutableMethod,
    copyTextDismissCtor: MethodReference?,
) {
    val neededLocals = if (copyTextDismissCtor != null) 3 else 2
    val method = ownerClass.expandRegisters(originalMethod, neededLocals - originalMethod.p0Register)
    val thisReg = method.p0Register
    val actionReg = thisReg + 1
    val onClickRef = methodReference(ON_ACTION_CLICKED_METHOD)
    method.insertHook(index = 0, excludedRegisters = listOf(thisReg, actionReg), relocateBranchTargets = false) {
        val actionLow = scratchRegister(RegisterLimit.FOUR_BIT)
        val matchReg = scratchRegister(RegisterLimit.FOUR_BIT)
        move(actionLow, actionReg, OBJECT_DESCRIPTOR)
        instanceOf(matchReg, actionLow, XCHAT_EDIT_HISTORY_ACTION_DESCRIPTOR)
        ifEqz(matchReg, Target.Local(NOT_EDIT_HISTORY_LABEL))
        invokeStatic(onClickRef, actionLow)
        if (copyTextDismissCtor != null) {
            val falseReg = scratchRegister(RegisterLimit.FOUR_BIT)
            newInstance(actionLow, copyTextDismissCtor.definingClass)
            constString(matchReg, "")
            constInt(falseReg, 0)
            invokeDirect(copyTextDismissCtor, actionLow, matchReg, falseReg)
            move(actionReg, actionLow, OBJECT_DESCRIPTOR)
        } else {
            returnVoid()
        }
        label(NOT_EDIT_HISTORY_LABEL)
    }
}
