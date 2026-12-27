/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.profileinfo

import app.crimera.bytecode.Block
import app.crimera.bytecode.insertHook
import app.crimera.patches.common.parameterDescriptors
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.utils.Constants.PROFILE_INFO_HELPER_DESCRIPTOR
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.smali.toInstruction
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MethodImplementationBuilder
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter

internal const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
internal const val STRING_DESCRIPTOR = "Ljava/lang/String;"
internal const val STRING_BUILDER_DESCRIPTOR = "Ljava/lang/StringBuilder;"
internal const val BOOLEAN_BOXED_DESCRIPTOR = "Ljava/lang/Boolean;"
internal const val INTEGER_BOXED_DESCRIPTOR = "Ljava/lang/Integer;"
internal const val LONG_BOXED_DESCRIPTOR = "Ljava/lang/Long;"
internal const val LIST_DESCRIPTOR = "Ljava/util/List;"
internal const val CLOSEABLE_DESCRIPTOR = "Ljava/io/Closeable;"
internal const val CONTEXT_DESCRIPTOR = "Landroid/content/Context;"
internal const val KOTLIN_LAZY_DESCRIPTOR = "Lkotlin/Lazy;"
internal const val CONTINUATION_DESCRIPTOR = "Lkotlin/coroutines/Continuation;"
internal const val COROUTINE_CONTEXT_DESCRIPTOR = "Lkotlin/coroutines/CoroutineContext;"
internal const val EMPTY_COROUTINE_CONTEXT_DESCRIPTOR = "Lkotlin/coroutines/EmptyCoroutineContext;"
internal const val COROUTINE_SINGLETONS_DESCRIPTOR = "Lkotlin/coroutines/intrinsics/CoroutineSingletons;"
internal const val DEFAULT_CONSTRUCTOR_MARKER = "Lkotlin/jvm/internal/DefaultConstructorMarker;"
internal const val NEWX_UTILS_DESCRIPTOR = "Lapp/morphe/extension/newx/utils/NewXUtils;"
internal const val INFO_ICON_DRAWABLE = "ic_vector_information_circle"

internal const val AUGMENT_MENU_ITEMS_DESCRIPTOR =
    "$PROFILE_INFO_HELPER_DESCRIPTOR->augmentMenuItems($OBJECT_DESCRIPTOR)$OBJECT_DESCRIPTOR"
internal const val HANDLE_HEADER_EVENT_DESCRIPTOR =
    "$PROFILE_INFO_HELPER_DESCRIPTOR->handleHeaderEvent($OBJECT_DESCRIPTOR$OBJECT_DESCRIPTOR)Z"

internal val IGET_OPCODES =
    setOf(
        Opcode.IGET,
        Opcode.IGET_WIDE,
        Opcode.IGET_OBJECT,
        Opcode.IGET_BOOLEAN,
        Opcode.IGET_BYTE,
        Opcode.IGET_CHAR,
        Opcode.IGET_SHORT,
    )

internal val IPUT_OPCODES =
    setOf(
        Opcode.IPUT,
        Opcode.IPUT_WIDE,
        Opcode.IPUT_OBJECT,
        Opcode.IPUT_BOOLEAN,
        Opcode.IPUT_BYTE,
        Opcode.IPUT_CHAR,
        Opcode.IPUT_SHORT,
    )

internal val WIDE_MOVE_OPCODES =
    setOf(Opcode.MOVE_WIDE, Opcode.MOVE_WIDE_FROM16, Opcode.MOVE_WIDE_16)

internal val SCALAR_MOVE_OPCODES =
    setOf(Opcode.MOVE, Opcode.MOVE_FROM16, Opcode.MOVE_16)

internal val STATIC_INVOKE_OPCODES =
    setOf(Opcode.INVOKE_STATIC, Opcode.INVOKE_STATIC_RANGE)

internal val VIRTUAL_INVOKE_OPCODES =
    setOf(Opcode.INVOKE_VIRTUAL, Opcode.INVOKE_VIRTUAL_RANGE)

internal val DIRECT_INVOKE_OPCODES =
    setOf(Opcode.INVOKE_DIRECT, Opcode.INVOKE_DIRECT_RANGE)

internal val INTERFACE_INVOKE_OPCODES =
    setOf(Opcode.INVOKE_INTERFACE, Opcode.INVOKE_INTERFACE_RANGE)

internal object ProfileUserToStringFingerprint : Fingerprint(
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings =
        listOf(
            "ProfileUser(id=",
            ", screenName=",
            ", friendship=",
        ),
)

internal object ProfileMenuItemToStringFingerprint : Fingerprint(
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings =
        listOf(
            "ProfileMenuItem(text=",
            ", icon=",
            ", clickEvent=",
        ),
)

