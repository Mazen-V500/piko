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
import app.crimera.patches.newx.models.fieldForToStringName
import app.crimera.patches.newx.models.fieldForToStringNameOrNull
import app.crimera.patches.newx.models.patchInstanceOfBridge
import app.crimera.patches.newx.models.replaceBridge
import app.crimera.patches.newx.models.requirePublicFields
import app.crimera.patches.newx.models.resolveNewXIconDescriptor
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
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference

private data class OptionalFieldSpec(
    val bridgeName: String,
    val fieldName: String,
    val expectedType: String,
    val returnType: String = expectedType,
)

internal fun attachHeaderEventInterface(headerEventType: String) {
    val headerEventClass =
        classDefByOrNull(headerEventType)
            ?: throw PatchException("NewX ProfileHeaderEvent interface not found: $headerEventType")
    if (!AccessFlags.INTERFACE.isSet(headerEventClass.accessFlags)) {
        throw PatchException("NewX ProfileHeaderEvent is not an interface: $headerEventType")
    }
    val abstractMethods = headerEventClass.methods.filter { AccessFlags.ABSTRACT.isSet(it.accessFlags) }
    if (abstractMethods.isNotEmpty()) {
        throw PatchException("NewX ProfileHeaderEvent is no longer an empty marker interface: $abstractMethods")
    }
    val eventClass = mutableClassDefBy(PROFILE_INFO_EVENT_DESCRIPTOR)
    if (headerEventType !in eventClass.interfaces) {
        eventClass.interfaces.add(headerEventType)
    }
}

