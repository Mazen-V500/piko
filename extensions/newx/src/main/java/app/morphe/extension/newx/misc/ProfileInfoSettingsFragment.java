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
 *
 * <p>Places the master switch at the top above a divider (matching Piko's other custom settings
 * screens), organizes the remaining toggles into three labeled groups with per-toggle summaries,
 * and enforces parent-child dependency disabling (both from the master switch and from
 * {@code Fetch extended profile data from X} to {@code Account signals & restrictions}).
 */
@SuppressWarnings({"deprecation", "unused"})
public final class ProfileInfoSettingsFragment extends CustomScreenFragment {
    private static final float DISABLED_ALPHA = 0.42f;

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

        // Master switch pinned above the scrollable child options (matching PostFilterFragment /
        // ForYouTopicFilterFragment) so users immediately see what controls the entire feature.
        masterBinding = addToggleRow(
                context,
                root,
                ProfileInfoModels.SETTING_ENABLED,
                "piko_newx_more_profile_info_title",
                "piko_newx_more_profile_info_summary",
                true,
                true
        );
        root.addView(SettingsUi.divider(context));

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
        ));

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, Theme.dpToPx(context, 4f), 0, Theme.dpToPx(context, 28f));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        // 1. Data sources
        TextView dataSourcesHeader = sectionHeader(context, "piko_newx_profile_info_settings_group_general", true);
        childGroupHeaders.add(dataSourcesHeader);
        content.addView(dataSourcesHeader);

        fetchExtraStatsBinding = addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_FETCH_EXTRA_STATS,
                "piko_newx_more_profile_info_fetch_extra_stats_title",
                "piko_newx_more_profile_info_fetch_extra_stats_summary",
                true,
                false
        );
        addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_ABOUT_ACCOUNT,
                "piko_newx_more_profile_info_about_account_title",
                "piko_newx_more_profile_info_about_account_summary",
                false,
                false
        );

        // 2. Essential sections (default ON)
        content.addView(sectionDivider(context));
        TextView essentialHeader = sectionHeader(context, "piko_newx_profile_info_settings_group_essential", false);
        childGroupHeaders.add(essentialHeader);
        content.addView(essentialHeader);

        addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_SECTION_STATS,
                "piko_newx_more_profile_info_section_stats_title",
                "piko_newx_more_profile_info_section_stats_summary",
                true,
                false
        );
        addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_SECTION_ACCOUNT,
                "piko_newx_more_profile_info_section_account_title",
                "piko_newx_more_profile_info_section_account_summary",
                true,
                false
        );
        addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_SECTION_RELATIONSHIP,
                "piko_newx_more_profile_info_section_relationship_title",
                "piko_newx_more_profile_info_section_relationship_summary",
                true,
                false
        );

        // 3. Extended sections (default OFF)
        content.addView(sectionDivider(context));
        TextView extendedHeader = sectionHeader(context, "piko_newx_profile_info_settings_group_extended", false);
        childGroupHeaders.add(extendedHeader);
        content.addView(extendedHeader);

        addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_SECTION_ACTIVITY,
                "piko_newx_more_profile_info_section_activity_title",
                "piko_newx_more_profile_info_section_activity_summary",
                false,
                false
        );
        addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_SECTION_ADDITIONAL_COUNTS,
                "piko_newx_more_profile_info_section_additional_counts_title",
                "piko_newx_more_profile_info_section_additional_counts_summary",
                false,
                false
        );
        addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_SECTION_DETAILS,
                "piko_newx_more_profile_info_section_details_title",
                "piko_newx_more_profile_info_section_details_summary",
                false,
                false
        );
        addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_SECTION_SIGNALS,
                "piko_newx_more_profile_info_section_signals_title",
                "piko_newx_more_profile_info_section_signals_summary",
                false,
                false
        );
        addToggleRow(
                context,
                content,
                ProfileInfoModels.SETTING_SECTION_MEDIA_URLS,
                "piko_newx_more_profile_info_section_media_urls_title",
                "piko_newx_more_profile_info_section_media_urls_summary",
                false,
                false
        );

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
        if (context == null) {
            throw new IllegalStateException("Profile info settings activity is missing");
        }
        return context;
    }

    private ToggleBinding addToggleRow(
            Context context,
            LinearLayout container,
            String settingId,
            String titleKey,
            String summaryKey,
            boolean defaultValue,
            boolean isMaster
    ) {
        boolean initialValue = readBooleanSetting(settingId, defaultValue);
        SettingsUi.SwitchRow row = SettingsUi.switchRow(
                context,
                StringRef.str(titleKey),
                StringRef.str(summaryKey),
                initialValue
        );
        ToggleBinding binding = new ToggleBinding(settingId, defaultValue, row);
        row.setOnCheckedChangeListener(checked -> {
            if (syncingUi) {
                return;
            }
            if (!binding.effectivelyEnabled) {
                boolean persisted = readBooleanSetting(settingId, defaultValue);
                syncingUi = true;
                try {
                    if (row.isChecked() != persisted) {
                        row.setChecked(persisted, false);
                    }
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
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        if (!isMaster) {
            childBindings.add(binding);
        }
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
            for (int i = 0; i < childBindings.size(); i++) {
                ToggleBinding binding = childBindings.get(i);
                boolean current = readBooleanSetting(binding.settingId, binding.defaultValue);
                if (binding.row.isChecked() != current) {
                    binding.row.setChecked(current, false);
                }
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
        boolean fetchExtraStatsEnabled = fetchExtraStatsBinding != null
                ? fetchExtraStatsBinding.row.isChecked()
                : readBooleanSetting(ProfileInfoModels.SETTING_FETCH_EXTRA_STATS, true);

        for (int i = 0; i < childBindings.size(); i++) {
            ToggleBinding binding = childBindings.get(i);
            boolean enabled = ProfileInfoModels.isSettingEffectivelyEnabled(
                    binding.settingId,
                    masterEnabled,
                    fetchExtraStatsEnabled
            );
            applyRowEnabledState(binding, enabled);
        }
        float headerAlpha = masterEnabled ? 1.0f : DISABLED_ALPHA;
        for (int i = 0; i < childGroupHeaders.size(); i++) {
            childGroupHeaders.get(i).setAlpha(headerAlpha);
        }
    }

    private static void applyRowEnabledState(ToggleBinding binding, boolean enabled) {
        binding.effectivelyEnabled = enabled;
        SettingsUi.SwitchRow row = binding.row;
        setViewTreeEnabled(row, enabled);
        row.setClickable(enabled);
        row.setFocusable(enabled);
        row.setAlpha(enabled ? 1.0f : DISABLED_ALPHA);
    }

    private static void setViewTreeEnabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        // SwitchControl draws its disabled state inside onDraw() without overriding setEnabled(),
        // so invalidate each descendant to update its visual state immediately.
        view.invalidate();
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                setViewTreeEnabled(group.getChildAt(i), enabled);
            }
        }
    }

    private static TextView sectionHeader(Context context, String titleResourceName, boolean isFirst) {
        TextView header = SettingsUi.summaryText(context);
        header.setText(StringRef.str(titleResourceName));
        header.setTextColor(Theme.primaryAccent(context));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setAllCaps(true);
        header.setGravity(Gravity.START);
        header.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        header.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        header.setPadding(
                Theme.dpToPx(context, 20f),
                Theme.dpToPx(context, isFirst ? 12f : 16f),
                Theme.dpToPx(context, 20f),
                Theme.dpToPx(context, 6f)
        );
        return header;
    }

    private static View sectionDivider(Context context) {
        View divider = SettingsUi.divider(context);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Theme.dpToPx(context, 0.75f))
        );
        params.topMargin = Theme.dpToPx(context, 6f);
        divider.setLayoutParams(params);
        return divider;
    }

    private static boolean readBooleanSetting(String settingId, boolean defaultValue) {
        Setting<?> setting = SettingsRegistry.settingOrNull(settingId);
        if (setting instanceof BooleanSetting toggle) {
            return Boolean.TRUE.equals(toggle.get());
        }
        return defaultValue;
    }

    private static void saveBooleanSetting(String settingId, boolean value) {
        Setting<?> setting = SettingsRegistry.settingOrNull(settingId);
        if (setting instanceof BooleanSetting toggle) {
            toggle.save(value);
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
