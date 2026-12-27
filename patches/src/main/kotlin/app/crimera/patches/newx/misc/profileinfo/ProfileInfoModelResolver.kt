/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.profileinfo

import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.OBJECT_MOVE_OPCODES
import app.crimera.patches.common.destinationRegisterOrNull
import app.crimera.patches.common.isAssignableTo
import app.crimera.patches.common.isObjectDescriptor
import app.crimera.patches.common.parameterDescriptors
import app.crimera.patches.common.requireAtMostOne
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.semantic.patchBooleanFieldGetter
import app.crimera.patches.common.semantic.patchObjectFieldGetter
import app.crimera.patches.common.semantic.patchWideFieldGetter
import app.crimera.patches.newx.models.patchBridge
import app.crimera.patches.newx.models.requireBridge
import app.crimera.patches.newx.models.requirePublicFields
import app.crimera.patches.newx.settings.resolveNewXIconField
import app.crimera.patches.newx.utils.Constants.PROFILE_INFO_EVENT_DESCRIPTOR
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.instructions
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
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OffsetInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference

private sealed interface AbstractValue {
    object Receiver : AbstractValue
    data class StringLiteral(val text: String) : AbstractValue
    data class FieldRead(val reference: FieldReference) : AbstractValue
    data class Builder(val tokens: MutableList<ToStringToken>) : AbstractValue
    object Unknown : AbstractValue
}

internal fun attachHeaderEventInterface(headerEventType: String) {
    val headerEventClass =
        classDefByOrNull(headerEventType)
            ?: throw PatchException("NewX ProfileHeaderEvent interface not found: $headerEventType")
    if (!AccessFlags.INTERFACE.isSet(headerEventClass.accessFlags)) {
        throw PatchException("NewX ProfileHeaderEvent is not an interface: $headerEventType")
    }
    val abstractMethods = headerEventClass.methods.filter { AccessFlags.ABSTRACT.isSet(it.accessFlags) }
    if (abstractMethods.isNotEmpty()) {
        throw PatchException(
            "NewX ProfileHeaderEvent is no longer an empty marker interface: ${abstractMethods.joinToString()}",
        )
    }
    val eventClass = mutableClassDefBy(PROFILE_INFO_EVENT_DESCRIPTOR)
    if (headerEventType !in eventClass.interfaces) {
        eventClass.interfaces.add(headerEventType)
    }
}

internal fun resolveProfileMenuItemModel(classLookup: (String) -> ClassDef?): ResolvedMenuItemModel {
    val match =
        requireExactlyOne(
            "NewX ProfileMenuItem.toString",
            ProfileMenuItemToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.originalClassDef.type }
    val menuItemClass = match.originalClassDef
    val menuItemType = menuItemClass.type
    val tokens = extractToStringTokens(match.originalMethod, classLookup)
    val textField = requireTokenField(tokens, "ProfileMenuItem(text=", "ProfileMenuItem.text")
    val iconField = requireTokenField(tokens, ", icon=", "ProfileMenuItem.icon")
    val clickEventField = requireTokenField(tokens, ", clickEvent=", "ProfileMenuItem.clickEvent")
    if (textField.type != STRING_DESCRIPTOR) {
        throw PatchException("NewX ProfileMenuItem.text is not String: $textField")
    }
    if (!iconField.type.startsWith("Lcom/x/icons/")) {
        throw PatchException("NewX ProfileMenuItem.icon has unexpected type: $iconField")
    }

    val mutableMenuItem = mutableClassDefBy(menuItemType)
    mutableMenuItem.requirePublicFields(listOf(clickEventField))
    val resolvedIcon = resolveNewXIconField(iconField.type, INFO_ICON_DRAWABLE, "profile info")

    val ctors =
        menuItemClass.methods.filter { method ->
            method.name == "<init>" &&
                method.returnType == "V" &&
                method.parameterDescriptors().take(3) == listOf(STRING_DESCRIPTOR, iconField.type, clickEventField.type)
        }
    val primaryCtors =
        ctors.filter { ctor ->
            ctor.parameterDescriptors().drop(3).all { it.isObjectDescriptor() && it != DEFAULT_CONSTRUCTOR_MARKER }
        }
    val chosenCtor: Method
    val defaultMaskIndex: Int?
    val defaultMaskValue: Int
    if (primaryCtors.isNotEmpty()) {
        chosenCtor = requireExactlyOne("NewX ProfileMenuItem primary constructor", primaryCtors)
        defaultMaskIndex = null
        defaultMaskValue = 0
    } else {
        val defaultMaskCtors =
            ctors.filter { ctor ->
                val tail = ctor.parameterDescriptors().drop(3)
                val lastIdx = tail.lastIndex
                when {
                    lastIdx >= 0 && tail[lastIdx] == "I" ->
                        tail.dropLast(1).all { it.isObjectDescriptor() && it != DEFAULT_CONSTRUCTOR_MARKER }
                    lastIdx >= 1 && tail[lastIdx] == DEFAULT_CONSTRUCTOR_MARKER && tail[lastIdx - 1] == "I" ->
                        tail.dropLast(2).all { it.isObjectDescriptor() && it != DEFAULT_CONSTRUCTOR_MARKER }
                    else -> false
                }
            }
        chosenCtor = requireExactlyOne("NewX ProfileMenuItem constructor", defaultMaskCtors)
        val params = chosenCtor.parameterDescriptors()
        val maskIdx = if (params[params.lastIndex] == "I") params.lastIndex else params.lastIndex - 1
        defaultMaskIndex = maskIdx
        var mask = 0
        for (idx in 3 until maskIdx) {
            mask = mask or (1 shl idx)
        }
        defaultMaskValue = mask
    }

    return ResolvedMenuItemModel(
        type = menuItemType,
        clickEventField = clickEventField,
        headerEventType = clickEventField.type,
        iconField = resolvedIcon,
        constructor = chosenCtor,
        defaultMaskIndex = defaultMaskIndex,
        defaultMaskValue = defaultMaskValue,
    )
}

