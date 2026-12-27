/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.profileinfo

import app.crimera.bytecode.Target
import app.crimera.bytecode.insertHook
import app.crimera.patches.common.isAssignableTo
import app.crimera.patches.common.isObjectDescriptor
import app.crimera.patches.common.parameterDescriptors
import app.crimera.patches.common.requireAtMostOne
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.resolveIntegerLiteralOnCurrentPath
import app.crimera.patches.common.semantic.patchObjectFieldGetter
import app.crimera.patches.newx.models.fieldForToStringName
import app.crimera.patches.newx.models.replaceBridge
import app.crimera.patches.newx.models.requirePublicFields
import app.crimera.patches.newx.utils.Constants.PROFILE_INFO_CONTINUATION_DESCRIPTOR
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.smali.toInstruction
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MethodImplementationBuilder
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod

internal fun attachContinuationInterfaceIfCompatible(): Boolean {
    val continuationInterface = classDefByOrNull(CONTINUATION_DESCRIPTOR) ?: return false
    if (!AccessFlags.INTERFACE.isSet(continuationInterface.accessFlags)) return false
    val abstractSignatures =
        continuationInterface.methods
            .filter { AccessFlags.ABSTRACT.isSet(it.accessFlags) }
            .map { "${it.name}(${it.parameterDescriptors().joinToString("")})${it.returnType}" }
            .toSet()
    if (abstractSignatures != setOf("getContext()$COROUTINE_CONTEXT_DESCRIPTOR", "resumeWith($OBJECT_DESCRIPTOR)V")) {
        return false
    }

    val continuationClass = mutableClassDefBy(PROFILE_INFO_CONTINUATION_DESCRIPTOR)
    val contextField =
        requireExactlyOne(
            "ProfileInfoContinuation.context field",
            continuationClass.fields.filter {
                !AccessFlags.STATIC.isSet(it.accessFlags) && it.name == "context" && it.type == OBJECT_DESCRIPTOR
            },
        )
    requireExactlyOne(
        "ProfileInfoContinuation.resumeWith(Object)V",
        continuationClass.methods.filter {
            !AccessFlags.STATIC.isSet(it.accessFlags) &&
                AccessFlags.PUBLIC.isSet(it.accessFlags) &&
                it.name == "resumeWith" &&
                it.parameterDescriptors() == listOf(OBJECT_DESCRIPTOR) &&
                it.returnType == "V"
        },
    )

    if (CONTINUATION_DESCRIPTOR !in continuationClass.interfaces) {
        continuationClass.interfaces.add(CONTINUATION_DESCRIPTOR)
    }

    val existingGetContext =
        requireAtMostOne(
            "ProfileInfoContinuation.getContext()",
            continuationClass.methods.filter {
                !AccessFlags.STATIC.isSet(it.accessFlags) &&
                    it.name == "getContext" &&
                    it.parameterTypes.isEmpty() &&
                    it.returnType == COROUTINE_CONTEXT_DESCRIPTOR
            },
        )
    if (existingGetContext == null) {
        val impl = MethodImplementationBuilder(2).apply { addInstruction("return-void".toInstruction()) }.methodImplementation
        val getContextMethod =
            MutableMethod(
                ImmutableMethod(
                    PROFILE_INFO_CONTINUATION_DESCRIPTOR,
                    "getContext",
                    emptyList(),
                    COROUTINE_CONTEXT_DESCRIPTOR,
                    AccessFlags.PUBLIC.value,
                    emptySet(),
                    emptySet(),
                    impl,
                ),
            )
        val methodImpl =
            getContextMethod.implementation
                ?: throw PatchException("Synthesized ProfileInfoContinuation.getContext has no implementation")
        methodImpl.removeInstruction(methodImpl.instructions.lastIndex)
        getContextMethod.insertHook(index = 0, relocateBranchTargets = false) {
            iget(0, 1, contextField)
            checkCast(0, COROUTINE_CONTEXT_DESCRIPTOR)
            returnObject(0)
        }
        continuationClass.methods.add(getContextMethod)
    }
    return true
}

internal fun resolveOptionalPresenterSession(
    presenterType: String,
    classLookup: (String) -> ClassDef?,
): ResolvedPresenterSession {
    val graphQlApiImplClass =
        requireExactlyOne(
            "GraphqlApiImpl",
            GraphQlApiImplErrorHandlerFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }.classDef
    val graphQlClientType =
        requireExactlyOne(
            "GraphQlApi interface",
            graphQlApiImplClass.interfaces.filter { it != OBJECT_DESCRIPTOR },
        )

    val screenNameQueryType =
        requireExactlyOne(
            "GetUserByScreenNameQuery",
            GetUserByScreenNameQueryToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }.classDef.type
    val profileRepoImplClass =
        requireExactlyOne(
            "ProfileRepository impl",
            Fingerprint(
                filters = listOf(methodCall(definingClass = screenNameQueryType, name = "<init>", returnType = "V")),
            ).matchAllOrNull().orEmpty().map { it.classDef }.distinctBy(ClassDef::getType),
        ) { it.type }

    val repoGraphQlClientField =
        requireExactlyOne("ProfileRepository.graphQlClient", profileRepoImplClass.instanceFields { it.type == graphQlClientType })
    val repoCoroutineContextField =
        requireAtMostOne("ProfileRepository.coroutineContext", profileRepoImplClass.instanceFields { it.type == COROUTINE_CONTEXT_DESCRIPTOR })

    val presenterClass = classLookup(presenterType) ?: throw PatchException("missing presenter class $presenterType")
    val presenterProfileRepoField =
        requireExactlyOne(
            "Presenter.profileRepo",
            presenterClass.instanceFields { it.type != OBJECT_DESCRIPTOR && isAssignableTo(profileRepoImplClass.type, it.type) },
        )

    mutableClassDefBy(presenterType).requirePublicFields(listOf(presenterProfileRepoField))
    mutableClassDefBy(profileRepoImplClass.type).requirePublicFields(listOfNotNull(repoGraphQlClientField, repoCoroutineContextField))

    return ResolvedPresenterSession(
        presenterProfileRepoField = presenterProfileRepoField,
        profileRepoImplType = profileRepoImplClass.type,
        graphQlClientType = graphQlClientType,
        graphQlApiImplClass = graphQlApiImplClass,
        repoGraphQlClientField = repoGraphQlClientField,
        repoCoroutineContextField = repoCoroutineContextField,
    )
}

