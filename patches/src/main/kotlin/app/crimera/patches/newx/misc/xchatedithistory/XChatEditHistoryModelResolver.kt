/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.xchatedithistory

import app.crimera.bytecode.Target
import app.crimera.patches.common.OBJECT_MOVE_OPCODES
import app.crimera.patches.common.parameterDescriptors
import app.crimera.patches.common.requireAtMostOne
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.semantic.patchBooleanFieldGetter
import app.crimera.patches.common.semantic.patchObjectFieldGetter
import app.crimera.patches.newx.models.patchBridge
import app.crimera.patches.newx.models.requireBridge
import app.crimera.patches.newx.models.requirePublicFields
import app.crimera.patches.newx.settings.resolveNewXIconField
import app.crimera.patches.newx.utils.Constants.XCHAT_EDIT_HISTORY_ACTION_DESCRIPTOR
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.numberOfParameterRegisters
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.registersUsed
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MethodImplementationBuilder
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.OffsetInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference

private const val STRING_BUILDER_DESCRIPTOR = "Ljava/lang/StringBuilder;"

private val SCALAR_MOVE_OPCODES = setOf(Opcode.MOVE, Opcode.MOVE_FROM16, Opcode.MOVE_16)
private val WIDE_MOVE_OPCODES = setOf(Opcode.MOVE_WIDE, Opcode.MOVE_WIDE_FROM16, Opcode.MOVE_WIDE_16)
private val IGET_OPCODES =
    setOf(
        Opcode.IGET,
        Opcode.IGET_WIDE,
        Opcode.IGET_OBJECT,
        Opcode.IGET_BOOLEAN,
        Opcode.IGET_BYTE,
        Opcode.IGET_CHAR,
        Opcode.IGET_SHORT,
    )
private val VIRTUAL_INVOKES = setOf(Opcode.INVOKE_VIRTUAL, Opcode.INVOKE_VIRTUAL_RANGE)
private val DIRECT_INVOKES = setOf(Opcode.INVOKE_DIRECT, Opcode.INVOKE_DIRECT_RANGE)
private val STATIC_INVOKES = setOf(Opcode.INVOKE_STATIC, Opcode.INVOKE_STATIC_RANGE)

internal data class ResolvedLongPressMenu(
    val type: String,
    val messageField: FieldReference,
    val messageItemInterfaceType: String,
    val buildActionsMethod: MutableMethod,
)

internal data class ResolvedMessageItemGetters(
    val messageItemType: String,
    val editHistoryGetter: MethodReference,
    val createdGetter: MethodReference?,
    val fullTextGetter: MethodReference?,
    val textContentGetter: MethodReference?,
    val messageInfoGetter: MethodReference?,
)

internal data class ResolvedEditItemModel(
    val type: String,
    val previousTextField: FieldReference,
    val timestampField: FieldReference,
)

internal data class ResolvedMessageInfoModel(
    val type: String,
    val showTimestampField: FieldReference,
    val showEditedField: FieldReference?,
)

internal sealed interface ToStringToken {
    data class Literal(val text: String) : ToStringToken
    data class Field(val reference: FieldReference) : ToStringToken
}

private sealed interface AbstractValue {
    object Receiver : AbstractValue
    data class StringLiteral(val text: String) : AbstractValue
    data class FieldRead(val reference: FieldReference) : AbstractValue
    data class Builder(val tokens: MutableList<ToStringToken>) : AbstractValue
    object Unknown : AbstractValue
}

/**
 * Rewrites `XChatEditHistoryAction` to directly extend NewX's resolved `MessageAction` abstract
 * base class (`c1`), widening `MessageAction` to public non-final and ensuring a public no-arg
 * `<init>()V` exists (synthesizing one when R8 stripped it) so `XChatEditHistoryAction.<init>`
 * invokes its direct superclass constructor on every Android ART verifier version.
 */