internal fun resolveProfileMenuItemsModel(classLookup: (String) -> ClassDef?): ResolvedMenuItemsModel {
    val match =
        requireExactlyOne(
            "NewX ProfileMenuItems.toString",
            ProfileMenuItemsToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.originalClassDef.type }
    // Read the unmodified class definition so sibling patches that hook ProfileMenuItems.<init>
    // (e.g., NewX: Hide profile Grok button) do not interfere with straight-line parameter tracing.
    val menuItemsClass = match.originalClassDef
    val menuItemsType = menuItemsClass.type
    val tokens = extractToStringTokens(match.originalMethod, classLookup)
    val overflowField = requireTokenField(tokens, ", overflowItems=", "ProfileMenuItems.overflowItems")
    if (!isAssignableTo(overflowField.type, LIST_DESCRIPTOR)) {
        throw PatchException("NewX ProfileMenuItems.overflowItems is not List-assignable: $overflowField")
    }

    val instanceFields = menuItemsClass.fields.filter { !AccessFlags.STATIC.isSet(it.accessFlags) }
    val primaryCtorCandidates =
        menuItemsClass.methods.filter { method ->
            method.name == "<init>" &&
                method.returnType == "V" &&
                method.parameterTypes.size == instanceFields.size &&
                method.implementation?.instructions?.any { insn ->
                    insn.opcode == Opcode.IPUT_OBJECT &&
                        insn.getReference<FieldReference>()?.toString() == overflowField.toString()
                } == true
        }
    val primaryCtor = requireExactlyOne("NewX ProfileMenuItems primary constructor", primaryCtorCandidates)
    val paramFields = traceConstructorParameterFields(primaryCtor, menuItemsType)
    if (paramFields.size != primaryCtor.parameterTypes.size) {
        throw PatchException("NewX ProfileMenuItems constructor did not map all parameters: $primaryCtor")
    }
    if (paramFields.none { it.toString() == overflowField.toString() }) {
        throw PatchException("NewX ProfileMenuItems constructor does not initialize overflowItems: $primaryCtor")
    }
    mutableClassDefBy(menuItemsType).requirePublicFields(paramFields)

    // Resolve SmallPersistentVector.EMPTY from ProfileMenuItems' default-arg constructor.
    val emptyFields =
        menuItemsClass.methods
            .filter { it.name == "<init>" }
            .flatMap { ctor ->
                ctor.implementation?.instructions?.toList().orEmpty().mapNotNull { insn ->
                    if (insn.opcode != Opcode.SGET_OBJECT) return@mapNotNull null
                    val field = insn.getReference<FieldReference>() ?: return@mapNotNull null
                    field.takeIf { isAssignableTo(field.type, overflowField.type) }
                }
            }.distinctBy(FieldReference::toString)
    val emptyPersistentListField =
        requireExactlyOne("NewX empty ImmutableList singleton in ProfileMenuItems", emptyFields)

    val emptyClass =
        classLookup(emptyPersistentListField.type)
            ?: throw PatchException("NewX empty ImmutableList class not found: ${emptyPersistentListField.type}")
    val baseClassDescriptor =
        emptyClass.superclass?.takeIf { isAssignableTo(it, overflowField.type) } ?: emptyClass.type
    val baseClass =
        classLookup(baseClassDescriptor)
            ?: throw PatchException("NewX persistent list base class not found: $baseClassDescriptor")
    val addMethodCandidates =
        baseClass.methods.filter { method ->
            !AccessFlags.STATIC.isSet(method.accessFlags) &&
                method.parameterDescriptors() == listOf(OBJECT_DESCRIPTOR) &&
                isAssignableTo(method.returnType, overflowField.type)
        }
    val addMethod = requireExactlyOne("NewX persistent list add(Object) method on $baseClassDescriptor", addMethodCandidates)

    return ResolvedMenuItemsModel(
        type = menuItemsType,
        overflowItemsField = overflowField,
        primaryConstructor = primaryCtor,
        constructorParamFields = paramFields,
        emptyPersistentListField = emptyPersistentListField,
        persistentListBaseType = baseClassDescriptor,
        persistentListAddMethod = addMethod,
    )
}

internal fun resolvePresenterDispatch(
    headerEventType: String,
    successType: String,
): ResolvedPresenterDispatch {
    val dispatchFingerprint =
        Fingerprint(
            returnType = "V",
            strings =
                listOf(
                    "share_profile_via",
                    "report_user",
                    "ProfileBioTranslator",
                ),
            custom = { method, _ ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    method.parameterDescriptors() == listOf(headerEventType)
            },
        )
    val match =
        requireExactlyOne(
            "NewX ProfileHeaderPresenter event dispatcher",
            dispatchFingerprint.matchAllOrNull().orEmpty(),
        ) { it.originalMethod.toString() }
    val presenterType = match.classDef.type
    val method = match.method
    val instructions = method.instructions.toList()

    val instanceOfIndices =
        instructions.indices.filter { idx ->
            instructions[idx].opcode == Opcode.INSTANCE_OF &&
                instructions[idx].getReference<TypeReference>()?.type == successType
        }
    val instanceOfIndex = requireExactlyOne("NewX ProfileHeaderState.Success instance-of in $method", instanceOfIndices)
    val instanceOfInsn = instructions[instanceOfIndex] as TwoRegisterInstruction
    val stateRegister = instanceOfInsn.registerB

    val moveResultIndex =
        traceStraightLineProducer(instructions, instanceOfIndex, stateRegister)
            ?: throw PatchException("Could not trace ProfileHeaderState value in $method")
    if (instructions[moveResultIndex].opcode != Opcode.MOVE_RESULT_OBJECT || moveResultIndex == 0) {
        throw PatchException("Expected move-result-object before instance-of in $method")
    }
    val getValueIndex = moveResultIndex - 1
    val getValueInsn = instructions[getValueIndex]
    val getValueRef =
        getValueInsn.getReference<MethodReference>()
            ?: throw PatchException("Expected getValue() invoke before move-result-object in $method")
    val getValueIsInterface =
        when (getValueInsn.opcode) {
            in INTERFACE_INVOKE_OPCODES -> true
            in VIRTUAL_INVOKE_OPCODES -> false
            else -> throw PatchException("Unexpected opcode for state flow getValue in $method: ${getValueInsn.opcode}")
        }
    if (getValueRef.name != "getValue" || getValueRef.parameterTypes.isNotEmpty()) {
        throw PatchException("Unexpected state getter before ProfileHeaderState check in $method: $getValueRef")
    }
    val receiverRegister =
        getValueInsn.registersUsed.singleOrNull()
            ?: throw PatchException("Expected single receiver for stateFlow.getValue() in $method")
    val stateFlowReadIndex =
        traceStraightLineProducer(instructions, getValueIndex, receiverRegister)
            ?: throw PatchException("Could not trace StateFlow field read in $method")
    val stateFlowReadInsn = instructions[stateFlowReadIndex]
    if (stateFlowReadInsn.opcode != Opcode.IGET_OBJECT) {
        throw PatchException("Expected iget-object for StateFlow field in $method: ${stateFlowReadInsn.opcode}")
    }
    val stateFlowField =
        stateFlowReadInsn.getReference<FieldReference>()
            ?: throw PatchException("Missing StateFlow field reference in $method")
    if (stateFlowField.definingClass != presenterType) {
        throw PatchException("StateFlow field does not belong to presenter $presenterType: $stateFlowField")
    }

    val contextFields =
        instructions.mapNotNull { insn ->
            if (insn.opcode != Opcode.IGET_OBJECT) return@mapNotNull null
            val field = insn.getReference<FieldReference>() ?: return@mapNotNull null
            field.takeIf { it.definingClass == presenterType && it.type == CONTEXT_DESCRIPTOR }
        }.distinctBy(FieldReference::toString)
    val contextField = requireExactlyOne("NewX ProfileHeaderPresenter Context field in $method", contextFields)

    mutableClassDefBy(presenterType).requirePublicFields(listOf(stateFlowField, contextField))

    return ResolvedPresenterDispatch(
        method = method,
        presenterType = presenterType,
        stateFlowField = stateFlowField,
        getValueMethod = getValueRef,
        getValueIsInterface = getValueIsInterface,
        contextField = contextField,
    )
}