internal fun resolveOptionalOkHttpBridge(
    session: ResolvedPresenterSession,
    classLookup: (String) -> ClassDef?,
): ResolvedOkHttpBridge {
    val httpEngineMatch =
        requireExactlyOne(
            "Apollo DefaultHttpEngine.execute",
            ApolloDefaultHttpEngineExecuteFingerprint.matchAllOrNull().orEmpty(),
        ) { it.originalMethod.toString() }
    val httpEngineClass = httpEngineMatch.classDef
    val execInsns =
        httpEngineMatch.originalMethod.implementation?.instructions?.toList()
            ?: throw PatchException("missing DefaultHttpEngine.execute body")

    val httpTransportClass =
        requireExactlyOne(
            "Apollo HttpNetworkTransport",
            ApolloHttpNetworkTransportErrorFingerprint.matchAllOrNull()
                .orEmpty()
                .filter { match ->
                    match.originalClassDef
                        .instanceFields { it.type != OBJECT_DESCRIPTOR && isAssignableTo(httpEngineClass.type, it.type) }
                        .isNotEmpty()
                },
        ) { it.classDef.type }.classDef
    val networkTransportInterface =
        requireExactlyOne("Apollo NetworkTransport interface", httpTransportClass.interfaces.filter { it != OBJECT_DESCRIPTOR })

    val (apolloClientProviderField, networkTransportField) =
        requireExactlyOne(
            "GraphqlApiImpl.apolloClientProvider",
            session.graphQlApiImplClass.instanceFields { it.type.isObjectDescriptor() }.mapNotNull { field ->
                val providerClass = classLookup(field.type) ?: return@mapNotNull null
                val transportField =
                    requireAtMostOne(
                        "Apollo NetworkTransport on ${providerClass.type}",
                        providerClass.instanceFields { it.type == networkTransportInterface },
                    ) ?: return@mapNotNull null
                field to transportField
            },
        ) { it.first.toString() }

    val httpEngineField =
        requireExactlyOne(
            "HttpNetworkTransport.httpEngine",
            httpTransportClass.instanceFields { it.type != OBJECT_DESCRIPTOR && isAssignableTo(httpEngineClass.type, it.type) },
        )

    // Dynamically resolve OkHttp types/methods from DefaultHttpEngine.execute (zero hardcoded OkHttp names).
    val requestBuilderUrlMethod =
        requireExactlyOne(
            "OkHttp Request.Builder.url(String)",
            execInsns.virtualCalls { ref ->
                ref.returnType == ref.definingClass &&
                    ref.parameterTypes.map(CharSequence::toString) == listOf(STRING_DESCRIPTOR) &&
                    !ref.definingClass.startsWith("Ljava/") &&
                    !ref.definingClass.startsWith("Lkotlin/")
            },
        )
    val requestBuilderType = requestBuilderUrlMethod.definingClass
    val requestBuilderClass = classLookup(requestBuilderType) ?: throw PatchException("missing Request.Builder class")
    val requestBuilderCtor =
        requireExactlyOne(
            "OkHttp Request.Builder.<init>()",
            requestBuilderClass.publicInstanceMethods { it.name == "<init>" && it.returnType == "V" && it.parameterTypes.isEmpty() },
        )
    val requestBuilderHeaderMethod =
        requireAtMostOne(
            "OkHttp Request.Builder.header(String, String)",
            requestBuilderClass.publicInstanceMethods {
                it.name == "header" &&
                    it.parameterDescriptors() == listOf(STRING_DESCRIPTOR, STRING_DESCRIPTOR) &&
                    it.returnType == requestBuilderType
            },
        )
    val requestBuilderBuildMethod =
        requireExactlyOne(
            "OkHttp Request.Builder.build()",
            execInsns.virtualCalls { ref ->
                ref.definingClass == requestBuilderType &&
                    ref.parameterTypes.isEmpty() &&
                    ref.returnType != requestBuilderType &&
                    ref.returnType.isObjectDescriptor()
            },
        )
    val requestType = requestBuilderBuildMethod.returnType

    val (newCallMethod, newCallIsInterface) =
        requireExactlyOne(
            "OkHttp Call.Factory.newCall(Request)",
            execInsns.mapNotNull { insn ->
                val isIface =
                    when (insn.opcode) {
                        in INTERFACE_INVOKE_OPCODES -> true
                        in VIRTUAL_INVOKE_OPCODES -> false
                        else -> return@mapNotNull null
                    }
                val ref = insn.getReference<MethodReference>() ?: return@mapNotNull null
                if (ref.parameterTypes.map(CharSequence::toString) == listOf(requestType) &&
                    ref.returnType.isObjectDescriptor() &&
                    ref.definingClass != requestType &&
                    ref.definingClass != requestBuilderType
                ) {
                    ref to isIface
                } else {
                    null
                }
            }.distinctBy { it.first.toString() },
        ) { it.first.toString() }
    val callFactoryType = newCallMethod.definingClass
    val callType = newCallMethod.returnType

    val responseCodeMethod =
        requireExactlyOne(
            "OkHttp Response.code()",
            execInsns.virtualCalls { ref ->
                ref.parameterTypes.isEmpty() && ref.returnType == "I" && isAssignableTo(ref.definingClass, CLOSEABLE_DESCRIPTOR)
            },
        )
    val responseType = responseCodeMethod.definingClass
    val responseHeaderMethod =
        classLookup(responseType)
            ?.publicInstanceMethods {
                it.parameterDescriptors() == listOf(STRING_DESCRIPTOR) && it.returnType == STRING_DESCRIPTOR
            }
            ?.let { list -> list.singleOrNull() ?: list.singleOrNull { it.name == "header" } }
    val responseBodyMethod =
        requireExactlyOne(
            "OkHttp Response.body()",
            execInsns.virtualCalls { ref ->
                ref.definingClass == responseType &&
                    ref.parameterTypes.isEmpty() &&
                    ref.returnType != responseType &&
                    isAssignableTo(ref.returnType, CLOSEABLE_DESCRIPTOR)
            },
        )
    val responseBodyType = responseBodyMethod.returnType
    val responseBodyClass = classLookup(responseBodyType) ?: throw PatchException("missing ResponseBody class")
    val responseBodyStreamMethod =
        responseBodyClass
            .publicInstanceMethods { it.parameterTypes.isEmpty() && it.returnType == INPUT_STREAM_DESCRIPTOR }
            .let { list -> list.singleOrNull() ?: list.singleOrNull { it.name == "byteStream" } }
    val responseBodyStringMethod =
        requireExactlyOne(
            "OkHttp ResponseBody.string()",
            responseBodyClass.publicInstanceMethods {
                it.parameterTypes.isEmpty() && it.returnType == STRING_DESCRIPTOR && it.name != "toString"
            },
        )

    val callClass = classLookup(callType) ?: throw PatchException("missing Call class")
    val callExecuteMethod =
        requireExactlyOne(
            "OkHttp Call.execute()",
            callClass.publicInstanceMethods { it.parameterTypes.isEmpty() && it.returnType == responseType },
        )
    val callCancelMethod =
        callClass
            .publicInstanceMethods { it.parameterTypes.isEmpty() && it.returnType == "V" }
            .let { list -> list.singleOrNull() ?: list.singleOrNull { it.name == "cancel" } }
    val callExecuteIsInterface = AccessFlags.INTERFACE.isSet(callClass.accessFlags)

    val callFactoryLazyField =
        requireAtMostOne(
            "DefaultHttpEngine Lazy<Call.Factory>",
            httpEngineClass.instanceFields { isAssignableTo(it.type, KOTLIN_LAZY_DESCRIPTOR) },
        )
    val callFactoryDirectField =
        requireAtMostOne(
            "DefaultHttpEngine direct Call.Factory",
            httpEngineClass.instanceFields { it.type != OBJECT_DESCRIPTOR && isAssignableTo(it.type, callFactoryType) },
        )
    if (callFactoryLazyField == null && callFactoryDirectField == null) {
        throw PatchException("missing DefaultHttpEngine Call.Factory field")
    }

    var lazyGetValueMethod: MethodReference? = null
    var lazyGetValueIsInterface = false
    if (callFactoryLazyField != null) {
        val lazyClass = classLookup(KOTLIN_LAZY_DESCRIPTOR) ?: throw PatchException("missing kotlin.Lazy")
        lazyGetValueMethod =
            requireExactlyOne(
                "kotlin.Lazy.getValue()",
                lazyClass.methods.filter {
                    !AccessFlags.STATIC.isSet(it.accessFlags) && it.parameterTypes.isEmpty() && it.returnType == OBJECT_DESCRIPTOR
                },
            )
        lazyGetValueIsInterface = AccessFlags.INTERFACE.isSet(lazyClass.accessFlags)
    }

    // Discover HttpEngine wrappers (e.g. NewX metrics-scribing wrapper holding OkHttpClient directly).
    val wrapperClasses =
        (
            ScribingHttpEngineFingerprint.matchAllOrNull().orEmpty().map { it.classDef } +
                Fingerprint(
                    filters = listOf(methodCall(definingClass = httpEngineClass.type, name = "<init>", returnType = "V")),
                ).matchAllOrNull().orEmpty().map { it.classDef }
            )
            .distinctBy(ClassDef::getType)
            .filter { cls ->
                cls.type != httpEngineClass.type &&
                    !AccessFlags.INTERFACE.isSet(cls.accessFlags) &&
                    isAssignableTo(cls.type, httpEngineField.type)
            }
    val httpEngineWrappers =
        wrapperClasses.mapNotNull { wrapperClass ->
            val directField =
                requireAtMostOne(
                    "HttpEngine wrapper Call.Factory on ${wrapperClass.type}",
                    wrapperClass.instanceFields { it.type != OBJECT_DESCRIPTOR && isAssignableTo(it.type, callFactoryType) },
                )
            val delegateField =
                requireAtMostOne(
                    "HttpEngine wrapper DefaultHttpEngine on ${wrapperClass.type}",
                    wrapperClass.instanceFields { it.type == httpEngineClass.type },
                )
            when {
                directField != null -> {
                    mutableClassDefBy(wrapperClass.type).requirePublicFields(listOf(directField))
                    ResolvedHttpEngineWrapper(wrapperClass.type, directField, null)
                }
                delegateField != null -> {
                    mutableClassDefBy(wrapperClass.type).requirePublicFields(listOf(delegateField))
                    ResolvedHttpEngineWrapper(wrapperClass.type, null, delegateField)
                }
                else -> null
            }
        }

    mutableClassDefBy(session.graphQlApiImplClass.type).requirePublicFields(listOf(apolloClientProviderField))
    mutableClassDefBy(apolloClientProviderField.type).requirePublicFields(listOf(networkTransportField))
    mutableClassDefBy(httpTransportClass.type).requirePublicFields(listOf(httpEngineField))
    listOfNotNull(callFactoryLazyField, callFactoryDirectField).takeIf { it.isNotEmpty() }?.let {
        mutableClassDefBy(httpEngineClass.type).requirePublicFields(it)
    }

    return ResolvedOkHttpBridge(
        graphQlApiImplType = session.graphQlApiImplClass.type,
        apolloClientProviderField = apolloClientProviderField,
        networkTransportField = networkTransportField,
        httpNetworkTransportType = httpTransportClass.type,
        httpEngineField = httpEngineField,
        httpEngineWrappers = httpEngineWrappers,
        defaultHttpEngineType = httpEngineClass.type,
        callFactoryLazyField = callFactoryLazyField,
        callFactoryDirectField = callFactoryDirectField,
        lazyGetValueMethod = lazyGetValueMethod,
        lazyGetValueIsInterface = lazyGetValueIsInterface,
        callFactoryType = callFactoryType,
        requestBuilderType = requestBuilderType,
        requestBuilderCtor = requestBuilderCtor,
        requestBuilderUrlMethod = requestBuilderUrlMethod,
        requestBuilderHeaderMethod = requestBuilderHeaderMethod,
        requestBuilderBuildMethod = requestBuilderBuildMethod,
        requestType = requestType,
        newCallMethod = newCallMethod,
        newCallIsInterface = newCallIsInterface,
        callType = callType,
        callExecuteMethod = callExecuteMethod,
        callExecuteIsInterface = callExecuteIsInterface,
        callCancelMethod = callCancelMethod,
        responseType = responseType,
        responseCodeMethod = responseCodeMethod,
        responseHeaderMethod = responseHeaderMethod,
        responseBodyMethod = responseBodyMethod,
        responseBodyType = responseBodyType,
        responseBodyStreamMethod = responseBodyStreamMethod,
        responseBodyStringMethod = responseBodyStringMethod,
    )
}

