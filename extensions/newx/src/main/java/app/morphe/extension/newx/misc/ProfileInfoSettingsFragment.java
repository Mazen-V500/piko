/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.crimera.settings.CustomScreenFragment;
import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.crimera.settings.SettingsUi;
import app.morphe.extension.newx.settings.NewXSettingsActivity;
import app.morphe.extension.newx.ui.Theme;
import app.morphe.extension.shared.StringRef;
import app.morphe.extension.shared.settings.BooleanSetting;
import app.morphe.extension.shared.settings.Setting;

/**
 * Custom Piko Settings screen for "NewX: More information on profile".
 * Pins the master switch above a divider, groups all child switches with summaries, and enforces
 * 2-level parent-child dependency disabling (master -> all children; extended fetch -> signals).
 */
@SuppressWarnings({"deprecation", "unused"})
public final class ProfileInfoSettingsFragment extends CustomScreenFragment {
    private static final float DISABLED_ALPHA = 0.42f;

    private static final ToggleSpec[] CHILD_SPECS = {
            new ToggleSpec("piko_newx_profile_info_settings_group_general",
                    ProfileInfoModels.SETTING_FETCH_EXTRA_STATS, "piko_newx_more_profile_info_fetch_extra_stats", true),
            new ToggleSpec(null, ProfileInfoModels.SETTING_ABOUT_ACCOUNT, "piko_newx_more_profile_info_about_account", false),

            new ToggleSpec("piko_newx_profile_info_settings_group_essential",
                    ProfileInfoModels.SETTING_SECTION_STATS, "piko_newx_more_profile_info_section_stats", true),
            new ToggleSpec(null, ProfileInfoModels.SETTING_SECTION_ACCOUNT, "piko_newx_more_profile_info_section_account", true),
            new ToggleSpec(null, ProfileInfoModels.SETTING_SECTION_RELATIONSHIP, "piko_newx_more_profile_info_section_relationship", true),

            new ToggleSpec("piko_newx_profile_info_settings_group_extended",
                    ProfileInfoModels.SETTING_SECTION_ACTIVITY, "piko_newx_more_profile_info_section_activity", false),
            new ToggleSpec(null, ProfileInfoModels.SETTING_SECTION_ADDITIONAL_COUNTS, "piko_newx_more_profile_info_section_additional_counts", false),
            new ToggleSpec(null, ProfileInfoModels.SETTING_SECTION_DETAILS, "piko_newx_more_profile_info_section_details", false),
            new ToggleSpec(null, ProfileInfoModels.SETTING_SECTION_SIGNALS, "piko_newx_more_profile_info_section_signals", false),
            new ToggleSpec(null, ProfileInfoModels.SETTING_SECTION_MEDIA_URLS, "piko_newx_more_profile_info_section_media_urls", false),
    };

    private final List<ToggleBinding> childBindings = new ArrayList<>();
    private final List<View> childGroupHeaders = new ArrayList<>();
    @Nullable private ToggleBinding masterBinding;
    @Nullable private ToggleBinding fetchExtraStatsBinding;
    private boolean syncingUi;

    @Override
    public View onCreateView(
            LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        Context context = requireContext();
        childBindings.clear();
        childGroupHeaders.clear();
        masterBinding = null;
        fetchExtraStatsBinding = null;

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(SettingsUi.backgroundColor(context));

        masterBinding = addToggleRow(
                context, root, ProfileInfoModels.SETTING_ENABLED, "piko_newx_more_profile_info", true, true);
        root.addView(SettingsUi.divider(context));

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, Theme.dpToPx(context, 4f), 0, Theme.dpToPx(context, 28f));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        boolean firstGroup = true;
        for (ToggleSpec spec : CHILD_SPECS) {
            if (spec.groupHeaderKey != null) {
                if (!firstGroup) content.addView(sectionDivider(context));
                TextView header = sectionHeader(context, spec.groupHeaderKey, firstGroup);
                childGroupHeaders.add(header);
                content.addView(header);
                firstGroup = false;
            }
            ToggleBinding binding = addToggleRow(context, content, spec.settingId, spec.keyPrefix, spec.defaultValue, false);
            if (ProfileInfoModels.SETTING_FETCH_EXTRA_STATS.equals(spec.settingId)) {
                fetchExtraStatsBinding = binding;
            }
        }

