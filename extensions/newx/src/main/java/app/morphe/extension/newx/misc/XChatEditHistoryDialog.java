/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

import app.morphe.extension.newx.misc.XChatEditHistoryHelper.EditHistoryModel;
import app.morphe.extension.newx.misc.XChatEditHistoryHelper.EditRevision;
import app.morphe.extension.newx.misc.XChatEditHistoryHelper.StringLookup;
import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.newx.ui.Theme;
import app.morphe.extension.shared.Utils;

/**
 * Native programmatic Android dialog renderer for "NewX: Show X Chat edit history".
 *
 * <p>Uses X-native {@link Theme} colors, rounded version cards in chronological order
 * ({@code Original}, {@code Edit 1}, ..., {@code Current}), explicit
 * {@link View#TEXT_ALIGNMENT_VIEW_START} and {@link View#TEXT_DIRECTION_FIRST_STRONG} on message
 * bodies for clean RTL/BiDi rendering, and tap-to-copy cards with Toast feedback.
 */
final class XChatEditHistoryDialog {

    private XChatEditHistoryDialog() {
    }

    static void show(
            Activity activity,
            EditHistoryModel model,
            Locale locale,
            StringLookup strings
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        boolean dark = Theme.isDark(activity);
        int dialogTheme = dark
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;

        ScrollView scrollView = new ScrollView(activity);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        int horizontalPad = Theme.dpToPx(activity, 20f);
        int topPad = Theme.dpToPx(activity, 8f);
        int bottomPad = Theme.dpToPx(activity, 12f);
        container.setPadding(horizontalPad, topPad, horizontalPad, bottomPad);
        scrollView.addView(
                container,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                )
        );

        populateContent(activity, container, model, locale, strings);

        String title = strings.get("piko_newx_xchat_edit_history_dialog_title");
        String closeLabel = strings.get("piko_newx_xchat_edit_history_close");
        String copyAllLabel = strings.get("piko_newx_xchat_edit_history_copy_all");

        AlertDialog.Builder builder = new AlertDialog.Builder(activity, dialogTheme)
                .setTitle(title)
                .setView(scrollView)
                .setPositiveButton(closeLabel, null);

        if (model.copyAllText != null && !model.copyAllText.isEmpty()) {
            builder.setNegativeButton(copyAllLabel, (dialog, which) -> copyToClipboard(
                    activity,
                    title,
                    model.copyAllText,
                    strings.get("piko_newx_xchat_edit_history_copied_all")
            ));
        }

        AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
        applyDialogThemeColors(activity, dialog);
    }

    private static void populateContent(
            Activity activity,
            LinearLayout container,
            EditHistoryModel model,
            Locale locale,
            StringLookup strings
    ) {
        int primaryText = Theme.primaryText(activity);
        int secondaryText = Theme.secondaryText(activity);
        int accentColor = Theme.primaryAccent(activity);
        int dividerColor = Theme.dividerColor(activity);
        int hairlineColor = withAlpha(dividerColor, 140);
        int cardBackground = Theme.surfaceVariant(activity);
        int rippleColor = Theme.rippleColor(activity);
        int cardRadius = Theme.dpToPx(activity, 12f);
        int borderPx = Math.max(1, Theme.dpToPx(activity, 0.75f));
        int hairlinePx = Math.max(1, Theme.dpToPx(activity, 0.5f));
        int cardGap = Theme.dpToPx(activity, 10f);

        if (model.revisions.isEmpty()) {
            TextView emptyView = new TextView(activity);
            emptyView.setText(strings.get("piko_newx_xchat_edit_history_unavailable"));
            emptyView.setTextColor(secondaryText);
            emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            emptyView.setGravity(Gravity.START);
            emptyView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            emptyView.setTextDirection(View.TEXT_DIRECTION_LOCALE);
            int pad = Theme.dpToPx(activity, 14f);
            emptyView.setPadding(pad, pad, pad, pad);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(cardBackground);
            bg.setCornerRadius(cardRadius);
            bg.setStroke(borderPx, dividerColor);
            emptyView.setBackground(bg);

            container.addView(emptyView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));
            return;
        }

        if (model.summarySubtitle != null && !model.summarySubtitle.isEmpty()) {
            TextView subtitleView = new TextView(activity);
            subtitleView.setText(model.summarySubtitle);
            subtitleView.setTextColor(secondaryText);
            subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            subtitleView.setGravity(Gravity.START);
            subtitleView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            subtitleView.setTextDirection(View.TEXT_DIRECTION_LOCALE);
            LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            subtitleParams.bottomMargin = Theme.dpToPx(activity, 10f);
            container.addView(subtitleView, subtitleParams);
        }

        if (model.notice != null && !model.notice.isEmpty()) {
            TextView noticeView = new TextView(activity);
            noticeView.setText(model.notice);
            noticeView.setTextColor(secondaryText);
            noticeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            noticeView.setGravity(Gravity.START);
            noticeView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            noticeView.setTextDirection(View.TEXT_DIRECTION_LOCALE);
            int pad = Theme.dpToPx(activity, 12f);
            noticeView.setPadding(pad, pad, pad, pad);

            GradientDrawable noticeBg = new GradientDrawable();
            noticeBg.setColor(cardBackground);
            noticeBg.setCornerRadius(cardRadius);
            noticeBg.setStroke(borderPx, dividerColor);
            noticeView.setBackground(noticeBg);

            LinearLayout.LayoutParams noticeParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            noticeParams.bottomMargin = cardGap;
            container.addView(noticeView, noticeParams);
        }

        String tapToCopyHint = strings.get("piko_newx_xchat_edit_history_tap_to_copy");
        String copiedVersionTemplate = strings.get("piko_newx_xchat_edit_history_copied_version");

        for (int index = 0; index < model.revisions.size(); index++) {
            EditRevision revision = model.revisions.get(index);
            View card = createRevisionCard(
                    activity,
                    revision,
                    primaryText,
                    secondaryText,
                    accentColor,
                    dividerColor,
                    hairlineColor,
                    cardBackground,
                    rippleColor,
                    cardRadius,
                    borderPx,
                    hairlinePx,
                    tapToCopyHint,
                    copiedVersionTemplate,
                    locale
            );
            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (index > 0) {
                cardParams.topMargin = cardGap;
            }
            container.addView(card, cardParams);
        }
    }

    private static View createRevisionCard(
            Activity activity,
            EditRevision revision,
            int primaryText,
            int secondaryText,
            int accentColor,
            int dividerColor,
            int hairlineColor,
            int cardBackground,
            int rippleColor,
            int cardRadius,
            int borderPx,
            int hairlinePx,
            String tapToCopyHint,
            String copiedVersionTemplate,
            Locale locale
    ) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);

        int padH = Theme.dpToPx(activity, 12f);
        int padV = Theme.dpToPx(activity, 10f);
        card.setPadding(padH, padV, padH, padV);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(cardBackground);
        cardBg.setCornerRadius(cardRadius);
        cardBg.setStroke(borderPx, revision.isCurrent ? withAlpha(accentColor, 150) : dividerColor);

        boolean isCopyable = revision.copyText != null;
        if (isCopyable) {
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(Color.WHITE);
            mask.setCornerRadius(cardRadius);
            card.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), cardBg, mask));
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(view -> {
                String toastMessage = XChatEditHistoryHelper.formatString(
                        locale,
                        copiedVersionTemplate,
                        revision.badge
                );
                copyToClipboard(activity, revision.badge, revision.copyText, toastMessage);
            });
        } else {
            card.setBackground(cardBg);
        }
        card.setClipToOutline(true);

        // Top row: revision badge pill + tap-to-copy hint
        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView badgeView = new TextView(activity);
        badgeView.setText(revision.badge);
        badgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        badgeView.setTypeface(Typeface.DEFAULT_BOLD);
        badgeView.setSingleLine(true);
        badgeView.setTextColor(revision.isCurrent ? accentColor : primaryText);
        int badgePadH = Theme.dpToPx(activity, 8f);
        int badgePadV = Theme.dpToPx(activity, 2.5f);
        badgeView.setPadding(badgePadH, badgePadV, badgePadH, badgePadV);

        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setCornerRadius(Theme.dpToPx(activity, 999f));
        badgeBg.setColor(revision.isCurrent ? withAlpha(accentColor, 34) : withAlpha(dividerColor, 95));
        badgeView.setBackground(badgeBg);

        headerRow.addView(badgeView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        View spacer = new View(activity);
        headerRow.addView(spacer, new LinearLayout.LayoutParams(0, 0, 1f));

        if (isCopyable) {
            TextView hintView = new TextView(activity);
            hintView.setText(tapToCopyHint);
            hintView.setTextColor(withAlpha(accentColor, 200));
            hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            hintView.setSingleLine(true);
            headerRow.addView(hintView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));
        }

        card.addView(headerRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        // Timestamp line
        if (revision.timestampLine != null && !revision.timestampLine.isEmpty()) {
            TextView timestampView = new TextView(activity);
            timestampView.setText(revision.timestampLine);
            timestampView.setTextColor(secondaryText);
            timestampView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            timestampView.setGravity(Gravity.START);
            timestampView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            timestampView.setTextDirection(View.TEXT_DIRECTION_LOCALE);
            LinearLayout.LayoutParams tsParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            tsParams.topMargin = Theme.dpToPx(activity, 4f);
            card.addView(timestampView, tsParams);
        }

        // Subtle divider between metadata header and revision text
        View separator = new View(activity);
        separator.setBackgroundColor(hairlineColor);
        LinearLayout.LayoutParams sepParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                hairlinePx
        );
        sepParams.topMargin = Theme.dpToPx(activity, 8f);
        sepParams.bottomMargin = Theme.dpToPx(activity, 8f);
        card.addView(separator, sepParams);

        // Full message text with explicit start alignment & BiDi direction
        TextView bodyView = new TextView(activity);
        bodyView.setText(revision.displayText);
        bodyView.setTextColor(revision.isEmptyPlaceholder ? secondaryText : primaryText);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        if (revision.isEmptyPlaceholder) {
            bodyView.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
        }
        bodyView.setLineSpacing(0f, 1.2f);
        bodyView.setGravity(Gravity.START);
        bodyView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        bodyView.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        if (!isCopyable) {
            bodyView.setTextIsSelectable(true);
        }

        card.addView(bodyView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        return card;
    }

    private static void applyDialogThemeColors(Activity activity, AlertDialog dialog) {
        Window window = dialog.getWindow();
        if (window != null) {
            GradientDrawable background = new GradientDrawable();
            background.setColor(Theme.surfaceContainerHigh(activity));
            background.setCornerRadius(Theme.dpToPx(activity, 20f));
            window.setBackgroundDrawable(background);
        }
        int accent = Theme.primaryAccent(activity);
        TextView positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (positiveButton != null) {
            positiveButton.setTextColor(accent);
        }
        TextView negativeButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (negativeButton != null) {
            negativeButton.setTextColor(accent);
        }
    }

    private static void copyToClipboard(Context context, String label, String value, String toastMessage) {
        try {
            ClipboardManager clipboard =
                    (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) {
                return;
            }
            clipboard.setPrimaryClip(ClipData.newPlainText(label, value));
            Utils.showToastShort(toastMessage);
        } catch (Throwable t) {
            NewXLogger.printException(() -> "Failed to copy X Chat edit history to clipboard", t);
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
