/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.postdeeplink

import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireAtMostOne
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXToggle
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.Constants.STANDALONE_POST_DEEPLINK_HELPER_DESCRIPTOR
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.p0Register
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.ClassDef

private const val FILTER_REFERRER_METHOD =
    "$STANDALONE_POST_DEEPLINK_HELPER_DESCRIPTOR->filterHomeInjectionReferrer($OBJECT_DESCRIPTOR)$OBJECT_DESCRIPTOR"
private const val FILTER_LEGACY_FLAG_METHOD =
    "$STANDALONE_POST_DEEPLINK_HELPER_DESCRIPTOR->filterLegacyHomeInjectionFlag(Z)Z"
private const val EXPECTED_LINK_ENUM_ENTRY = "LINK"
private const val EXPECTED_PUSH_ENUM_ENTRY = "PUSH"
private const val MAX_8BIT_REGISTER = 255

/**
 * Prevents NewX from redirecting incoming tweet deep links and tweet notifications into the Home
 * ("For You") timeline via status injection, restoring the classic standalone Post Detail screen.
 */
@Suppress("unused")
val newXStandalonePostDeeplinkPatch =
    patch(
        name = "NewX: Open tweet links in standalone view",
        description =
            "Opens tweet deep links and notifications directly in the standalone post detail view instead of injecting them into the Home timeline.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        newXToggle(
            id = "newx.links.standalone_tweet_deeplinks",
            category = Categories.LINKS,
            strings =
                settingStrings(
                    "piko_newx_standalone_tweet_deeplinks_title",
                    summary = "piko_newx_standalone_tweet_deeplinks_summary",
                ),
            order = 530,
            defaultValue = true,
        )
        newXToggle(
            id = "newx.links.standalone_tweet_notifications",
            category = Categories.LINKS,
            strings =
                settingStrings(
                    "piko_newx_standalone_tweet_notifications_title",
                    summary = "piko_newx_standalone_tweet_notifications_summary",
                ),
            order = 540,
            defaultValue = true,
        )

        execute {
            val referrerClass =
                requireAtMostOne(
                    "NewX HomeInjectionReferrer enum",
                    HomeInjectionReferrerFingerprint.matchAllOrNull()
                        .orEmpty()
                        .map { it.originalClassDef }
                        .distinctBy { it.type },
                ) { it.type }

            if (referrerClass != null) {
                validateHomeInjectionReferrerEnum(referrerClass)
                val routeBuilder =
                    requireExactlyOne(
                        "NewX post-detail deep-link route builder",
                        postDetailDeeplinkRouteBuilderFingerprint(referrerClass.type).matchAllOrNull().orEmpty(),
                    ) { "${it.originalClassDef.type}->${it.originalMethod.name}" }
                val method = routeBuilder.method
                val referrerRegister = method.p0Register + 2
                if (referrerRegister > MAX_8BIT_REGISTER) {
                    throw PatchException(
                        "NewX post-detail deep-link referrer register exceeds 8-bit limit: v$referrerRegister",
                    )
                }

                // Clear the HomeInjectionReferrer argument at route-builder entry according to Piko
                // settings so both a(Intent) (external links & push notifications) and b(Uri) build
                // standalone PostDetailArgs.FromId instead of MainLandingArgs(HOME, injectedPostId).
                method.insertHook(
                    index = 0,
                    excludedRegisters = listOf(referrerRegister),
                    relocateBranchTargets = false,
                ) {
                    invokeStatic(methodReference(FILTER_REFERRER_METHOD), referrerRegister)
                    moveResult(referrerRegister, OBJECT_DESCRIPTOR)
                    checkCast(referrerRegister, referrerClass.type)
                }
            } else {
                val legacyRouteBuilder =
                    requireExactlyOne(
                        "NewX legacy post-detail deep-link route builder",
                        LegacyPostDetailDeeplinkRouteBuilderFingerprint.matchAllOrNull().orEmpty(),
                    ) { "${it.originalClassDef.type}->${it.originalMethod.name}" }
                val method = legacyRouteBuilder.method
                val injectFlagRegister = method.p0Register + 2
                if (injectFlagRegister > MAX_8BIT_REGISTER) {
                    throw PatchException(
                        "NewX legacy post-detail deep-link flag register exceeds 8-bit limit: v$injectFlagRegister",
                    )
                }

                method.insertHook(
                    index = 0,
                    excludedRegisters = listOf(injectFlagRegister),
                    relocateBranchTargets = false,
                ) {
                    invokeStatic(methodReference(FILTER_LEGACY_FLAG_METHOD), injectFlagRegister)
                    moveResult(injectFlagRegister, "Z")
                }
            }
        }
    }

private fun validateHomeInjectionReferrerEnum(referrerClass: ClassDef) {
    val enumFieldNames =
        referrerClass.staticFields
            .filter { field ->
                AccessFlags.ENUM.isSet(field.accessFlags) &&
                    field.type == referrerClass.type
            }
            .map { it.name }
            .toSet()
    if (EXPECTED_LINK_ENUM_ENTRY !in enumFieldNames || EXPECTED_PUSH_ENUM_ENTRY !in enumFieldNames) {
        throw PatchException(
            "NewX HomeInjectionReferrer ${referrerClass.type} is missing expected LINK/PUSH entries: $enumFieldNames",
        )
    }
}
