/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.xchatedithistory

import app.crimera.bytecode.Target
import app.crimera.patches.common.parameterDescriptors
import app.crimera.patches.common.requireAtMostOne
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.semantic.patchBooleanFieldGetter
import app.crimera.patches.common.semantic.patchObjectFieldGetter
import app.crimera.patches.newx.models.fieldForToStringName
import app.crimera.patches.newx.models.fieldForToStringNameOrNull
import app.crimera.patches.newx.models.patchBridge
import app.crimera.patches.newx.models.requireBridge
import app.crimera.patches.newx.models.requirePublicFields
import app.crimera.patches.newx.models.requireSingleInstanceField
import app.crimera.patches.newx.settings.resolveNewXIconField
import app.crimera.patches.newx.utils.Constants.XCHAT_EDIT_HISTORY_ACTION_DESCRIPTOR
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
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
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference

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

private fun Int.widenPublic(removeFinal: Boolean = false): Int {
    val cleared =
        this and AccessFlags.PRIVATE.value.inv() and AccessFlags.PROTECTED.value.inv() and
            (if (removeFinal) AccessFlags.FINAL.value.inv() else -1)
    return cleared or AccessFlags.PUBLIC.value
}

private fun Method.outlinedFieldOrNull(fieldName: String): FieldReference? =
    try {
        fieldForToStringNameOrNull(fieldName)
    } catch (_: PatchException) {
        null
    }

private fun Method.isConcreteZeroArg(expectedReturnType: String): Boolean =
    !AccessFlags.STATIC.isSet(accessFlags) &&
        !AccessFlags.ABSTRACT.isSet(accessFlags) &&
        !AccessFlags.CONSTRUCTOR.isSet(accessFlags) &&
        parameterTypes.isEmpty() &&
        returnType == expectedReturnType

private fun Method.toZeroArgRef(): MethodReference =
    ImmutableMethodReference(definingClass, name, emptyList(), returnType)

/**
 * Rewrites `XChatEditHistoryAction` to extend NewX's resolved `MessageAction` base class,
 * widening `MessageAction` to public non-final and synthesizing a public `<init>()V` when R8
 * stripped it so `XChatEditHistoryAction.<init>` satisfies strict ART verifiers everywhere.
 */
internal fun attachMessageActionSuperclass(messageActionType: String) {
    val baseClass = mutableClassDefBy(messageActionType)
    if (AccessFlags.INTERFACE.isSet(baseClass.accessFlags)) {
        throw PatchException("NewX MessageAction base type is unexpectedly an interface: $messageActionType")
    }
    val abstractMethods = baseClass.methods.filter { AccessFlags.ABSTRACT.isSet(it.accessFlags) }
    if (abstractMethods.isNotEmpty()) {
        throw PatchException("NewX MessageAction base type has abstract methods: ${abstractMethods.joinToString()}")
    }
    baseClass.accessFlags = baseClass.accessFlags.widenPublic(removeFinal = true)

    val baseCtor =
        requireAtMostOne(
            "NewX MessageAction no-arg constructor on $messageActionType",
            baseClass.methods.filter { it.name == "<init>" && it.returnType == "V" && it.parameterTypes.isEmpty() },
        )
    if (baseCtor == null && baseClass.methods.any { it.name == "<init>" }) {
        throw PatchException("NewX MessageAction base type has no no-arg constructor: $messageActionType")
    }

    val actionClass = mutableClassDefBy(XCHAT_EDIT_HISTORY_ACTION_DESCRIPTOR)
    actionClass.setSuperClass(messageActionType)

    if (baseCtor == null) {
        val ctorImpl =
            MethodImplementationBuilder(1).apply {
                addInstruction(
                    BuilderInstruction35c(
                        Opcode.INVOKE_DIRECT, 1, 0, 0, 0, 0, 0,
                        ImmutableMethodReference(OBJECT_DESCRIPTOR, "<init>", emptyList(), "V"),
                    ),
                )
                addInstruction(BuilderInstruction10x(Opcode.RETURN_VOID))
            }.methodImplementation
        baseClass.methods.add(
            MutableMethod(
                ImmutableMethod(
                    messageActionType, "<init>", emptyList(), "V",
                    AccessFlags.PUBLIC.value or AccessFlags.CONSTRUCTOR.value,
                    emptySet(), emptySet(), ctorImpl,
                ),
            ),
        )
    } else {
        baseCtor.accessFlags = baseCtor.accessFlags.widenPublic()
    }

    val actionCtor =
        requireExactlyOne(
            "XChatEditHistoryAction(Object) constructor",
            actionClass.methods.filter {
                it.name == "<init>" && it.returnType == "V" && it.parameterDescriptors() == listOf(OBJECT_DESCRIPTOR)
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
            Opcode.INVOKE_DIRECT, 1, receiverReg, 0, 0, 0, 0,
            ImmutableMethodReference(messageActionType, "<init>", emptyList(), "V"),
        ),
    )
}

