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
import app.crimera.patches.newx.models.requirePublicFields
import app.crimera.patches.newx.utils.Constants.PROFILE_INFO_CONTINUATION_DESCRIPTOR
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.util.getReference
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
    val expectedSignatures =
        setOf(
            "getContext()$COROUTINE_CONTEXT_DESCRIPTOR",
            "resumeWith($OBJECT_DESCRIPTOR)V",
        )
    if (abstractSignatures != expectedSignatures) return false

    val continuationClass = mutableClassDefBy(PROFILE_INFO_CONTINUATION_DESCRIPTOR)
    val contextField =
        requireExactlyOne(
            "ProfileInfoContinuation.context field",
            continuationClass.fields.filter { field ->
                !AccessFlags.STATIC.isSet(field.accessFlags) &&
                    field.name == "context" &&
                    field.type == OBJECT_DESCRIPTOR
            },
        )
    requireExactlyOne(
        "ProfileInfoContinuation.resumeWith(Object)V",
        continuationClass.methods.filter { method ->
            !AccessFlags.STATIC.isSet(method.accessFlags) &&
                AccessFlags.PUBLIC.isSet(method.accessFlags) &&
                method.name == "resumeWith" &&
                method.parameterDescriptors() == listOf(OBJECT_DESCRIPTOR) &&
                method.returnType == "V"
        },
    )

    if (CONTINUATION_DESCRIPTOR !in continuationClass.interfaces) {
        continuationClass.interfaces.add(CONTINUATION_DESCRIPTOR)
    }

    val existingGetContext =
        requireAtMostOne(
            "ProfileInfoContinuation.getContext()",
            continuationClass.methods.filter { method ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    method.name == "getContext" &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == COROUTINE_CONTEXT_DESCRIPTOR
            },
        )
    if (existingGetContext == null) {
        val impl =
            MethodImplementationBuilder(2).apply {
                addInstruction("return-void".toInstruction())
            }.methodImplementation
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
            // p0 = v1 (this), v0 = local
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
    val graphQlApiImplMatch =
        requireExactlyOne(
            "GraphqlApiImpl",
            GraphQlApiImplErrorHandlerFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val graphQlApiImplClass = graphQlApiImplMatch.classDef
    val graphQlClientType =
        requireExactlyOne(
            "GraphQlApi interface",
            graphQlApiImplClass.interfaces.filter { it != OBJECT_DESCRIPTOR },
        )

    val screenNameQueryMatch =
        requireExactlyOne(
            "GetUserByScreenNameQuery",
            GetUserByScreenNameQueryToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val screenNameQueryType = screenNameQueryMatch.classDef.type
    val repoCallerMatches =
        Fingerprint(
            filters = listOf(methodCall(definingClass = screenNameQueryType, name = "<init>", returnType = "V")),
        ).matchAllOrNull().orEmpty()
    val profileRepoImplClass =
        requireExactlyOne(
            "ProfileRepository impl",
            repoCallerMatches.map { it.classDef }.distinctBy(ClassDef::getType),
        ) { it.type }

    val repoGraphQlClientField =
        requireExactlyOne(
            "ProfileRepository.graphQlClient",
            profileRepoImplClass.fields.filter { field ->
                !AccessFlags.STATIC.isSet(field.accessFlags) && field.type == graphQlClientType
            },
        )

    val repoCoroutineContextField =
        requireAtMostOne(
            "ProfileRepository.coroutineContext",
            profileRepoImplClass.fields.filter { field ->
                !AccessFlags.STATIC.isSet(field.accessFlags) && field.type == COROUTINE_CONTEXT_DESCRIPTOR
            },
        )

    val presenterClass =
        classLookup(presenterType)
            ?: throw PatchException("missing presenter class $presenterType")
    val presenterProfileRepoField =
        requireExactlyOne(
            "Presenter.profileRepo",
            presenterClass.fields.filter { field ->
                !AccessFlags.STATIC.isSet(field.accessFlags) &&
                    field.type != OBJECT_DESCRIPTOR &&
                    isAssignableTo(profileRepoImplClass.type, field.type)
            },
        )

    mutableClassDefBy(presenterType).requirePublicFields(listOf(presenterProfileRepoField))
    val repoFieldsToExpose =
        listOfNotNull(repoGraphQlClientField, repoCoroutineContextField)
    mutableClassDefBy(profileRepoImplClass.type).requirePublicFields(repoFieldsToExpose)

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
    // 1. Locate Apollo HttpNetworkTransport and its NetworkTransport interface.
    val httpTransportMatch =
        requireExactlyOne(
            "Apollo HttpNetworkTransport",
            ApolloHttpNetworkTransportErrorFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val httpTransportClass = httpTransportMatch.classDef
    val networkTransportInterface =
        requireExactlyOne(
            "Apollo NetworkTransport interface",
            httpTransportClass.interfaces.filter { it != OBJECT_DESCRIPTOR },
        )

    // 2. Locate Apollo DefaultHttpEngine and its execute(...) method.
    val httpEngineMatch =
        requireExactlyOne(
            "Apollo DefaultHttpEngine.execute",
            ApolloDefaultHttpEngineExecuteFingerprint.matchAllOrNull().orEmpty(),
        ) { it.originalMethod.toString() }
    val httpEngineClass = httpEngineMatch.classDef
    val httpEngineExecInstructions =
        httpEngineMatch.originalMethod.implementation?.instructions?.toList()
            ?: throw PatchException("missing DefaultHttpEngine.execute body")

    // 3. Walk GraphqlApiImpl -> ApolloClientProvider -> NetworkTransport -> HttpNetworkTransport -> HttpEngine.
    val providerCandidates =
        session.graphQlApiImplClass.fields.mapNotNull { field ->
            if (AccessFlags.STATIC.isSet(field.accessFlags) || !field.type.isObjectDescriptor()) {
                return@mapNotNull null
            }
            val providerClass = classLookup(field.type) ?: return@mapNotNull null
            val transportField =
                requireAtMostOne(
                    "Apollo NetworkTransport field on ${providerClass.type}",
                    providerClass.fields.filter { pf ->
                        !AccessFlags.STATIC.isSet(pf.accessFlags) && pf.type == networkTransportInterface
                    },
                ) ?: return@mapNotNull null
            field to transportField
        }
    val (apolloClientProviderField, networkTransportField) =
        requireExactlyOne(
            "GraphqlApiImpl.apolloClientProvider",
            providerCandidates,
        ) { it.first.toString() }

    val httpEngineField =
        requireExactlyOne(
            "HttpNetworkTransport.httpEngine",
            httpTransportClass.fields.filter { field ->
                !AccessFlags.STATIC.isSet(field.accessFlags) &&
                    field.type != OBJECT_DESCRIPTOR &&
                    isAssignableTo(httpEngineClass.type, field.type)
            },
        )

    // 4. Dynamically resolve OkHttp Request.Builder, Request, Call.Factory, Call, Response, ResponseBody
    //    directly from DefaultHttpEngine.execute bytecode (zero hardcoded OkHttp names).
    val urlMethodRefs =
        httpEngineExecInstructions.mapNotNull { insn ->
            if (insn.opcode !in VIRTUAL_INVOKE_OPCODES) return@mapNotNull null
            val ref = insn.getReference<MethodReference>() ?: return@mapNotNull null
            ref.takeIf {
                it.returnType == it.definingClass &&
                    it.parameterTypes.map(CharSequence::toString) == listOf(STRING_DESCRIPTOR) &&
                    !it.definingClass.startsWith("Ljava/") &&
                    !it.definingClass.startsWith("Lkotlin/")
            }
        }.distinctBy(MethodReference::toString)
    val requestBuilderUrlMethod =
        requireExactlyOne(
            "OkHttp Request.Builder.url(String)",
            urlMethodRefs,
        )
    val requestBuilderType = requestBuilderUrlMethod.definingClass
    val requestBuilderClass =
        classLookup(requestBuilderType)
            ?: throw PatchException("missing Request.Builder class")
    val requestBuilderCtor =
        requireExactlyOne(
            "OkHttp Request.Builder.<init>()",
            requestBuilderClass.methods.filter { method ->
                method.name == "<init>" &&
                    method.returnType == "V" &&
                    AccessFlags.PUBLIC.isSet(method.accessFlags) &&
                    method.parameterTypes.isEmpty()
            },
        )
    val requestBuilderHeaderMethod =
        requireAtMostOne(
            "OkHttp Request.Builder.header(String, String)",
            requestBuilderClass.methods.filter { method ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    AccessFlags.PUBLIC.isSet(method.accessFlags) &&
                    method.name == "header" &&
                    method.parameterDescriptors() == listOf(STRING_DESCRIPTOR, STRING_DESCRIPTOR) &&
                    method.returnType == requestBuilderType
            },
        )

    val buildMethodRefs =
        httpEngineExecInstructions.mapNotNull { insn ->
            if (insn.opcode !in VIRTUAL_INVOKE_OPCODES) return@mapNotNull null
            val ref = insn.getReference<MethodReference>() ?: return@mapNotNull null
            ref.takeIf {
                it.definingClass == requestBuilderType &&
                    it.parameterTypes.isEmpty() &&
                    it.returnType != requestBuilderType &&
                    it.returnType.isObjectDescriptor()
            }
        }.distinctBy(MethodReference::toString)
    val requestBuilderBuildMethod =
        requireExactlyOne(
            "OkHttp Request.Builder.build()",
            buildMethodRefs,
        )
    val requestType = requestBuilderBuildMethod.returnType

    val newCallCandidates =
        httpEngineExecInstructions.mapNotNull { insn ->
            val isInterface =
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
                ref to isInterface
            } else {
                null
            }
        }.distinctBy { it.first.toString() }
    val (newCallMethod, newCallIsInterface) =
        requireExactlyOne(
            "OkHttp Call.Factory.newCall(Request)",
            newCallCandidates,
        ) { it.first.toString() }
    val callFactoryType = newCallMethod.definingClass
    val callType = newCallMethod.returnType

    val responseCodeRefs =
        httpEngineExecInstructions.mapNotNull { insn ->
            if (insn.opcode !in VIRTUAL_INVOKE_OPCODES) return@mapNotNull null
            val ref = insn.getReference<MethodReference>() ?: return@mapNotNull null
            ref.takeIf {
                it.parameterTypes.isEmpty() &&
                    it.returnType == "I" &&
                    isAssignableTo(it.definingClass, CLOSEABLE_DESCRIPTOR)
            }
        }.distinctBy(MethodReference::toString)
    val responseCodeMethod =
        requireExactlyOne(
            "OkHttp Response.code()",
            responseCodeRefs,
        )
    val responseType = responseCodeMethod.definingClass

    val responseBodyRefs =
        httpEngineExecInstructions.mapNotNull { insn ->
            if (insn.opcode !in VIRTUAL_INVOKE_OPCODES) return@mapNotNull null
            val ref = insn.getReference<MethodReference>() ?: return@mapNotNull null
            ref.takeIf {
                it.definingClass == responseType &&
                    it.parameterTypes.isEmpty() &&
                    it.returnType != responseType &&
                    isAssignableTo(it.returnType, CLOSEABLE_DESCRIPTOR)
            }
        }.distinctBy(MethodReference::toString)
    val responseBodyMethod =
        requireExactlyOne(
            "OkHttp Response.body()",
            responseBodyRefs,
        )
    val responseBodyType = responseBodyMethod.returnType
    val responseBodyClass =
        classLookup(responseBodyType)
            ?: throw PatchException("missing ResponseBody class")
    val responseBodyStringMethod =
        requireExactlyOne(
            "OkHttp ResponseBody.string()",
            responseBodyClass.methods.filter { method ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    AccessFlags.PUBLIC.isSet(method.accessFlags) &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == STRING_DESCRIPTOR &&
                    method.name != "toString"
            },
        )

    val callClass =
        classLookup(callType)
            ?: throw PatchException("missing Call class")
    val callExecuteMethod =
        requireExactlyOne(
            "OkHttp Call.execute()",
            callClass.methods.filter { method ->
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                    AccessFlags.PUBLIC.isSet(method.accessFlags) &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == responseType
            },
        )
    val callExecuteIsInterface = AccessFlags.INTERFACE.isSet(callClass.accessFlags)

    // 5. Resolve DefaultHttpEngine's Call.Factory storage (Lazy<Call.Factory> or direct Call.Factory).
    val callFactoryLazyField =
        requireAtMostOne(
            "DefaultHttpEngine Lazy<Call.Factory>",
            httpEngineClass.fields.filter { field ->
                !AccessFlags.STATIC.isSet(field.accessFlags) &&
                    isAssignableTo(field.type, KOTLIN_LAZY_DESCRIPTOR)
            },
        )
    val callFactoryDirectField =
        requireAtMostOne(
            "DefaultHttpEngine direct Call.Factory",
            httpEngineClass.fields.filter { field ->
                !AccessFlags.STATIC.isSet(field.accessFlags) &&
                    field.type != OBJECT_DESCRIPTOR &&
                    isAssignableTo(field.type, callFactoryType)
            },
        )
    if (callFactoryLazyField == null && callFactoryDirectField == null) {
        throw PatchException("missing DefaultHttpEngine Call.Factory field")
    }

    var lazyGetValueMethod: MethodReference? = null
    var lazyGetValueIsInterface = false
    if (callFactoryLazyField != null) {
        val lazyInterfaceClass =
            classLookup(KOTLIN_LAZY_DESCRIPTOR)
                ?: throw PatchException("missing kotlin.Lazy")
        lazyGetValueMethod =
            requireExactlyOne(
                "kotlin.Lazy.getValue()",
                lazyInterfaceClass.methods.filter { method ->
                    !AccessFlags.STATIC.isSet(method.accessFlags) &&
                        method.parameterTypes.isEmpty() &&
                        method.returnType == OBJECT_DESCRIPTOR
                },
            )
        lazyGetValueIsInterface = AccessFlags.INTERFACE.isSet(lazyInterfaceClass.accessFlags)
    }

    // 6. Discover custom HttpEngine wrapper implementations (such as NewX's metrics-scribing
    //    HttpEngine wrapper holding the live authenticated OkHttpClient directly).
    val wrapperClassesByString =
        ScribingHttpEngineFingerprint.matchAllOrNull().orEmpty().map { it.classDef }
    val wrapperClassesByDefaultEngineCtor =
        Fingerprint(
            filters = listOf(methodCall(definingClass = httpEngineClass.type, name = "<init>", returnType = "V")),
        ).matchAllOrNull().orEmpty().map { it.classDef }
    val httpEngineWrapperClasses =
        (wrapperClassesByString + wrapperClassesByDefaultEngineCtor)
            .distinctBy(ClassDef::getType)
            .filter { cls ->
                cls.type != httpEngineClass.type &&
                    !AccessFlags.INTERFACE.isSet(cls.accessFlags) &&
                    isAssignableTo(cls.type, httpEngineField.type)
            }
    val httpEngineWrappers =
        httpEngineWrapperClasses.mapNotNull { wrapperClass ->
            val directField =
                requireAtMostOne(
                    "HttpEngine wrapper Call.Factory on ${wrapperClass.type}",
                    wrapperClass.fields.filter { field ->
                        !AccessFlags.STATIC.isSet(field.accessFlags) &&
                            field.type != OBJECT_DESCRIPTOR &&
                            isAssignableTo(field.type, callFactoryType)
                    },
                )
            val delegateField =
                requireAtMostOne(
                    "HttpEngine wrapper DefaultHttpEngine on ${wrapperClass.type}",
                    wrapperClass.fields.filter { field ->
                        !AccessFlags.STATIC.isSet(field.accessFlags) &&
                            field.type == httpEngineClass.type
                    },
                )
            when {
                directField != null -> {
                    mutableClassDefBy(wrapperClass.type).requirePublicFields(listOf(directField))
                    ResolvedHttpEngineWrapper(
                        wrapperType = wrapperClass.type,
                        directCallFactoryField = directField,
                        delegateDefaultHttpEngineField = null,
                    )
                }

                delegateField != null -> {
                    mutableClassDefBy(wrapperClass.type).requirePublicFields(listOf(delegateField))
                    ResolvedHttpEngineWrapper(
                        wrapperType = wrapperClass.type,
                        directCallFactoryField = null,
                        delegateDefaultHttpEngineField = delegateField,
                    )
                }

                else -> null
            }
        }

    mutableClassDefBy(session.graphQlApiImplClass.type).requirePublicFields(listOf(apolloClientProviderField))
    mutableClassDefBy(apolloClientProviderField.type).requirePublicFields(listOf(networkTransportField))
    mutableClassDefBy(httpTransportClass.type).requirePublicFields(listOf(httpEngineField))
    val defaultEngineFields = listOfNotNull(callFactoryLazyField, callFactoryDirectField)
    if (defaultEngineFields.isNotEmpty()) {
        mutableClassDefBy(httpEngineClass.type).requirePublicFields(defaultEngineFields)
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
        responseType = responseType,
        responseCodeMethod = responseCodeMethod,
        responseBodyMethod = responseBodyMethod,
        responseBodyType = responseBodyType,
        responseBodyStringMethod = responseBodyStringMethod,
    )
}

internal fun resolveOptionalCoroutineRuntime(
    classLookup: (String) -> ClassDef?,
): ResolvedCoroutineRuntime {
    if (!attachContinuationInterfaceIfCompatible()) {
        throw PatchException("incompatible Continuation interface")
    }
    val emptyContextClass =
        classLookup(EMPTY_COROUTINE_CONTEXT_DESCRIPTOR)
            ?: throw PatchException("missing EmptyCoroutineContext")
    val emptyCoroutineContextField =
        requireExactlyOne(
            "EmptyCoroutineContext.INSTANCE",
            emptyContextClass.fields.filter { field ->
                AccessFlags.STATIC.isSet(field.accessFlags) &&
                    field.type == EMPTY_COROUTINE_CONTEXT_DESCRIPTOR
            },
        )
    if (!AccessFlags.PUBLIC.isSet(emptyCoroutineContextField.accessFlags)) {
        mutableClassDefBy(EMPTY_COROUTINE_CONTEXT_DESCRIPTOR).requirePublicFields(listOf(emptyCoroutineContextField))
    }

    val singletonsClass =
        classLookup(COROUTINE_SINGLETONS_DESCRIPTOR)
            ?: throw PatchException("missing CoroutineSingletons")
    val coroutineSuspendedField =
        requireExactlyOne(
            "COROUTINE_SUSPENDED",
            singletonsClass.fields.filter { field ->
                AccessFlags.STATIC.isSet(field.accessFlags) &&
                    field.name == "COROUTINE_SUSPENDED" &&
                    field.type == COROUTINE_SINGLETONS_DESCRIPTOR
            },
        )
    if (!AccessFlags.PUBLIC.isSet(coroutineSuspendedField.accessFlags)) {
        mutableClassDefBy(COROUTINE_SINGLETONS_DESCRIPTOR).requirePublicFields(listOf(coroutineSuspendedField))
    }

    return ResolvedCoroutineRuntime(
        emptyCoroutineContextField = emptyCoroutineContextField,
        coroutineSuspendedField = coroutineSuspendedField,
    )
}

internal fun resolveOptionalNativeMediaCountFallback(
    session: ResolvedPresenterSession,
    classLookup: (String) -> ClassDef?,
): ResolvedNativeMediaCountFallback {
    // 1. Resolve UserProfileLiveTimelineEntryIds GraphQL query class and its (String) constructor.
    val queryMatch =
        requireExactlyOne(
            "UserProfileLiveTimelineEntryIds",
            UserProfileLiveTimelineQueryToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val queryClass = queryMatch.classDef
    if (!classReferencesString(queryClass) { it == "UserProfileLiveTimelineEntryIds" } ||
        !classReferencesString(queryClass) { it.contains("legacy { media_count }") }
    ) {
        throw PatchException("UserProfileLiveTimelineEntryIds missing media_count")
    }
    val queryConstructor =
        requireExactlyOne(
            "UserProfileLiveTimelineEntryIds.<init>(String)",
            queryClass.methods.filter { method ->
                method.name == "<init>" &&
                    method.returnType == "V" &&
                    AccessFlags.PUBLIC.isSet(method.accessFlags) &&
                    method.parameterDescriptors() == listOf(STRING_DESCRIPTOR)
            },
        )

    // 2. Resolve Legacy(media_count=) response DTO and its boxed Long media_count field.
    val legacyMatch =
        requireExactlyOne(
            "Legacy(media_count=)",
            LegacyMediaCountToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val legacyType = legacyMatch.classDef.type
    val legacyTokens =
        extractToStringTokensOrNull(legacyMatch.originalMethod, classLookup)
            ?: throw PatchException("Legacy.toString tokens unreadable")
    val legacyMediaCountField =
        requireTokenField(legacyTokens, "Legacy(media_count=", "Legacy.media_count")
    if (legacyMediaCountField.type != LONG_BOXED_DESCRIPTOR) {
        throw PatchException("Legacy.media_count unexpected type")
    }

    // 3. Locate the unique repository method that constructs the query and reads Legacy.media_count.
    val callerMatches =
        Fingerprint(
            filters = listOf(methodCall(definingClass = queryClass.type, name = "<init>", returnType = "V")),
            custom = { method, _ ->
                method.implementation?.instructions?.any { insn ->
                    insn.opcode == Opcode.IGET_OBJECT &&
                        insn.getReference<FieldReference>()?.toString() == legacyMediaCountField.toString()
                } == true
            },
        ).matchAllOrNull().orEmpty()
    val callerMatch =
        requireExactlyOne(
            "UserProfileLiveTimelineEntryIds caller",
            callerMatches,
        ) { it.originalMethod.toString() }
    val callerInstructions =
        callerMatch.originalMethod.implementation?.instructions?.toList()
            ?: throw PatchException("missing media_count caller body")

    // 4. Resolve static GraphQlApi execute helper and com.x.result.Success unwrap.
    val (resolvedExecuteMethod, defaultMask) =
        resolveGraphQlExecuteHelper(callerInstructions, session.graphQlClientType, queryClass.type, classLookup)
    val (resultSuccessType, resultValueField) =
        resolveResultSuccessUnwrap(callerInstructions, classLookup, "media_count")

    // 5. Resolve the response DTO chain: Data -> User_result -> Result -> OnUser -> Legacy.
    val dataType = resolveCheckedDataDtoType(callerInstructions, "Data(user_result=", "media_count Data DTO", classLookup)
    val dataTokens =
        resolveOptionalModelToStringTokens(dataType, "Data(user_result=", classLookup)
            ?: throw PatchException("Data DTO tokens unreadable")
    val dataUserResultField = requireTokenField(dataTokens, "Data(user_result=", "Data.user_result")
    val userResultType = dataUserResultField.type
    val userResultTokens =
        resolveOptionalModelToStringTokens(userResultType, "User_result(result=", classLookup)
            ?: throw PatchException("User_result DTO tokens unreadable")
    val userResultField = requireTokenField(userResultTokens, "User_result(result=", "User_result.result")
    val resultUnionType = userResultField.type
    val resultUnionTokens =
        resolveOptionalModelToStringTokens(resultUnionType, "Result(__typename=", classLookup)
            ?: throw PatchException("Result union tokens unreadable")
    val resultOnUserField = requireTokenField(resultUnionTokens, ", onUser=", "Result.onUser")
    val onUserType = resultOnUserField.type
    val onUserTokens =
        resolveOptionalModelToStringTokens(onUserType, "OnUser(legacy=", classLookup)
            ?: throw PatchException("OnUser DTO tokens unreadable")
    val onUserLegacyField = requireTokenField(onUserTokens, "OnUser(legacy=", "OnUser.legacy")
    if (onUserLegacyField.type != legacyType) {
        throw PatchException("OnUser.legacy type mismatch")
    }

    mutableClassDefBy(resultSuccessType).requirePublicFields(listOf(resultValueField))
    mutableClassDefBy(dataType).requirePublicFields(listOf(dataUserResultField))
    mutableClassDefBy(userResultType).requirePublicFields(listOf(userResultField))
    mutableClassDefBy(resultUnionType).requirePublicFields(listOf(resultOnUserField))
    mutableClassDefBy(onUserType).requirePublicFields(listOf(onUserLegacyField))
    mutableClassDefBy(legacyType).requirePublicFields(listOf(legacyMediaCountField))

    return ResolvedNativeMediaCountFallback(
        graphQlClientType = session.graphQlClientType,
        queryType = queryClass.type,
        queryConstructor = queryConstructor,
        executeStaticMethod = resolvedExecuteMethod,
        defaultMask = defaultMask,
        resultSuccessType = resultSuccessType,
        resultValueField = resultValueField,
        dataType = dataType,
        dataUserResultField = dataUserResultField,
        userResultField = userResultField,
        resultOnUserField = resultOnUserField,
        onUserLegacyField = onUserLegacyField,
        legacyMediaCountField = legacyMediaCountField,
    )
}

internal fun resolveOptionalAboutProfileQuery(
    session: ResolvedPresenterSession,
    classLookup: (String) -> ClassDef?,
): ResolvedAboutProfileQuery {
    // 1. Resolve AboutProfileQuery(rest_id=) and its public (String) constructor.
    val queryMatch =
        requireExactlyOne(
            "AboutProfileQuery",
            AboutProfileQueryToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val queryClass = queryMatch.classDef
    if (!classReferencesString(queryClass) { it == "AboutProfileQuery" } ||
        !classReferencesString(queryClass) { it.contains("account_based_in") }
    ) {
        throw PatchException("AboutProfileQuery missing account_based_in")
    }
    val queryConstructor =
        requireExactlyOne(
            "AboutProfileQuery.<init>(String)",
            queryClass.methods.filter { method ->
                method.name == "<init>" &&
                    method.returnType == "V" &&
                    AccessFlags.PUBLIC.isSet(method.accessFlags) &&
                    method.parameterDescriptors() == listOf(STRING_DESCRIPTOR)
            },
        )

    // 2. Locate the unique repository method that constructs AboutProfileQuery and casts to Data.
    val callerMatches =
        Fingerprint(
            filters = listOf(methodCall(definingClass = queryClass.type, name = "<init>", returnType = "V")),
        ).matchAllOrNull().orEmpty().filter { match ->
            val insns = match.originalMethod.implementation?.instructions?.toList().orEmpty()
            insns.any { insn ->
                insn.opcode == Opcode.CHECK_CAST &&
                    hasDataToStringPrefix(
                        insn.getReference<TypeReference>()?.type,
                        "Data(user_result_by_rest_id=",
                        classLookup,
                    )
            }
        }
    val callerMatch =
        requireExactlyOne(
            "AboutProfileQuery caller",
            callerMatches,
        ) { it.originalMethod.toString() }
    val callerInstructions =
        callerMatch.originalMethod.implementation?.instructions?.toList()
            ?: throw PatchException("missing AboutProfileQuery caller body")

    // 3. Resolve static GraphQlApi execute helper and com.x.result.Success unwrap.
    val (resolvedExecuteMethod, defaultMask) =
        resolveGraphQlExecuteHelper(callerInstructions, session.graphQlClientType, queryClass.type, classLookup)
    val (resultSuccessType, resultValueField) =
        resolveResultSuccessUnwrap(callerInstructions, classLookup, "AboutProfileQuery")

    // 4. Resolve core DTO chain: Data -> User_result_by_rest_id -> Result -> AboutProfileUser -> About_profile -> AboutProfile.
    val dataType =
        resolveCheckedDataDtoType(callerInstructions, "Data(user_result_by_rest_id=", "AboutProfileQuery Data DTO", classLookup)
    val dataTokens =
        resolveOptionalModelToStringTokens(dataType, "Data(user_result_by_rest_id=", classLookup)
            ?: throw PatchException("AboutProfileQuery Data tokens unreadable")
    val dataUserResultField =
        requireTokenField(dataTokens, "Data(user_result_by_rest_id=", "AboutData.user_result_by_rest_id")
    val userResultType = dataUserResultField.type
    val userResultTokens =
        resolveOptionalModelToStringTokens(userResultType, "User_result_by_rest_id(", classLookup, prefixMatch = true)
            ?: throw PatchException("AboutProfileQuery User_result_by_rest_id tokens unreadable")
    val userResultField =
        optionalToStringField(userResultTokens, "User_result_by_rest_id", "result", "AboutUserResult.result")
            ?: throw PatchException("AboutProfileQuery User_result_by_rest_id.result missing")
    val resultUnionType = userResultField.type
    val resultUnionTokens =
        resolveOptionalModelToStringTokens(resultUnionType, "Result(", classLookup, prefixMatch = true)
            ?: throw PatchException("AboutProfileQuery Result tokens unreadable")
    val resultAboutUserField =
        optionalToStringField(resultUnionTokens, "Result", "aboutProfileUser", "AboutResult.aboutProfileUser")
            ?: throw PatchException("AboutProfileQuery Result.aboutProfileUser missing")
    val aboutUserType = resultAboutUserField.type
    val aboutUserTokens =
        resolveOptionalModelToStringTokens(aboutUserType, "AboutProfileUser(", classLookup, prefixMatch = true)
            ?: throw PatchException("AboutProfileUser tokens unreadable")
    val aboutUserAboutProfileWrapperField =
        optionalToStringField(aboutUserTokens, "AboutProfileUser", "about_profile", "AboutProfileUser.about_profile")
            ?: throw PatchException("AboutProfileUser.about_profile missing")
    val aboutProfileWrapperType = aboutUserAboutProfileWrapperField.type
    val aboutProfileWrapperTokens =
        resolveOptionalModelToStringTokens(aboutProfileWrapperType, "About_profile(", classLookup, prefixMatch = true)
            ?: throw PatchException("About_profile wrapper tokens unreadable")
    val aboutProfileWrapperField =
        optionalToStringField(aboutProfileWrapperTokens, "About_profile", "aboutProfile", "About_profile.aboutProfile")
            ?: throw PatchException("About_profile.aboutProfile missing")
    val aboutProfileType = aboutProfileWrapperField.type
    val aboutProfileTokens =
        resolveOptionalModelToStringTokens(aboutProfileType, "AboutProfile(", classLookup, prefixMatch = true)
            ?: throw PatchException("AboutProfile tokens unreadable")

    // 5. Resolve optional fields on AboutProfile and Username_changes.
    val accountBasedInField =
        optionalToStringField(aboutProfileTokens, "AboutProfile", "account_based_in", "AboutProfile.account_based_in")
            ?.takeIf { it.type == STRING_DESCRIPTOR }
    val locationAccurateField =
        optionalToStringField(aboutProfileTokens, "AboutProfile", "location_accurate", "AboutProfile.location_accurate")
            ?.takeIf { it.type == BOOLEAN_BOXED_DESCRIPTOR }
    val createdCountryField =
        optionalToStringField(aboutProfileTokens, "AboutProfile", "created_country", "AboutProfile.created_country")
            ?.takeIf { it.type == STRING_DESCRIPTOR }
    val createdCountryAccurateField =
        optionalToStringField(
            aboutProfileTokens,
            "AboutProfile",
            "created_country_accurate",
            "AboutProfile.created_country_accurate",
        )?.takeIf { it.type == BOOLEAN_BOXED_DESCRIPTOR }
    val sourceField =
        optionalToStringField(aboutProfileTokens, "AboutProfile", "source", "AboutProfile.source")
            ?.takeIf { it.type == STRING_DESCRIPTOR }
    val verifiedSinceMsecField =
        optionalToStringField(aboutProfileTokens, "AboutProfile", "verified_since_msec", "AboutProfile.verified_since_msec")
            ?.takeIf { it.type == STRING_DESCRIPTOR }
    val usernameChangesField =
        optionalToStringField(aboutProfileTokens, "AboutProfile", "username_changes", "AboutProfile.username_changes")
            ?.takeIf { it.type.isObjectDescriptor() }
    val affiliateUsernameField =
        optionalToStringField(aboutProfileTokens, "AboutProfile", "affiliate_username", "AboutProfile.affiliate_username")
            ?.takeIf { it.type == STRING_DESCRIPTOR }
    val affiliateUrlField =
        optionalToStringField(aboutProfileTokens, "AboutProfile", "affiliate_url", "AboutProfile.affiliate_url")
            ?.takeIf { it.type == STRING_DESCRIPTOR }

    var usernameChangesType: String? = null
    var usernameChangesCountField: FieldReference? = null
    var usernameChangesLastChangedMsecField: FieldReference? = null
    if (usernameChangesField != null) {
        val ucType = usernameChangesField.type
        val ucTokens = resolveOptionalModelToStringTokens(ucType, "Username_changes(", classLookup, prefixMatch = true)
        if (ucTokens != null) {
            usernameChangesType = ucType
            usernameChangesCountField =
                optionalToStringField(ucTokens, "Username_changes", "count", "Username_changes.count")
                    ?.takeIf { it.type == STRING_DESCRIPTOR }
            usernameChangesLastChangedMsecField =
                optionalToStringField(
                    ucTokens,
                    "Username_changes",
                    "last_changed_at_msec",
                    "Username_changes.last_changed_at_msec",
                )?.takeIf { it.type == STRING_DESCRIPTOR }
        }
    }

    // 6. Resolve optional Verification_info / Reason and Privacy sub-models on AboutProfileUser.
    val aboutUserVerificationInfoField =
        optionalToStringField(
            aboutUserTokens,
            "AboutProfileUser",
            "verification_info",
            "AboutProfileUser.verification_info",
        )?.takeIf { it.type.isObjectDescriptor() }
    var verificationInfoType: String? = null
    var isIdentityVerifiedField: FieldReference? = null
    var verificationReasonField: FieldReference? = null
    var verificationReasonType: String? = null
    var overrideVerifiedYearField: FieldReference? = null
    if (aboutUserVerificationInfoField != null) {
        val viType = aboutUserVerificationInfoField.type
        val viTokens = resolveOptionalModelToStringTokens(viType, "Verification_info(", classLookup, prefixMatch = true)
        if (viTokens != null) {
            verificationInfoType = viType
            isIdentityVerifiedField =
                optionalToStringField(
                    viTokens,
                    "Verification_info",
                    "is_identity_verified",
                    "Verification_info.is_identity_verified",
                )?.takeIf { it.type == BOOLEAN_BOXED_DESCRIPTOR }
            verificationReasonField =
                optionalToStringField(viTokens, "Verification_info", "reason", "Verification_info.reason")
                    ?.takeIf { it.type.isObjectDescriptor() }
            if (verificationReasonField != null) {
                val rType = verificationReasonField.type
                val rTokens = resolveOptionalModelToStringTokens(rType, "Reason(", classLookup, prefixMatch = true)
                if (rTokens != null) {
                    verificationReasonType = rType
                    overrideVerifiedYearField =
                        optionalToStringField(rTokens, "Reason", "override_verified_year", "Reason.override_verified_year")
                            ?.takeIf { it.type == INTEGER_BOXED_DESCRIPTOR }
                }
            }
        }
    }

    val aboutUserPrivacyField =
        optionalToStringField(aboutUserTokens, "AboutProfileUser", "privacy", "AboutProfileUser.privacy")
            ?.takeIf { it.type.isObjectDescriptor() }
    var privacyType: String? = null
    var isSuspendedField: FieldReference? = null
    if (aboutUserPrivacyField != null) {
        val pType = aboutUserPrivacyField.type
        val pTokens = resolveOptionalModelToStringTokens(pType, "Privacy(", classLookup, prefixMatch = true)
        if (pTokens != null) {
            privacyType = pType
            isSuspendedField =
                optionalToStringField(pTokens, "Privacy", "suspended", "Privacy.suspended")
                    ?.takeIf { it.type == BOOLEAN_BOXED_DESCRIPTOR }
        }
    }

    // 7. Ensure all resolved fields are public for cross-package zero-reflection access.
    mutableClassDefBy(resultSuccessType).requirePublicFields(listOf(resultValueField))
    mutableClassDefBy(dataType).requirePublicFields(listOf(dataUserResultField))
    mutableClassDefBy(userResultType).requirePublicFields(listOf(userResultField))
    mutableClassDefBy(resultUnionType).requirePublicFields(listOf(resultAboutUserField))
    mutableClassDefBy(aboutUserType).requirePublicFields(
        listOfNotNull(
            aboutUserAboutProfileWrapperField,
            aboutUserVerificationInfoField,
            aboutUserPrivacyField,
        ),
    )
    mutableClassDefBy(aboutProfileWrapperType).requirePublicFields(listOf(aboutProfileWrapperField))
    val aboutProfileFields =
        listOfNotNull(
            accountBasedInField,
            locationAccurateField,
            createdCountryField,
            createdCountryAccurateField,
            sourceField,
            verifiedSinceMsecField,
            usernameChangesField,
            affiliateUsernameField,
            affiliateUrlField,
        )
    if (aboutProfileFields.isNotEmpty()) {
        mutableClassDefBy(aboutProfileType).requirePublicFields(aboutProfileFields)
    }
    if (usernameChangesType != null) {
        val ucFields = listOfNotNull(usernameChangesCountField, usernameChangesLastChangedMsecField)
        if (ucFields.isNotEmpty()) {
            mutableClassDefBy(usernameChangesType).requirePublicFields(ucFields)
        }
    }
    if (verificationInfoType != null) {
        val viFields = listOfNotNull(isIdentityVerifiedField, verificationReasonField)
        if (viFields.isNotEmpty()) {
            mutableClassDefBy(verificationInfoType).requirePublicFields(viFields)
        }
    }
    if (verificationReasonType != null && overrideVerifiedYearField != null) {
        mutableClassDefBy(verificationReasonType).requirePublicFields(listOf(overrideVerifiedYearField))
    }
    if (privacyType != null && isSuspendedField != null) {
        mutableClassDefBy(privacyType).requirePublicFields(listOf(isSuspendedField))
    }

    return ResolvedAboutProfileQuery(
        graphQlClientType = session.graphQlClientType,
        queryType = queryClass.type,
        queryConstructor = queryConstructor,
        executeStaticMethod = resolvedExecuteMethod,
        defaultMask = defaultMask,
        resultSuccessType = resultSuccessType,
        resultValueField = resultValueField,
        dataType = dataType,
        dataUserResultField = dataUserResultField,
        userResultField = userResultField,
        resultAboutUserField = resultAboutUserField,
        aboutUserType = aboutUserType,
        aboutUserAboutProfileWrapperField = aboutUserAboutProfileWrapperField,
        aboutProfileWrapperField = aboutProfileWrapperField,
        aboutProfileType = aboutProfileType,
        accountBasedInField = accountBasedInField,
        locationAccurateField = locationAccurateField,
        createdCountryField = createdCountryField,
        createdCountryAccurateField = createdCountryAccurateField,
        sourceField = sourceField,
        verifiedSinceMsecField = verifiedSinceMsecField,
        usernameChangesField = usernameChangesField,
        usernameChangesType = usernameChangesType,
        usernameChangesCountField = usernameChangesCountField,
        usernameChangesLastChangedMsecField = usernameChangesLastChangedMsecField,
        affiliateUsernameField = affiliateUsernameField,
        affiliateUrlField = affiliateUrlField,
        aboutUserVerificationInfoField = aboutUserVerificationInfoField,
        verificationInfoType = verificationInfoType,
        isIdentityVerifiedField = isIdentityVerifiedField,
        verificationReasonField = verificationReasonField,
        verificationReasonType = verificationReasonType,
        overrideVerifiedYearField = overrideVerifiedYearField,
        aboutUserPrivacyField = aboutUserPrivacyField,
        privacyType = privacyType,
        isSuspendedField = isSuspendedField,
    )
}

private fun resolveGraphQlExecuteHelper(
    callerInstructions: List<Instruction>,
    graphQlClientType: String,
    queryType: String,
    classLookup: (String) -> ClassDef?,
): Pair<MethodReference, Int> {
    val executeCallIndices =
        callerInstructions.indices.filter { idx ->
            val insn = callerInstructions[idx]
            if (insn.opcode !in STATIC_INVOKE_OPCODES) return@filter false
            val ref = insn.getReference<MethodReference>() ?: return@filter false
            val params = ref.parameterTypes.map(CharSequence::toString)
            params.size >= 4 &&
                params[0] == graphQlClientType &&
                ref.returnType == OBJECT_DESCRIPTOR &&
                isAssignableTo(queryType, params[1]) &&
                params[params.lastIndex - 1] == CONTINUATION_DESCRIPTOR &&
                params[params.lastIndex] == "I" &&
                params.subList(2, params.lastIndex - 1).all { it.isObjectDescriptor() }
        }
    val executeCallIndex = requireExactlyOne("GraphQL execute static call", executeCallIndices)
    val executeCallInsn = callerInstructions[executeCallIndex]
    val executeStaticRef =
        executeCallInsn.getReference<MethodReference>()
            ?: throw PatchException("missing GraphQL execute ref")
    val executeParams = executeStaticRef.parameterTypes.map(CharSequence::toString)
    val executeOwnerClass =
        classLookup(executeStaticRef.definingClass)
            ?: throw PatchException("missing GraphQL execute owner")
    val resolvedExecuteMethod =
        requireExactlyOne(
            "GraphQL execute method",
            executeOwnerClass.methods.filter { method ->
                AccessFlags.STATIC.isSet(method.accessFlags) &&
                    AccessFlags.PUBLIC.isSet(method.accessFlags) &&
                    method.name == executeStaticRef.name &&
                    method.returnType == executeStaticRef.returnType &&
                    method.parameterDescriptors() == executeParams
            },
        )
    val executeCallRegs = callSlotRegisters(executeCallInsn, executeStaticRef.parameterTypes, hasReceiver = false)
    if (executeCallRegs.size != executeParams.size) {
        throw PatchException("GraphQL execute call arg mismatch")
    }
    val maskRegister = executeCallRegs[executeCallRegs.lastIndex]
    val defaultMask =
        callerInstructions.resolveIntegerLiteralOnCurrentPath(executeCallIndex, maskRegister)
            ?: throw PatchException("GraphQL execute default mask unresolved")
    return resolvedExecuteMethod to defaultMask
}

private fun resolveResultSuccessUnwrap(
    callerInstructions: List<Instruction>,
    classLookup: (String) -> ClassDef?,
    callerLabel: String,
): Pair<String, FieldReference> {
    val resultSuccessMatch =
        requireExactlyOne(
            "com.x.result.Success",
            XResultSuccessToStringFingerprint.matchAllOrNull().orEmpty(),
        ) { it.classDef.type }
    val resultSuccessType = resultSuccessMatch.classDef.type
    val resultSuccessTokens =
        extractToStringTokensOrNull(resultSuccessMatch.originalMethod, classLookup)
            ?: throw PatchException("Result.Success.toString unreadable")
    val resultValueField =
        requireTokenField(resultSuccessTokens, "Success(value=", "Result.Success.value")
    val callerUnwrapsSuccess =
        callerInstructions.any { insn ->
            (insn.opcode == Opcode.CHECK_CAST || insn.opcode == Opcode.INSTANCE_OF) &&
                insn.getReference<TypeReference>()?.type == resultSuccessType
        } &&
            callerInstructions.any { insn ->
                insn.opcode == Opcode.IGET_OBJECT &&
                    insn.getReference<FieldReference>()?.toString() == resultValueField.toString()
            }
    if (!callerUnwrapsSuccess) {
        throw PatchException("$callerLabel caller does not unwrap Result.Success")
    }
    return resultSuccessType to resultValueField
}

private fun resolveCheckedDataDtoType(
    callerInstructions: List<Instruction>,
    expectedPrefix: String,
    semanticLabel: String,
    classLookup: (String) -> ClassDef?,
): String {
    val dataTypeCandidates =
        callerInstructions.mapNotNull { insn ->
            if (insn.opcode != Opcode.CHECK_CAST) return@mapNotNull null
            val targetType = insn.getReference<TypeReference>()?.type ?: return@mapNotNull null
            targetType.takeIf { hasDataToStringPrefix(it, expectedPrefix, classLookup) }
        }.distinct()
    return requireExactlyOne(semanticLabel, dataTypeCandidates)
}

private fun hasDataToStringPrefix(
    typeDescriptor: String?,
    expectedPrefix: String,
    classLookup: (String) -> ClassDef?,
): Boolean {
    if (typeDescriptor == null) return false
    val targetClass = classLookup(typeDescriptor) ?: return false
    val toStringMethod =
        requireAtMostOne(
            "NewX $typeDescriptor.toString",
            targetClass.methods.filter { m ->
                m.name == "toString" &&
                    m.parameterTypes.isEmpty() &&
                    m.returnType == STRING_DESCRIPTOR &&
                    !AccessFlags.STATIC.isSet(m.accessFlags)
            },
        ) ?: return false
    return toStringMethod.implementation?.instructions?.any { strInsn ->
        (strInsn.opcode == Opcode.CONST_STRING || strInsn.opcode == Opcode.CONST_STRING_JUMBO) &&
            strInsn.getReference<StringReference>()?.string == expectedPrefix
    } == true
}

private fun optionalToStringField(
    tokens: List<ToStringToken>,
    className: String,
    fieldName: String,
    semanticName: String,
): FieldReference? =
    optionalTokenField(tokens, "$className($fieldName=", semanticName)
        ?: optionalTokenField(tokens, ", $fieldName=", semanticName)

internal fun patchPresenterSessionBridges(
    helperClass: MutableClass,
    presenterType: String,
    session: ResolvedPresenterSession,
) {
    replaceBridgeMethod(
        owner = helperClass,
        name = "extractGraphQlClientFromPresenter",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 3,
    ) {
        ifEqz(2, Target.Local("null_graphql_client"))
        checkCast(2, presenterType)
        iget(0, 2, session.presenterProfileRepoField)
        instanceOf(1, 0, session.profileRepoImplType)
        ifEqz(1, Target.Local("null_graphql_client"))
        checkCast(0, session.profileRepoImplType)
        iget(0, 0, session.repoGraphQlClientField)
        returnObject(0)
        label("null_graphql_client")
        constInt(0, 0)
        returnObject(0)
    }

    val coroutineContextField = session.repoCoroutineContextField ?: return
    replaceBridgeMethod(
        owner = helperClass,
        name = "extractCoroutineContextFromPresenter",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 3,
    ) {
        ifEqz(2, Target.Local("null_coroutine_ctx"))
        checkCast(2, presenterType)
        iget(0, 2, session.presenterProfileRepoField)
        instanceOf(1, 0, session.profileRepoImplType)
        ifEqz(1, Target.Local("null_coroutine_ctx"))
        checkCast(0, session.profileRepoImplType)
        iget(0, 0, coroutineContextField)
        returnObject(0)
        label("null_coroutine_ctx")
        constInt(0, 0)
        returnObject(0)
    }
}

internal fun patchOkHttpBridges(
    helperClass: MutableClass,
    okHttp: ResolvedOkHttpBridge,
) {
    replaceBridgeMethod(
        owner = helperClass,
        name = "extractNetworkTransportFromGraphQlClient",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 3,
    ) {
        ifEqz(2, Target.Local("null_transport"))
        instanceOf(1, 2, okHttp.graphQlApiImplType)
        ifEqz(1, Target.Local("null_transport"))
        checkCast(2, okHttp.graphQlApiImplType)
        iget(0, 2, okHttp.apolloClientProviderField)
        ifEqz(0, Target.Local("null_transport"))
        iget(0, 0, okHttp.networkTransportField)
        returnObject(0)
        label("null_transport")
        constInt(0, 0)
        returnObject(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "extractHttpEngineFromNetworkTransport",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 3,
    ) {
        ifEqz(2, Target.Local("null_engine"))
        instanceOf(1, 2, okHttp.httpNetworkTransportType)
        ifEqz(1, Target.Local("null_engine"))
        checkCast(2, okHttp.httpNetworkTransportType)
        iget(0, 2, okHttp.httpEngineField)
        returnObject(0)
        label("null_engine")
        constInt(0, 0)
        returnObject(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "extractCallFactoryFromGraphQlClient",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 3,
    ) {
        ifEqz(2, Target.Local("null_call_factory"))
        instanceOf(1, 2, okHttp.graphQlApiImplType)
        ifEqz(1, Target.Local("null_call_factory"))
        checkCast(2, okHttp.graphQlApiImplType)
        iget(0, 2, okHttp.apolloClientProviderField)
        ifEqz(0, Target.Local("null_call_factory"))
        iget(0, 0, okHttp.networkTransportField)
        instanceOf(1, 0, okHttp.httpNetworkTransportType)
        ifEqz(1, Target.Local("null_call_factory"))
        checkCast(0, okHttp.httpNetworkTransportType)
        iget(0, 0, okHttp.httpEngineField)
        ifEqz(0, Target.Local("null_call_factory"))

        instanceOf(1, 0, okHttp.callFactoryType)
        ifNez(1, Target.Local("return_call_factory"))

        okHttp.httpEngineWrappers.forEachIndexed { idx, wrapper ->
            val nextLabel = "wrapper_next_$idx"
            instanceOf(1, 0, wrapper.wrapperType)
            ifEqz(1, Target.Local(nextLabel))
            checkCast(0, wrapper.wrapperType)
            if (wrapper.directCallFactoryField != null) {
                iget(0, 0, wrapper.directCallFactoryField)
                instanceOf(1, 0, okHttp.callFactoryType)
                ifEqz(1, Target.Local("null_call_factory"))
                returnObject(0)
            } else if (wrapper.delegateDefaultHttpEngineField != null) {
                iget(0, 0, wrapper.delegateDefaultHttpEngineField)
                goto(Target.Local("default_http_engine"))
            }
            label(nextLabel)
        }

        label("default_http_engine")
        instanceOf(1, 0, okHttp.defaultHttpEngineType)
        ifEqz(1, Target.Local("null_call_factory"))
        checkCast(0, okHttp.defaultHttpEngineType)
        if (okHttp.callFactoryDirectField != null) {
            iget(0, 0, okHttp.callFactoryDirectField)
            instanceOf(1, 0, okHttp.callFactoryType)
            ifEqz(1, Target.Local("null_call_factory"))
            returnObject(0)
        } else if (okHttp.callFactoryLazyField != null && okHttp.lazyGetValueMethod != null) {
            iget(0, 0, okHttp.callFactoryLazyField)
            ifEqz(0, Target.Local("null_call_factory"))
            if (okHttp.lazyGetValueIsInterface) {
                invokeInterface(okHttp.lazyGetValueMethod, 0)
            } else {
                invokeVirtual(okHttp.lazyGetValueMethod, 0)
            }
            moveResult(0, OBJECT_DESCRIPTOR)
            instanceOf(1, 0, okHttp.callFactoryType)
            ifEqz(1, Target.Local("null_call_factory"))
            returnObject(0)
        } else {
            goto(Target.Local("null_call_factory"))
        }

        label("return_call_factory")
        returnObject(0)
        label("null_call_factory")
        constInt(0, 0)
        returnObject(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "executeAuthenticatedGet",
        parameterTypes = listOf(OBJECT_DESCRIPTOR, STRING_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 6,
    ) {
        ifEqz(4, Target.Local("null_response"))
        ifEqz(5, Target.Local("null_response"))
        checkCast(4, okHttp.callFactoryType)
        newInstance(1, okHttp.requestBuilderType)
        invokeDirect(okHttp.requestBuilderCtor, 1)
        invokeVirtual(okHttp.requestBuilderUrlMethod, 1, 5)
        moveResult(1, okHttp.requestBuilderType)
        if (okHttp.requestBuilderHeaderMethod != null) {
            constString(2, "Accept")
            constString(3, "application/json")
            invokeVirtual(okHttp.requestBuilderHeaderMethod, 1, 2, 3)
            moveResult(1, okHttp.requestBuilderType)
        }
        invokeVirtual(okHttp.requestBuilderBuildMethod, 1)
        moveResult(1, okHttp.requestType)
        if (okHttp.newCallIsInterface) {
            invokeInterface(okHttp.newCallMethod, 4, 1)
        } else {
            invokeVirtual(okHttp.newCallMethod, 4, 1)
        }
        moveResult(0, okHttp.callType)
        ifEqz(0, Target.Local("null_response"))
        if (okHttp.callExecuteIsInterface) {
            invokeInterface(okHttp.callExecuteMethod, 0)
        } else {
            invokeVirtual(okHttp.callExecuteMethod, 0)
        }
        moveResult(0, okHttp.responseType)
        returnObject(0)
        label("null_response")
        constInt(0, 0)
        returnObject(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "getHttpResponseCode",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = "I",
        registerCount = 2,
    ) {
        ifEqz(1, Target.Local("invalid_code"))
        checkCast(1, okHttp.responseType)
        invokeVirtual(okHttp.responseCodeMethod, 1)
        moveResult(0, "I")
        returnValue(0)
        label("invalid_code")
        constInt(0, -1)
        returnValue(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "readHttpResponseBody",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = STRING_DESCRIPTOR,
        registerCount = 2,
    ) {
        ifEqz(1, Target.Local("null_body"))
        checkCast(1, okHttp.responseType)
        invokeVirtual(okHttp.responseBodyMethod, 1)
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
    replaceBridgeMethod(
        owner = helperClass,
        name = "getEmptyCoroutineContext",
        parameterTypes = emptyList(),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 1,
    ) {
        sget(0, runtime.emptyCoroutineContextField)
        returnObject(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "isCoroutineSuspended",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = "Z",
        registerCount = 2,
    ) {
        sget(0, runtime.coroutineSuspendedField)
        ifNe(0, 1, Target.Local("not_suspended"))
        constInt(0, 1)
        returnValue(0)
        label("not_suspended")
        constInt(0, 0)
        returnValue(0)
    }
}

private fun patchGraphQlQueryExecutionBridge(
    helperClass: MutableClass,
    bridgeName: String,
    graphQlClientType: String,
    queryType: String,
    queryConstructor: MethodReference,
    executeStaticMethod: MethodReference,
    defaultMask: Int,
) {
    val argCount = executeStaticMethod.parameterTypes.size
    if (argCount < 4 || argCount > 20) {
        throw PatchException("NewX GraphQL execute helper has unexpected arity: $argCount")
    }
    val localCount = maxOf(argCount, 3)
    val registerCount = localCount + 3
    replaceBridgeMethod(
        owner = helperClass,
        name = bridgeName,
        parameterTypes = listOf(OBJECT_DESCRIPTOR, STRING_DESCRIPTOR, OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = registerCount,
    ) {
        val clientParamReg = localCount
        val userIdParamReg = localCount + 1
        val contParamReg = localCount + 2
        move(0, clientParamReg, OBJECT_DESCRIPTOR)
        checkCast(0, graphQlClientType)
        newInstance(1, queryType)
        move(2, userIdParamReg, STRING_DESCRIPTOR)
        invokeDirect(queryConstructor, 1, 2)
        for (idx in 2 until argCount - 2) {
            constInt(idx, 0)
        }
        move(argCount - 2, contParamReg, OBJECT_DESCRIPTOR)
        checkCast(argCount - 2, CONTINUATION_DESCRIPTOR)
        constInt(argCount - 1, defaultMask)
        invokeStatic(executeStaticMethod, *IntArray(argCount) { it })
        moveResult(0, OBJECT_DESCRIPTOR)
        returnObject(0)
    }
}

internal fun patchNativeMediaCountFallbackBridges(
    helperClass: MutableClass,
    mediaQuery: ResolvedNativeMediaCountFallback,
) {
    patchGraphQlQueryExecutionBridge(
        helperClass = helperClass,
        bridgeName = "executeMediaCountQuery",
        graphQlClientType = mediaQuery.graphQlClientType,
        queryType = mediaQuery.queryType,
        queryConstructor = mediaQuery.queryConstructor,
        executeStaticMethod = mediaQuery.executeStaticMethod,
        defaultMask = mediaQuery.defaultMask,
    )

    replaceBridgeMethod(
        owner = helperClass,
        name = "extractMediaCountFromResult",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = LONG_BOXED_DESCRIPTOR,
        registerCount = 3,
    ) {
        instanceOf(1, 2, mediaQuery.resultSuccessType)
        ifEqz(1, Target.Local("null_media_count"))
        checkCast(2, mediaQuery.resultSuccessType)
        iget(0, 2, mediaQuery.resultValueField)
        instanceOf(1, 0, mediaQuery.dataType)
        ifEqz(1, Target.Local("null_media_count"))
        checkCast(0, mediaQuery.dataType)
        iget(0, 0, mediaQuery.dataUserResultField)
        ifEqz(0, Target.Local("null_media_count"))
        iget(0, 0, mediaQuery.userResultField)
        ifEqz(0, Target.Local("null_media_count"))
        iget(0, 0, mediaQuery.resultOnUserField)
        ifEqz(0, Target.Local("null_media_count"))
        iget(0, 0, mediaQuery.onUserLegacyField)
        ifEqz(0, Target.Local("null_media_count"))
        iget(0, 0, mediaQuery.legacyMediaCountField)
        returnObject(0)
        label("null_media_count")
        constInt(0, 0)
        returnObject(0)
    }
}

internal fun patchAboutProfileBridges(
    helperClass: MutableClass,
    aboutQuery: ResolvedAboutProfileQuery,
) {
    patchGraphQlQueryExecutionBridge(
        helperClass = helperClass,
        bridgeName = "executeAboutProfileQuery",
        graphQlClientType = aboutQuery.graphQlClientType,
        queryType = aboutQuery.queryType,
        queryConstructor = aboutQuery.queryConstructor,
        executeStaticMethod = aboutQuery.executeStaticMethod,
        defaultMask = aboutQuery.defaultMask,
    )

    replaceBridgeMethod(
        owner = helperClass,
        name = "extractAboutProfileUserFromResult",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 3,
    ) {
        instanceOf(1, 2, aboutQuery.resultSuccessType)
        ifEqz(1, Target.Local("null_about_user"))
        checkCast(2, aboutQuery.resultSuccessType)
        iget(0, 2, aboutQuery.resultValueField)
        instanceOf(1, 0, aboutQuery.dataType)
        ifEqz(1, Target.Local("null_about_user"))
        checkCast(0, aboutQuery.dataType)
        iget(0, 0, aboutQuery.dataUserResultField)
        ifEqz(0, Target.Local("null_about_user"))
        iget(0, 0, aboutQuery.userResultField)
        ifEqz(0, Target.Local("null_about_user"))
        iget(0, 0, aboutQuery.resultAboutUserField)
        returnObject(0)
        label("null_about_user")
        constInt(0, 0)
        returnObject(0)
    }

    replaceBridgeMethod(
        owner = helperClass,
        name = "extractAboutProfileFromAboutUser",
        parameterTypes = listOf(OBJECT_DESCRIPTOR),
        returnType = OBJECT_DESCRIPTOR,
        registerCount = 3,
    ) {
        instanceOf(1, 2, aboutQuery.aboutUserType)
        ifEqz(1, Target.Local("null_about_profile"))
        checkCast(2, aboutQuery.aboutUserType)
        iget(0, 2, aboutQuery.aboutUserAboutProfileWrapperField)
        ifEqz(0, Target.Local("null_about_profile"))
        iget(0, 0, aboutQuery.aboutProfileWrapperField)
        returnObject(0)
        label("null_about_profile")
        constInt(0, 0)
        returnObject(0)
    }

    val aboutType = aboutQuery.aboutProfileType
    aboutQuery.accountBasedInField?.let {
        helperClass.patchObjectFieldGetter("getAboutAccountBasedIn", aboutType, it, STRING_DESCRIPTOR)
    }
    aboutQuery.locationAccurateField?.let {
        helperClass.patchObjectFieldGetter("getAboutLocationAccurate", aboutType, it, BOOLEAN_BOXED_DESCRIPTOR)
    }
    aboutQuery.createdCountryField?.let {
        helperClass.patchObjectFieldGetter("getAboutCreatedCountry", aboutType, it, STRING_DESCRIPTOR)
    }
    aboutQuery.createdCountryAccurateField?.let {
        helperClass.patchObjectFieldGetter("getAboutCreatedCountryAccurate", aboutType, it, BOOLEAN_BOXED_DESCRIPTOR)
    }
    aboutQuery.sourceField?.let {
        helperClass.patchObjectFieldGetter("getAboutSource", aboutType, it, STRING_DESCRIPTOR)
    }
    aboutQuery.verifiedSinceMsecField?.let {
        helperClass.patchObjectFieldGetter("getAboutVerifiedSinceMsec", aboutType, it, STRING_DESCRIPTOR)
    }
    aboutQuery.usernameChangesField?.let {
        helperClass.patchObjectFieldGetter("getAboutUsernameChanges", aboutType, it, OBJECT_DESCRIPTOR)
    }
    aboutQuery.usernameChangesType?.let { ucType ->
        aboutQuery.usernameChangesCountField?.let {
            helperClass.patchObjectFieldGetter("getAboutUsernameChangesCount", ucType, it, STRING_DESCRIPTOR)
        }
        aboutQuery.usernameChangesLastChangedMsecField?.let {
            helperClass.patchObjectFieldGetter("getAboutUsernameChangesLastChangedMsec", ucType, it, STRING_DESCRIPTOR)
        }
    }
    aboutQuery.affiliateUsernameField?.let {
        helperClass.patchObjectFieldGetter("getAboutAffiliateUsername", aboutType, it, STRING_DESCRIPTOR)
    }
    aboutQuery.affiliateUrlField?.let {
        helperClass.patchObjectFieldGetter("getAboutAffiliateUrl", aboutType, it, STRING_DESCRIPTOR)
    }
    aboutQuery.aboutUserVerificationInfoField?.let {
        helperClass.patchObjectFieldGetter("getAboutVerificationInfo", aboutQuery.aboutUserType, it, OBJECT_DESCRIPTOR)
    }
    aboutQuery.verificationInfoType?.let { viType ->
        aboutQuery.isIdentityVerifiedField?.let {
            helperClass.patchObjectFieldGetter("getAboutIsIdentityVerified", viType, it, BOOLEAN_BOXED_DESCRIPTOR)
        }
        aboutQuery.verificationReasonField?.let {
            helperClass.patchObjectFieldGetter("getAboutVerificationReason", viType, it, OBJECT_DESCRIPTOR)
        }
    }
    aboutQuery.verificationReasonType?.let { rType ->
        aboutQuery.overrideVerifiedYearField?.let {
            helperClass.patchObjectFieldGetter("getAboutOverrideVerifiedYear", rType, it, INTEGER_BOXED_DESCRIPTOR)
        }
    }
    aboutQuery.aboutUserPrivacyField?.let {
        helperClass.patchObjectFieldGetter("getAboutPrivacy", aboutQuery.aboutUserType, it, OBJECT_DESCRIPTOR)
    }
    aboutQuery.privacyType?.let { pType ->
        aboutQuery.isSuspendedField?.let {
            helperClass.patchObjectFieldGetter("getAboutIsSuspended", pType, it, BOOLEAN_BOXED_DESCRIPTOR)
        }
    }
}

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