internal fun patchMenuAndPresenterBridges(
    helperClass: MutableClass,
    menuItem: ResolvedMenuItemModel,
    menuItems: ResolvedMenuItemsModel,
    successType: String,
    successProfileUserField: FieldReference,
    presenter: ResolvedPresenterDispatch,
) {
    mutableClassDefBy(successType).requirePublicFields(listOf(successProfileUserField))

    val menuItemParamCount = menuItem.constructor.parameterTypes.size
    val createRegisterCount = menuItemParamCount + 2
    val eventInstanceField =
        ImmutableFieldReference(PROFILE_INFO_EVENT_DESCRIPTOR, "INSTANCE", PROFILE_INFO_EVENT_DESCRIPTOR)
    replaceBridgeMethod(
        owner = helperClass,
        name = "createMenuItem",
        parameterTypes = listOf(STRING_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = createRegisterCount,
    ) {
        val textParamReg = createRegisterCount - 1
        newInstance(0, menuItem.type)
        move(1, textParamReg, STRING_DESCRIPTOR)
        sget(2, menuItem.iconField)
        sget(3, eventInstanceField)
        for (idx in 3 until menuItemParamCount) {
            val reg = idx + 1
            if (idx == menuItem.defaultMaskIndex) {
                constInt(reg, menuItem.defaultMaskValue)
            } else {
                constInt(reg, 0)
            }
        }
        invokeDirect(menuItem.constructor, *IntArray(menuItemParamCount + 1) { it })
        returnObject(0)
    }

    helperClass.patchObjectFieldGetter(
        name = "getMenuItemClickEvent",
        ownerDescriptor = menuItem.type,
        field = menuItem.clickEventField,
        returnType = OBJECT_DESCRIPTOR,
    )

    helperClass.patchObjectFieldGetter(
        name = "getOverflowItems",
        ownerDescriptor = menuItems.type,
        field = menuItems.overflowItemsField,
        returnType = LIST_DESCRIPTOR,
    )

    val copyParamCount = menuItems.constructorParamFields.size
    val copyRegisterCount = copyParamCount + 3
    if (copyRegisterCount > 16) {
        throw PatchException("NewX ProfileMenuItems has too many fields for 4-bit iget bridge: $copyParamCount")
    }
    replaceBridgeMethod(
        owner = helperClass,
        name = "copyMenuItemsWithOverflow",
        parameterTypes = listOf(OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = copyRegisterCount,
    ) {
        val oldMenuReg = copyRegisterCount - 2
        val newOverflowReg = copyRegisterCount - 1
        checkCast(oldMenuReg, menuItems.type)
        checkCast(newOverflowReg, menuItems.overflowItemsField.type)
        newInstance(0, menuItems.type)
        menuItems.constructorParamFields.forEachIndexed { idx, field ->
            val argReg = idx + 1
            if (field.toString() == menuItems.overflowItemsField.toString()) {
                move(argReg, newOverflowReg, menuItems.overflowItemsField.type)
            } else {
                iget(argReg, oldMenuReg, field)
            }
        }
        invokeDirect(menuItems.primaryConstructor, *IntArray(copyParamCount + 1) { it })
        returnObject(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "emptyPersistentList",
        parameterTypes = emptyList(),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 1,
    ) {
        sget(0, menuItems.emptyPersistentListField)
        returnObject(0)
    }

    val isPersistentList = helperClass.requireBridge("isPersistentList", OBJECT_DESCRIPTOR, "Z")
    isPersistentList.patchBridge {
        val receiver = isPersistentList.p0Register
        instanceOf(receiver, receiver, menuItems.persistentListBaseType)
        returnValue(receiver)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "addToPersistentList",
        parameterTypes = listOf(OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 3,
    ) {
        checkCast(1, menuItems.persistentListBaseType)
        invokeVirtual(menuItems.persistentListAddMethod, 1, 2)
        moveResult(0, menuItems.persistentListAddMethod.returnType)
        returnObject(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "extractProfileUserFromPresenter",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 3,
    ) {
        ifEqz(2, Target.Local("null_profile_user"))
        checkCast(2, presenter.presenterType)
        iget(0, 2, presenter.stateFlowField)
        ifEqz(0, Target.Local("null_profile_user"))
        if (presenter.getValueIsInterface) {
            invokeInterface(presenter.getValueMethod, 0)
        } else {
            invokeVirtual(presenter.getValueMethod, 0)
        }
        moveResult(0, OBJECT_DESCRIPTOR)
        instanceOf(1, 0, successType)
        ifEqz(1, Target.Local("null_profile_user"))
        checkCast(0, successType)
        iget(0, 0, successProfileUserField)
        returnObject(0)
        label("null_profile_user")
        constInt(0, 0)
        returnObject(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "extractContextFromPresenter",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = CONTEXT_DESCRIPTOR,
        registerCount = 2,
    ) {
        ifEqz(1, Target.Local("null_context"))
        checkCast(1, presenter.presenterType)
        iget(0, 1, presenter.contextField)
        returnObject(0)
        label("null_context")
        constInt(0, 0)
        returnObject(0)
    }
}

internal fun patchProfileUserBridges(
    helperClass: MutableClass,
    profileUserType: String,
    profileUserTokens: List<ToStringToken>,
    classLookup: (String) -> ClassDef?,
) {
    fun requiredUserField(label: String, semantic: String): FieldReference =
        requireTokenField(profileUserTokens, label, "ProfileUser.$semantic")

    fun optionalUserField(label: String, semantic: String): FieldReference? =
        optionalTokenField(profileUserTokens, label, "ProfileUser.$semantic")

    // Core required ProfileUser fields
    val idField = requiredUserField("ProfileUser(id=", "id")
    val screenNameField = requiredUserField(", screenName=", "screenName")
    val nameField = requiredUserField(", name=", "name")
    val isProtectedField = requiredUserField(", isProtected=", "isProtected")
    val relationshipCountsField = requiredUserField(", relationshipCounts=", "relationshipCounts")

    // Optional / version-dependent ProfileUser fields
    val verifiedTypeField = optionalUserField(", verifiedType=", "verifiedType")
    val userLabelField = optionalUserField(", userLabel=", "userLabel")
    val profileImageUrlField =
        optionalUserField(", profileImageUrl=", "profileImageUrl")
            ?.takeIf { it.type == STRING_DESCRIPTOR }
    val profileBannerUrlField =
        optionalUserField(", profileBackgroundPhotoUrl=", "profileBackgroundPhotoUrl")
            ?.takeIf { it.type == STRING_DESCRIPTOR }
    val friendshipField = optionalUserField(", friendship=", "friendship")
    val createdAtField = optionalUserField(", createdAt=", "createdAt")
    val birthdateField = optionalUserField(", birthdate=", "birthdate")
    val locationField = optionalUserField(", location=", "location")
    val bioLanguageField = optionalUserField(", profileDescriptionLanguage=", "profileDescriptionLanguage")
    val websiteField = optionalUserField(", website=", "website")
    val professionalField = optionalUserField(", professional=", "professional")
    val affiliateCountField = optionalUserField(", businessAffiliateCount=", "businessAffiliateCount")
    val tweetCountsField = optionalUserField(", tweetCounts=", "tweetCounts")
    val highlightsInfoField = optionalUserField(", highlightsInfo=", "highlightsInfo")
    val publishedArticleCountField = optionalUserField(", publishedArticleCount=", "publishedArticleCount")
    val pinnedPostIdsField = optionalUserField(", pinnedPostIds=", "pinnedPostIds")
    val interstitialTypeField = optionalUserField(", profileInterstitialType=", "profileInterstitialType")
    val canReceiveGiftField = optionalUserField(", canReceiveGift=", "canReceiveGift")
    val isWithheldField = optionalUserField(", isWithheldForProfilePolicy=", "isWithheldForProfilePolicy")
    val canPayField = optionalUserField(", canPay=", "canPay")
    val parodyLabelField = optionalUserField(", parodyCommentaryFanLabel=", "parodyCommentaryFanLabel")

    mutableClassDefBy(profileUserType).requirePublicFields(
        listOfNotNull(
            idField, screenNameField, nameField, verifiedTypeField, userLabelField,
            profileImageUrlField, profileBannerUrlField, isProtectedField, friendshipField,
            createdAtField, birthdateField, locationField, bioLanguageField, websiteField,
            professionalField, relationshipCountsField, affiliateCountField, tweetCountsField,
            highlightsInfoField, publishedArticleCountField, pinnedPostIdsField,
            interstitialTypeField, canReceiveGiftField, isWithheldField, canPayField,
            parodyLabelField,
        ),
    )

    helperClass.patchObjectFieldGetter("getUserId", profileUserType, idField, OBJECT_DESCRIPTOR)
    helperClass.patchObjectFieldGetter("getUserScreenName", profileUserType, screenNameField, STRING_DESCRIPTOR)
    helperClass.patchObjectFieldGetter("getUserName", profileUserType, nameField, STRING_DESCRIPTOR)
    helperClass.patchBooleanFieldGetter("getUserIsProtected", profileUserType, isProtectedField)
    helperClass.patchObjectFieldGetter("getUserRelationshipCounts", profileUserType, relationshipCountsField, OBJECT_DESCRIPTOR)

    verifiedTypeField?.let { helperClass.patchObjectFieldGetter("getUserVerifiedType", profileUserType, it, OBJECT_DESCRIPTOR) }
    userLabelField?.let { helperClass.patchObjectFieldGetter("getUserLabel", profileUserType, it, OBJECT_DESCRIPTOR) }
    profileImageUrlField?.let { helperClass.patchObjectFieldGetter("getUserProfileImageUrl", profileUserType, it, STRING_DESCRIPTOR) }
    profileBannerUrlField?.let { helperClass.patchObjectFieldGetter("getUserProfileBannerUrl", profileUserType, it, STRING_DESCRIPTOR) }
    friendshipField?.let { helperClass.patchObjectFieldGetter("getUserFriendship", profileUserType, it, OBJECT_DESCRIPTOR) }
    createdAtField?.let { helperClass.patchObjectFieldGetter("getUserCreatedAt", profileUserType, it, OBJECT_DESCRIPTOR) }
    birthdateField?.let { helperClass.patchObjectFieldGetter("getUserBirthdate", profileUserType, it, OBJECT_DESCRIPTOR) }
    locationField?.let { helperClass.patchObjectFieldGetter("getUserLocation", profileUserType, it, STRING_DESCRIPTOR) }
    bioLanguageField?.let { helperClass.patchObjectFieldGetter("getUserBioLanguage", profileUserType, it, STRING_DESCRIPTOR) }
    websiteField?.let { helperClass.patchObjectFieldGetter("getUserWebsite", profileUserType, it, OBJECT_DESCRIPTOR) }
    professionalField?.let { helperClass.patchObjectFieldGetter("getUserProfessional", profileUserType, it, OBJECT_DESCRIPTOR) }
    affiliateCountField?.let { helperClass.patchObjectFieldGetter("getUserAffiliateCount", profileUserType, it, OBJECT_DESCRIPTOR) }
    tweetCountsField?.let { helperClass.patchObjectFieldGetter("getUserTweetCounts", profileUserType, it, OBJECT_DESCRIPTOR) }
    highlightsInfoField?.let { helperClass.patchObjectFieldGetter("getUserHighlightsInfo", profileUserType, it, OBJECT_DESCRIPTOR) }
    publishedArticleCountField?.let { helperClass.patchObjectFieldGetter("getUserPublishedArticleCount", profileUserType, it, OBJECT_DESCRIPTOR) }
    pinnedPostIdsField?.let { helperClass.patchObjectFieldGetter("getUserPinnedPostIds", profileUserType, it, OBJECT_DESCRIPTOR) }
    interstitialTypeField?.let { helperClass.patchObjectFieldGetter("getUserInterstitialType", profileUserType, it, STRING_DESCRIPTOR) }
    canReceiveGiftField?.let { helperClass.patchBoxedBooleanFieldGetter("getUserCanReceiveGift", profileUserType, it) }
    isWithheldField?.let { helperClass.patchBoxedBooleanFieldGetter("getUserIsWithheld", profileUserType, it) }
    canPayField?.let { helperClass.patchObjectFieldGetter("getUserCanPay", profileUserType, it, OBJECT_DESCRIPTOR) }
    parodyLabelField?.let { helperClass.patchObjectFieldGetter("getUserParodyLabel", profileUserType, it, OBJECT_DESCRIPTOR) }

    // RelationshipCounts bridges (following/followers required; superFollowers/subscriptions optional)
    val countsType = relationshipCountsField.type
    val countsTokens = resolveModelToStringTokens(countsType, "RelationshipCounts(following=", classLookup)
    val followingField = requireTokenField(countsTokens, "RelationshipCounts(following=", "RelationshipCounts.following")
    val followersField = requireTokenField(countsTokens, ", followers=", "RelationshipCounts.followers")
    val superFollowersField = optionalTokenField(countsTokens, ", superFollowers=", "RelationshipCounts.superFollowers")
    val subscriptionsField = optionalTokenField(countsTokens, ", subscriptions=", "RelationshipCounts.subscriptions")
    mutableClassDefBy(countsType).requirePublicFields(
        listOfNotNull(followingField, followersField, superFollowersField, subscriptionsField),
    )
    helperClass.patchWideFieldGetter("getCountsFollowing", countsType, followingField)
    helperClass.patchWideFieldGetter("getCountsFollowers", countsType, followersField)
    superFollowersField?.let { helperClass.patchObjectFieldGetter("getCountsSuperFollowers", countsType, it, OBJECT_DESCRIPTOR) }
    subscriptionsField?.let { helperClass.patchObjectFieldGetter("getCountsSubscriptions", countsType, it, OBJECT_DESCRIPTOR) }

    // Friendship bridges (all fields optional for cross-version resilience)
    if (friendshipField != null) {
        val friendshipType = friendshipField.type
        val friendshipTokens =
            resolveOptionalModelToStringTokens(friendshipType, "Friendship(isFollowedByMe=", classLookup)
        if (friendshipTokens != null) {
            val friendshipBoolMappings =
                listOf(
                    "getFriendshipFollowedByMe" to "Friendship(isFollowedByMe=",
                    "getFriendshipFollowingMe" to ", isFollowingMe=",
                    "getFriendshipBlockedByMe" to ", isBlockedByMe=",
                    "getFriendshipBlockingMe" to ", isBlockingMe=",
                    "getFriendshipMutedByMe" to ", isMutedByMe=",
                    "getFriendshipMutingMe" to ", isMutingMe=",
                    "getFriendshipCanDm" to ", canDM=",
                    "getFriendshipCanMediaTag" to ", canMediaTag=",
                    "getFriendshipWantRetweets" to ", wantRetweets=",
                    "getFriendshipFollowRequestPending" to ", isFollowRequestPending=",
                    "getFriendshipDmBlockingMe" to ", isDmBlockingMe=",
                    "getFriendshipDmBlockedByMe" to ", isDmBlockedByMe=",
                    "getFriendshipSuperFollowingMe" to ", isSuperFollowingMe=",
                    "getFriendshipSuperFollowedByMe" to ", isSuperFollowedByMe=",
                    "getFriendshipSuperFollowEligible" to ", isSuperFollowEligible=",
                    "getFriendshipLiveFollowedByMe" to ", isLiveFollowedByMe=",
                )
            val resolvedBoolFields =
                friendshipBoolMappings.mapNotNull { (bridgeName, label) ->
                    optionalTokenField(friendshipTokens, label, "Friendship.$bridgeName")
                        ?.takeIf { it.type == "Z" }
                        ?.let { bridgeName to it }
                }
            val postNotificationTypeField =
                optionalTokenField(friendshipTokens, ", postNotificationType=", "Friendship.postNotificationType")
                    ?.takeIf { it.type.isObjectDescriptor() }

            val allFriendshipFields = resolvedBoolFields.map { it.second } + listOfNotNull(postNotificationTypeField)
            if (allFriendshipFields.isNotEmpty()) {
                mutableClassDefBy(friendshipType).requirePublicFields(allFriendshipFields)
                resolvedBoolFields.forEach { (bridgeName, field) ->
                    helperClass.patchBoxedBooleanFieldGetter(bridgeName, friendshipType, field)
                }
                postNotificationTypeField?.let {
                    helperClass.patchObjectFieldGetter("getFriendshipPostNotificationType", friendshipType, it, OBJECT_DESCRIPTOR)
                }
            }
        }
    }

    // HighlightsInfo bridges (optional)
    if (highlightsInfoField != null) {
        val highlightsType = highlightsInfoField.type
        val highlightsTokens =
            resolveOptionalModelToStringTokens(highlightsType, "HighlightsInfo(canHighlight=", classLookup)
        if (highlightsTokens != null) {
            val canHighlightField =
                optionalTokenField(highlightsTokens, "HighlightsInfo(canHighlight=", "HighlightsInfo.canHighlight")
                    ?.takeIf { it.type == "Z" }
            val numHighlightedField =
                optionalTokenField(highlightsTokens, ", numHighlightedPosts=", "HighlightsInfo.numHighlightedPosts")
                    ?.takeIf { it.type == "I" }
            val fields = listOfNotNull(canHighlightField, numHighlightedField)
            if (fields.isNotEmpty()) {
                mutableClassDefBy(highlightsType).requirePublicFields(fields)
                canHighlightField?.let { helperClass.patchBoxedBooleanFieldGetter("getHighlightsCanHighlight", highlightsType, it) }
                numHighlightedField?.let { helperClass.patchBoxedIntFieldGetter("getHighlightsCount", highlightsType, it) }
            }
        }
    }

    // Professional bridges (optional: category + optional type on builds that expose it)
    if (professionalField != null) {
        val professionalType = professionalField.type
        val professionalTokens =
            resolveOptionalModelToStringTokens(
                modelType = professionalType,
                expectedPrefix = "Professional(",
                classLookup = classLookup,
                prefixMatch = true,
            )
        if (professionalTokens != null) {
            val categoryField =
                (
                    optionalTokenField(professionalTokens, "Professional(category=", "Professional.category")
                        ?: optionalTokenField(professionalTokens, ", category=", "Professional.category")
                )?.takeIf { it.type == STRING_DESCRIPTOR }
            val profTypeField =
                (
                    optionalTokenField(professionalTokens, ", type=", "Professional.type")
                        ?: optionalTokenField(professionalTokens, "Professional(type=", "Professional.type")
                )?.takeIf { it.type.isObjectDescriptor() }
            val fields = listOfNotNull(categoryField, profTypeField)
            if (fields.isNotEmpty()) {
                mutableClassDefBy(professionalType).requirePublicFields(fields)
                categoryField?.let {
                    helperClass.patchObjectFieldGetter("getProfessionalCategory", professionalType, it, STRING_DESCRIPTOR)
                }
                profTypeField?.let {
                    helperClass.patchObjectFieldGetter("getProfessionalType", professionalType, it, OBJECT_DESCRIPTOR)
                }
            }
        }
    }

    // Website (UrlEntity) bridges (optional)
    if (websiteField != null) {
        val websiteType = websiteField.type
        val websiteTokens =
            resolveOptionalModelToStringTokens(websiteType, "UrlEntity(displayUrl=", classLookup)
        if (websiteTokens != null) {
            val displayUrlField =
                optionalTokenField(websiteTokens, "UrlEntity(displayUrl=", "UrlEntity.displayUrl")
                    ?.takeIf { it.type == STRING_DESCRIPTOR }
            val expandedUrlField =
                optionalTokenField(websiteTokens, ", expandedUrl=", "UrlEntity.expandedUrl")
                    ?.takeIf { it.type == STRING_DESCRIPTOR }
            val fields = listOfNotNull(displayUrlField, expandedUrlField)
            if (fields.isNotEmpty()) {
                mutableClassDefBy(websiteType).requirePublicFields(fields)
                displayUrlField?.let { helperClass.patchObjectFieldGetter("getWebsiteDisplayUrl", websiteType, it, STRING_DESCRIPTOR) }
                expandedUrlField?.let { helperClass.patchObjectFieldGetter("getWebsiteExpandedUrl", websiteType, it, STRING_DESCRIPTOR) }
            }
        }
    }

    // UserLabel bridges (optional: type + description)
    if (userLabelField != null) {
        val userLabelType = userLabelField.type
        val userLabelTokens =
            resolveOptionalModelToStringTokens(userLabelType, "UserLabel(type=", classLookup)
        if (userLabelTokens != null) {
            val labelTypeField =
                optionalTokenField(userLabelTokens, "UserLabel(type=", "UserLabel.type")
                    ?.takeIf { it.type.isObjectDescriptor() }
            val labelDescField =
                optionalTokenField(userLabelTokens, ", description=", "UserLabel.description")
                    ?.takeIf { it.type == STRING_DESCRIPTOR }
            val fields = listOfNotNull(labelTypeField, labelDescField)
            if (fields.isNotEmpty()) {
                mutableClassDefBy(userLabelType).requirePublicFields(fields)
                labelTypeField?.let {
                    helperClass.patchObjectFieldGetter("getUserLabelType", userLabelType, it, OBJECT_DESCRIPTOR)
                }
                labelDescField?.let {
                    helperClass.patchObjectFieldGetter("getUserLabelDescription", userLabelType, it, STRING_DESCRIPTOR)
                }
            }
        }
    }
}

internal fun injectSuccessMenuItemsHook(
    successType: String,
    menuItemsField: FieldReference,
) {
    val mutableSuccess = mutableClassDefBy(successType)
    val ctorCandidates =
        mutableSuccess.methods.filter { method ->
            method.name == "<init>" &&
                method.returnType == "V" &&
                method.implementation?.instructions?.any { insn ->
                    insn.opcode == Opcode.IPUT_OBJECT &&
                        insn.getReference<FieldReference>()?.toString() == menuItemsField.toString()
                } == true
        }
    val constructor = requireExactlyOne("NewX ProfileHeaderState.Success constructor", ctorCandidates)
    val instructions = constructor.instructions.toList()
    val storeIndices =
        instructions.indices.filter { idx ->
            instructions[idx].opcode == Opcode.IPUT_OBJECT &&
                instructions[idx].getReference<FieldReference>()?.toString() == menuItemsField.toString()
        }
    val storeIndex = requireExactlyOne("NewX ProfileHeaderState.Success menuItems store", storeIndices)
    val store = instructions[storeIndex] as TwoRegisterInstruction
    val valueRegister = store.registerA
    if (valueRegister > 255) {
        throw PatchException("NewX ProfileHeaderState.Success menuItems register exceeds v255: v$valueRegister")
    }
    constructor.insertHook(
        index = storeIndex,
        excludedRegisters = listOf(store.registerA, store.registerB),
        relocateBranchTargets = true,
    ) {
        invokeStatic(methodReference(AUGMENT_MENU_ITEMS_DESCRIPTOR), valueRegister)
        moveResult(valueRegister, OBJECT_DESCRIPTOR)
        checkCast(valueRegister, menuItemsField.type)
    }
}

internal fun injectPresenterEventHook(dispatcherMethod: MutableMethod) {
    val receiverRegister = dispatcherMethod.p0Register
    val eventRegister = receiverRegister + 1
    dispatcherMethod.insertHook(
        index = 0,
        excludedRegisters = listOf(receiverRegister, eventRegister),
        relocateBranchTargets = false,
    ) {
        val handledReg = scratchRegister()
        invokeStatic(methodReference(HANDLE_HEADER_EVENT_DESCRIPTOR), receiverRegister, eventRegister)
        moveResult(handledReg, "Z")
        ifEqz(handledReg, Target.Original)
        returnVoid()
    }
}

private fun MutableClass.patchBoxedBooleanFieldGetter(
    name: String,
    ownerDescriptor: String,
    field: FieldReference,
) {
    if (field.type != "Z") {
        throw PatchException("Expected boolean field for $name on $ownerDescriptor, got $field")
    }
    replaceBridgeMethod(
        owner = this,
        name = name,
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = BOOLEAN_BOXED_DESCRIPTOR,
        registerCount = 2,
    ) {
        ifEqz(1, Target.Local("null_bool"))
        checkCast(1, ownerDescriptor)
        iget(0, 1, field)
        invokeStatic(methodReference("Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;"), 0)
        moveResult(0, BOOLEAN_BOXED_DESCRIPTOR)
        returnObject(0)
        label("null_bool")
        constInt(0, 0)
        returnObject(0)
    }
}

private fun MutableClass.patchBoxedIntFieldGetter(
    name: String,
    ownerDescriptor: String,
    field: FieldReference,
) {
    if (field.type != "I") {
        throw PatchException("Expected int field for $name on $ownerDescriptor, got $field")
    }
    replaceBridgeMethod(
        owner = this,
        name = name,
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = INTEGER_BOXED_DESCRIPTOR,
        registerCount = 2,
    ) {
        ifEqz(1, Target.Local("null_int"))
        checkCast(1, ownerDescriptor)
        iget(0, 1, field)
        invokeStatic(methodReference("Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;"), 0)
        moveResult(0, INTEGER_BOXED_DESCRIPTOR)
        returnObject(0)
        label("null_int")
        constInt(0, 0)
        returnObject(0)
    }
}

internal fun resolveModelToStringTokens(
    modelType: String,
    expectedPrefix: String,
    classLookup: (String) -> ClassDef?,
): List<ToStringToken> {
    val classDef =
        classLookup(modelType)
            ?: throw PatchException("NewX profile model class not found: $modelType")
    val toStringCandidates =
        classDef.methods.filter { method ->
            method.name == "toString" &&
                method.parameterTypes.isEmpty() &&
                method.returnType == STRING_DESCRIPTOR &&
                !AccessFlags.STATIC.isSet(method.accessFlags)
        }
    val toStringMethod = requireExactlyOne("NewX $modelType.toString", toStringCandidates)
    val tokens = extractToStringTokens(toStringMethod, classLookup)
    val hasPrefix = tokens.any { it is ToStringToken.Literal && it.text == expectedPrefix }
    if (!hasPrefix) {
        throw PatchException("NewX $modelType.toString did not emit expected prefix '$expectedPrefix'")
    }
    return tokens
}

internal fun resolveOptionalModelToStringTokens(
    modelType: String,
    expectedPrefix: String,
    classLookup: (String) -> ClassDef?,
    prefixMatch: Boolean = false,
): List<ToStringToken>? {
    val classDef = classLookup(modelType) ?: return null
    val toStringMethod =
        requireAtMostOne(
            "NewX $modelType.toString",
            classDef.methods.filter { method ->
                method.name == "toString" &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == STRING_DESCRIPTOR &&
                    !AccessFlags.STATIC.isSet(method.accessFlags)
            },
        ) ?: return null
    val tokens = extractToStringTokensOrNull(toStringMethod, classLookup) ?: return null
    val hasPrefix =
        tokens.any { token ->
            token is ToStringToken.Literal &&
                if (prefixMatch) token.text.startsWith(expectedPrefix) else token.text == expectedPrefix
        }
    return tokens.takeIf { hasPrefix }
}

internal fun requireTokenField(
    tokens: List<ToStringToken>,
    label: String,
    semanticName: String,
): FieldReference {
    val labelIndices =
        tokens.indices.filter { idx ->
            val token = tokens[idx]
            token is ToStringToken.Literal && token.text == label
        }
    val labelIndex = requireExactlyOne("NewX toString label '$label' for $semanticName", labelIndices)
    val next =
        tokens.getOrNull(labelIndex + 1) as? ToStringToken.Field
            ?: throw PatchException("NewX toString label '$label' for $semanticName is not followed by a field read")
    return next.reference
}

internal fun optionalTokenField(
    tokens: List<ToStringToken>,
    label: String,
    semanticName: String,
): FieldReference? {
    val labelIndices =
        tokens.indices.filter { idx ->
            val token = tokens[idx]
            token is ToStringToken.Literal && token.text == label
        }
    val labelIndex =
        requireAtMostOne("NewX toString label '$label' for $semanticName", labelIndices)
            ?: return null
    val next =
        tokens.getOrNull(labelIndex + 1) as? ToStringToken.Field
            ?: throw PatchException("NewX toString label '$label' for $semanticName is not followed by a field read")
    return next.reference
}

/**
 * Traces a straight-line Kotlin data-class `toString()` (including R8-outlined static
 * `StringBuilder` helpers) into its flat ordered sequence of appended literals and field reads.
 */
internal fun extractToStringTokens(
    toStringMethod: Method,
    classLookup: (String) -> ClassDef?,
): List<ToStringToken> =
    extractToStringTokensOrNull(toStringMethod, classLookup)
        ?: throw PatchException("NewX toString did not return a straight-line StringBuilder sequence: $toStringMethod")

internal fun extractToStringTokensOrNull(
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
                if (insn.opcode == Opcode.IGET_WIDE) {
                    regs.remove(read.registerA + 1)
                }
                pendingResult = AbstractValue.Unknown
            }

            Opcode.NEW_INSTANCE -> {
                val dst = (insn as OneRegisterInstruction).registerA
                val type = insn.getReference<TypeReference>()?.type
                regs[dst] =
                    if (type == STRING_BUILDER_DESCRIPTOR) {
                        AbstractValue.Builder(mutableListOf())
                    } else {
                        AbstractValue.Unknown
                    }
                pendingResult = AbstractValue.Unknown
            }

            in DIRECT_INVOKE_OPCODES -> {
                val ref = insn.getReference<MethodReference>()
                if (ref != null && ref.definingClass == STRING_BUILDER_DESCRIPTOR && ref.name == "<init>") {
                    val slotRegs = callSlotRegisters(insn, ref.parameterTypes, hasReceiver = true)
                    val receiver = regs[slotRegs.firstOrNull() ?: -1] as? AbstractValue.Builder
                    if (receiver != null && ref.parameterTypes.size == 1 && slotRegs.size == 2) {
                        appendValueToBuilder(receiver, regs[slotRegs[1]] ?: AbstractValue.Unknown)
                    }
                }
                pendingResult = AbstractValue.Unknown
            }

            in VIRTUAL_INVOKE_OPCODES -> {
                val ref = insn.getReference<MethodReference>()
                if (ref != null && ref.definingClass == STRING_BUILDER_DESCRIPTOR) {
                    val slotRegs = callSlotRegisters(insn, ref.parameterTypes, hasReceiver = true)
                    val receiver = regs[slotRegs.firstOrNull() ?: -1] as? AbstractValue.Builder
                    when {
                        ref.name == "append" && ref.parameterTypes.size == 1 && receiver != null && slotRegs.size == 2 -> {
                            appendValueToBuilder(receiver, regs[slotRegs[1]] ?: AbstractValue.Unknown)
                            pendingResult = receiver
                        }
                        ref.name == "toString" && ref.parameterTypes.isEmpty() && receiver != null -> {
                            pendingResult = receiver
                        }
                        else -> pendingResult = AbstractValue.Unknown
                    }
                } else if (ref != null && ref.definingClass == STRING_DESCRIPTOR && ref.name == "concat") {
                    val slotRegs = callSlotRegisters(insn, ref.parameterTypes, hasReceiver = true)
                    val builder = AbstractValue.Builder(mutableListOf())
                    if (slotRegs.size == 2) {
                        appendValueToBuilder(builder, regs[slotRegs[0]] ?: AbstractValue.Unknown)
                        appendValueToBuilder(builder, regs[slotRegs[1]] ?: AbstractValue.Unknown)
                    }
                    pendingResult = builder
                } else {
                    pendingResult = AbstractValue.Unknown
                }
            }

            in STATIC_INVOKE_OPCODES -> {
                val ref = insn.getReference<MethodReference>()
                val slotRegs =
                    if (ref != null) callSlotRegisters(insn, ref.parameterTypes, hasReceiver = false) else emptyList()
                val argValues = slotRegs.map { regs[it] ?: AbstractValue.Unknown }
                val hasBuilderArg = argValues.any { it is AbstractValue.Builder }
                val returnsBuilderOrString =
                    ref != null && (ref.returnType == STRING_BUILDER_DESCRIPTOR || ref.returnType == STRING_DESCRIPTOR)
                val isNonStdlibHelper =
                    ref != null &&
                        !ref.definingClass.startsWith("Ljava/") &&
                        !ref.definingClass.startsWith("Lkotlin/")
                if (ref != null && isNonStdlibHelper && (hasBuilderArg || returnsBuilderOrString)) {
                    val calleeClass = classLookup(ref.definingClass)
                    val callee =
                        if (calleeClass != null) {
                            requireAtMostOne(
                                "NewX toString helper $ref",
                                calleeClass.methods.filter { candidate ->
                                    AccessFlags.STATIC.isSet(candidate.accessFlags) &&
                                        candidate.name == ref.name &&
                                        candidate.returnType == ref.returnType &&
                                        candidate.parameterDescriptors() == ref.parameterTypes.map(CharSequence::toString)
                                },
                            )
                        } else {
                            null
                        }
                    val calleeImpl = callee?.implementation
                    if (callee != null && calleeImpl != null) {
                        val calleeInitRegs = mutableMapOf<Int, AbstractValue>()
                        var cursor = calleeImpl.registerCount - callee.numberOfParameterRegisters
                        ref.parameterTypes.forEachIndexed { idx, paramType ->
                            calleeInitRegs[cursor] = argValues[idx]
                            cursor += if (paramType.toString() in setOf("J", "D")) 2 else 1
                        }
                        pendingResult =
                            traceStraightLineStringBuilder(
                                method = callee,
                                ownerClass = ownerClass,
                                initialRegisters = calleeInitRegs,
                                classLookup = classLookup,
                                depth = depth + 1,
                            )
                    } else {
                        pendingResult = AbstractValue.Unknown
                    }
                } else {
                    pendingResult = AbstractValue.Unknown
                }
            }

            Opcode.MOVE_RESULT_OBJECT, Opcode.MOVE_RESULT, Opcode.MOVE_RESULT_WIDE -> {
                val dst = (insn as OneRegisterInstruction).registerA
                regs[dst] = pendingResult
                if (insn.opcode == Opcode.MOVE_RESULT_WIDE) {
                    regs.remove(dst + 1)
                }
                pendingResult = AbstractValue.Unknown
            }

            Opcode.RETURN_OBJECT -> {
                val returnReg = (insn as OneRegisterInstruction).registerA
                return regs[returnReg] ?: AbstractValue.Unknown
            }

            Opcode.RETURN_VOID -> return AbstractValue.Unknown

            else -> {
                val dst = insn.destinationRegisterOrNull()
                if (dst != null && insn.opcode != Opcode.CHECK_CAST) {
                    regs.remove(dst)
                    if (insn.opcode.setsWideRegister()) regs.remove(dst + 1)
                }
                pendingResult = AbstractValue.Unknown
            }
        }
    }
    return AbstractValue.Unknown
}

private fun appendValueToBuilder(builder: AbstractValue.Builder, value: AbstractValue) {
    when (value) {
        is AbstractValue.StringLiteral -> builder.tokens.add(ToStringToken.Literal(value.text))
        is AbstractValue.FieldRead -> builder.tokens.add(ToStringToken.Field(value.reference))
        is AbstractValue.Builder -> builder.tokens.addAll(value.tokens)
        else -> builder.tokens.add(ToStringToken.Unknown)
    }
}

internal fun callSlotRegisters(
    insn: Instruction,
    parameterTypes: List<CharSequence>,
    hasReceiver: Boolean,
): List<Int> {
    val used = insn.registersUsed
    val result = mutableListOf<Int>()
    var cursor = 0
    if (hasReceiver) {
        if (cursor >= used.size) return emptyList()
        result.add(used[cursor])
        cursor += 1
    }
    for (paramType in parameterTypes) {
        if (cursor >= used.size) return emptyList()
        result.add(used[cursor])
        cursor += if (paramType.toString() in setOf("J", "D")) 2 else 1
    }
    return result
}

private fun traceConstructorParameterFields(
    constructor: Method,
    ownerType: String,
): List<FieldReference> {
    val impl =
        constructor.implementation
            ?: throw PatchException("NewX constructor has no implementation: $constructor")
    val code = impl.instructions.toList()
    if (impl.tryBlocks.isNotEmpty()) {
        throw PatchException("NewX ProfileMenuItems constructor must not contain try blocks: $constructor")
    }
    val receiverReg = impl.registerCount - constructor.numberOfParameterRegisters
    val paramOrigin = mutableMapOf<Int, Int>()
    var cursor = receiverReg + 1
    constructor.parameterTypes.forEachIndexed { idx, type ->
        paramOrigin[cursor] = idx
        cursor += if (type.toString() in setOf("J", "D")) 2 else 1
    }
    val thisRegs = mutableSetOf(receiverReg)
    val paramToField = mutableMapOf<Int, FieldReference>()

    // Trace the straight-line initialization prefix before any trailing conditional hook
    // (such as NewX: Hide profile Grok button's clearFieldsInConstructorWhenEnabled hook).
    for (insn in code) {
        if (insn is OffsetInstruction) {
            break
        }
        when (insn.opcode) {
            in OBJECT_MOVE_OPCODES, in SCALAR_MOVE_OPCODES, in WIDE_MOVE_OPCODES -> {
                val move = insn as TwoRegisterInstruction
                val origin = paramOrigin[move.registerB]
                paramOrigin.remove(move.registerA)
                if (origin != null) paramOrigin[move.registerA] = origin
                if (move.registerB in thisRegs) thisRegs.add(move.registerA) else thisRegs.remove(move.registerA)
            }

            in IPUT_OPCODES -> {
                val put = insn as TwoRegisterInstruction
                val field = insn.getReference<FieldReference>() ?: continue
                if (field.definingClass == ownerType && put.registerB in thisRegs) {
                    val paramIndex =
                        paramOrigin[put.registerA]
                            ?: throw PatchException("ProfileMenuItems field $field not stored from parameter in $constructor")
                    val existing = paramToField.put(paramIndex, field)
                    if (existing != null && existing.toString() != field.toString()) {
                        throw PatchException("ProfileMenuItems parameter $paramIndex stores multiple fields in $constructor")
                    }
                }
            }

            else -> {
                val dst = insn.destinationRegisterOrNull()
                if (dst != null && insn.opcode != Opcode.CHECK_CAST) {
                    paramOrigin.remove(dst)
                    thisRegs.remove(dst)
                    if (insn.opcode.setsWideRegister()) {
                        paramOrigin.remove(dst + 1)
                        thisRegs.remove(dst + 1)
                    }
                }
            }
        }
    }

    val mappedFields =
        constructor.parameterTypes.indices.map { idx ->
            paramToField[idx]
                ?: throw PatchException("ProfileMenuItems constructor parameter $idx did not map to a field in $constructor")
        }
    if (mappedFields.distinctBy(FieldReference::toString).size != mappedFields.size) {
        throw PatchException("ProfileMenuItems constructor mapped multiple parameters to the same field in $constructor")
    }
    return mappedFields
}

private fun traceStraightLineProducer(
    instructions: List<Instruction>,
    beforeIndex: Int,
    targetRegister: Int,
): Int? {
    var tracked = targetRegister
    for (idx in (beforeIndex - 1) downTo 0) {
        val insn = instructions[idx]
        if (insn is OffsetInstruction) return null
        val dst = insn.destinationRegisterOrNull() ?: continue
        if (dst != tracked) continue
        if (insn.opcode == Opcode.CHECK_CAST) continue
        if (insn.opcode in OBJECT_MOVE_OPCODES) {
            tracked = (insn as TwoRegisterInstruction).registerB
            continue
        }
        return idx
    }
    return null
}
