/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.postdeeplink

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.string
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

internal const val NAVIGATION_PACKAGE_SCOPE = "Lcom/x/navigation/"
internal const val POST_DETAIL_DEEPLINK_PACKAGE_SCOPE = "Lcom/x/postdetail/deeplink/"
internal const val ENUM_DESCRIPTOR = "Ljava/lang/Enum;"
internal const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
internal const val URI_DESCRIPTOR = "Landroid/net/Uri;"
internal const val LIST_DESCRIPTOR = "Ljava/util/List;"

internal const val HOME_INJECTION_REFERRER_SERIAL_NAME = "com.x.navigation.HomeInjectionReferrer"
internal const val POST_QUOTES_ROUTE_PATTERN = "/i/status/{postId}/quotes"
internal const val POST_WEB_STATUS_ROUTE_PATTERN = "/i/web/status/{postId}"
internal const val POST_HANDLE_STATUS_ROUTE_PATTERN = "/{handle}/status/{postId}"

/**
 * Matches the `@Serializable enum class HomeInjectionReferrer` (entries `PUSH`, `LINK`) via its
 * stable kotlinx.serialization descriptor name.
 */
internal object HomeInjectionReferrerFingerprint : Fingerprint(
    definingClass = NAVIGATION_PACKAGE_SCOPE,
    filters = listOf(string(HOME_INJECTION_REFERRER_SERIAL_NAME)),
    custom = { _, classDef ->
        classDef.superclass == ENUM_DESCRIPTOR &&
            AccessFlags.ENUM.isSet(classDef.accessFlags)
    },
)

/**
 * Matches NewX's post-detail deep-link route builder `d(Uri, HomeInjectionReferrer) -> List`,
 * which is the single funnel for both `a(Intent)` (external deep links + push notifications) and
 * `b(Uri)` (direct URI deep links).
 */
internal fun postDetailDeeplinkRouteBuilderFingerprint(referrerDescriptor: String): Fingerprint =
    Fingerprint(
        definingClass = POST_DETAIL_DEEPLINK_PACKAGE_SCOPE,
        parameters = listOf(URI_DESCRIPTOR, referrerDescriptor),
        returnType = LIST_DESCRIPTOR,
        custom = { method, classDef ->
            !AccessFlags.STATIC.isSet(method.accessFlags) &&
                !AccessFlags.ABSTRACT.isSet(method.accessFlags) &&
                !AccessFlags.CONSTRUCTOR.isSet(method.accessFlags) &&
                !AccessFlags.INTERFACE.isSet(classDef.accessFlags) &&
                classDef.containsAnyStringConstant(
                    POST_QUOTES_ROUTE_PATTERN,
                    POST_WEB_STATUS_ROUTE_PATTERN,
                    POST_HANDLE_STATUS_ROUTE_PATTERN,
                )
        },
    )

/**
 * Fallback fingerprint for older NewX builds where the post-detail deep-link route builder took a
 * plain `boolean` home-injection flag instead of `HomeInjectionReferrer`.
 */
internal object LegacyPostDetailDeeplinkRouteBuilderFingerprint : Fingerprint(
    definingClass = POST_DETAIL_DEEPLINK_PACKAGE_SCOPE,
    parameters = listOf(URI_DESCRIPTOR, "Z"),
    returnType = LIST_DESCRIPTOR,
    custom = { method, classDef ->
        !AccessFlags.STATIC.isSet(method.accessFlags) &&
            !AccessFlags.ABSTRACT.isSet(method.accessFlags) &&
            !AccessFlags.CONSTRUCTOR.isSet(method.accessFlags) &&
            !AccessFlags.INTERFACE.isSet(classDef.accessFlags) &&
            classDef.containsAnyStringConstant(
                POST_QUOTES_ROUTE_PATTERN,
                POST_WEB_STATUS_ROUTE_PATTERN,
                POST_HANDLE_STATUS_ROUTE_PATTERN,
            )
    },
)

private fun ClassDef.containsAnyStringConstant(vararg targets: String): Boolean {
    val targetSet = targets.toSet()
    return methods.any { method ->
        method.implementation?.instructions?.any { instruction ->
            val reference = (instruction as? ReferenceInstruction)?.reference as? StringReference
            reference != null && reference.string in targetSet
        } == true
    }
}
