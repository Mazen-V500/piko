/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.profileinfo

import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.misc.extension.newXInitHook
import app.crimera.patches.newx.models.fieldForToStringName
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.Constants.PROFILE_INFO_HELPER_DESCRIPTOR
import app.crimera.patches.newx.utils.Constants.PROFILE_INFO_SETTINGS_FRAGMENT_DESCRIPTOR
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.customScreen
import app.crimera.patches.settings.settingStrings
import app.crimera.patches.settings.toggle
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.proxy.mutableTypes.MutableClass
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val NEWX_UTILS_INIT_METHOD = "$NEWX_UTILS_DESCRIPTOR->initialize($CONTEXT_DESCRIPTOR)V"

private val PROFILE_INFO_TOGGLES =
    listOf(
        Triple("newx.profile.more_profile_info", "piko_newx_more_profile_info", true),
        Triple("newx.profile.more_profile_info.fetch_extra_stats", "piko_newx_more_profile_info_fetch_extra_stats", true),
        Triple("newx.profile.more_profile_info.about_account", "piko_newx_more_profile_info_about_account", false),
        Triple("newx.profile.more_profile_info.section_stats", "piko_newx_more_profile_info_section_stats", true),
        Triple("newx.profile.more_profile_info.section_account", "piko_newx_more_profile_info_section_account", true),
        Triple("newx.profile.more_profile_info.section_relationship", "piko_newx_more_profile_info_section_relationship", true),
        Triple("newx.profile.more_profile_info.section_activity", "piko_newx_more_profile_info_section_activity", false),
        Triple("newx.profile.more_profile_info.section_additional_counts", "piko_newx_more_profile_info_section_additional_counts", false),
        Triple("newx.profile.more_profile_info.section_details", "piko_newx_more_profile_info_section_details", false),
        Triple("newx.profile.more_profile_info.section_signals", "piko_newx_more_profile_info_section_signals", false),
        Triple("newx.profile.more_profile_info.section_media_urls", "piko_newx_more_profile_info_section_media_urls", false),
    )

