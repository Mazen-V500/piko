/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.profileinfo

import app.crimera.patches.newx.models.replaceBridge
import app.crimera.patches.newx.models.toStringModelFingerprint
import app.crimera.patches.newx.utils.Constants.PROFILE_INFO_HELPER_DESCRIPTOR
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.registersUsed
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

internal const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
internal const val STRING_DESCRIPTOR = "Ljava/lang/String;"
internal const val BOOLEAN_BOXED_DESCRIPTOR = "Ljava/lang/Boolean;"
internal const val INTEGER_BOXED_DESCRIPTOR = "Ljava/lang/Integer;"
internal const val LONG_BOXED_DESCRIPTOR = "Ljava/lang/Long;"
internal const val LIST_DESCRIPTOR = "Ljava/util/List;"
internal const val CLOSEABLE_DESCRIPTOR = "Ljava/io/Closeable;"
internal const val INPUT_STREAM_DESCRIPTOR = "Ljava/io/InputStream;"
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
internal val SCALAR_AND_WIDE_MOVE_OPCODES =
    setOf(
        Opcode.MOVE,
        Opcode.MOVE_FROM16,
        Opcode.MOVE_16,
        Opcode.MOVE_WIDE,
        Opcode.MOVE_WIDE_FROM16,
        Opcode.MOVE_WIDE_16,
    )
internal val STATIC_INVOKE_OPCODES = setOf(Opcode.INVOKE_STATIC, Opcode.INVOKE_STATIC_RANGE)
internal val VIRTUAL_INVOKE_OPCODES = setOf(Opcode.INVOKE_VIRTUAL, Opcode.INVOKE_VIRTUAL_RANGE)
internal val INTERFACE_INVOKE_OPCODES = setOf(Opcode.INVOKE_INTERFACE, Opcode.INVOKE_INTERFACE_RANGE)

internal val ProfileUserToStringFingerprint =
    toStringModelFingerprint("ProfileUser", "id", "screenName", "friendship")

internal val ProfileMenuItemToStringFingerprint =
    toStringModelFingerprint("ProfileMenuItem", "text", "icon", "clickEvent")

internal val ProfileMenuItemsToStringFingerprint =
    toStringModelFingerprint("ProfileMenuItems", "overflowItems")

internal val ProfileHeaderStateSuccessToStringFingerprint =
    toStringModelFingerprint("Success", "profileUser", "menuItems")

internal object GraphQlApiImplErrorHandlerFingerprint : Fingerprint(
    strings = listOf("CAUGHT AN APOLLO EXCEPTION for "),
)

internal object ApolloHttpNetworkTransportErrorFingerprint : Fingerprint(
    strings = listOf("Error while reading JSON response"),
)

internal object ApolloDefaultHttpEngineExecuteFingerprint : Fingerprint(
    strings =
        listOf(
            "Failed to execute GraphQL http network request",
            "HTTP QUERY or POST requires a request body",
        ),
)

internal object ScribingHttpEngineFingerprint : Fingerprint(
    strings = listOf("x-network-request-metrics-call-id"),
)

internal val UserProfileLiveTimelineQueryToStringFingerprint =
    toStringModelFingerprint("UserProfileLiveTimelineEntryIdsQuery", "rest_id")

internal object LegacyMediaCountToStringFingerprint : Fingerprint(
    returnType = STRING_DESCRIPTOR,
    parameters = emptyList(),
    strings = listOf("Legacy(media_count="),
)

internal val GetUserByScreenNameQueryToStringFingerprint =
    toStringModelFingerprint("GetUserByScreenNameQuery", "screen_name")

internal val AboutProfileQueryToStringFingerprint =
    toStringModelFingerprint("AboutProfileQuery", "rest_id")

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

internal data class FieldBridgeSpec(
    val bridgeName: String,
    val ownerType: String,
    val field: FieldReference,
    val returnType: String,
)

internal data class ChainStep(
    val castType: String? = null,
    val field: FieldReference,
)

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
    val callCancelMethod: MethodReference?,
    val responseType: String,
    val responseCodeMethod: MethodReference,
    val responseHeaderMethod: MethodReference?,
    val responseBodyMethod: MethodReference,
    val responseBodyType: String,
    val responseBodyStreamMethod: MethodReference?,
    val responseBodyStringMethod: MethodReference,
)

internal data class ResolvedCoroutineRuntime(
    val emptyCoroutineContextField: FieldReference,
    val coroutineSuspendedField: FieldReference,
)

internal data class ResolvedGraphQlQueryExecution(
    val graphQlClientType: String,
    val queryType: String,
    val queryConstructor: MethodReference,
    val executeStaticMethod: MethodReference,
    val defaultMask: Int,
    val resultSuccessType: String,
    val resultValueField: FieldReference,
    val dataType: String,
)

internal data class ResolvedNativeMediaCountFallback(
    val execution: ResolvedGraphQlQueryExecution,
    val extractChain: List<ChainStep>,
)

internal data class ResolvedAboutProfileQuery(
    val execution: ResolvedGraphQlQueryExecution,
    val userExtractChain: List<ChainStep>,
    val profileExtractChain: List<ChainStep>,
    val fieldGetters: List<FieldBridgeSpec>,
)

internal fun patchStringConstantGetter(
    owner: MutableClass,
    name: String,
    value: String,
) {
    owner.replaceBridge(name, "", STRING_DESCRIPTOR, minLocals = 1) {
        constString(0, value)
        returnObject(0)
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
        result.add(used[cursor++])
    }
    for (paramType in parameterTypes) {
        if (cursor >= used.size) return emptyList()
        result.add(used[cursor])
        cursor += if (paramType.toString() == "J" || paramType.toString() == "D") 2 else 1
    }
    return result
}

internal fun ClassDef.instanceFields(
    predicate: (com.android.tools.smali.dexlib2.iface.Field) -> Boolean,
): List<com.android.tools.smali.dexlib2.iface.Field> =
    fields.filter { !com.android.tools.smali.dexlib2.AccessFlags.STATIC.isSet(it.accessFlags) && predicate(it) }

internal fun ClassDef.publicInstanceMethods(
    predicate: (com.android.tools.smali.dexlib2.iface.Method) -> Boolean,
): List<com.android.tools.smali.dexlib2.iface.Method> =
    methods.filter {
        !com.android.tools.smali.dexlib2.AccessFlags.STATIC.isSet(it.accessFlags) &&
            com.android.tools.smali.dexlib2.AccessFlags.PUBLIC.isSet(it.accessFlags) &&
            predicate(it)
    }
