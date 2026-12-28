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

import java.lang.ref.WeakReference;
import java.util.Locale;

import app.morphe.extension.newx.misc.XChatEditHistoryHelper.EditHistoryModel;
import app.morphe.extension.newx.misc.XChatEditHistoryHelper.EditRevision;
import app.morphe.extension.newx.misc.XChatEditHistoryHelper.StringLookup;
import app.morphe.extension.newx.ui.Theme;
import app.morphe.extension.shared.Utils;

/**
 * Native programmatic Android dialog renderer for "NewX: Show X Chat edit history".
 *
 * <p>Uses X-native {@link Theme} colors, rounded version cards in chronological order, explicit
 * RTL/BiDi alignment on message bodies, single-instance dialog guard, and Binder-safe tap-to-copy.
 */
final class XChatEditHistoryDialog {
    private static WeakReference<AlertDialog> activeDialogRef = new WeakReference<>(null);
    private static WeakReference<Activity> activeActivityRef = new WeakReference<>(null);

    private XChatEditHistoryDialog() {
    }

    private static final class Style {
        final int primaryText, secondaryText, accent, divider, hairline, cardBg, ripple;
        final int cardRadius, borderPx, hairlinePx, cardGap, padH, padV;
        final String tapToCopyHint, copiedVersionTpl;

        Style(Activity a, StringLookup strings) {
            primaryText = Theme.primaryText(a);
            secondaryText = Theme.secondaryText(a);
            accent = Theme.primaryAccent(a);
            divider = Theme.dividerColor(a);
            hairline = withAlpha(divider, 140);
            cardBg = Theme.surfaceVariant(a);
            ripple = Theme.rippleColor(a);
            cardRadius = Theme.dpToPx(a, 12f);
            borderPx = Math.max(1, Theme.dpToPx(a, 0.75f));
            hairlinePx = Math.max(1, Theme.dpToPx(a, 0.5f));
            cardGap = Theme.dpToPx(a, 10f);
            padH = Theme.dpToPx(a, 12f);
            padV = Theme.dpToPx(a, 10f);
            tapToCopyHint = strings.get("piko_newx_xchat_edit_history_tap_to_copy");
            copiedVersionTpl = strings.get("piko_newx_xchat_edit_history_copied_version");
        }
    }