internal object ProfileMenuItemsToStringFingerprint : Fingerprint(
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings =
        listOf(
            ", overflowItems=",
        ),
    custom = { method, _ ->
        method.implementation?.instructions?.any { insn ->
            (insn.opcode == Opcode.CONST_STRING || insn.opcode == Opcode.CONST_STRING_JUMBO) &&
                insn.getReference<StringReference>()?.string?.startsWith("ProfileMenuItems(") == true
        } == true
    },
)

internal object ProfileHeaderStateSuccessToStringFingerprint : Fingerprint(
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings =
        listOf(
            "Success(profileUser=",
            ", menuItems=",
        ),
)

internal object GraphQlApiImplErrorHandlerFingerprint : Fingerprint(
    definingClass = "Lcom/x/repositories/graphql/",
    strings = listOf("CAUGHT AN APOLLO EXCEPTION for "),
)

internal object ApolloHttpNetworkTransportErrorFingerprint : Fingerprint(
    definingClass = "Lcom/apollographql/apollo/network/",
    strings = listOf("Error while reading JSON response"),
)

internal object ApolloDefaultHttpEngineExecuteFingerprint : Fingerprint(
    definingClass = "Lcom/apollographql/apollo/network/",
    strings =
        listOf(
            "Failed to execute GraphQL http network request",
            "HTTP QUERY or POST requires a request body",
        ),
)

internal object ScribingHttpEngineFingerprint : Fingerprint(
    strings = listOf("x-network-request-metrics-call-id"),
)

internal object UserProfileLiveTimelineQueryToStringFingerprint : Fingerprint(
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings = listOf("UserProfileLiveTimelineEntryIdsQuery(rest_id="),
)

internal object LegacyMediaCountToStringFingerprint : Fingerprint(
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings = listOf("Legacy(media_count="),
)

internal object GetUserByScreenNameQueryToStringFingerprint : Fingerprint(
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings = listOf("GetUserByScreenNameQuery(screen_name="),
)

internal object AboutProfileQueryToStringFingerprint : Fingerprint(
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings = listOf("AboutProfileQuery(rest_id="),
)

internal object XResultSuccessToStringFingerprint : Fingerprint(
    definingClass = "Lcom/x/result/",
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings = listOf("Success(value="),
)

internal sealed interface OptionalResolution<out T> {
    data class Resolved<T>(val value: T) : OptionalResolution<T>
    data class Failed(val reason: String) : OptionalResolution<Nothing>
}

internal inline fun <T> runOptionalResolver(block: () -> T): OptionalResolution<T> =
    try {
        OptionalResolution.Resolved(block())
    } catch (exception: PatchException) {
        val cleaned =
            (exception.message ?: "unknown")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(100)
                .ifEmpty { "unknown" }
        OptionalResolution.Failed(cleaned)
    }

internal sealed interface ToStringToken {
    data class Literal(val text: String) : ToStringToken
    data class Field(val reference: FieldReference) : ToStringToken
    object Unknown : ToStringToken
}

internal data class ResolvedMenuItemModel(
    val type: String,
    val clickEventField: FieldReference,
    val headerEventType: String,
    val iconField: FieldReference,
    val constructor: MethodReference,
    val defaultMaskIndex: Int?,
    val defaultMaskValue: Int,
)

internal data class ResolvedMenuItemsModel(
    val type: String,
    val overflowItemsField: FieldReference,
    val primaryConstructor: MethodReference,
    val constructorParamFields: List<FieldReference>,
    val emptyPersistentListField: FieldReference,
    val persistentListBaseType: String,
    val persistentListAddMethod: MethodReference,
)

internal data class ResolvedPresenterDispatch(
    val method: MutableMethod,
    val presenterType: String,
    val stateFlowField: FieldReference,
    val getValueMethod: MethodReference,
    val getValueIsInterface: Boolean,
    val contextField: FieldReference,
)

internal data class ResolvedPresenterSession(
    val presenterProfileRepoField: FieldReference,
    val profileRepoImplType: String,
    val graphQlClientType: String,
    val graphQlApiImplClass: ClassDef,
    val repoGraphQlClientField: FieldReference,
    val repoCoroutineContextField: FieldReference?,
)

internal data class ResolvedHttpEngineWrapper(
    val wrapperType: String,
    val directCallFactoryField: FieldReference?,
    val delegateDefaultHttpEngineField: FieldReference?,
)