        refreshDependencyStates();
        return root;
    }

    @Override
    public void onResume() {
        super.onResume();
        Activity activity = getActivity();
        if (activity instanceof NewXSettingsActivity settingsActivity) {
            settingsActivity.setPageTitle(StringRef.str("piko_newx_group_profile_info_title"));
        }
        syncFromRegistry();
    }

    private Context requireContext() {
        Context context = getActivity();
        if (context == null) throw new IllegalStateException("Profile info settings activity is missing");
        return context;
    }

    private ToggleBinding addToggleRow(
            Context context, LinearLayout container, String settingId, String keyPrefix,
            boolean defaultValue, boolean isMaster
    ) {
        SettingsUi.SwitchRow row = SettingsUi.switchRow(
                context,
                StringRef.str(keyPrefix + "_title"),
                StringRef.str(keyPrefix + "_summary"),
                readBooleanSetting(settingId, defaultValue)
        );
        ToggleBinding binding = new ToggleBinding(settingId, defaultValue, row);
        row.setOnCheckedChangeListener(checked -> {
            if (syncingUi) return;
            if (!binding.effectivelyEnabled) {
                boolean persisted = readBooleanSetting(settingId, defaultValue);
                syncingUi = true;
                try {
                    if (row.isChecked() != persisted) row.setChecked(persisted, false);
                } finally {
                    syncingUi = false;
                }
                return;
            }
            saveBooleanSetting(settingId, checked);
            if (isMaster || ProfileInfoModels.SETTING_FETCH_EXTRA_STATS.equals(settingId)) {
                refreshDependencyStates();
            }
        });
        container.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (!isMaster) childBindings.add(binding);
        return binding;
    }

    private void syncFromRegistry() {
        syncingUi = true;
        try {
            if (masterBinding != null) {
                boolean masterEnabled = readBooleanSetting(ProfileInfoModels.SETTING_ENABLED, true);
                if (masterBinding.row.isChecked() != masterEnabled) {
                    masterBinding.row.setChecked(masterEnabled, false);
                }
            }
            for (ToggleBinding binding : childBindings) {
                boolean current = readBooleanSetting(binding.settingId, binding.defaultValue);
                if (binding.row.isChecked() != current) binding.row.setChecked(current, false);
            }
        } finally {
            syncingUi = false;
        }
        refreshDependencyStates();
    }

    private void refreshDependencyStates() {
        boolean masterEnabled = masterBinding != null
                ? masterBinding.row.isChecked()
                : readBooleanSetting(ProfileInfoModels.SETTING_ENABLED, true);
        boolean fetchExtraEnabled = fetchExtraStatsBinding != null
                ? fetchExtraStatsBinding.row.isChecked()
                : readBooleanSetting(ProfileInfoModels.SETTING_FETCH_EXTRA_STATS, true);

        for (ToggleBinding binding : childBindings) {
            boolean enabled = ProfileInfoModels.isSettingEffectivelyEnabled(
                    binding.settingId, masterEnabled, fetchExtraEnabled);
            binding.effectivelyEnabled = enabled;
            setViewTreeEnabled(binding.row, enabled);
            binding.row.setClickable(enabled);
            binding.row.setFocusable(enabled);
            binding.row.setAlpha(enabled ? 1.0f : DISABLED_ALPHA);
        }
        float headerAlpha = masterEnabled ? 1.0f : DISABLED_ALPHA;
        for (View header : childGroupHeaders) {
            header.setAlpha(headerAlpha);
        }
    }

    private static void setViewTreeEnabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        view.invalidate(); // SwitchControl checks isEnabled() in onDraw() without overriding setEnabled().
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                setViewTreeEnabled(group.getChildAt(i), enabled);
            }
        }
    }

    private static TextView sectionHeader(Context context, String titleKey, boolean isFirst) {
        TextView header = SettingsUi.summaryText(context);
        header.setText(StringRef.str(titleKey));
        header.setTextColor(Theme.primaryAccent(context));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setAllCaps(true);
        header.setGravity(Gravity.START);
        header.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        header.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        int hPad = Theme.dpToPx(context, 20f);
        header.setPadding(hPad, Theme.dpToPx(context, isFirst ? 12f : 16f), hPad, Theme.dpToPx(context, 6f));
        return header;
    }

    private static View sectionDivider(Context context) {
        View divider = SettingsUi.divider(context);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Theme.dpToPx(context, 0.75f)));
        lp.topMargin = Theme.dpToPx(context, 6f);
        divider.setLayoutParams(lp);
        return divider;
    }

    private static boolean readBooleanSetting(String settingId, boolean defaultValue) {
        Setting<?> s = SettingsRegistry.settingOrNull(settingId);
        return s instanceof BooleanSetting toggle ? Boolean.TRUE.equals(toggle.get()) : defaultValue;
    }

    private static void saveBooleanSetting(String settingId, boolean value) {
        Setting<?> s = SettingsRegistry.settingOrNull(settingId);
        if (s instanceof BooleanSetting toggle) toggle.save(value);
    }

    private static final class ToggleSpec {
        @Nullable final String groupHeaderKey;
        final String settingId, keyPrefix;
        final boolean defaultValue;

        ToggleSpec(@Nullable String groupHeaderKey, String settingId, String keyPrefix, boolean defaultValue) {
            this.groupHeaderKey = groupHeaderKey;
            this.settingId = settingId;
            this.keyPrefix = keyPrefix;
            this.defaultValue = defaultValue;
        }
    }

    private static final class ToggleBinding {
        final String settingId;
        final boolean defaultValue;
        final SettingsUi.SwitchRow row;
        boolean effectivelyEnabled = true;

        ToggleBinding(String settingId, boolean defaultValue, SettingsUi.SwitchRow row) {
            this.settingId = settingId;
            this.defaultValue = defaultValue;
            this.row = row;
        }
    }
}
