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
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXToggle
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.Constants.XCHAT_EDIT_HISTORY_ACTION_DESCRIPTOR
import app.crimera.patches.newx.utils.Constants.XCHAT_EDIT_HISTORY_HELPER_DESCRIPTOR
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.AppTarget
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
        compatibleWith(
            COMPATIBILITY_NEW_X.including(
                AppTarget(version = "12.53.0-prod.01", minSdk = 32),
                AppTarget(version = "12.55.0-beta.01", minSdk = 32),
            ),
        )
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        newXToggle(
            id = "newx.content.xchat_edit_history",
            category = Categories.CONTENT,
            strings = settingStrings("piko_newx_xchat_edit_history"),
            order = 370,
            defaultValue = true,
        )

        execute {
            val classLookup: (String) -> ClassDef? = { descriptor -> classDefByOrNull(descriptor) }

            val actionHandlerMatch =
                requireExactlyOne(
                    "NewX X Chat MessageActionClick handler",
                    MessageActionClickHandlerFingerprint.matchAllOrNull().orEmpty(),
                ) { "${it.originalClassDef.type}->${it.originalMethod.name}" }
            val actionHandlerMethod = actionHandlerMatch.method
            val messageActionType = actionHandlerMatch.originalMethod.parameterTypes[0].toString()

            val sortOrderMatch =
                requireExactlyOne(
                    "NewX X Chat MessageAction sort-order mapper",
                    messageActionSortOrderFingerprint(messageActionType).matchAllOrNull().orEmpty(),
                ) { "${it.originalClassDef.type}->${it.originalMethod.name}" }
            val iconMatch =
                requireExactlyOne(
                    "NewX X Chat MessageAction icon mapper",
                    messageActionIconFingerprint(messageActionType).matchAllOrNull().orEmpty(),
                ) { "${it.originalClassDef.type}->${it.originalMethod.name}" }
            val destructiveMatch =
                requireExactlyOne(
                    "NewX X Chat MessageAction destructive mapper",
                    messageActionDestructiveFingerprint(messageActionType).matchAllOrNull().orEmpty(),
                ) { "${it.originalClassDef.type}->${it.originalMethod.name}" }
            val labelResMatch =
                requireExactlyOne(
                    "NewX X Chat MessageAction label resource mapper",
                    messageActionLabelResFingerprint(messageActionType).matchAllOrNull().orEmpty(),
                ) { "${it.originalClassDef.type}->${it.originalMethod.name}" }

            val longPressMenu = resolveLongPressMenu(classLookup)
            val editItemModel = resolveEditItemModel(classLookup)
            val messageInfoModel = resolveOptionalMessageInfoModel(classLookup)
            val messageItemGetters =
                resolveMessageItemGetters(
                    messageItemType = longPressMenu.messageItemInterfaceType,
                    messageInfoType = messageInfoModel?.type,
                    classLookup = classLookup,
                )
            val instantEpochMillisMethod = resolveInstantEpochMillisMethod(classLookup)
            val historyIconField = resolveEditHistoryIconField(iconMatch.originalMethod.returnType)
            val copyTextDismissCtor =
                resolveOptionalCopyTextDismissCtor(
                    messageActionType = messageActionType,
                    actionHandlerMethod = actionHandlerMatch.originalMethod,
                )

            // Ensure Activity tracking is initialized even when this patch is applied standalone.
            wireNewXUtilsInitIfNeeded()

            // Subclass X Chat's sealed MessageAction base class cleanly.
            attachMessageActionSuperclass(messageActionType)

            // Populate zero-reflection model bridges on XChatEditHistoryHelper.
            val helperClass = mutableClassDefBy(XCHAT_EDIT_HISTORY_HELPER_DESCRIPTOR)
            patchHelperBridges(
                helperClass = helperClass,
                longPress = longPressMenu,
                messageGetters = messageItemGetters,
                editItem = editItemModel,
                messageInfo = messageInfoModel,
                instantEpochMillisMethod = instantEpochMillisMethod,
            )

            // 1. Append XChatEditHistoryAction in LongPress.buildActions() for edited messages only.
            hookLongPressBuildActions(mutableClassDefBy(longPressMenu.type), longPressMenu.buildActionsMethod)

            // 2. Handle XChatEditHistoryAction in sort-order, icon, destructive, and label mappers.
            hookStaticMessageActionMapper(sortOrderMatch.classDef, sortOrderMatch.method) { resultReg ->
                constInt(resultReg, EDIT_HISTORY_SORT_ORDER)
                returnValue(resultReg)
            }
            hookStaticMessageActionMapper(iconMatch.classDef, iconMatch.method) { resultReg ->
                sget(resultReg, historyIconField)
                returnObject(resultReg)
            }
            hookStaticMessageActionMapper(destructiveMatch.classDef, destructiveMatch.method) { resultReg ->
                constInt(resultReg, 0)
                returnValue(resultReg)
            }
            val labelResRef = methodReference(MENU_LABEL_RES_METHOD)
            hookStaticMessageActionMapper(labelResMatch.classDef, labelResMatch.method) { resultReg ->
                invokeStatic(labelResRef)
                moveResult(resultReg, "I")
                returnValue(resultReg)
            }

            // 3. Intercept XChatEditHistoryAction in MessageActionClick handler and dismiss menu.
            hookActionClickHandler(actionHandlerMatch.classDef, actionHandlerMethod, copyTextDismissCtor)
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
            invokeStatic(
                methodReference(NEWX_UTILS_INIT_METHOD),
                applicationOnCreate.p0Register,
            )
        }
    }
}