    static void show(Activity activity, EditHistoryModel model, Locale locale, StringLookup strings) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            XChatEditHistoryHelper.resetClickDebounce();
            return;
        }
        AlertDialog existing = activeDialogRef.get();
        if (existing != null && existing.isShowing()) {
            if (activeActivityRef.get() == activity) return;
            try {
                existing.dismiss();
            } catch (Throwable ignored) {
            }
        }

        int dialogTheme = Theme.isDark(activity)
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;

        ScrollView scrollView = new ScrollView(activity);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        int hPad = Theme.dpToPx(activity, 20f);
        container.setPadding(hPad, Theme.dpToPx(activity, 8f), hPad, Theme.dpToPx(activity, 12f));
        scrollView.addView(container, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        populateContent(activity, container, model, locale, strings);

        String title = strings.get("piko_newx_xchat_edit_history_dialog_title");
        AlertDialog.Builder builder = new AlertDialog.Builder(activity, dialogTheme)
                .setTitle(title)
                .setView(scrollView)
                .setPositiveButton(strings.get("piko_newx_xchat_edit_history_close"), null);

        if (model.copyAllText != null && !model.copyAllText.isEmpty()) {
            builder.setNegativeButton(strings.get("piko_newx_xchat_edit_history_copy_all"), (d, w) ->
                    copyToClipboard(activity, title, model.copyAllText,
                            strings.get("piko_newx_xchat_edit_history_copied_all")));
        }

        AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(ignored -> {
            if (activeDialogRef.get() == dialog) {
                activeDialogRef = new WeakReference<>(null);
                activeActivityRef = new WeakReference<>(null);
            }
            XChatEditHistoryHelper.resetClickDebounce();
        });
        activeDialogRef = new WeakReference<>(dialog);
        activeActivityRef = new WeakReference<>(activity);
        dialog.show();
        applyDialogThemeColors(activity, dialog);
    }

    private static void populateContent(
            Activity a, LinearLayout container, EditHistoryModel model, Locale locale, StringLookup strings
    ) {
        Style s = new Style(a, strings);

        if (model.revisions.isEmpty()) {
            container.addView(
                    boxedMessage(a, strings.get("piko_newx_xchat_edit_history_unavailable"), 13.5f, Theme.dpToPx(a, 14f), s),
                    matchWrap()
            );
            return;
        }

        if (model.summarySubtitle != null && !model.summarySubtitle.isEmpty()) {
            TextView subtitle = startText(a, model.summarySubtitle, s.secondaryText, 12.5f, View.TEXT_DIRECTION_LOCALE);
            LinearLayout.LayoutParams lp = matchWrap();
            lp.bottomMargin = s.cardGap;
            container.addView(subtitle, lp);
        }

        if (model.notice != null && !model.notice.isEmpty()) {
            LinearLayout.LayoutParams lp = matchWrap();
            lp.bottomMargin = s.cardGap;
            container.addView(boxedMessage(a, model.notice, 13f, s.padH, s), lp);
        }

        for (int i = 0; i < model.revisions.size(); i++) {
            LinearLayout.LayoutParams lp = matchWrap();
            if (i > 0) lp.topMargin = s.cardGap;
            container.addView(createRevisionCard(a, model.revisions.get(i), s, locale), lp);
        }
    }

    private static View createRevisionCard(Activity a, EditRevision rev, Style s, Locale locale) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(s.padH, s.padV, s.padH, s.padV);

        int stroke = rev.isCurrent ? withAlpha(s.accent, 150) : s.divider;
        GradientDrawable cardBg = roundedBox(s.cardBg, s.cardRadius, s.borderPx, stroke);

        boolean copyable = rev.copyText != null;
        if (copyable) {
            GradientDrawable mask = roundedBox(Color.WHITE, s.cardRadius, 0, 0);
            card.setBackground(new RippleDrawable(ColorStateList.valueOf(s.ripple), cardBg, mask));
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(v -> copyToClipboard(
                    a, rev.badge, rev.copyText,
                    XChatEditHistoryHelper.formatString(locale, s.copiedVersionTpl, rev.badge)
            ));
        } else {
            card.setBackground(cardBg);
        }
        card.setClipToOutline(true);

        // Top row: badge pill + tap-to-copy hint
        LinearLayout headerRow = new LinearLayout(a);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView badge = new TextView(a);
        badge.setText(rev.badge);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setSingleLine(true);
        badge.setTextColor(rev.isCurrent ? s.accent : s.primaryText);
        int badgeH = Theme.dpToPx(a, 8f);
        int badgeV = Theme.dpToPx(a, 2.5f);
        badge.setPadding(badgeH, badgeV, badgeH, badgeV);
        badge.setBackground(roundedBox(
                rev.isCurrent ? withAlpha(s.accent, 34) : withAlpha(s.divider, 95),
                Theme.dpToPx(a, 999f), 0, 0
        ));
        headerRow.addView(badge, wrapWrap());
        headerRow.addView(new View(a), new LinearLayout.LayoutParams(0, 0, 1f));

        if (copyable) {
            TextView hint = new TextView(a);
            hint.setText(s.tapToCopyHint);
            hint.setTextColor(withAlpha(s.accent, 200));
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            hint.setSingleLine(true);
            headerRow.addView(hint, wrapWrap());
        }
        card.addView(headerRow, matchWrap());

        if (rev.timestampLine != null && !rev.timestampLine.isEmpty()) {
            TextView ts = startText(a, rev.timestampLine, s.secondaryText, 11.5f, View.TEXT_DIRECTION_LOCALE);
            LinearLayout.LayoutParams lp = matchWrap();
            lp.topMargin = Theme.dpToPx(a, 4f);
            card.addView(ts, lp);
        }

        View separator = new View(a);
        separator.setBackgroundColor(s.hairline);
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, s.hairlinePx);
        int sepGap = Theme.dpToPx(a, 8f);
        sepLp.topMargin = sepGap;
        sepLp.bottomMargin = sepGap;
        card.addView(separator, sepLp);

        TextView body = startText(
                a, rev.displayText, rev.isEmptyPlaceholder ? s.secondaryText : s.primaryText,
                14f, View.TEXT_DIRECTION_FIRST_STRONG
        );
        if (rev.isEmptyPlaceholder) body.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
        body.setLineSpacing(0f, 1.2f);
        if (!copyable) body.setTextIsSelectable(true);
        card.addView(body, matchWrap());

        return card;
    }

    private static TextView boxedMessage(Activity a, String text, float sp, int pad, Style s) {
        TextView tv = startText(a, text, s.secondaryText, sp, View.TEXT_DIRECTION_LOCALE);
        tv.setPadding(pad, pad, pad, pad);
        tv.setBackground(roundedBox(s.cardBg, s.cardRadius, s.borderPx, s.divider));
        return tv;
    }

    private static TextView startText(Activity a, String text, int color, float sp, int direction) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setGravity(Gravity.START);
        tv.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        tv.setTextDirection(direction);
        return tv;
    }

    private static GradientDrawable roundedBox(int fill, float radius, int strokePx, int strokeColor) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(radius);
        if (strokePx > 0) bg.setStroke(strokePx, strokeColor);
        return bg;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static void applyDialogThemeColors(Activity activity, AlertDialog dialog) {
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(roundedBox(Theme.surfaceContainerHigh(activity), Theme.dpToPx(activity, 20f), 0, 0));
        }
        int accent = Theme.primaryAccent(activity);
        for (int buttonId : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE}) {
            TextView button = dialog.getButton(buttonId);
            if (button != null) button.setTextColor(accent);
        }
    }

    private static void copyToClipboard(Context context, String label, String value, String toastMessage) {
        try {
            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            String bounded = XChatEditHistoryHelper.truncateForClipboard(value);
            clipboard.setPrimaryClip(ClipData.newPlainText(label, bounded));
            Utils.showToastShort(toastMessage);
        } catch (Throwable t) {
            XChatEditHistoryHelper.logErrorSafe("Failed to copy X Chat edit history to clipboard", t);
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