internal fun attachMessageActionSuperclass(messageActionType: String) {
    val baseClass = mutableClassDefBy(messageActionType)
    if (AccessFlags.INTERFACE.isSet(baseClass.accessFlags)) {
        throw PatchException("NewX MessageAction base type is unexpectedly an interface: $messageActionType")
    }
    val nonAbstractMethods = baseClass.methods.filter { AccessFlags.ABSTRACT.isSet(it.accessFlags) }
    if (nonAbstractMethods.isNotEmpty()) {
        throw PatchException(
            "NewX MessageAction base type has abstract methods: ${nonAbstractMethods.joinToString()}",
        )
    }

    val widenedClassFlags =
        (baseClass.accessFlags and AccessFlags.PRIVATE.value.inv() and AccessFlags.PROTECTED.value.inv() and AccessFlags.FINAL.value.inv()) or
            AccessFlags.PUBLIC.value
    baseClass.accessFlags = widenedClassFlags

    val baseCtor =
        requireAtMostOne(
            "NewX MessageAction no-arg constructor on $messageActionType",
            baseClass.methods.filter { method ->
                method.name == "<init>" &&
                    method.returnType == "V" &&
                    method.parameterTypes.isEmpty()
            },
        )
    val hasAnyCtor = baseClass.methods.any { it.name == "<init>" }
    if (baseCtor == null && hasAnyCtor) {
        throw PatchException("NewX MessageAction base type has no no-arg constructor: $messageActionType")
    }

    val actionClass = mutableClassDefBy(XCHAT_EDIT_HISTORY_ACTION_DESCRIPTOR)
    actionClass.setSuperClass(messageActionType)

    if (baseCtor == null) {
        // R8 strips the empty <init>()V on abstract MessageAction (`c1`). Synthesize a clean
        // public <init>()V { super(); } on `c1` so our cross-package subclass invokes its direct
        // superclass constructor and satisfies strict ART/JVM verifiers everywhere.
        val ctorImpl =
            MethodImplementationBuilder(1).apply {
                addInstruction(
                    BuilderInstruction35c(
                        Opcode.INVOKE_DIRECT,
                        1,
                        0,
                        0,
                        0,
                        0,
                        0,
                        ImmutableMethodReference(OBJECT_DESCRIPTOR, "<init>", emptyList(), "V"),
                    ),
                )
                addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
            }.methodImplementation
        baseClass.methods.add(
            MutableMethod(
                ImmutableMethod(
                    messageActionType,
                    "<init>",
                    emptyList(),
                    "V",
                    AccessFlags.PUBLIC.value or AccessFlags.CONSTRUCTOR.value,
                    emptySet(),
                    emptySet(),
                    ctorImpl,
                ),
            ),
        )
    } else {
        baseCtor.accessFlags =
            (baseCtor.accessFlags and AccessFlags.PRIVATE.value.inv() and AccessFlags.PROTECTED.value.inv()) or
                AccessFlags.PUBLIC.value
    }
    val actionCtor =
        requireExactlyOne(
            "XChatEditHistoryAction(Object) constructor",
            actionClass.methods.filter { method ->
                method.name == "<init>" &&
                    method.returnType == "V" &&
                    method.parameterDescriptors() == listOf(OBJECT_DESCRIPTOR)
            },
        )
    val superInitIndex =
        requireExactlyOne(
            "Object.<init>() call in XChatEditHistoryAction.<init>",
            actionCtor.instructions.indices.filter { index ->
                val insn = actionCtor.instructions[index]
                val ref = insn.getReference<MethodReference>()
                insn.opcode == Opcode.INVOKE_DIRECT &&
                    ref?.definingClass == OBJECT_DESCRIPTOR &&
                    ref.name == "<init>" &&
                    ref.parameterTypes.isEmpty()
            },
        )
    val receiverReg =
        actionCtor.instructions[superInitIndex].registersUsed.singleOrNull()
            ?: throw PatchException("XChatEditHistoryAction super.<init> does not have a single receiver register")

    actionCtor.replaceInstruction(
        superInitIndex,
        BuilderInstruction35c(
            Opcode.INVOKE_DIRECT,
            1,
            receiverReg,
            0,
            0,
            0,
            0,
            ImmutableMethodReference(messageActionType, "<init>", emptyList(), "V"),
        ),
    )
}