/**
 * Hooks every `return-object` of `LongPress.buildActions()` (`f4.a` / `g4.a`) to append
 * `XChatEditHistoryAction` for edited messages.
 *
 * R8 reuses `p0` (`this`) mid-method for `pendingMessage` (which is `null` on all sent messages),
 * so we first expand the frame by 1 register via [cloneMutable]: `cloneMutable` shifts `p0` up by
 * 1 and copies it into the original `p0` slot at entry, leaving the shifted `p0` untouched across
 * the entire method body so every return site still holds the pristine `LongPress` instance.
 */
private fun hookLongPressBuildActions(
    ownerClass: MutableClass,
    originalMethod: MutableMethod,
) {
    val buildActionsMethod =
        originalMethod.cloneMutable(additionalRegisters = 1).also { expanded ->
            ownerClass.methods.remove(originalMethod)
            ownerClass.methods.add(expanded)
        }
    val returnIndices =
        buildActionsMethod.instructions.indices.filter { index ->
            buildActionsMethod.instructions[index].opcode == Opcode.RETURN_OBJECT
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

/**
 * Prepends an `instance-of XChatEditHistoryAction` guard to a static `(MessageAction) -> R`
 * mapper method. Passes `p0` directly to `instance-of` whenever it fits in 4 bits (`< 16`) so
 * 2-register mappers (such as `q4.a` / `p4.a` / `j5.c0` with `v0` local + `v1` param) only need
 * a single 4-bit scratch register; falls back to copying `p0` low when `p0 >= 16` or expanding
 * the frame with [cloneMutable] when `p0 == 0`.
 */
private fun hookStaticMessageActionMapper(
    ownerClass: MutableClass,
    originalMethod: MutableMethod,
    emitMatchedReturn: Block.(resultReg: Int) -> Unit,
) {
    val method =
        if (originalMethod.p0Register == 0) {
            originalMethod.cloneMutable(additionalRegisters = 1).also { expanded ->
                ownerClass.methods.remove(originalMethod)
                ownerClass.methods.add(expanded)
            }
        } else {
            originalMethod
        }
    val actionReg = method.p0Register
    method.insertHook(
        index = 0,
        excludedRegisters = listOf(actionReg),
        relocateBranchTargets = false,
    ) {
        val action4Bit =
            if (actionReg < 16) {
                actionReg
            } else {
                scratchRegister(RegisterLimit.FOUR_BIT).also { low ->
                    move(low, actionReg, OBJECT_DESCRIPTOR)
                }
            }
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
    val method =
        if (originalMethod.p0Register < neededLocals) {
            originalMethod.cloneMutable(additionalRegisters = neededLocals - originalMethod.p0Register).also { expanded ->
                ownerClass.methods.remove(originalMethod)
                ownerClass.methods.add(expanded)
            }
        } else {
            originalMethod
        }
    val thisReg = method.p0Register
    val actionReg = thisReg + 1
    val onClickRef = methodReference(ON_ACTION_CLICKED_METHOD)
    method.insertHook(
        index = 0,
        excludedRegisters = listOf(thisReg, actionReg),
        relocateBranchTargets = false,
    ) {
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