internal fun resolveOptionalCoroutineRuntime(classLookup: (String) -> ClassDef?): ResolvedCoroutineRuntime {
    if (!attachContinuationInterfaceIfCompatible()) {
        throw PatchException("incompatible Continuation interface")
    }
    val emptyContextField =
        requireStaticField(classLookup, EMPTY_COROUTINE_CONTEXT_DESCRIPTOR, "EmptyCoroutineContext.INSTANCE") {
            it.type == EMPTY_COROUTINE_CONTEXT_DESCRIPTOR
        }
    val suspendedField =
        requireStaticField(classLookup, COROUTINE_SINGLETONS_DESCRIPTOR, "COROUTINE_SUSPENDED") {
            it.name == "COROUTINE_SUSPENDED" && it.type == COROUTINE_SINGLETONS_DESCRIPTOR
        }
    return ResolvedCoroutineRuntime(emptyContextField, suspendedField)
}

internal fun resolveOptionalNativeMediaCountFallback(
    session: ResolvedPresenterSession,
    classLookup: (String) -> ClassDef?,
): ResolvedNativeMediaCountFallback {
    val queryClass =
        requireExactlyOne(
            "UserProfileLiveTimelineEntryIds",
            UserProfileLiveTimelineQueryToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }.classDef
    if (!classReferencesString(queryClass) { it == "UserProfileLiveTimelineEntryIds" } ||
        !classReferencesString(queryClass) { it.contains("legacy { media_count }") }
    ) {
        throw PatchException("UserProfileLiveTimelineEntryIds missing media_count")
    }

    val legacyMatch =
        requireExactlyOne(
            "Legacy(media_count=)",
            LegacyMediaCountToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val legacyMediaCountField = legacyMatch.originalMethod.fieldForToStringName("media_count")
    if (legacyMediaCountField.type != LONG_BOXED_DESCRIPTOR) {
        throw PatchException("Legacy.media_count unexpected type: ${legacyMediaCountField.type}")
    }

    val execution =
        resolveGraphQlQueryExecution(
            session = session,
            queryClass = queryClass,
            dataPrefix = "Data(user_result=",
            label = "media_count",
            classLookup = classLookup,
            callerFilter = { insns ->
                insns.any {
                    it.opcode == Opcode.IGET_OBJECT &&
                        it.getReference<FieldReference>()?.toString() == legacyMediaCountField.toString()
                }
            },
        )

    // Walk Data -> User_result -> Result -> OnUser -> Legacy -> media_count
    val dataUserResult = requireFieldStep(execution.dataType, "Data(", "user_result", classLookup)
    val userResult = requireFieldStep(dataUserResult.type, "User_result(", "result", classLookup)
    val resultOnUser = requireFieldStep(userResult.type, "Result(", "onUser", classLookup)
    val onUserLegacy = requireFieldStep(resultOnUser.type, "OnUser(", "legacy", classLookup)
    if (onUserLegacy.type != legacyMatch.classDef.type) {
        throw PatchException("OnUser.legacy type mismatch: ${onUserLegacy.type}")
    }
    mutableClassDefBy(legacyMatch.classDef.type).requirePublicFields(listOf(legacyMediaCountField))

    return ResolvedNativeMediaCountFallback(
        execution = execution,
        extractChain =
            listOf(
                ChainStep(execution.resultSuccessType, execution.resultValueField),
                ChainStep(execution.dataType, dataUserResult),
                ChainStep(field = userResult),
                ChainStep(field = resultOnUser),
                ChainStep(field = onUserLegacy),
                ChainStep(field = legacyMediaCountField),
            ),
    )
}

internal fun resolveOptionalAboutProfileQuery(
    session: ResolvedPresenterSession,
    classLookup: (String) -> ClassDef?,
): ResolvedAboutProfileQuery {
    val queryClass =
        requireExactlyOne(
            "AboutProfileQuery",
            AboutProfileQueryToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }.classDef
    if (!classReferencesString(queryClass) { it == "AboutProfileQuery" } ||
        !classReferencesString(queryClass) { it.contains("account_based_in") }
    ) {
        throw PatchException("AboutProfileQuery missing account_based_in")
    }

    val execution =
        resolveGraphQlQueryExecution(
            session = session,
            queryClass = queryClass,
            dataPrefix = "Data(user_result_by_rest_id=",
            label = "AboutProfileQuery",
            classLookup = classLookup,
            callerFilter = { insns ->
                insns.any {
                    it.opcode == Opcode.CHECK_CAST &&
                        findModelToStringOrNull(
                            it.getReference<TypeReference>()?.type ?: return@any false,
                            "Data(user_result_by_rest_id=",
                            classLookup,
                        ) != null
                }
            },
        )

    // Core DTO chain: Data -> User_result_by_rest_id -> Result -> AboutProfileUser -> About_profile -> AboutProfile
    val dataUserResult = requireFieldStep(execution.dataType, "Data(", "user_result_by_rest_id", classLookup)
    val userResult = requireFieldStep(dataUserResult.type, "User_result_by_rest_id(", "result", classLookup)
    val resultAboutUser = requireFieldStep(userResult.type, "Result(", "aboutProfileUser", classLookup)
    val aboutUserType = resultAboutUser.type
    val aboutUserToString = requireModelToString(aboutUserType, "AboutProfileUser(", classLookup)
    val aboutProfileWrapper = aboutUserToString.fieldForToStringName("about_profile")
    val aboutProfileField = requireFieldStep(aboutProfileWrapper.type, "About_profile(", "aboutProfile", classLookup)
    val aboutProfileType = aboutProfileField.type
    val aboutProfileToString = requireModelToString(aboutProfileType, "AboutProfile(", classLookup)

    val getters = mutableListOf<FieldBridgeSpec>()
    fun collectOptional(
        ownerType: String,
        toString: com.android.tools.smali.dexlib2.iface.Method,
        specs: List<Triple<String, String, String>>,
    ): Map<String, FieldReference> {
        val found = mutableMapOf<String, FieldReference>()
        for ((bridgeName, fieldName, expectedType) in specs) {
            val field = toString.optionalToStringField(fieldName) ?: continue
            val ok = if (expectedType == OBJECT_DESCRIPTOR) field.type.isObjectDescriptor() else field.type == expectedType
            if (ok) {
                found[fieldName] = field
                getters += FieldBridgeSpec(bridgeName, ownerType, field, expectedType)
            }
        }
        if (found.isNotEmpty()) {
            mutableClassDefBy(ownerType).requirePublicFields(found.values.toList())
        }
        return found
    }

    fun collectSubModel(
        ownerType: String?,
        prefix: String,
        specs: List<Triple<String, String, String>>,
    ): Map<String, FieldReference> {
        val toString = ownerType?.let { findModelToStringOrNull(it, prefix, classLookup) } ?: return emptyMap()
        return collectOptional(ownerType, toString, specs)
    }

    val aboutProfileFields =
        collectOptional(
            aboutProfileType,
            aboutProfileToString,
            listOf(
                Triple("getAboutAccountBasedIn", "account_based_in", STRING_DESCRIPTOR),
                Triple("getAboutLocationAccurate", "location_accurate", BOOLEAN_BOXED_DESCRIPTOR),
                Triple("getAboutCreatedCountry", "created_country", STRING_DESCRIPTOR),
                Triple("getAboutCreatedCountryAccurate", "created_country_accurate", BOOLEAN_BOXED_DESCRIPTOR),
                Triple("getAboutSource", "source", STRING_DESCRIPTOR),
                Triple("getAboutVerifiedSinceMsec", "verified_since_msec", STRING_DESCRIPTOR),
                Triple("getAboutUsernameChanges", "username_changes", OBJECT_DESCRIPTOR),
                Triple("getAboutAffiliateUsername", "affiliate_username", STRING_DESCRIPTOR),
                Triple("getAboutAffiliateUrl", "affiliate_url", STRING_DESCRIPTOR),
            ),
        )
    collectSubModel(
        aboutProfileFields["username_changes"]?.type,
        "Username_changes(",
        listOf(
            Triple("getAboutUsernameChangesCount", "count", STRING_DESCRIPTOR),
            Triple("getAboutUsernameChangesLastChangedMsec", "last_changed_at_msec", STRING_DESCRIPTOR),
        ),
    )

    val aboutUserExtras =
        collectOptional(
            aboutUserType,
            aboutUserToString,
            listOf(
                Triple("getAboutVerificationInfo", "verification_info", OBJECT_DESCRIPTOR),
                Triple("getAboutPrivacy", "privacy", OBJECT_DESCRIPTOR),
            ),
        )
    val viFields =
        collectSubModel(
            aboutUserExtras["verification_info"]?.type,
            "Verification_info(",
            listOf(
                Triple("getAboutIsIdentityVerified", "is_identity_verified", BOOLEAN_BOXED_DESCRIPTOR),
                Triple("getAboutVerificationReason", "reason", OBJECT_DESCRIPTOR),
            ),
        )
    collectSubModel(
        viFields["reason"]?.type,
        "Reason(",
        listOf(Triple("getAboutOverrideVerifiedYear", "override_verified_year", INTEGER_BOXED_DESCRIPTOR)),
    )
    collectSubModel(
        aboutUserExtras["privacy"]?.type,
        "Privacy(",
        listOf(Triple("getAboutIsSuspended", "suspended", BOOLEAN_BOXED_DESCRIPTOR)),
    )

    mutableClassDefBy(aboutUserType).requirePublicFields(listOf(aboutProfileWrapper))

    return ResolvedAboutProfileQuery(
        execution = execution,
        userExtractChain =
            listOf(
                ChainStep(execution.resultSuccessType, execution.resultValueField),
                ChainStep(execution.dataType, dataUserResult),
                ChainStep(field = userResult),
                ChainStep(field = resultAboutUser),
            ),
        profileExtractChain =
            listOf(
                ChainStep(aboutUserType, aboutProfileWrapper),
                ChainStep(field = aboutProfileField),
            ),
        fieldGetters = getters,
    )
}

internal fun patchPresenterSessionBridges(
    helperClass: MutableClass,
    presenterType: String,
    session: ResolvedPresenterSession,
) {
    patchFieldChainGetter(
        helperClass = helperClass,
        bridgeName = "extractGraphQlClientFromPresenter",
        returnType = OBJECT_DESCRIPTOR,
        steps =
            listOf(
                ChainStep(presenterType, session.presenterProfileRepoField),
                ChainStep(session.profileRepoImplType, session.repoGraphQlClientField),
            ),
    )
    session.repoCoroutineContextField?.let { ctxField ->
        patchFieldChainGetter(
            helperClass = helperClass,
            bridgeName = "extractCoroutineContextFromPresenter",
            returnType = OBJECT_DESCRIPTOR,
            steps =
                listOf(
                    ChainStep(presenterType, session.presenterProfileRepoField),
                    ChainStep(session.profileRepoImplType, ctxField),
                ),
        )
    }
}

internal fun patchOkHttpBridges(
    helperClass: MutableClass,
    okHttp: ResolvedOkHttpBridge,
) {
    helperClass.replaceBridge("extractCallFactoryFromGraphQlClient", OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR, minLocals = 2) { m ->
        val clientReg = m.p0Register
        ifEqz(clientReg, Target.Local("null_cf"))
        instanceOf(1, clientReg, okHttp.graphQlApiImplType)
        ifEqz(1, Target.Local("null_cf"))
        checkCast(clientReg, okHttp.graphQlApiImplType)
        iget(0, clientReg, okHttp.apolloClientProviderField)
        ifEqz(0, Target.Local("null_cf"))
        iget(0, 0, okHttp.networkTransportField)
        instanceOf(1, 0, okHttp.httpNetworkTransportType)
        ifEqz(1, Target.Local("null_cf"))
        checkCast(0, okHttp.httpNetworkTransportType)
        iget(0, 0, okHttp.httpEngineField)
        ifEqz(0, Target.Local("null_cf"))

        instanceOf(1, 0, okHttp.callFactoryType)
        ifNez(1, Target.Local("ret_cf"))

        okHttp.httpEngineWrappers.forEachIndexed { idx, wrapper ->
            val next = "wrapper_next_$idx"
            instanceOf(1, 0, wrapper.wrapperType)
            ifEqz(1, Target.Local(next))
            checkCast(0, wrapper.wrapperType)
            if (wrapper.directCallFactoryField != null) {
                iget(0, 0, wrapper.directCallFactoryField)
                instanceOf(1, 0, okHttp.callFactoryType)
                ifEqz(1, Target.Local("null_cf"))
                returnObject(0)
            } else if (wrapper.delegateDefaultHttpEngineField != null) {
                iget(0, 0, wrapper.delegateDefaultHttpEngineField)
                goto(Target.Local("default_engine"))
            }
            label(next)
        }

        label("default_engine")
        instanceOf(1, 0, okHttp.defaultHttpEngineType)
        ifEqz(1, Target.Local("null_cf"))
        checkCast(0, okHttp.defaultHttpEngineType)
        when {
            okHttp.callFactoryDirectField != null -> {
                iget(0, 0, okHttp.callFactoryDirectField)
                instanceOf(1, 0, okHttp.callFactoryType)
                ifEqz(1, Target.Local("null_cf"))
                returnObject(0)
            }
            okHttp.callFactoryLazyField != null && okHttp.lazyGetValueMethod != null -> {
                iget(0, 0, okHttp.callFactoryLazyField)
                ifEqz(0, Target.Local("null_cf"))
                if (okHttp.lazyGetValueIsInterface) invokeInterface(okHttp.lazyGetValueMethod, 0)
                else invokeVirtual(okHttp.lazyGetValueMethod, 0)
                moveResult(0, OBJECT_DESCRIPTOR)
                instanceOf(1, 0, okHttp.callFactoryType)
                ifEqz(1, Target.Local("null_cf"))
                returnObject(0)
            }
            else -> goto(Target.Local("null_cf"))
        }

        label("ret_cf")
        returnObject(0)
        label("null_cf")
        constInt(0, 0)
        returnObject(0)
    }

    helperClass.replaceBridge(
        "createAuthenticatedCall",
        "$OBJECT_DESCRIPTOR$STRING_DESCRIPTOR",
        OBJECT_DESCRIPTOR,
        minLocals = 4,
    ) { m ->
        val factoryReg = m.p0Register
        val urlReg = m.p0Register + 1
        ifEqz(factoryReg, Target.Local("null_call"))
        ifEqz(urlReg, Target.Local("null_call"))
        checkCast(factoryReg, okHttp.callFactoryType)
        newInstance(1, okHttp.requestBuilderType)
        invokeDirect(okHttp.requestBuilderCtor, 1)
        invokeVirtual(okHttp.requestBuilderUrlMethod, 1, urlReg)
        moveResult(1, okHttp.requestBuilderType)
        if (okHttp.requestBuilderHeaderMethod != null) {
            constString(2, "Accept")
            constString(3, "application/json")
            invokeVirtual(okHttp.requestBuilderHeaderMethod, 1, 2, 3)
            moveResult(1, okHttp.requestBuilderType)
        }
        invokeVirtual(okHttp.requestBuilderBuildMethod, 1)
        moveResult(1, okHttp.requestType)
        if (okHttp.newCallIsInterface) invokeInterface(okHttp.newCallMethod, factoryReg, 1)
        else invokeVirtual(okHttp.newCallMethod, factoryReg, 1)
        moveResult(0, okHttp.callType)
        returnObject(0)
        label("null_call")
        constInt(0, 0)
        returnObject(0)
    }

    helperClass.replaceBridge("executeHttpCall", OBJECT_DESCRIPTOR, OBJECT_DESCRIPTOR, minLocals = 1) { m ->
        val callReg = m.p0Register
        ifEqz(callReg, Target.Local("null_resp"))
        checkCast(callReg, okHttp.callType)
        if (okHttp.callExecuteIsInterface) invokeInterface(okHttp.callExecuteMethod, callReg)
        else invokeVirtual(okHttp.callExecuteMethod, callReg)
        moveResult(0, okHttp.responseType)
        returnObject(0)
        label("null_resp")
        constInt(0, 0)
        returnObject(0)
    }

    okHttp.callCancelMethod?.let { cancelMethod ->
        helperClass.replaceBridge("cancelHttpCall", OBJECT_DESCRIPTOR, "V", minLocals = 0) { m ->
            val callReg = m.p0Register
            ifEqz(callReg, Target.Local("done"))
            checkCast(callReg, okHttp.callType)
            if (okHttp.callExecuteIsInterface) invokeInterface(cancelMethod, callReg)
            else invokeVirtual(cancelMethod, callReg)
            label("done")
            returnVoid()
        }
    }

    helperClass.replaceBridge("getHttpResponseCode", OBJECT_DESCRIPTOR, "I", minLocals = 1) { m ->
        val respReg = m.p0Register
        ifEqz(respReg, Target.Local("invalid_code"))
        checkCast(respReg, okHttp.responseType)
        invokeVirtual(okHttp.responseCodeMethod, respReg)
        moveResult(0, "I")
        returnValue(0)
        label("invalid_code")
        constInt(0, -1)
        returnValue(0)
    }

    okHttp.responseHeaderMethod?.let { headerMethod ->
        helperClass.replaceBridge(
            "getHttpResponseHeader",
            "$OBJECT_DESCRIPTOR$STRING_DESCRIPTOR",
            STRING_DESCRIPTOR,
            minLocals = 1,
        ) { m ->
            val respReg = m.p0Register
            val nameReg = m.p0Register + 1
            ifEqz(respReg, Target.Local("null_hdr"))
            ifEqz(nameReg, Target.Local("null_hdr"))
            checkCast(respReg, okHttp.responseType)
            invokeVirtual(headerMethod, respReg, nameReg)
            moveResult(0, STRING_DESCRIPTOR)
            returnObject(0)
            label("null_hdr")
            constInt(0, 0)
            returnObject(0)
        }
    }

    okHttp.responseBodyStreamMethod?.let { streamMethod ->
        helperClass.replaceBridge("openHttpResponseBodyStream", OBJECT_DESCRIPTOR, INPUT_STREAM_DESCRIPTOR, minLocals = 1) { m ->
            val respReg = m.p0Register
            ifEqz(respReg, Target.Local("null_stream"))
            checkCast(respReg, okHttp.responseType)
            invokeVirtual(okHttp.responseBodyMethod, respReg)
            moveResult(0, okHttp.responseBodyType)
            ifEqz(0, Target.Local("null_stream"))
            invokeVirtual(streamMethod, 0)
            moveResult(0, INPUT_STREAM_DESCRIPTOR)
            returnObject(0)
            label("null_stream")
            constInt(0, 0)
            returnObject(0)
        }
    }

    helperClass.replaceBridge("readHttpResponseBody", OBJECT_DESCRIPTOR, STRING_DESCRIPTOR, minLocals = 1) { m ->
        val respReg = m.p0Register
        ifEqz(respReg, Target.Local("null_body"))
        checkCast(respReg, okHttp.responseType)
        invokeVirtual(okHttp.responseBodyMethod, respReg)
        moveResult(0, okHttp.responseBodyType)
        ifEqz(0, Target.Local("null_body"))
        invokeVirtual(okHttp.responseBodyStringMethod, 0)
        moveResult(0, STRING_DESCRIPTOR)
        returnObject(0)
        label("null_body")
        constInt(0, 0)
        returnObject(0)
    }
}

internal fun patchCoroutineRuntimeBridges(
    helperClass: MutableClass,
    runtime: ResolvedCoroutineRuntime,
) {
    helperClass.replaceBridge("getEmptyCoroutineContext", "", OBJECT_DESCRIPTOR, minLocals = 1) {
        sget(0, runtime.emptyCoroutineContextField)
        returnObject(0)
    }
    helperClass.replaceBridge("isCoroutineSuspended", OBJECT_DESCRIPTOR, "Z", minLocals = 1) { m ->
        sget(0, runtime.coroutineSuspendedField)
        ifNe(0, m.p0Register, Target.Local("not_suspended"))
        constInt(0, 1)
        returnValue(0)
        label("not_suspended")
        constInt(0, 0)
        returnValue(0)
    }
}

internal fun patchNativeMediaCountFallbackBridges(
    helperClass: MutableClass,
    mediaQuery: ResolvedNativeMediaCountFallback,
) {
    patchGraphQlQueryExecutionBridge(helperClass, "executeMediaCountQuery", mediaQuery.execution)
    patchFieldChainGetter(helperClass, "extractMediaCountFromResult", LONG_BOXED_DESCRIPTOR, mediaQuery.extractChain)
}

internal fun patchAboutProfileBridges(
    helperClass: MutableClass,
    aboutQuery: ResolvedAboutProfileQuery,
) {
    patchGraphQlQueryExecutionBridge(helperClass, "executeAboutProfileQuery", aboutQuery.execution)
    patchFieldChainGetter(helperClass, "extractAboutProfileUserFromResult", OBJECT_DESCRIPTOR, aboutQuery.userExtractChain)
    patchFieldChainGetter(helperClass, "extractAboutProfileFromAboutUser", OBJECT_DESCRIPTOR, aboutQuery.profileExtractChain)
    aboutQuery.fieldGetters.forEach { spec ->
        helperClass.patchObjectFieldGetter(spec.bridgeName, spec.ownerType, spec.field, spec.returnType)
    }
}

private fun patchGraphQlQueryExecutionBridge(
    helperClass: MutableClass,
    bridgeName: String,
    execution: ResolvedGraphQlQueryExecution,
) {
    val argCount = execution.executeStaticMethod.parameterTypes.size
    if (argCount < 4 || argCount > 20) {
        throw PatchException("NewX GraphQL execute helper has unexpected arity: $argCount")
    }
    helperClass.replaceBridge(
        name = bridgeName,
        parameters = "$OBJECT_DESCRIPTOR$STRING_DESCRIPTOR$OBJECT_DESCRIPTOR",
        returnType = OBJECT_DESCRIPTOR,
        minLocals = maxOf(argCount, 3),
    ) { m ->
        val clientReg = m.p0Register
        val userIdReg = m.p0Register + 1
        val contReg = m.p0Register + 2
        move(0, clientReg, OBJECT_DESCRIPTOR)
        checkCast(0, execution.graphQlClientType)
        newInstance(1, execution.queryType)
        move(2, userIdReg, STRING_DESCRIPTOR)
        invokeDirect(execution.queryConstructor, 1, 2)
        for (idx in 2 until argCount - 2) {
            constInt(idx, 0)
        }
        move(argCount - 2, contReg, OBJECT_DESCRIPTOR)
        checkCast(argCount - 2, CONTINUATION_DESCRIPTOR)
        constInt(argCount - 1, execution.defaultMask)
        invokeStatic(execution.executeStaticMethod, *IntArray(argCount) { it })
        moveResult(0, OBJECT_DESCRIPTOR)
        returnObject(0)
    }
}

/**
 * Generates a null-safe, type-checked `iget` chain bridge:
 * each [ChainStep] optionally verifies `instanceOf`/`checkCast` before reading its field.
 */
private fun patchFieldChainGetter(
    helperClass: MutableClass,
    bridgeName: String,
    returnType: String,
    steps: List<ChainStep>,
) {
    helperClass.replaceBridge(bridgeName, OBJECT_DESCRIPTOR, returnType, minLocals = 2) { m ->
        move(0, m.p0Register, OBJECT_DESCRIPTOR)
        for (step in steps) {
            ifEqz(0, Target.Local("null_out"))
            if (step.castType != null) {
                instanceOf(1, 0, step.castType)
                ifEqz(1, Target.Local("null_out"))
                checkCast(0, step.castType)
            }
            iget(0, 0, step.field)
        }
        returnObject(0)
        label("null_out")
        constInt(0, 0)
        returnObject(0)
    }
}

private fun resolveGraphQlQueryExecution(
    session: ResolvedPresenterSession,
    queryClass: ClassDef,
    dataPrefix: String,
    label: String,
    classLookup: (String) -> ClassDef?,
    callerFilter: (List<Instruction>) -> Boolean,
): ResolvedGraphQlQueryExecution {
    val queryConstructor =
        requireExactlyOne(
            "${queryClass.type}.<init>(String)",
            queryClass.methods.filter {
                it.name == "<init>" &&
                    it.returnType == "V" &&
                    AccessFlags.PUBLIC.isSet(it.accessFlags) &&
                    it.parameterDescriptors() == listOf(STRING_DESCRIPTOR)
            },
        )
    val callerMatch =
        requireExactlyOne(
            "$label GraphQL caller",
            Fingerprint(
                filters = listOf(methodCall(definingClass = queryClass.type, name = "<init>", returnType = "V")),
            ).matchAllOrNull().orEmpty().filter { m ->
                callerFilter(m.originalMethod.implementation?.instructions?.toList().orEmpty())
            },
        ) { it.originalMethod.toString() }
    val callerInsns =
        callerMatch.originalMethod.implementation?.instructions?.toList()
            ?: throw PatchException("missing $label caller body")

    val executeCallIdx =
        requireExactlyOne(
            "GraphQL execute static call ($label)",
            callerInsns.indices.filter { idx ->
                val insn = callerInsns[idx]
                if (insn.opcode !in STATIC_INVOKE_OPCODES) return@filter false
                val ref = insn.getReference<MethodReference>() ?: return@filter false
                val params = ref.parameterTypes.map(CharSequence::toString)
                params.size >= 4 &&
                    params[0] == session.graphQlClientType &&
                    ref.returnType == OBJECT_DESCRIPTOR &&
                    isAssignableTo(queryClass.type, params[1]) &&
                    params[params.lastIndex - 1] == CONTINUATION_DESCRIPTOR &&
                    params.last() == "I" &&
                    params.subList(2, params.lastIndex - 1).all { it.isObjectDescriptor() }
            },
        )
    val executeInsn = callerInsns[executeCallIdx]
    val executeRef = executeInsn.getReference<MethodReference>() ?: throw PatchException("missing GraphQL execute ref")
    val executeParams = executeRef.parameterTypes.map(CharSequence::toString)
    val executeOwner = classLookup(executeRef.definingClass) ?: throw PatchException("missing GraphQL execute owner")
    val executeMethod =
        requireExactlyOne(
            "GraphQL execute method ($label)",
            executeOwner.methods.filter {
                AccessFlags.STATIC.isSet(it.accessFlags) &&
                    AccessFlags.PUBLIC.isSet(it.accessFlags) &&
                    it.name == executeRef.name &&
                    it.returnType == executeRef.returnType &&
                    it.parameterDescriptors() == executeParams
            },
        )
    val callRegs = callSlotRegisters(executeInsn, executeRef.parameterTypes, hasReceiver = false)
    if (callRegs.size != executeParams.size) throw PatchException("GraphQL execute call arg mismatch")
    val defaultMask =
        callerInsns.resolveIntegerLiteralOnCurrentPath(executeCallIdx, callRegs.last())
            ?: throw PatchException("GraphQL execute default mask unresolved")

    val (resultSuccessType, resultValueField) =
        requireExactlyOne(
            "$label Result.Success unwrap",
            callerInsns.mapNotNull { insn ->
                if (insn.opcode != Opcode.CHECK_CAST && insn.opcode != Opcode.INSTANCE_OF) return@mapNotNull null
                val target = insn.getReference<TypeReference>()?.type ?: return@mapNotNull null
                val toString = findModelToStringOrNull(target, "Success(value=", classLookup) ?: return@mapNotNull null
                val valueField = toString.optionalToStringField("value") ?: return@mapNotNull null
                val readsValue =
                    callerInsns.any {
                        it.opcode == Opcode.IGET_OBJECT &&
                            it.getReference<FieldReference>()?.toString() == valueField.toString()
                    }
                if (readsValue) target to valueField else null
            }.distinctBy { it.first },
        ) { it.first }
    mutableClassDefBy(resultSuccessType).requirePublicFields(listOf(resultValueField))

    val dataType =
        requireExactlyOne(
            "$label Data DTO",
            callerInsns.mapNotNull { insn ->
                if (insn.opcode != Opcode.CHECK_CAST) return@mapNotNull null
                val target = insn.getReference<TypeReference>()?.type ?: return@mapNotNull null
                target.takeIf { findModelToStringOrNull(it, dataPrefix, classLookup) != null }
            }.distinct(),
        )

    return ResolvedGraphQlQueryExecution(
        graphQlClientType = session.graphQlClientType,
        queryType = queryClass.type,
        queryConstructor = queryConstructor,
        executeStaticMethod = executeMethod,
        defaultMask = defaultMask,
        resultSuccessType = resultSuccessType,
        resultValueField = resultValueField,
        dataType = dataType,
    )
}

private fun requireFieldStep(
    modelType: String,
    expectedPrefix: String,
    fieldName: String,
    classLookup: (String) -> ClassDef?,
): FieldReference {
    val field = requireModelToString(modelType, expectedPrefix, classLookup).fieldForToStringName(fieldName)
    mutableClassDefBy(modelType).requirePublicFields(listOf(field))
    return field
}

private fun requireStaticField(
    classLookup: (String) -> ClassDef?,
    ownerDescriptor: String,
    label: String,
    predicate: (com.android.tools.smali.dexlib2.iface.Field) -> Boolean,
): FieldReference {
    val owner = classLookup(ownerDescriptor) ?: throw PatchException("missing $ownerDescriptor")
    val field =
        requireExactlyOne(
            label,
            owner.fields.filter { AccessFlags.STATIC.isSet(it.accessFlags) && predicate(it) },
        )
    if (!AccessFlags.PUBLIC.isSet(field.accessFlags)) {
        mutableClassDefBy(ownerDescriptor).requirePublicFields(listOf(field))
    }
    return field
}

private fun List<Instruction>.virtualCalls(predicate: (MethodReference) -> Boolean): List<MethodReference> =
    mapNotNull { insn ->
        if (insn.opcode !in VIRTUAL_INVOKE_OPCODES) return@mapNotNull null
        insn.getReference<MethodReference>()?.takeIf(predicate)
    }.distinctBy(MethodReference::toString)

private fun classReferencesString(
    classDef: ClassDef,
    predicate: (String) -> Boolean,
): Boolean =
    classDef.methods.any { method ->
        method.implementation?.instructions?.any { insn ->
            (insn.opcode == Opcode.CONST_STRING || insn.opcode == Opcode.CONST_STRING_JUMBO) &&
                insn.getReference<StringReference>()?.string?.let(predicate) == true
        } == true
    }