internal fun resolveLongPressMenu(classLookup: (String) -> ClassDef?): ResolvedLongPressMenu {
    val match =
        requireExactlyOne(
            "NewX X Chat LongPress.toString",
            LongPressMenuToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val longPressType = match.classDef.type
    val tokens = extractToStringTokens(match.originalMethod, classLookup)
    val messageField = requireTokenField(tokens, "LongPress(message=", "LongPress.message")
    if (!messageField.type.startsWith(DM_MODEL_PACKAGE_SCOPE)) {
        throw PatchException("NewX LongPress.message has unexpected type: $messageField")
    }

    val mutableLongPress = mutableClassDefBy(longPressType)
    mutableLongPress.requirePublicFields(listOf(messageField))

    val buildActionsMethod =
        requireExactlyOne(
            "NewX LongPress.buildActions() returning List on $longPressType",
            mutableLongPress.methods.filter { method ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    !AccessFlags.ABSTRACT.isSet(method.accessFlags) &&
                    !AccessFlags.CONSTRUCTOR.isSet(method.accessFlags) &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == LIST_DESCRIPTOR
            },
        ) { "${it.definingClass}->${it.name}" }

    return ResolvedLongPressMenu(
        type = longPressType,
        messageField = messageField,
        messageItemInterfaceType = messageField.type,
        buildActionsMethod = buildActionsMethod,
    )
}

internal fun resolveEditItemModel(classLookup: (String) -> ClassDef?): ResolvedEditItemModel {
    val match =
        requireExactlyOne(
            "NewX X Chat EditItem.toString",
            EditItemToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val editItemType = match.classDef.type
    val tokens = extractToStringTokensOrNull(match.originalMethod, classLookup)
    val previousTextField =
        tokens?.let { optionalTokenField(it, ", previousText=", "EditItem.previousText") }
            ?: resolveEditItemPreviousTextStructurally(match.originalClassDef)
    val timestampField =
        tokens?.let { optionalTokenField(it, ", timestamp=", "EditItem.timestamp") }
            ?: resolveSingleInstanceFieldOfType(match.originalClassDef, KOTLIN_INSTANT_DESCRIPTOR, "EditItem.timestamp")

    if (previousTextField.type != STRING_DESCRIPTOR) {
        throw PatchException("NewX EditItem.previousText is not String: $previousTextField")
    }
    if (timestampField.type != KOTLIN_INSTANT_DESCRIPTOR) {
        throw PatchException("NewX EditItem.timestamp is not Instant: $timestampField")
    }

    mutableClassDefBy(editItemType).requirePublicFields(listOf(previousTextField, timestampField))

    return ResolvedEditItemModel(
        type = editItemType,
        previousTextField = previousTextField,
        timestampField = timestampField,
    )
}

private fun resolveSingleInstanceFieldOfType(
    classDef: ClassDef,
    fieldType: String,
    semanticName: String,
): FieldReference =
    requireExactlyOne(
        "NewX $semanticName instance field of type $fieldType on ${classDef.type}",
        classDef.fields.filter { field ->
            !AccessFlags.STATIC.isSet(field.accessFlags) && field.type == fieldType
        },
    ) { "${it.definingClass}->${it.name}" }

/**
 * Structural fallback for `EditItem.previousText`: the `String` field assigned from the second
 * parameter of the primary `(String editId, String previousText, List entities, Instant)` ctor.
 */
private fun resolveEditItemPreviousTextStructurally(classDef: ClassDef): FieldReference {
    val ctor =
        requireExactlyOne(
            "NewX EditItem(String, String, List, Instant) constructor on ${classDef.type}",
            classDef.methods.filter { method ->
                method.name == "<init>" &&
                    method.parameterDescriptors() ==
                    listOf(STRING_DESCRIPTOR, STRING_DESCRIPTOR, LIST_DESCRIPTOR, KOTLIN_INSTANT_DESCRIPTOR)
            },
        ) { "${it.definingClass}->${it.name}" }
    val impl = ctor.implementation ?: throw PatchException("NewX EditItem constructor has no implementation")
    // p0 = this, p1 = editId, p2 = previousText.
    val previousTextParamReg = impl.registerCount - ctor.numberOfParameterRegisters + 2
    val assignments =
        impl.instructions.filter { insn ->
            insn.opcode == Opcode.IPUT_OBJECT &&
                (insn as TwoRegisterInstruction).registerA == previousTextParamReg &&
                insn.getReference<FieldReference>()?.let { ref ->
                    ref.definingClass == classDef.type && ref.type == STRING_DESCRIPTOR
                } == true
        }
    val assignment = requireExactlyOne("NewX EditItem.previousText ctor assignment", assignments)
    return assignment.getReference<FieldReference>()
        ?: throw PatchException("NewX EditItem.previousText assignment has no field reference")
}

internal fun resolveOptionalMessageInfoModel(classLookup: (String) -> ClassDef?): ResolvedMessageInfoModel? {
    val match =
        requireAtMostOne(
            "NewX X Chat MessageInfo.toString",
            MessageInfoToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type } ?: return null
    val tokens = extractToStringTokensOrNull(match.originalMethod, classLookup) ?: return null
    val showTimestampField = optionalTokenField(tokens, ", showTimestamp=", "MessageInfo.showTimestamp") ?: return null
    if (showTimestampField.type != KOTLIN_INSTANT_DESCRIPTOR) {
        return null
    }
    val showEditedField =
        optionalTokenField(tokens, ", showEdited=", "MessageInfo.showEdited")
            ?.takeIf { it.type == "Z" }
    mutableClassDefBy(match.classDef.type).requirePublicFields(listOfNotNull(showTimestampField, showEditedField))
    return ResolvedMessageInfoModel(
        type = match.classDef.type,
        showTimestampField = showTimestampField,
        showEditedField = showEditedField,
    )
}

internal fun resolveMessageItemGetters(
    messageItemType: String,
    messageInfoType: String?,
    classLookup: (String) -> ClassDef?,
): ResolvedMessageItemGetters {
    val messageItemInterface =
        classLookup(messageItemType)
            ?: throw PatchException("NewX MessageItem interface not found: $messageItemType")
    if (!AccessFlags.INTERFACE.isSet(messageItemInterface.accessFlags)) {
        throw PatchException("NewX MessageItem is not an interface: $messageItemType")
    }

    val interfaceHierarchy = collectInterfaceHierarchy(messageItemType, classLookup)

    val concreteMatches =
        TextAndAttachmentToStringFingerprint.matchAllOrNull()
            .orEmpty()
            .filter { match -> implementsInterface(match.originalClassDef, messageItemType, classLookup) }
    if (concreteMatches.isEmpty()) {
        throw PatchException("No NewX TextAndAttachment implementation found for $messageItemType")
    }

    val editHistoryCandidates = mutableListOf<MethodReference>()
    val createdCandidates = mutableListOf<MethodReference>()
    val fullTextCandidates = mutableListOf<MethodReference>()
    val textContentCandidates = mutableListOf<MethodReference>()
    val messageInfoCandidates = mutableListOf<MethodReference>()

    for (match in concreteMatches) {
        val concreteClass = match.originalClassDef
        val concreteTokens = extractToStringTokensOrNull(match.originalMethod, classLookup) ?: continue

        optionalTokenField(concreteTokens, ", editHistory=", "TextAndAttachment.editHistory")?.let { field ->
            resolveOptionalInterfaceGetterForField(
                concreteClass = concreteClass,
                field = field,
                expectedReturnType = LIST_DESCRIPTOR,
                interfaceHierarchy = interfaceHierarchy,
                semanticName = "MessageItem.editHistory()",
            )?.let { editHistoryCandidates.add(it) }
        }

        optionalTokenField(concreteTokens, ", created=", "TextAndAttachment.created")?.let { field ->
            resolveOptionalInterfaceGetterForField(
                concreteClass = concreteClass,
                field = field,
                expectedReturnType = KOTLIN_INSTANT_DESCRIPTOR,
                interfaceHierarchy = interfaceHierarchy,
                semanticName = "MessageItem.created()",
            )?.let { createdCandidates.add(it) }
        }

        optionalTokenField(concreteTokens, ", fullText=", "TextAndAttachment.fullText")?.let { field ->
            resolveOptionalInterfaceGetterForField(
                concreteClass = concreteClass,
                field = field,
                expectedReturnType = STRING_DESCRIPTOR,
                interfaceHierarchy = interfaceHierarchy,
                semanticName = "MessageItem.fullText()",
            )?.let { fullTextCandidates.add(it) }
        }

        optionalTokenField(concreteTokens, ", textContent=", "TextAndAttachment.textContent")?.let { field ->
            resolveOptionalInterfaceGetterForField(
                concreteClass = concreteClass,
                field = field,
                expectedReturnType = STRING_DESCRIPTOR,
                interfaceHierarchy = interfaceHierarchy,
                semanticName = "MessageItem.getTextContent()",
            )?.let { textContentCandidates.add(it) }
        }

        if (messageInfoType != null) {
            optionalTokenField(concreteTokens, ", messageInfo=", "TextAndAttachment.messageInfo")?.let { field ->
                resolveOptionalInterfaceGetterForField(
                    concreteClass = concreteClass,
                    field = field,
                    expectedReturnType = messageInfoType,
                    interfaceHierarchy = interfaceHierarchy,
                    semanticName = "MessageItem.messageInfo()",
                )?.let { messageInfoCandidates.add(it) }
            }
        }
    }

    val editHistoryGetter =
        requireExactlyOne(
            "NewX MessageItem.editHistory() getter",
            editHistoryCandidates.distinctBy { it.toString() },
        ) { "${it.definingClass}->${it.name}" }

    val createdGetter =
        requireAtMostOne(
            "NewX MessageItem.created() getter",
            createdCandidates.distinctBy { it.toString() },
        ) { "${it.definingClass}->${it.name}" }
            ?: resolveOptionalUniqueInterfaceMethod(
                interfaceHierarchy = interfaceHierarchy,
                expectedReturnType = KOTLIN_INSTANT_DESCRIPTOR,
                semanticName = "MessageItem.created()",
            )

    val fullTextGetter =
        requireAtMostOne(
            "NewX MessageItem.fullText() getter",
            fullTextCandidates.distinctBy { it.toString() },
        ) { "${it.definingClass}->${it.name}" }

    val textContentGetter =
        requireAtMostOne(
            "NewX MessageItem.getTextContent() getter",
            textContentCandidates.distinctBy { it.toString() },
        ) { "${it.definingClass}->${it.name}" }

    val messageInfoGetter =
        if (messageInfoType != null) {
            requireAtMostOne(
                "NewX MessageItem.messageInfo() getter",
                messageInfoCandidates.distinctBy { it.toString() },
            ) { "${it.definingClass}->${it.name}" }
                ?: resolveOptionalUniqueInterfaceMethod(
                    interfaceHierarchy = interfaceHierarchy,
                    expectedReturnType = messageInfoType,
                    semanticName = "MessageItem.messageInfo()",
                )
        } else {
            null
        }

    return ResolvedMessageItemGetters(
        messageItemType = messageItemType,
        editHistoryGetter = editHistoryGetter,
        createdGetter = createdGetter,
        fullTextGetter = fullTextGetter,
        textContentGetter = textContentGetter,
        messageInfoGetter = messageInfoGetter,
    )
}

private fun implementsInterface(
    classDef: ClassDef,
    targetInterface: String,
    classLookup: (String) -> ClassDef?,
): Boolean {
    val visited = hashSetOf<String>()
    fun walk(current: ClassDef?): Boolean {
        if (current == null || !visited.add(current.type)) return false
        if (current.type == targetInterface) return true
        for (iface in current.interfaces) {
            if (iface.toString() == targetInterface) return true
            if (walk(classLookup(iface.toString()))) return true
        }
        val sup = current.superclass
        if (sup != null && sup != OBJECT_DESCRIPTOR) {
            return walk(classLookup(sup))
        }
        return false
    }
    return walk(classDef)
}

internal fun resolveInstantEpochMillisMethod(classLookup: (String) -> ClassDef?): MethodReference {
    val instantClass =
        classLookup(KOTLIN_INSTANT_DESCRIPTOR)
            ?: throw PatchException("Kotlin Instant class not found: $KOTLIN_INSTANT_DESCRIPTOR")
    val epochMillisMethod =
        requireExactlyOne(
            "kotlin.time.Instant epoch-milliseconds method",
            instantClass.methods.filter { method ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    !AccessFlags.ABSTRACT.isSet(method.accessFlags) &&
                    !AccessFlags.CONSTRUCTOR.isSet(method.accessFlags) &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == "J"
            },
        ) { "${it.definingClass}->${it.name}" }
    return ImmutableMethodReference(
        epochMillisMethod.definingClass,
        epochMillisMethod.name,
        emptyList(),
        "J",
    )
}

internal fun resolveEditHistoryIconField(iconType: String): FieldReference {
    val preferredDrawables = listOf(HISTORY_ICON_DRAWABLE, CLOCK_ICON_DRAWABLE, INFO_ICON_DRAWABLE)
    var lastError: PatchException? = null
    for (drawableName in preferredDrawables) {
        try {
            return resolveNewXIconField(iconType, drawableName, "X Chat edit history ($drawableName)")
        } catch (exception: PatchException) {
            lastError = exception
        }
    }
    throw lastError ?: PatchException("Failed to resolve X Chat edit history icon for $iconType")
}

internal fun resolveOptionalCopyTextDismissCtor(
    messageActionType: String,
    actionHandlerMethod: Method,
): MethodReference? {
    val copyTextMatch =
        requireAtMostOne(
            "NewX X Chat CopyText.toString",
            CopyTextActionToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type } ?: return null
    val copyTextClass = copyTextMatch.originalClassDef
    if (copyTextClass.superclass != messageActionType) {
        return null
    }
    if (!actionHandlerMethod.hasInstanceOfCheckForType(copyTextClass.type)) {
        return null
    }
    val ctor =
        requireAtMostOne(
            "NewX X Chat CopyText(String, boolean) constructor",
            copyTextClass.methods.filter { method ->
                method.name == "<init>" &&
                    method.returnType == "V" &&
                    method.parameterDescriptors() == listOf(STRING_DESCRIPTOR, "Z")
            },
        ) ?: return null
    return ImmutableMethodReference(
        ctor.definingClass,
        ctor.name,
        listOf(STRING_DESCRIPTOR, "Z"),
        "V",
    )
}

internal fun patchHelperBridges(
    helperClass: MutableClass,
    longPress: ResolvedLongPressMenu,
    messageGetters: ResolvedMessageItemGetters,
    editItem: ResolvedEditItemModel,
    messageInfo: ResolvedMessageInfoModel?,
    instantEpochMillisMethod: MethodReference,
) {
    helperClass.patchObjectFieldGetter(
        name = "getMessageFromLongPress",
        ownerDescriptor = longPress.type,
        field = longPress.messageField,
        returnType = OBJECT_DESCRIPTOR,
    )

    patchInterfaceObjectGetterBridge(
        helperClass = helperClass,
        bridgeName = "getEditHistory",
        interfaceGetter = messageGetters.editHistoryGetter,
        returnType = LIST_DESCRIPTOR,
    )
    messageGetters.createdGetter?.let { getter ->
        patchInterfaceObjectGetterBridge(
            helperClass = helperClass,
            bridgeName = "getMessageCreatedInstant",
            interfaceGetter = getter,
            returnType = OBJECT_DESCRIPTOR,
        )
    }
    messageGetters.fullTextGetter?.let { getter ->
        patchInterfaceObjectGetterBridge(
            helperClass = helperClass,
            bridgeName = "getMessageFullText",
            interfaceGetter = getter,
            returnType = STRING_DESCRIPTOR,
        )
    }
    messageGetters.textContentGetter?.let { getter ->
        patchInterfaceObjectGetterBridge(
            helperClass = helperClass,
            bridgeName = "getMessageTextContent",
            interfaceGetter = getter,
            returnType = STRING_DESCRIPTOR,
        )
    }
    messageGetters.messageInfoGetter?.let { getter ->
        patchInterfaceObjectGetterBridge(
            helperClass = helperClass,
            bridgeName = "getMessageInfo",
            interfaceGetter = getter,
            returnType = OBJECT_DESCRIPTOR,
        )
    }
    if (messageInfo != null) {
        helperClass.patchObjectFieldGetter(
            name = "getMessageInfoShowTimestamp",
            ownerDescriptor = messageInfo.type,
            field = messageInfo.showTimestampField,
            returnType = OBJECT_DESCRIPTOR,
        )
        messageInfo.showEditedField?.let { showEditedField ->
            helperClass.patchBooleanFieldGetter(
                name = "getMessageInfoShowEdited",
                ownerDescriptor = messageInfo.type,
                field = showEditedField,
            )
        }
    }

    helperClass.patchObjectFieldGetter(
        name = "getEditItemPreviousText",
        ownerDescriptor = editItem.type,
        field = editItem.previousTextField,
        returnType = STRING_DESCRIPTOR,
    )
    helperClass.patchObjectFieldGetter(
        name = "getEditItemTimestamp",
        ownerDescriptor = editItem.type,
        field = editItem.timestampField,
        returnType = OBJECT_DESCRIPTOR,
    )

    val epochMillisBridge = helperClass.requireBridge("getInstantEpochMillis", OBJECT_DESCRIPTOR, "J")
    val instantReg = epochMillisBridge.p0Register
    val resultReg = if (instantReg >= 2) 0 else instantReg
    epochMillisBridge.patchBridge {
        ifNez(instantReg, Target.Local("non_null_instant"))
        constLong(resultReg, Long.MIN_VALUE)
        returnWide(resultReg)
        label("non_null_instant")
        checkCast(instantReg, KOTLIN_INSTANT_DESCRIPTOR)
        invokeVirtual(instantEpochMillisMethod, instantReg)
        moveResult(resultReg, "J")
        returnWide(resultReg)
    }
}

private fun patchInterfaceObjectGetterBridge(
    helperClass: MutableClass,
    bridgeName: String,
    interfaceGetter: MethodReference,
    returnType: String,
) {
    val bridge = helperClass.requireBridge(bridgeName, OBJECT_DESCRIPTOR, returnType)
    val receiver = bridge.p0Register
    bridge.patchBridge {
        ifNez(receiver, Target.Local("non_null"))
        constInt(receiver, 0)
        returnObject(receiver)
        label("non_null")
        checkCast(receiver, interfaceGetter.definingClass)
        invokeInterface(interfaceGetter, receiver)
        moveResult(receiver, returnType)
        returnObject(receiver)
    }
}

private fun collectInterfaceHierarchy(
    rootInterfaceType: String,
    classLookup: (String) -> ClassDef?,
): List<ClassDef> {
    val visited = linkedSetOf<String>()
    val ordered = mutableListOf<ClassDef>()
    fun visit(type: String) {
        if (!visited.add(type)) return
        val def = classLookup(type) ?: return
        if (!AccessFlags.INTERFACE.isSet(def.accessFlags)) return
        ordered.add(def)
        for (superInterface in def.interfaces) {
            visit(superInterface.toString())
        }
    }
    visit(rootInterfaceType)
    return ordered
}

private fun resolveOptionalInterfaceGetterForField(
    concreteClass: ClassDef,
    field: FieldReference,
    expectedReturnType: String,
    interfaceHierarchy: List<ClassDef>,
    semanticName: String,
): MethodReference? {
    val concreteGetters = findSimpleFieldGetters(concreteClass, field, expectedReturnType)
    val concreteGetter =
        requireAtMostOne("concrete getter for $semanticName", concreteGetters) { it.name } ?: return null
    val matchingInterfaceMethods =
        interfaceHierarchy.flatMap { iface ->
            iface.methods.filter { method ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    method.name == concreteGetter.name &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == expectedReturnType
            }
        }
    val interfaceMethod =
        requireAtMostOne("interface declaration for $semanticName", matchingInterfaceMethods) {
            "${it.definingClass}->${it.name}"
        } ?: return null
    return ImmutableMethodReference(
        interfaceMethod.definingClass,
        interfaceMethod.name,
        emptyList(),
        interfaceMethod.returnType,
    )
}

private fun resolveOptionalUniqueInterfaceMethod(
    interfaceHierarchy: List<ClassDef>,
    expectedReturnType: String,
    semanticName: String,
): MethodReference? {
    val matches =
        interfaceHierarchy.flatMap { iface ->
            iface.methods.filter { method ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    AccessFlags.ABSTRACT.isSet(method.accessFlags) &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == expectedReturnType
            }
        }
    val method =
        requireAtMostOne("unique interface method for $semanticName", matches) {
            "${it.definingClass}->${it.name}"
        } ?: return null
    return ImmutableMethodReference(
        method.definingClass,
        method.name,
        emptyList(),
        method.returnType,
    )
}

private fun findSimpleFieldGetters(
    concreteClass: ClassDef,
    field: FieldReference,
    expectedReturnType: String,
): List<Method> =
    concreteClass.methods.filter { method ->
        if (AccessFlags.STATIC.isSet(method.accessFlags) ||
            AccessFlags.ABSTRACT.isSet(method.accessFlags) ||
            AccessFlags.CONSTRUCTOR.isSet(method.accessFlags) ||
            method.parameterTypes.isNotEmpty() ||
            method.returnType != expectedReturnType
        ) {
            return@filter false
        }
        val impl = method.implementation ?: return@filter false
        val insns = impl.instructions.toList()
        if (insns.size != 2) return@filter false
        val readInsn = insns[0]
        val retInsn = insns[1]
        if (readInsn.opcode != Opcode.IGET_OBJECT || retInsn.opcode != Opcode.RETURN_OBJECT) {
            return@filter false
        }
        val read = readInsn as TwoRegisterInstruction
        val ret = retInsn as OneRegisterInstruction
        val thisReg = impl.registerCount - 1
        val ref = readInsn.getReference<FieldReference>()
        ref?.definingClass == concreteClass.type &&
            ref.name == field.name &&
            ref.type == field.type &&
            read.registerB == thisReg &&
            ret.registerA == read.registerA
    }

// -----------------------------------------------------------------------------
// Self-contained Kotlin data-class toString() token extractor (handles R8 helpers)
// -----------------------------------------------------------------------------

private fun requireTokenField(
    tokens: List<ToStringToken>,
    label: String,
    semanticName: String,
): FieldReference {
    val labelIndices =
        tokens.indices.filter { idx ->
            val token = tokens[idx]
            token is ToStringToken.Literal && (token.text == label || token.text.endsWith(label))
        }
    val labelIndex = requireExactlyOne("NewX toString label '$label' for $semanticName", labelIndices)
    val next =
        tokens.getOrNull(labelIndex + 1) as? ToStringToken.Field
            ?: throw PatchException("NewX toString label '$label' for $semanticName is not followed by a field read")
    return next.reference
}

private fun optionalTokenField(
    tokens: List<ToStringToken>,
    label: String,
    semanticName: String,
): FieldReference? {
    val labelIndices =
        tokens.indices.filter { idx ->
            val token = tokens[idx]
            token is ToStringToken.Literal && (token.text == label || token.text.endsWith(label))
        }
    val labelIndex =
        requireAtMostOne("NewX toString label '$label' for $semanticName", labelIndices)
            ?: return null
    val next =
        tokens.getOrNull(labelIndex + 1) as? ToStringToken.Field
            ?: throw PatchException("NewX toString label '$label' for $semanticName is not followed by a field read")
    return next.reference
}

private fun extractToStringTokens(
    toStringMethod: Method,
    classLookup: (String) -> ClassDef?,
): List<ToStringToken> =
    extractToStringTokensOrNull(toStringMethod, classLookup)
        ?: throw PatchException("NewX toString did not return a straight-line StringBuilder sequence: $toStringMethod")

private fun extractToStringTokensOrNull(
    toStringMethod: Method,
    classLookup: (String) -> ClassDef?,
): List<ToStringToken>? {
    val impl = toStringMethod.implementation ?: return null
    val initialRegs = mutableMapOf<Int, AbstractValue>()
    val receiverReg = impl.registerCount - toStringMethod.numberOfParameterRegisters
    initialRegs[receiverReg] = AbstractValue.Receiver
    val result =
        traceStraightLineStringBuilder(
            method = toStringMethod,
            ownerClass = toStringMethod.definingClass,
            initialRegisters = initialRegs,
            classLookup = classLookup,
            depth = 0,
        )
    return (result as? AbstractValue.Builder)?.tokens
}

private fun traceStraightLineStringBuilder(
    method: Method,
    ownerClass: String,
    initialRegisters: Map<Int, AbstractValue>,
    classLookup: (String) -> ClassDef?,
    depth: Int,
): AbstractValue {
    if (depth > 4) return AbstractValue.Unknown
    val impl = method.implementation ?: return AbstractValue.Unknown
    val code = impl.instructions.toList()
    if (impl.tryBlocks.isNotEmpty() || code.any { it is OffsetInstruction }) {
        return AbstractValue.Unknown
    }

    val regs = initialRegisters.toMutableMap()
    var pendingResult: AbstractValue = AbstractValue.Unknown

    for (insn in code) {
        when (insn.opcode) {
            Opcode.CONST_STRING, Opcode.CONST_STRING_JUMBO -> {
                val dst = (insn as OneRegisterInstruction).registerA
                val str = insn.getReference<StringReference>()?.string
                regs[dst] = if (str != null) AbstractValue.StringLiteral(str) else AbstractValue.Unknown
                pendingResult = AbstractValue.Unknown
            }

            in OBJECT_MOVE_OPCODES, in SCALAR_MOVE_OPCODES -> {
                val move = insn as TwoRegisterInstruction
                regs[move.registerA] = regs[move.registerB] ?: AbstractValue.Unknown
                pendingResult = AbstractValue.Unknown
            }

            in WIDE_MOVE_OPCODES -> {
                val move = insn as TwoRegisterInstruction
                regs[move.registerA] = regs[move.registerB] ?: AbstractValue.Unknown
                regs.remove(move.registerA + 1)
                pendingResult = AbstractValue.Unknown
            }

            in IGET_OPCODES -> {
                val read = insn as TwoRegisterInstruction
                val field = insn.getReference<FieldReference>()
                val targetValue = regs[read.registerB]
                regs[read.registerA] =
                    if (field != null && targetValue is AbstractValue.Receiver && field.definingClass == ownerClass) {
                        AbstractValue.FieldRead(field)
                    } else {
                        AbstractValue.Unknown
                    }
                pendingResult = AbstractValue.Unknown
            }

            Opcode.NEW_INSTANCE -> {
                val dst = (insn as OneRegisterInstruction).registerA
                val type = insn.getReference<com.android.tools.smali.dexlib2.iface.reference.TypeReference>()?.type
                regs[dst] =
                    if (type == STRING_BUILDER_DESCRIPTOR) {
                        AbstractValue.Builder(mutableListOf())
                    } else {
                        AbstractValue.Unknown
                    }
                pendingResult = AbstractValue.Unknown
            }

            in DIRECT_INVOKES -> {
                val ref = insn.getReference<MethodReference>()
                val argRegs = insn.registersUsed
                if (ref?.definingClass == STRING_BUILDER_DESCRIPTOR && ref.name == "<init>" && argRegs.isNotEmpty()) {
                    val builder = regs[argRegs[0]] as? AbstractValue.Builder
                    if (builder != null && ref.parameterTypes.size == 1 && argRegs.size >= 2) {
                        appendAbstractValue(builder, regs[argRegs[1]] ?: AbstractValue.Unknown)
                    }
                }
                pendingResult = AbstractValue.Unknown
            }

            in VIRTUAL_INVOKES -> {
                val ref = insn.getReference<MethodReference>()
                val argRegs = insn.registersUsed
                if (ref?.definingClass == STRING_BUILDER_DESCRIPTOR && argRegs.isNotEmpty()) {
                    val builder = regs[argRegs[0]] as? AbstractValue.Builder
                    when (ref.name) {
                        "append" -> {
                            if (builder != null && argRegs.size >= 2) {
                                appendAbstractValue(builder, regs[argRegs[1]] ?: AbstractValue.Unknown)
                            }
                            pendingResult = builder ?: AbstractValue.Unknown
                        }

                        "toString" -> {
                            pendingResult = builder ?: AbstractValue.Unknown
                        }

                        else -> pendingResult = AbstractValue.Unknown
                    }
                } else {
                    pendingResult = AbstractValue.Unknown
                }
            }

            in STATIC_INVOKES -> {
                val ref = insn.getReference<MethodReference>()
                val argRegs = insn.registersUsed
                pendingResult =
                    if (ref != null) {
                        evaluateStaticHelper(ref, argRegs, regs, ownerClass, classLookup, depth)
                    } else {
                        AbstractValue.Unknown
                    }
            }

            Opcode.MOVE_RESULT_OBJECT, Opcode.MOVE_RESULT -> {
                val dst = (insn as OneRegisterInstruction).registerA
                regs[dst] = pendingResult
                pendingResult = AbstractValue.Unknown
            }

            Opcode.MOVE_RESULT_WIDE -> {
                val dst = (insn as OneRegisterInstruction).registerA
                regs[dst] = AbstractValue.Unknown
                regs.remove(dst + 1)
                pendingResult = AbstractValue.Unknown
            }

            Opcode.RETURN_OBJECT -> {
                val retReg = (insn as OneRegisterInstruction).registerA
                return regs[retReg] ?: AbstractValue.Unknown
            }

            Opcode.RETURN_VOID -> return AbstractValue.Unknown

            else -> {
                if (insn is OneRegisterInstruction && insn.opcode.setsRegister()) {
                    regs[insn.registerA] = AbstractValue.Unknown
                }
                pendingResult = AbstractValue.Unknown
            }
        }
    }

    return AbstractValue.Unknown
}

private fun evaluateStaticHelper(
    ref: MethodReference,
    argRegs: List<Int>,
    callerRegs: Map<Int, AbstractValue>,
    ownerClass: String,
    classLookup: (String) -> ClassDef?,
    depth: Int,
): AbstractValue {
    val targetClass = classLookup(ref.definingClass) ?: return AbstractValue.Unknown
    val targetMethod =
        requireAtMostOne(
            "NewX toString static helper $ref",
            targetClass.methods.filter { candidate ->
                AccessFlags.STATIC.isSet(candidate.accessFlags) &&
                    candidate.name == ref.name &&
                    candidate.returnType == ref.returnType &&
                    candidate.parameterDescriptors() == ref.parameterTypes.map(CharSequence::toString)
            },
        ) ?: return AbstractValue.Unknown
    val targetImpl = targetMethod.implementation ?: return AbstractValue.Unknown

    val helperRegs = mutableMapOf<Int, AbstractValue>()
    var paramReg = targetImpl.registerCount - targetMethod.numberOfParameterRegisters
    var argIdx = 0
    for (paramType in targetMethod.parameterDescriptors()) {
        val value = argRegs.getOrNull(argIdx)?.let { callerRegs[it] } ?: AbstractValue.Unknown
        helperRegs[paramReg] = value
        val isWide = paramType == "J" || paramType == "D"
        paramReg += if (isWide) 2 else 1
        argIdx += if (isWide) 2 else 1
    }
    return traceStraightLineStringBuilder(
        method = targetMethod,
        ownerClass = ownerClass,
        initialRegisters = helperRegs,
        classLookup = classLookup,
        depth = depth + 1,
    )
}

private fun appendAbstractValue(
    builder: AbstractValue.Builder,
    value: AbstractValue,
) {
    when (value) {
        is AbstractValue.StringLiteral -> builder.tokens.add(ToStringToken.Literal(value.text))
        is AbstractValue.FieldRead -> builder.tokens.add(ToStringToken.Field(value.reference))
        is AbstractValue.Builder -> builder.tokens.addAll(value.tokens)
        else -> Unit
    }
}