internal data class ResolvedOkHttpBridge(
    val graphQlApiImplType: String,
    val apolloClientProviderField: FieldReference,
    val networkTransportField: FieldReference,
    val httpNetworkTransportType: String,
    val httpEngineField: FieldReference,
    val httpEngineWrappers: List<ResolvedHttpEngineWrapper>,
    val defaultHttpEngineType: String,
    val callFactoryLazyField: FieldReference?,
    val callFactoryDirectField: FieldReference?,
    val lazyGetValueMethod: MethodReference?,
    val lazyGetValueIsInterface: Boolean,
    val callFactoryType: String,
    val requestBuilderType: String,
    val requestBuilderCtor: MethodReference,
    val requestBuilderUrlMethod: MethodReference,
    val requestBuilderHeaderMethod: MethodReference?,
    val requestBuilderBuildMethod: MethodReference,
    val requestType: String,
    val newCallMethod: MethodReference,
    val newCallIsInterface: Boolean,
    val callType: String,
    val callExecuteMethod: MethodReference,
    val callExecuteIsInterface: Boolean,
    val responseType: String,
    val responseCodeMethod: MethodReference,
    val responseBodyMethod: MethodReference,
    val responseBodyType: String,
    val responseBodyStringMethod: MethodReference,
)

internal data class ResolvedCoroutineRuntime(
    val emptyCoroutineContextField: FieldReference,
    val coroutineSuspendedField: FieldReference,
)

internal data class ResolvedNativeMediaCountFallback(
    val graphQlClientType: String,
    val queryType: String,
    val queryConstructor: MethodReference,
    val executeStaticMethod: MethodReference,
    val defaultMask: Int,
    val resultSuccessType: String,
    val resultValueField: FieldReference,
    val dataType: String,
    val dataUserResultField: FieldReference,
    val userResultField: FieldReference,
    val resultOnUserField: FieldReference,
    val onUserLegacyField: FieldReference,
    val legacyMediaCountField: FieldReference,
)

internal data class ResolvedAboutProfileQuery(
    val graphQlClientType: String,
    val queryType: String,
    val queryConstructor: MethodReference,
    val executeStaticMethod: MethodReference,
    val defaultMask: Int,
    val resultSuccessType: String,
    val resultValueField: FieldReference,
    val dataType: String,
    val dataUserResultField: FieldReference,
    val userResultField: FieldReference,
    val resultAboutUserField: FieldReference,
    val aboutUserType: String,
    val aboutUserAboutProfileWrapperField: FieldReference,
    val aboutProfileWrapperField: FieldReference,
    val aboutProfileType: String,
    val accountBasedInField: FieldReference?,
    val locationAccurateField: FieldReference?,
    val createdCountryField: FieldReference?,
    val createdCountryAccurateField: FieldReference?,
    val sourceField: FieldReference?,
    val verifiedSinceMsecField: FieldReference?,
    val usernameChangesField: FieldReference?,
    val usernameChangesType: String?,
    val usernameChangesCountField: FieldReference?,
    val usernameChangesLastChangedMsecField: FieldReference?,
    val affiliateUsernameField: FieldReference?,
    val affiliateUrlField: FieldReference?,
    val aboutUserVerificationInfoField: FieldReference?,
    val verificationInfoType: String?,
    val isIdentityVerifiedField: FieldReference?,
    val verificationReasonField: FieldReference?,
    val verificationReasonType: String?,
    val overrideVerifiedYearField: FieldReference?,
    val aboutUserPrivacyField: FieldReference?,
    val privacyType: String?,
    val isSuspendedField: FieldReference?,
)

internal fun patchStringConstantGetter(
    owner: MutableClass,
    name: String,
    value: String,
) {
    replaceBridgeMethod(
        owner = owner,
        name = name,
        parameterTypes = emptyList(),
        returnType = STRING_DESCRIPTOR,
        registerCount = 1,
    ) {
        constString(0, value)
        returnObject(0)
    }
}

internal fun replaceBridgeMethod(
    owner: MutableClass,
    name: String,
    parameterTypes: List<String>,
    returnType: String,
    registerCount: Int,
    body: Block.() -> Unit,
) {
    val placeholder =
        requireExactlyOne(
            "NewX bridge placeholder ${owner.type}->$name",
            owner.methods.filter { method ->
                method.name == name &&
                    method.parameterDescriptors() == parameterTypes &&
                    method.returnType == returnType
            },
        )
    val implementation =
        MethodImplementationBuilder(registerCount).apply {
            addInstruction("return-void".toInstruction())
        }.methodImplementation
    val replacement =
        MutableMethod(
            ImmutableMethod(
                owner.type,
                name,
                parameterTypes.map { ImmutableMethodParameter(it, emptySet(), null) },
                returnType,
                placeholder.accessFlags,
                emptySet(),
                emptySet(),
                implementation,
            ),
        )
    val replacementImpl =
        replacement.implementation
            ?: throw PatchException("NewX bridge replacement has no implementation: ${owner.type}->$name")
    replacementImpl.removeInstruction(replacementImpl.instructions.lastIndex)
    replacement.insertHook(index = 0, relocateBranchTargets = false, block = body)

    owner.methods.remove(placeholder)
    owner.methods.add(replacement)
}
