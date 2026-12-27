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
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.Constants.PROFILE_INFO_HELPER_DESCRIPTOR
import app.crimera.patches.newx.utils.Constants.PROFILE_INFO_SETTINGS_FRAGMENT_DESCRIPTOR
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.customScreen
import app.crimera.patches.settings.settingStrings
import app.crimera.patches.settings.toggle
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.p0Register
import com.android.tools.smali.dexlib2.iface.ClassDef

@Suppress("unused")
val newXMoreProfileInfoPatch =
    patch(
        name = "NewX: More information on profile",
        description = "Adds a Profile info option to the profile overflow menu showing customizable account stats and details.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        newXSettings {
            category(Categories.POST_ACTIONS_MEDIA) {
                // Dedicated custom screen organizes all 11 toggles into 3 labeled groups with
                // per-toggle descriptions and master-switch gating.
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
                // Hidden registry toggles back the custom screen so Piko Settings backup/restore
                // persists every option automatically without cluttering the parent category list.
                toggle(
                    id = "newx.profile.more_profile_info",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_title",
                            summary = "piko_newx_more_profile_info_summary",
                        ),
                    order = 326,
                    defaultValue = true,
                    visible = false,
                )
                toggle(
                    id = "newx.profile.more_profile_info.fetch_extra_stats",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_fetch_extra_stats_title",
                            summary = "piko_newx_more_profile_info_fetch_extra_stats_summary",
                        ),
                    order = 327,
                    defaultValue = true,
                    visible = false,
                )
                toggle(
                    id = "newx.profile.more_profile_info.about_account",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_about_account_title",
                            summary = "piko_newx_more_profile_info_about_account_summary",
                        ),
                    order = 328,
                    defaultValue = false,
                    visible = false,
                )
                // Essential sections: enabled by default
                toggle(
                    id = "newx.profile.more_profile_info.section_stats",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_section_stats_title",
                            summary = "piko_newx_more_profile_info_section_stats_summary",
                        ),
                    order = 329,
                    defaultValue = true,
                    visible = false,
                )
                toggle(
                    id = "newx.profile.more_profile_info.section_account",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_section_account_title",
                            summary = "piko_newx_more_profile_info_section_account_summary",
                        ),
                    order = 330,
                    defaultValue = true,
                    visible = false,
                )
                toggle(
                    id = "newx.profile.more_profile_info.section_relationship",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_section_relationship_title",
                            summary = "piko_newx_more_profile_info_section_relationship_summary",
                        ),
                    order = 331,
                    defaultValue = true,
                    visible = false,
                )
                // Extended sections: disabled by default
                toggle(
                    id = "newx.profile.more_profile_info.section_activity",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_section_activity_title",
                            summary = "piko_newx_more_profile_info_section_activity_summary",
                        ),
                    order = 332,
                    defaultValue = false,
                    visible = false,
                )
                toggle(
                    id = "newx.profile.more_profile_info.section_additional_counts",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_section_additional_counts_title",
                            summary = "piko_newx_more_profile_info_section_additional_counts_summary",
                        ),
                    order = 333,
                    defaultValue = false,
                    visible = false,
                )
                toggle(
                    id = "newx.profile.more_profile_info.section_details",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_section_details_title",
                            summary = "piko_newx_more_profile_info_section_details_summary",
                        ),
                    order = 334,
                    defaultValue = false,
                    visible = false,
                )
                toggle(
                    id = "newx.profile.more_profile_info.section_signals",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_section_signals_title",
                            summary = "piko_newx_more_profile_info_section_signals_summary",
                        ),
                    order = 335,
                    defaultValue = false,
                    visible = false,
                )
                toggle(
                    id = "newx.profile.more_profile_info.section_media_urls",
                    strings =
                        settingStrings(
                            "piko_newx_more_profile_info_section_media_urls_title",
                            summary = "piko_newx_more_profile_info_section_media_urls_summary",
                        ),
                    order = 336,
                    defaultValue = false,
                    visible = false,
                )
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
            val profileUserTokens = extractToStringTokens(profileUserToString.originalMethod, classLookup)

            val menuItemModel = resolveProfileMenuItemModel(classLookup)
            val menuItemsModel = resolveProfileMenuItemsModel(classLookup)

            val successMatch =
                requireExactlyOne(
                    "NewX ProfileHeaderState.Success.toString",
                    ProfileHeaderStateSuccessToStringFingerprint.matchAllOrNull().orEmpty(),
                ) { it.classDef.type }
            val successType = successMatch.classDef.type
            val successTokens = extractToStringTokens(successMatch.originalMethod, classLookup)
            val successProfileUserField = requireTokenField(successTokens, "Success(profileUser=", "Success.profileUser")
            val successMenuItemsField = requireTokenField(successTokens, ", menuItems=", "Success.menuItems")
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

            // Attach NewX's ProfileHeaderEvent interface to our marker singleton event.
            attachHeaderEventInterface(menuItemModel.headerEventType)

            // Wire Application.onCreate -> NewXUtils.initialize(Context) so Activity fallback tracking is active.
            val applicationOnCreate = newXInitHook.fingerprint.method
            applicationOnCreate.insertHook(0, relocateBranchTargets = false) {
                invokeStatic(
                    methodReference("$NEWX_UTILS_DESCRIPTOR->initialize($CONTEXT_DESCRIPTOR)V"),
                    applicationOnCreate.p0Register,
                )
            }

            // Populate zero-reflection bridges on ProfileInfoHelper.
            val helperClass = mutableClassDefBy(PROFILE_INFO_HELPER_DESCRIPTOR)
            patchMenuAndPresenterBridges(
                helperClass = helperClass,
                menuItem = menuItemModel,
                menuItems = menuItemsModel,
                successType = successType,
                successProfileUserField = successProfileUserField,
                presenter = presenterDispatch,
            )

            // Optional authenticated session bridges (each degrades gracefully on older/future X
            // updates, recording patch-time status for Logcat diagnostics only).
            when (
                val sessionResolution =
                    runOptionalResolver { resolveOptionalPresenterSession(presenterDispatch.presenterType, classLookup) }
            ) {
                is OptionalResolution.Failed -> {
                    patchStringConstantGetter(helperClass, "getSessionBridgeStatus", "patch-failed:${sessionResolution.reason}")
                    patchStringConstantGetter(helperClass, "getOkHttpBridgeStatus", "skipped(session-failed)")
                    patchStringConstantGetter(helperClass, "getGraphQlFallbackBridgeStatus", "skipped(session-failed)")
                    patchStringConstantGetter(helperClass, "getAboutProfileBridgeStatus", "skipped(session-failed)")
                }

                is OptionalResolution.Resolved -> {
                    val presenterSession = sessionResolution.value
                    patchStringConstantGetter(helperClass, "getSessionBridgeStatus", "ok")
                    patchPresenterSessionBridges(
                        helperClass = helperClass,
                        presenterType = presenterDispatch.presenterType,
                        session = presenterSession,
                    )

                    when (
                        val okHttpResolution =
                            runOptionalResolver { resolveOptionalOkHttpBridge(presenterSession, classLookup) }
                    ) {
                        is OptionalResolution.Resolved -> {
                            patchStringConstantGetter(helperClass, "getOkHttpBridgeStatus", "ok")
                            patchOkHttpBridges(helperClass = helperClass, okHttp = okHttpResolution.value)
                        }

                        is OptionalResolution.Failed -> {
                            patchStringConstantGetter(
                                helperClass,
                                "getOkHttpBridgeStatus",
                                "patch-failed:${okHttpResolution.reason}",
                            )
                        }
                    }

                    when (
                        val coroutineResolution =
                            runOptionalResolver { resolveOptionalCoroutineRuntime(classLookup) }
                    ) {
                        is OptionalResolution.Failed -> {
                            val reason = "patch-failed:${coroutineResolution.reason}"
                            patchStringConstantGetter(helperClass, "getGraphQlFallbackBridgeStatus", reason)
                            patchStringConstantGetter(helperClass, "getAboutProfileBridgeStatus", reason)
                        }

                        is OptionalResolution.Resolved -> {
                            patchCoroutineRuntimeBridges(
                                helperClass = helperClass,
                                runtime = coroutineResolution.value,
                            )

                            when (
                                val mediaFallbackResolution =
                                    runOptionalResolver {
                                        resolveOptionalNativeMediaCountFallback(presenterSession, classLookup)
                                    }
                            ) {
                                is OptionalResolution.Resolved -> {
                                    patchStringConstantGetter(helperClass, "getGraphQlFallbackBridgeStatus", "ok")
                                    patchNativeMediaCountFallbackBridges(
                                        helperClass = helperClass,
                                        mediaQuery = mediaFallbackResolution.value,
                                    )
                                }

                                is OptionalResolution.Failed -> {
                                    patchStringConstantGetter(
                                        helperClass,
                                        "getGraphQlFallbackBridgeStatus",
                                        "patch-failed:${mediaFallbackResolution.reason}",
                                    )
                                }
                            }

                            when (
                                val aboutResolution =
                                    runOptionalResolver {
                                        resolveOptionalAboutProfileQuery(presenterSession, classLookup)
                                    }
                            ) {
                                is OptionalResolution.Resolved -> {
                                    patchStringConstantGetter(helperClass, "getAboutProfileBridgeStatus", "ok")
                                    patchAboutProfileBridges(
                                        helperClass = helperClass,
                                        aboutQuery = aboutResolution.value,
                                    )
                                }

                                is OptionalResolution.Failed -> {
                                    patchStringConstantGetter(
                                        helperClass,
                                        "getAboutProfileBridgeStatus",
                                        "patch-failed:${aboutResolution.reason}",
                                    )
                                }
                            }
                        }
                    }
                }
            }

            patchProfileUserBridges(
                helperClass = helperClass,
                profileUserType = profileUserType,
                profileUserTokens = profileUserTokens,
                classLookup = classLookup,
            )

            // Hook ProfileHeaderState.Success.<init> right before storing menuItems.
            injectSuccessMenuItemsHook(
                successType = successType,
                menuItemsField = successMenuItemsField,
            )

            // Hook ProfileHeaderPresenter event dispatcher at entry to intercept ProfileInfoMenuEvent.
            injectPresenterEventHook(presenterDispatch.method)
        }
    }