internal fun resolveProfileMenuItemModel(): ResolvedMenuItemModel {
    val match =
        requireExactlyOne(
            "NewX ProfileMenuItem.toString",
            ProfileMenuItemToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.originalClassDef.type }
    val menuItemClass = match.originalClassDef
    val menuItemType = menuItemClass.type
    val toString = match.originalMethod
    val textField = toString.fieldForToStringName("text")
    val iconField = toString.fieldForToStringName("icon")
    val clickEventField = toString.fieldForToStringName("clickEvent")
    val iconDescriptor = resolveNewXIconDescriptor()
    if (textField.type != STRING_DESCRIPTOR || iconField.type != iconDescriptor) {
        throw PatchException("NewX ProfileMenuItem has unexpected field types: text=$textField icon=$iconField")
    }

    mutableClassDefBy(menuItemType).requirePublicFields(listOf(clickEventField))
    val resolvedIcon = resolveNewXIconField(iconDescriptor, INFO_ICON_DRAWABLE, "profile info")

    val ctors =
        menuItemClass.methods.filter { m ->
            m.name == "<init>" &&
                m.returnType == "V" &&
                m.parameterDescriptors().take(3) == listOf(STRING_DESCRIPTOR, iconField.type, clickEventField.type)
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
                val last = tail.lastIndex
                when {
                    last >= 0 && tail[last] == "I" ->
                        tail.dropLast(1).all { it.isObjectDescriptor() && it != DEFAULT_CONSTRUCTOR_MARKER }
                    last >= 1 && tail[last] == DEFAULT_CONSTRUCTOR_MARKER && tail[last - 1] == "I" ->
                        tail.dropLast(2).all { it.isObjectDescriptor() && it != DEFAULT_CONSTRUCTOR_MARKER }
                    else -> false
                }
            }
        chosenCtor = requireExactlyOne("NewX ProfileMenuItem constructor", defaultMaskCtors)
        val params = chosenCtor.parameterDescriptors()
        val maskIdx = if (params.last() == "I") params.lastIndex else params.lastIndex - 1
        defaultMaskIndex = maskIdx
        defaultMaskValue = (3 until maskIdx).fold(0) { acc, idx -> acc or (1 shl idx) }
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
    // Read unmodified ClassDef so sibling hooks on ProfileMenuItems.<init> (e.g. Hide profile Grok button)
    // never interfere with straight-line parameter tracing.
    val menuItemsClass = match.originalClassDef
    val menuItemsType = menuItemsClass.type
    val overflowField = match.originalMethod.fieldForToStringName("overflowItems")
    if (!isAssignableTo(overflowField.type, LIST_DESCRIPTOR)) {
        throw PatchException("NewX ProfileMenuItems.overflowItems is not List-assignable: $overflowField")
    }

    val instanceFieldCount = menuItemsClass.fields.count { !AccessFlags.STATIC.isSet(it.accessFlags) }
    val primaryCtor =
        requireExactlyOne(
            "NewX ProfileMenuItems primary constructor",
            menuItemsClass.methods.filter { m ->
                m.name == "<init>" &&
                    m.returnType == "V" &&
                    m.parameterTypes.size == instanceFieldCount &&
                    m.implementation?.instructions?.any {
                        it.opcode == Opcode.IPUT_OBJECT &&
                            it.getReference<FieldReference>()?.toString() == overflowField.toString()
                    } == true
            },
        )
    val paramFields = traceConstructorParameterFields(primaryCtor, menuItemsType)
    if (paramFields.size != primaryCtor.parameterTypes.size || paramFields.none { it.toString() == overflowField.toString() }) {
        throw PatchException("NewX ProfileMenuItems constructor parameter mapping invalid: $primaryCtor")
    }
    mutableClassDefBy(menuItemsType).requirePublicFields(paramFields)

    val emptyPersistentListField =
        requireExactlyOne(
            "NewX empty ImmutableList singleton in ProfileMenuItems",
            menuItemsClass.methods
                .filter { it.name == "<init>" }
                .flatMap { ctor ->
                    ctor.implementation?.instructions?.toList().orEmpty().mapNotNull { insn ->
                        if (insn.opcode != Opcode.SGET_OBJECT) return@mapNotNull null
                        insn.getReference<FieldReference>()?.takeIf { isAssignableTo(it.type, overflowField.type) }
                    }
                }.distinctBy(FieldReference::toString),
        )
    val emptyClass =
        classLookup(emptyPersistentListField.type)
            ?: throw PatchException("NewX empty ImmutableList class not found: ${emptyPersistentListField.type}")
    val baseDescriptor = emptyClass.superclass?.takeIf { isAssignableTo(it, overflowField.type) } ?: emptyClass.type
    val baseClass =
        classLookup(baseDescriptor)
            ?: throw PatchException("NewX persistent list base class not found: $baseDescriptor")
    val addMethod =
        requireExactlyOne(
            "NewX persistent list add(Object) on $baseDescriptor",
            baseClass.methods.filter { m ->
                !AccessFlags.STATIC.isSet(m.accessFlags) &&
                    m.parameterDescriptors() == listOf(OBJECT_DESCRIPTOR) &&
                    isAssignableTo(m.returnType, overflowField.type)
            },
        )

    return ResolvedMenuItemsModel(
        type = menuItemsType,
        overflowItemsField = overflowField,
        primaryConstructor = primaryCtor,
        constructorParamFields = paramFields,
        emptyPersistentListField = emptyPersistentListField,
        persistentListBaseType = baseDescriptor,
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
            strings = listOf("share_profile_via", "report_user", "ProfileBioTranslator"),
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

    val instanceOfIndex =
        requireExactlyOne(
            "NewX ProfileHeaderState.Success instance-of in $method",
            instructions.indices.filter { idx ->
                instructions[idx].opcode == Opcode.INSTANCE_OF &&
                    instructions[idx].getReference<TypeReference>()?.type == successType
            },
        )
    val stateRegister = (instructions[instanceOfIndex] as TwoRegisterInstruction).registerB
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
    val receiverReg =
        getValueInsn.registersUsed.singleOrNull()
            ?: throw PatchException("Expected single receiver for stateFlow.getValue() in $method")
    val stateFlowReadIndex =
        traceStraightLineProducer(instructions, getValueIndex, receiverReg)
            ?: throw PatchException("Could not trace StateFlow field read in $method")
    val stateFlowField =
        instructions[stateFlowReadIndex]
            .takeIf { it.opcode == Opcode.IGET_OBJECT }
            ?.getReference<FieldReference>()
            ?.takeIf { it.definingClass == presenterType }
            ?: throw PatchException("Could not resolve StateFlow field on $presenterType in $method")

    val contextField =
        requireExactlyOne(
            "NewX ProfileHeaderPresenter Context field in $method",
            instructions.mapNotNull { insn ->
                if (insn.opcode != Opcode.IGET_OBJECT) return@mapNotNull null
                insn.getReference<FieldReference>()?.takeIf {
                    it.definingClass == presenterType && it.type == CONTEXT_DESCRIPTOR
                }
            }.distinctBy(FieldReference::toString),
        )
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
    val eventInstanceField =
        ImmutableFieldReference(PROFILE_INFO_EVENT_DESCRIPTOR, "INSTANCE", PROFILE_INFO_EVENT_DESCRIPTOR)
    helperClass.replaceBridge("createMenuItem", STRING_DESCRIPTOR, OBJECT_DESCRIPTOR, minLocals = menuItemParamCount + 1) { m ->
        newInstance(0, menuItem.type)
        move(1, m.p0Register, STRING_DESCRIPTOR)
        sget(2, menuItem.iconField)
        sget(3, eventInstanceField)
        for (idx in 3 until menuItemParamCount) {
            constInt(idx + 1, if (idx == menuItem.defaultMaskIndex) menuItem.defaultMaskValue else 0)
        }
        invokeDirect(menuItem.constructor, *IntArray(menuItemParamCount + 1) { it })
        returnObject(0)
    }

    helperClass.patchObjectFieldGetter("getMenuItemClickEvent", menuItem.type, menuItem.clickEventField, OBJECT_DESCRIPTOR)
    helperClass.patchObjectFieldGetter("getOverflowItems", menuItems.type, menuItems.overflowItemsField, LIST_DESCRIPTOR)

    val copyParamCount = menuItems.constructorParamFields.size
    if (copyParamCount + 3 > 16) {
        throw PatchException("NewX ProfileMenuItems has too many fields for 4-bit iget bridge: $copyParamCount")
    }
    helperClass.replaceBridge(
        "copyMenuItemsWithOverflow",
        "$OBJECT_DESCRIPTOR$OBJECT_DESCRIPTOR",
        OBJECT_DESCRIPTOR,
        minLocals = copyParamCount + 1,
    ) { m ->
        val oldMenuReg = m.p0Register
        val newOverflowReg = m.p0Register + 1
        checkCast(oldMenuReg, menuItems.type)
        checkCast(newOverflowReg, menuItems.overflowItemsField.type)
        newInstance(0, menuItems.type)
        menuItems.constructorParamFields.forEachIndexed { idx, field ->
            if (field.toString() == menuItems.overflowItemsField.toString()) {
                move(idx + 1, newOverflowReg, menuItems.overflowItemsField.type)
            } else {
                iget(idx + 1, oldMenuReg, field)
            }
        }
        invokeDirect(menuItems.primaryConstructor, *IntArray(copyParamCount + 1) { it })
        returnObject(0)
    }

    helperClass.replaceBridge("emptyPersistentList", "", OBJECT_DESCRIPTOR, minLocals = 1) {
        sget(0, menuItems.emptyPersistentListField)
        returnObject(0)
    }
    helperClass.patchInstanceOfBridge("isPersistentList", menuItems.persistentListBaseType)
    helperClass.replaceBridge(
        "addToPersistentList",
        "$OBJECT_DESCRIPTOR$OBJECT_DESCRIPTOR",
        OBJECT_DESCRIPTOR,
        minLocals = 1,
    ) { m ->
        val listReg = m.p0Register
        val itemReg = m.p0Register + 1
        checkCast(listReg, menuItems.persistentListBaseType)
        invokeVirtual(menuItems.persistentListAddMethod, listReg, itemReg)
        moveResult(0, menuItems.persistentListAddMethod.returnType)
        returnObject(0)
    }

    helperClass.replaceBridge("extractProfileUserFromPresenter", OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR, minLocals = 2) { m ->
        val presenterReg = m.p0Register
        ifEqz(presenterReg, Target.Local("null_profile_user"))
        checkCast(presenterReg, presenter.presenterType)
        iget(0, presenterReg, presenter.stateFlowField)
        ifEqz(0, Target.Local("null_profile_user"))
        if (presenter.getValueIsInterface) invokeInterface(presenter.getValueMethod, 0) else invokeVirtual(presenter.getValueMethod, 0)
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

    helperClass.replaceBridge("extractContextFromPresenter", OBJECT_DESCRIPTOR, CONTEXT_DESCRIPTOR, minLocals = 1) { m ->
        val presenterReg = m.p0Register
        ifEqz(presenterReg, Target.Local("null_context"))
        checkCast(presenterReg, presenter.presenterType)
        iget(0, presenterReg, presenter.contextField)
        returnObject(0)
        label("null_context")
        constInt(0, 0)
        returnObject(0)
    }
}

internal fun patchProfileUserBridges(
    helperClass: MutableClass,
    profileUserType: String,
    profileUserToString: Method,
    classLookup: (String) -> ClassDef?,
) {
    // Core required ProfileUser fields
    val idField = profileUserToString.fieldForToStringName("id")
    val screenNameField = profileUserToString.fieldForToStringName("screenName")
    val nameField = profileUserToString.fieldForToStringName("name")
    val isProtectedField = profileUserToString.fieldForToStringName("isProtected")
    val relationshipCountsField = profileUserToString.fieldForToStringName("relationshipCounts")

    val requiredFields = listOf(idField, screenNameField, nameField, isProtectedField, relationshipCountsField)
    mutableClassDefBy(profileUserType).requirePublicFields(requiredFields)
    helperClass.patchObjectFieldGetter("getUserId", profileUserType, idField, OBJECT_DESCRIPTOR)
    helperClass.patchObjectFieldGetter("getUserScreenName", profileUserType, screenNameField, STRING_DESCRIPTOR)
    helperClass.patchObjectFieldGetter("getUserName", profileUserType, nameField, STRING_DESCRIPTOR)
    helperClass.patchBooleanFieldGetter("getUserIsProtected", profileUserType, isProtectedField)
    helperClass.patchObjectFieldGetter("getUserRelationshipCounts", profileUserType, relationshipCountsField, OBJECT_DESCRIPTOR)

    // Optional / version-dependent ProfileUser fields
    val userOptionalSpecs =
        listOf(
            OptionalFieldSpec("getUserVerifiedType", "verifiedType", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserLabel", "userLabel", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserProfileImageUrl", "profileImageUrl", STRING_DESCRIPTOR),
            OptionalFieldSpec("getUserProfileBannerUrl", "profileBackgroundPhotoUrl", STRING_DESCRIPTOR),
            OptionalFieldSpec("getUserFriendship", "friendship", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserCreatedAt", "createdAt", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserBirthdate", "birthdate", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserLocation", "location", STRING_DESCRIPTOR),
            OptionalFieldSpec("getUserBioLanguage", "profileDescriptionLanguage", STRING_DESCRIPTOR),
            OptionalFieldSpec("getUserWebsite", "website", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserProfessional", "professional", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserAffiliateCount", "businessAffiliateCount", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserTweetCounts", "tweetCounts", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserHighlightsInfo", "highlightsInfo", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserPublishedArticleCount", "publishedArticleCount", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserPinnedPostIds", "pinnedPostIds", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserInterstitialType", "profileInterstitialType", STRING_DESCRIPTOR),
            OptionalFieldSpec("getUserCanReceiveGift", "canReceiveGift", "Z", BOOLEAN_BOXED_DESCRIPTOR),
            OptionalFieldSpec("getUserIsWithheld", "isWithheldForProfilePolicy", "Z", BOOLEAN_BOXED_DESCRIPTOR),
            OptionalFieldSpec("getUserCanPay", "canPay", OBJECT_DESCRIPTOR),
            OptionalFieldSpec("getUserParodyLabel", "parodyCommentaryFanLabel", OBJECT_DESCRIPTOR),
        )
    val resolvedUserFields = bindOptionalToStringFields(helperClass, profileUserType, profileUserToString, userOptionalSpecs)

    // RelationshipCounts (following/followers required; superFollowers/subscriptions optional)
    val countsType = relationshipCountsField.type
    val countsToString = requireModelToString(countsType, "RelationshipCounts(", classLookup)
    val followingField = countsToString.fieldForToStringName("following")
    val followersField = countsToString.fieldForToStringName("followers")
    val superFollowersField = countsToString.optionalToStringField("superFollowers")
    val subscriptionsField = countsToString.optionalToStringField("subscriptions")
    mutableClassDefBy(countsType).requirePublicFields(
        listOfNotNull(followingField, followersField, superFollowersField, subscriptionsField),
    )
    helperClass.patchWideFieldGetter("getCountsFollowing", countsType, followingField)
    helperClass.patchWideFieldGetter("getCountsFollowers", countsType, followersField)
    superFollowersField?.let { helperClass.patchObjectFieldGetter("getCountsSuperFollowers", countsType, it, OBJECT_DESCRIPTOR) }
    subscriptionsField?.let { helperClass.patchObjectFieldGetter("getCountsSubscriptions", countsType, it, OBJECT_DESCRIPTOR) }

    // Optional sub-models
    bindOptionalSubModel(
        helperClass = helperClass,
        modelType = resolvedUserFields["friendship"]?.type,
        expectedPrefix = "Friendship(",
        classLookup = classLookup,
        specs =
            listOf(
                OptionalFieldSpec("getFriendshipFollowedByMe", "isFollowedByMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipFollowingMe", "isFollowingMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipBlockedByMe", "isBlockedByMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipBlockingMe", "isBlockingMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipMutedByMe", "isMutedByMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipMutingMe", "isMutingMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipCanDm", "canDM", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipCanMediaTag", "canMediaTag", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipWantRetweets", "wantRetweets", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipFollowRequestPending", "isFollowRequestPending", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipDmBlockingMe", "isDmBlockingMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipDmBlockedByMe", "isDmBlockedByMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipSuperFollowingMe", "isSuperFollowingMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipSuperFollowedByMe", "isSuperFollowedByMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipSuperFollowEligible", "isSuperFollowEligible", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipLiveFollowedByMe", "isLiveFollowedByMe", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getFriendshipPostNotificationType", "postNotificationType", OBJECT_DESCRIPTOR),
            ),
    )

    bindOptionalSubModel(
        helperClass = helperClass,
        modelType = resolvedUserFields["highlightsInfo"]?.type,
        expectedPrefix = "HighlightsInfo(",
        classLookup = classLookup,
        specs =
            listOf(
                OptionalFieldSpec("getHighlightsCanHighlight", "canHighlight", "Z", BOOLEAN_BOXED_DESCRIPTOR),
                OptionalFieldSpec("getHighlightsCount", "numHighlightedPosts", "I", INTEGER_BOXED_DESCRIPTOR),
            ),
    )

    bindOptionalSubModel(
        helperClass = helperClass,
        modelType = resolvedUserFields["professional"]?.type,
        expectedPrefix = "Professional(",
        classLookup = classLookup,
        specs =
            listOf(
                OptionalFieldSpec("getProfessionalCategory", "category", STRING_DESCRIPTOR),
                OptionalFieldSpec("getProfessionalType", "type", OBJECT_DESCRIPTOR),
            ),
    )

    bindOptionalSubModel(
        helperClass = helperClass,
        modelType = resolvedUserFields["website"]?.type,
        expectedPrefix = "UrlEntity(",
        classLookup = classLookup,
        specs =
            listOf(
                OptionalFieldSpec("getWebsiteDisplayUrl", "displayUrl", STRING_DESCRIPTOR),
                OptionalFieldSpec("getWebsiteExpandedUrl", "expandedUrl", STRING_DESCRIPTOR),
            ),
    )

    bindOptionalSubModel(
        helperClass = helperClass,
        modelType = resolvedUserFields["userLabel"]?.type,
        expectedPrefix = "UserLabel(",
        classLookup = classLookup,
        specs =
            listOf(
                OptionalFieldSpec("getUserLabelType", "type", OBJECT_DESCRIPTOR),
                OptionalFieldSpec("getUserLabelDescription", "description", STRING_DESCRIPTOR),
            ),
    )
}

internal fun injectSuccessMenuItemsHook(
    successType: String,
    menuItemsField: FieldReference,
) {
    val mutableSuccess = mutableClassDefBy(successType)
    val constructor =
        requireExactlyOne(
            "NewX ProfileHeaderState.Success constructor",
            mutableSuccess.methods.filter { m ->
                m.name == "<init>" &&
                    m.returnType == "V" &&
                    m.implementation?.instructions?.any {
                        it.opcode == Opcode.IPUT_OBJECT &&
                            it.getReference<FieldReference>()?.toString() == menuItemsField.toString()
                    } == true
            },
        )
    val instructions = constructor.instructions.toList()
    val storeIndex =
        requireExactlyOne(
            "NewX ProfileHeaderState.Success menuItems store",
            instructions.indices.filter { idx ->
                instructions[idx].opcode == Opcode.IPUT_OBJECT &&
                    instructions[idx].getReference<FieldReference>()?.toString() == menuItemsField.toString()
            },
        )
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

internal fun findModelToStringOrNull(
    modelType: String,
    expectedPrefix: String,
    classLookup: (String) -> ClassDef?,
): Method? {
    val classDef = classLookup(modelType) ?: return null
    val method =
        requireAtMostOne(
            "NewX $modelType.toString",
            classDef.methods.filter { m ->
                m.name == "toString" &&
                    m.parameterTypes.isEmpty() &&
                    m.returnType == STRING_DESCRIPTOR &&
                    !AccessFlags.STATIC.isSet(m.accessFlags)
            },
        ) ?: return null
    val hasPrefix =
        method.implementation?.instructions?.any { insn ->
            (insn.opcode == Opcode.CONST_STRING || insn.opcode == Opcode.CONST_STRING_JUMBO) &&
                insn.getReference<StringReference>()?.string?.startsWith(expectedPrefix) == true
        } == true
    return method.takeIf { hasPrefix }
}

internal fun requireModelToString(
    modelType: String,
    expectedPrefix: String,
    classLookup: (String) -> ClassDef?,
): Method =
    findModelToStringOrNull(modelType, expectedPrefix, classLookup)
        ?: throw PatchException("NewX $modelType.toString with prefix '$expectedPrefix' not found")

internal fun Method.optionalToStringField(fieldName: String): FieldReference? =
    try {
        fieldForToStringNameOrNull(fieldName)
    } catch (_: PatchException) {
        null
    }

private fun bindOptionalSubModel(
    helperClass: MutableClass,
    modelType: String?,
    expectedPrefix: String,
    classLookup: (String) -> ClassDef?,
    specs: List<OptionalFieldSpec>,
) {
    if (modelType == null) return
    val toString = findModelToStringOrNull(modelType, expectedPrefix, classLookup) ?: return
    bindOptionalToStringFields(helperClass, modelType, toString, specs)
}

private fun bindOptionalToStringFields(
    helperClass: MutableClass,
    ownerType: String,
    toStringMethod: Method,
    specs: List<OptionalFieldSpec>,
): Map<String, FieldReference> {
    val resolved = mutableListOf<Pair<OptionalFieldSpec, FieldReference>>()
    for (spec in specs) {
        val field = toStringMethod.optionalToStringField(spec.fieldName) ?: continue
        val matchesType =
            when (spec.expectedType) {
                OBJECT_DESCRIPTOR -> field.type.isObjectDescriptor()
                else -> field.type == spec.expectedType
            }
        if (matchesType) {
            resolved += spec to field
        }
    }
    if (resolved.isEmpty()) return emptyMap()
    mutableClassDefBy(ownerType).requirePublicFields(resolved.map { it.second })
    for ((spec, field) in resolved) {
        when (spec.expectedType) {
            "Z" -> helperClass.patchBoxedPrimitiveFieldGetter(
                spec.bridgeName,
                ownerType,
                field,
                BOOLEAN_BOXED_DESCRIPTOR,
                "Ljava/lang/Boolean;->valueOf(Z)Ljava/lang/Boolean;",
            )
            "I" -> helperClass.patchBoxedPrimitiveFieldGetter(
                spec.bridgeName,
                ownerType,
                field,
                INTEGER_BOXED_DESCRIPTOR,
                "Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;",
            )
            else -> helperClass.patchObjectFieldGetter(spec.bridgeName, ownerType, field, spec.returnType)
        }
    }
    return resolved.associate { (spec, field) -> spec.fieldName to field }
}

private fun MutableClass.patchBoxedPrimitiveFieldGetter(
    name: String,
    ownerDescriptor: String,
    field: FieldReference,
    boxedType: String,
    valueOfDescriptor: String,
) {
    replaceBridge(name, OBJECT_DESCRIPTOR, boxedType, minLocals = 1) { m ->
        val objReg = m.p0Register
        ifEqz(objReg, Target.Local("null_prim"))
        checkCast(objReg, ownerDescriptor)
        iget(0, objReg, field)
        invokeStatic(methodReference(valueOfDescriptor), 0)
        moveResult(0, boxedType)
        returnObject(0)
        label("null_prim")
        constInt(0, 0)
        returnObject(0)
    }
}

private fun traceConstructorParameterFields(
    constructor: Method,
    ownerType: String,
): List<FieldReference> {
    val impl =
        constructor.implementation
            ?: throw PatchException("NewX constructor has no implementation: $constructor")
    if (impl.tryBlocks.isNotEmpty()) {
        throw PatchException("NewX ProfileMenuItems constructor must not contain try blocks: $constructor")
    }
    val receiverReg = impl.registerCount - constructor.numberOfParameterRegisters
    val paramOrigin = mutableMapOf<Int, Int>()
    var cursor = receiverReg + 1
    constructor.parameterTypes.forEachIndexed { idx, type ->
        paramOrigin[cursor] = idx
        cursor += if (type.toString() == "J" || type.toString() == "D") 2 else 1
    }
    val thisRegs = mutableSetOf(receiverReg)
    val paramToField = mutableMapOf<Int, FieldReference>()

    // Trace the straight-line prefix before any trailing hook (e.g. Hide profile Grok button).
    for (insn in impl.instructions) {
        if (insn is OffsetInstruction) break
        when (insn.opcode) {
            in OBJECT_MOVE_OPCODES, in SCALAR_AND_WIDE_MOVE_OPCODES -> {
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
                    val paramIdx =
                        paramOrigin[put.registerA]
                            ?: throw PatchException("ProfileMenuItems field $field not stored from parameter in $constructor")
                    val existing = paramToField.put(paramIdx, field)
                    if (existing != null && existing.toString() != field.toString()) {
                        throw PatchException("ProfileMenuItems param $paramIdx stores multiple fields in $constructor")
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
        if (dst != tracked || insn.opcode == Opcode.CHECK_CAST) continue
        if (insn.opcode in OBJECT_MOVE_OPCODES) {
            tracked = (insn as TwoRegisterInstruction).registerB
            continue
        }
        return idx
    }
    return null
}