internal fun resolveLongPressMenu(): ResolvedLongPressMenu {
    val match =
        requireExactlyOne(
            "NewX X Chat LongPress.toString",
            LongPressMenuToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val longPressType = match.classDef.type
    val messageField = match.originalMethod.fieldForToStringName("message")
    if (!messageField.type.isAppModelDescriptor()) {
        throw PatchException("NewX LongPress.message has unexpected type: $messageField")
    }

    val mutableLongPress = mutableClassDefBy(longPressType)
    mutableLongPress.requirePublicFields(listOf(messageField))

    val buildActionsMethod =
        requireExactlyOne(
            "NewX LongPress.buildActions() returning List on $longPressType",
            mutableLongPress.methods.filter { it.isConcreteZeroArg(LIST_DESCRIPTOR) },
        ) { "${it.definingClass}->${it.name}" }

    return ResolvedLongPressMenu(longPressType, messageField, messageField.type, buildActionsMethod)
}

internal fun resolveEditItemModel(): ResolvedEditItemModel {
    val match =
        requireExactlyOne(
            "NewX X Chat EditItem.toString",
            EditItemToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val editItemType = match.classDef.type
    val previousTextField =
        match.originalMethod.outlinedFieldOrNull("previousText")
            ?: resolveEditItemPreviousTextStructurally(match.originalClassDef)
    val timestampField =
        match.originalMethod.outlinedFieldOrNull("timestamp")
            ?: match.originalClassDef.requireSingleInstanceField(KOTLIN_INSTANT_DESCRIPTOR, "EditItem.timestamp")

    if (previousTextField.type != STRING_DESCRIPTOR) {
        throw PatchException("NewX EditItem.previousText is not String: $previousTextField")
    }
    if (timestampField.type != KOTLIN_INSTANT_DESCRIPTOR) {
        throw PatchException("NewX EditItem.timestamp is not Instant: $timestampField")
    }
    mutableClassDefBy(editItemType).requirePublicFields(listOf(previousTextField, timestampField))
    return ResolvedEditItemModel(editItemType, previousTextField, timestampField)
}

/** Structural fallback: String field written from param 2 of `(editId, previousText, entities, timestamp)`. */
private fun resolveEditItemPreviousTextStructurally(classDef: ClassDef): FieldReference {
    val ctor =
        requireExactlyOne(
            "NewX EditItem(String, String, List, Instant) constructor on ${classDef.type}",
            classDef.methods.filter {
                it.name == "<init>" &&
                    it.parameterDescriptors() ==
                    listOf(STRING_DESCRIPTOR, STRING_DESCRIPTOR, LIST_DESCRIPTOR, KOTLIN_INSTANT_DESCRIPTOR)
            },
        ) { "${it.definingClass}->${it.name}" }
    val impl = ctor.implementation ?: throw PatchException("NewX EditItem constructor has no implementation")
    val previousTextParamReg = impl.registerCount - ctor.numberOfParameterRegisters + 2
    val assignment =
        requireExactlyOne(
            "NewX EditItem.previousText ctor assignment",
            impl.instructions.filter { insn ->
                insn.opcode == Opcode.IPUT_OBJECT &&
                    (insn as TwoRegisterInstruction).registerA == previousTextParamReg &&
                    insn.getReference<FieldReference>()?.let {
                        it.definingClass == classDef.type && it.type == STRING_DESCRIPTOR
                    } == true
            },
        )
    return assignment.getReference<FieldReference>()
        ?: throw PatchException("NewX EditItem.previousText assignment has no field reference")
}

internal fun resolveOptionalMessageInfoModel(): ResolvedMessageInfoModel? {
    val match =
        requireAtMostOne(
            "NewX X Chat MessageInfo.toString",
            MessageInfoToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type } ?: return null
    val showTimestampField =
        match.originalMethod.outlinedFieldOrNull("showTimestamp")
            ?.takeIf { it.type == KOTLIN_INSTANT_DESCRIPTOR }
            ?: return null
    val showEditedField =
        match.originalMethod.outlinedFieldOrNull("showEdited")
            ?.takeIf { it.type == "Z" }
    mutableClassDefBy(match.classDef.type).requirePublicFields(listOfNotNull(showTimestampField, showEditedField))
    return ResolvedMessageInfoModel(match.classDef.type, showTimestampField, showEditedField)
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
            .filter { implementsInterface(it.originalClassDef, messageItemType, classLookup) }
    if (concreteMatches.isEmpty()) {
        throw PatchException("No NewX TextAndAttachment implementation found for $messageItemType")
    }

    fun collectInterfaceGetters(
        fieldName: String,
        expectedReturnType: String,
        semanticName: String,
    ): List<MethodReference> =
        concreteMatches.mapNotNull { match ->
            val field = match.originalMethod.outlinedFieldOrNull(fieldName) ?: return@mapNotNull null
            resolveOptionalInterfaceGetterForField(
                concreteClass = match.originalClassDef,
                field = field,
                expectedReturnType = expectedReturnType,
                interfaceHierarchy = interfaceHierarchy,
                semanticName = semanticName,
            )
        }.distinctBy(MethodReference::toString)

    fun optionalGetter(
        fieldName: String,
        expectedReturnType: String,
        semanticName: String,
        allowUniqueFallback: Boolean = false,
    ): MethodReference? =
        requireAtMostOne(
            "NewX $semanticName getter",
            collectInterfaceGetters(fieldName, expectedReturnType, semanticName),
        ) { "${it.definingClass}->${it.name}" }
            ?: if (allowUniqueFallback) {
                resolveOptionalUniqueInterfaceMethod(interfaceHierarchy, expectedReturnType, semanticName)
            } else {
                null
            }

    val editHistoryGetter =
        requireExactlyOne(
            "NewX MessageItem.editHistory() getter",
            collectInterfaceGetters("editHistory", LIST_DESCRIPTOR, "MessageItem.editHistory()"),
        ) { "${it.definingClass}->${it.name}" }

    return ResolvedMessageItemGetters(
        messageItemType = messageItemType,
        editHistoryGetter = editHistoryGetter,
        createdGetter = optionalGetter("created", KOTLIN_INSTANT_DESCRIPTOR, "MessageItem.created()", allowUniqueFallback = true),
        fullTextGetter = optionalGetter("fullText", STRING_DESCRIPTOR, "MessageItem.fullText()"),
        textContentGetter = optionalGetter("textContent", STRING_DESCRIPTOR, "MessageItem.getTextContent()"),
        messageInfoGetter = messageInfoType?.let {
            optionalGetter("messageInfo", it, "MessageItem.messageInfo()", allowUniqueFallback = true)
        },
    )
}

internal fun resolveInstantEpochMillisMethod(classLookup: (String) -> ClassDef?): MethodReference {
    val instantClass =
        classLookup(KOTLIN_INSTANT_DESCRIPTOR)
            ?: throw PatchException("Kotlin Instant class not found: $KOTLIN_INSTANT_DESCRIPTOR")
    return requireExactlyOne(
        "kotlin.time.Instant epoch-milliseconds method",
        instantClass.methods.filter { it.isConcreteZeroArg("J") },
    ) { "${it.definingClass}->${it.name}" }.toZeroArgRef()
}

internal fun resolveEditHistoryIconField(iconType: String): FieldReference {
    var lastError: PatchException? = null
    for (drawableName in EDIT_HISTORY_ICON_CANDIDATES) {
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
            CopyTextActionToStringFingerprint.matchAllOrNull()
                .orEmpty()
                .filter { it.originalClassDef.superclass == messageActionType },
        ) { it.classDef.type } ?: return null
    val copyTextClass = copyTextMatch.originalClassDef
    // Verify CopyText is tested ONLY via instance-of inside actionHandlerMethod (never cast or
    // dereferenced), proving dismissal cannot overwrite the user's clipboard.
    if (!actionHandlerMethod.referencesTypeOnlyViaInstanceOf(copyTextClass.type)) return null

    val mutableCopyText = mutableClassDefBy(copyTextClass.type)
    val ctor =
        requireAtMostOne(
            "NewX X Chat CopyText(String, boolean) constructor",
            mutableCopyText.methods.filter {
                it.name == "<init>" &&
                    it.returnType == "V" &&
                    it.parameterDescriptors() == listOf(STRING_DESCRIPTOR, "Z")
            },
        ) ?: return null
    mutableCopyText.accessFlags = mutableCopyText.accessFlags.widenPublic()
    ctor.accessFlags = ctor.accessFlags.widenPublic()
    return ImmutableMethodReference(ctor.definingClass, ctor.name, listOf(STRING_DESCRIPTOR, "Z"), "V")
}

internal fun patchHelperBridges(
    helperClass: MutableClass,
    longPress: ResolvedLongPressMenu,
    messageGetters: ResolvedMessageItemGetters,
    editItem: ResolvedEditItemModel,
    messageInfo: ResolvedMessageInfoModel?,
    instantEpochMillisMethod: MethodReference,
) {
    helperClass.patchObjectFieldGetter("getMessageFromLongPress", longPress.type, longPress.messageField, OBJECT_DESCRIPTOR)

    val interfaceGetters =
        listOf(
            Triple("getEditHistory", messageGetters.editHistoryGetter, LIST_DESCRIPTOR),
            Triple("getMessageCreatedInstant", messageGetters.createdGetter, OBJECT_DESCRIPTOR),
            Triple("getMessageFullText", messageGetters.fullTextGetter, STRING_DESCRIPTOR),
            Triple("getMessageTextContent", messageGetters.textContentGetter, STRING_DESCRIPTOR),
            Triple("getMessageInfo", messageGetters.messageInfoGetter, OBJECT_DESCRIPTOR),
        )
    for ((bridgeName, getter, returnType) in interfaceGetters) {
        if (getter != null) {
            patchInterfaceObjectGetterBridge(helperClass, bridgeName, getter, returnType)
        }
    }

    if (messageInfo != null) {
        helperClass.patchObjectFieldGetter(
            "getMessageInfoShowTimestamp", messageInfo.type, messageInfo.showTimestampField, OBJECT_DESCRIPTOR,
        )
        messageInfo.showEditedField?.let {
            helperClass.patchBooleanFieldGetter("getMessageInfoShowEdited", messageInfo.type, it)
        }
    }

    helperClass.patchObjectFieldGetter("getEditItemPreviousText", editItem.type, editItem.previousTextField, STRING_DESCRIPTOR)
    helperClass.patchObjectFieldGetter("getEditItemTimestamp", editItem.type, editItem.timestampField, OBJECT_DESCRIPTOR)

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

private fun implementsInterface(
    classDef: ClassDef,
    targetInterface: String,
    classLookup: (String) -> ClassDef?,
): Boolean {
    val visited = hashSetOf<String>()
    fun walk(current: ClassDef?): Boolean {
        if (current == null || !visited.add(current.type)) return false
        if (current.type == targetInterface) return true
        if (current.interfaces.any { it.toString() == targetInterface || walk(classLookup(it.toString())) }) return true
        val sup = current.superclass
        return sup != null && sup != OBJECT_DESCRIPTOR && walk(classLookup(sup))
    }
    return walk(classDef)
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
        def.interfaces.forEach { visit(it.toString()) }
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
    val concreteGetter =
        requireAtMostOne("concrete getter for $semanticName", findSimpleFieldGetters(concreteClass, field, expectedReturnType)) {
            it.name
        } ?: return null
    return requireAtMostOne(
        "interface declaration for $semanticName",
        interfaceHierarchy.flatMap { iface ->
            iface.methods.filter {
                !AccessFlags.STATIC.isSet(it.accessFlags) &&
                    it.name == concreteGetter.name &&
                    it.parameterTypes.isEmpty() &&
                    it.returnType == expectedReturnType
            }
        },
    ) { "${it.definingClass}->${it.name}" }?.toZeroArgRef()
}

private fun resolveOptionalUniqueInterfaceMethod(
    interfaceHierarchy: List<ClassDef>,
    expectedReturnType: String,
    semanticName: String,
): MethodReference? =
    requireAtMostOne(
        "unique interface method for $semanticName",
        interfaceHierarchy.flatMap { iface ->
            iface.methods.filter {
                !AccessFlags.STATIC.isSet(it.accessFlags) &&
                    AccessFlags.ABSTRACT.isSet(it.accessFlags) &&
                    it.parameterTypes.isEmpty() &&
                    it.returnType == expectedReturnType
            }
        },
    ) { "${it.definingClass}->${it.name}" }?.toZeroArgRef()

private fun findSimpleFieldGetters(
    concreteClass: ClassDef,
    field: FieldReference,
    expectedReturnType: String,
): List<Method> =
    concreteClass.methods.filter { method ->
        if (!method.isConcreteZeroArg(expectedReturnType)) return@filter false
        val impl = method.implementation ?: return@filter false
        val insns = impl.instructions.toList()
        if (insns.size != 2 || insns[0].opcode != Opcode.IGET_OBJECT || insns[1].opcode != Opcode.RETURN_OBJECT) {
            return@filter false
        }
        val read = insns[0] as TwoRegisterInstruction
        val ret = insns[1] as OneRegisterInstruction
        val ref = insns[0].getReference<FieldReference>()
        ref?.definingClass == concreteClass.type &&
            ref.name == field.name &&
            ref.type == field.type &&
            read.registerB == impl.registerCount - 1 &&
            ret.registerA == read.registerA
    }