@Suppress("unused")
val newXMoreProfileInfoPatch =
    patch(
        name = "NewX: More information on profile",
        description = "Adds a Profile info option to the profile overflow menu showing customizable account stats and details.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        dependsOn(newXExtensionPatch)

        newXSettings {
            category(Categories.POST_ACTIONS_MEDIA) {
                customScreen(
                    id = "newx.post_actions_media.profile_info",
                    strings =
                        settingStrings(
                            "piko_newx_group_profile_info_title",
                            summary = "piko_newx_group_profile_info_summary",
                        ),
                    order = 325,
                    fragmentClassDescriptor = PROFILE_INFO_SETTINGS_FRAGMENT_DESCRIPTOR,
                    iconResourceName = INFO_ICON_DRAWABLE,
                )
                PROFILE_INFO_TOGGLES.forEachIndexed { index, (id, keyPrefix, defaultValue) ->
                    toggle(
                        id = id,
                        strings = settingStrings("${keyPrefix}_title", summary = "${keyPrefix}_summary"),
                        order = 326 + index,
                        defaultValue = defaultValue,
                        visible = false,
                    )
                }
            }
        }

        execute {
            val classLookup: (String) -> ClassDef? = { descriptor -> classDefByOrNull(descriptor) }

            val profileUserToString =
                requireExactlyOne(
                    "NewX ProfileUser.toString",
                    ProfileUserToStringFingerprint.matchAllOrNull().orEmpty(),
                ) { it.classDef.type }
            val profileUserType = profileUserToString.classDef.type

            val menuItemModel = resolveProfileMenuItemModel()
            val menuItemsModel = resolveProfileMenuItemsModel(classLookup)

            val successMatch =
                requireExactlyOne(
                    "NewX ProfileHeaderState.Success.toString",
                    ProfileHeaderStateSuccessToStringFingerprint.matchAllOrNull().orEmpty(),
                ) { it.classDef.type }
            val successType = successMatch.classDef.type
            val successProfileUserField = successMatch.originalMethod.fieldForToStringName("profileUser")
            val successMenuItemsField = successMatch.originalMethod.fieldForToStringName("menuItems")
            if (successProfileUserField.type != profileUserType) {
                throw PatchException(
                    "NewX ProfileHeaderState.Success.profileUser has unexpected type: ${successProfileUserField.type}",
                )
            }
            if (successMenuItemsField.type != menuItemsModel.type) {
                throw PatchException(
                    "NewX ProfileHeaderState.Success.menuItems has unexpected type: ${successMenuItemsField.type}",
                )
            }

            val presenterDispatch = resolvePresenterDispatch(menuItemModel.headerEventType, successType)
            attachHeaderEventInterface(menuItemModel.headerEventType)
            wireNewXUtilsInitIfNeeded()

            val helperClass = mutableClassDefBy(PROFILE_INFO_HELPER_DESCRIPTOR)
            patchMenuAndPresenterBridges(
                helperClass = helperClass,
                menuItem = menuItemModel,
                menuItems = menuItemsModel,
                successType = successType,
                successProfileUserField = successProfileUserField,
                presenter = presenterDispatch,
            )

            // Optional authenticated session bridges (each degrades gracefully on future X builds).
            val presenterSession =
                resolveAndPatchOptional(
                    helperClass = helperClass,
                    statusBridge = "getSessionBridgeStatus",
                    resolve = { resolveOptionalPresenterSession(presenterDispatch.presenterType, classLookup) },
                    patch = { patchPresenterSessionBridges(helperClass, presenterDispatch.presenterType, it) },
                )
            if (presenterSession == null) {
                patchStringConstantGetter(helperClass, "getOkHttpBridgeStatus", "skipped(session-failed)")
                patchStringConstantGetter(helperClass, "getGraphQlFallbackBridgeStatus", "skipped(session-failed)")
                patchStringConstantGetter(helperClass, "getAboutProfileBridgeStatus", "skipped(session-failed)")
            } else {
                resolveAndPatchOptional(
                    helperClass = helperClass,
                    statusBridge = "getOkHttpBridgeStatus",
                    resolve = { resolveOptionalOkHttpBridge(presenterSession, classLookup) },
                    patch = { patchOkHttpBridges(helperClass, it) },
                )
                when (val coroutineRes = runOptionalResolver { resolveOptionalCoroutineRuntime(classLookup) }) {
                    is OptionalResolution.Failed -> {
                        val reason = "patch-failed:${coroutineRes.reason}"
                        patchStringConstantGetter(helperClass, "getGraphQlFallbackBridgeStatus", reason)
                        patchStringConstantGetter(helperClass, "getAboutProfileBridgeStatus", reason)
                    }
                    is OptionalResolution.Resolved -> {
                        patchCoroutineRuntimeBridges(helperClass, coroutineRes.value)
                        resolveAndPatchOptional(
                            helperClass = helperClass,
                            statusBridge = "getGraphQlFallbackBridgeStatus",
                            resolve = { resolveOptionalNativeMediaCountFallback(presenterSession, classLookup) },
                            patch = { patchNativeMediaCountFallbackBridges(helperClass, it) },
                        )
                        resolveAndPatchOptional(
                            helperClass = helperClass,
                            statusBridge = "getAboutProfileBridgeStatus",
                            resolve = { resolveOptionalAboutProfileQuery(presenterSession, classLookup) },
                            patch = { patchAboutProfileBridges(helperClass, it) },
                        )
                    }
                }
            }

            patchProfileUserBridges(
                helperClass = helperClass,
                profileUserType = profileUserType,
                profileUserToString = profileUserToString.originalMethod,
                classLookup = classLookup,
            )
            injectSuccessMenuItemsHook(successType = successType, menuItemsField = successMenuItemsField)
            injectPresenterEventHook(presenterDispatch.method)
        }
    }

private inline fun <T> resolveAndPatchOptional(
    helperClass: MutableClass,
    statusBridge: String,
    resolve: () -> T,
    patch: (T) -> Unit,
): T? =
    when (val resolution = runOptionalResolver(resolve)) {
        is OptionalResolution.Resolved -> {
            patchStringConstantGetter(helperClass, statusBridge, "ok")
            patch(resolution.value)
            resolution.value
        }
        is OptionalResolution.Failed -> {
            patchStringConstantGetter(helperClass, statusBridge, "patch-failed:${resolution.reason}")
            null
        }
    }

private fun wireNewXUtilsInitIfNeeded() {
    val applicationOnCreate = newXInitHook.fingerprint.method
    val alreadyInitialized =
        applicationOnCreate.instructions.any { insn ->
            insn.opcode == Opcode.INVOKE_STATIC &&
                insn.getReference<MethodReference>()?.toString() == NEWX_UTILS_INIT_METHOD
        }
    if (!alreadyInitialized) {
        applicationOnCreate.insertHook(0, relocateBranchTargets = false) {
            invokeStatic(methodReference(NEWX_UTILS_INIT_METHOD), applicationOnCreate.p0Register)
        }
    }
}
