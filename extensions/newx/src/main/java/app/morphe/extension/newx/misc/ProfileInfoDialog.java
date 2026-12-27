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
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.newx.misc.ProfileInfoModels.DialogModel;
import app.morphe.extension.newx.misc.ProfileInfoModels.Row;
import app.morphe.extension.newx.misc.ProfileInfoModels.Section;
import app.morphe.extension.newx.misc.ProfileInfoModels.StatTile;
import app.morphe.extension.newx.misc.ProfileInfoModels.StringLookup;
import app.morphe.extension.newx.ui.Theme;
import app.morphe.extension.shared.Utils;

/**
 * Native programmatic Android dialog renderer for "NewX: More information on profile".
 */
final class ProfileInfoDialog {
    private static final String LOG_TAG = "PikoProfileInfo";

    private ProfileInfoDialog() {
    }

    static DialogHandle show(
            Activity activity,
            DialogModel initialModel,
            String userIdForButton,
            Locale locale,
            StringLookup strings
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;

        int dialogTheme = Theme.isDark(activity)
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;

        ScrollView scrollView = new ScrollView(activity);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int hPad = Theme.dpToPx(activity, 20f);
        content.setPadding(hPad, Theme.dpToPx(activity, 10f), hPad, Theme.dpToPx(activity, 12f));
        scrollView.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        DialogModel[] currentModel = new DialogModel[]{initialModel};
        populateContent(activity, content, initialModel, locale, strings);

        String copySummaryLabel = strings.get("piko_newx_profile_info_copy_summary");
        AlertDialog.Builder builder = new AlertDialog.Builder(activity, dialogTheme)
                .setTitle(strings.get("piko_newx_profile_info_dialog_title"))
                .setView(scrollView)
                .setPositiveButton(strings.get("piko_newx_profile_info_close"), null)
                .setNegativeButton(copySummaryLabel, (d, w) -> {
                    String summary = ProfileInfoModels.buildCopySummaryText(currentModel[0]);
                    if (!summary.isEmpty()) {
                        copyToClipboard(activity, copySummaryLabel, summary,
                                strings.get("piko_newx_profile_info_copied_summary"));
                    }
                });

        if (userIdForButton != null) {
            builder.setNeutralButton(strings.get("piko_newx_profile_info_copy_id"), (d, w) -> copyToClipboard(
                    activity, strings.get("piko_newx_profile_info_label_user_id"), userIdForButton,
                    strings.get("piko_newx_profile_info_copied_id")));
        }

        AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(true);
        DialogHandle handle = new DialogHandle(activity, dialog, scrollView, content, currentModel, locale, strings);
        dialog.setOnDismissListener(ignored -> handle.markDismissed());
        dialog.show();
        applyDialogThemeColors(activity, dialog);
        return handle;
    }

    static final class DialogHandle {
        private final WeakReference<Activity> activityRef;
        private final WeakReference<AlertDialog> dialogRef;
        private final WeakReference<ScrollView> scrollViewRef;
        private final WeakReference<LinearLayout> contentRef;
        private final DialogModel[] currentModel;
        private final Locale locale;
        private final StringLookup strings;
        private volatile boolean dismissed;

        DialogHandle(
                Activity activity, AlertDialog dialog, ScrollView scrollView, LinearLayout content,
                DialogModel[] currentModel, Locale locale, StringLookup strings
        ) {
            this.activityRef = new WeakReference<>(activity);
            this.dialogRef = new WeakReference<>(dialog);
            this.scrollViewRef = new WeakReference<>(scrollView);
            this.contentRef = new WeakReference<>(content);
            this.currentModel = currentModel;
            this.locale = locale;
            this.strings = strings;
        }

        void markDismissed() {
            dismissed = true;
            activityRef.clear();
            dialogRef.clear();
            scrollViewRef.clear();
            contentRef.clear();
        }

        boolean isAlive() {
            if (dismissed) return false;
            Activity a = activityRef.get();
            return a != null && dialogRef.get() != null && !a.isFinishing() && !a.isDestroyed();
        }

        void update(DialogModel updatedModel) {
            if (dismissed) return;
            Activity a = activityRef.get();
            AlertDialog d = dialogRef.get();
            ScrollView sv = scrollViewRef.get();
            LinearLayout content = contentRef.get();
            if (a == null || d == null || sv == null || content == null) return;
            if (a.isFinishing() || a.isDestroyed() || !d.isShowing()) return;
            int savedScrollY = sv.getScrollY();
            currentModel[0] = updatedModel;
            populateContent(a, content, updatedModel, locale, strings);
            sv.post(() -> {
                if (!dismissed && d.isShowing()) sv.scrollTo(0, savedScrollY);
            });
        }
    }

    private static final class Style {
        final int primaryText, secondaryText, accent, divider, hairline, cardBg, ripple;
        final int sectionGap, headerGap, cardRadius, borderPx, hairlinePx, padH, padV;
        final String tapHint, copiedTpl, userIdLabel, copiedIdToast;

        Style(Activity a, StringLookup strings) {
            primaryText = Theme.primaryText(a);
            secondaryText = Theme.secondaryText(a);
            accent = Theme.primaryAccent(a);
            divider = Theme.dividerColor(a);
            hairline = withAlpha(divider, 140);
            cardBg = Theme.surfaceVariant(a);
            ripple = Theme.rippleColor(a);
            sectionGap = Theme.dpToPx(a, 14f);
            headerGap = Theme.dpToPx(a, 6f);
            cardRadius = Theme.dpToPx(a, 12f);
            borderPx = Math.max(1, Theme.dpToPx(a, 0.75f));
            hairlinePx = Math.max(1, Theme.dpToPx(a, 0.5f));
            padH = Theme.dpToPx(a, 12f);
            padV = Theme.dpToPx(a, 9f);
            tapHint = strings.get("piko_newx_profile_info_tap_to_copy");
            copiedTpl = strings.get("piko_newx_profile_info_copied_value");
            userIdLabel = strings.get("piko_newx_profile_info_label_user_id");
            copiedIdToast = strings.get("piko_newx_profile_info_copied_id");
        }
    }

    private static void populateContent(
            Activity activity, LinearLayout container, DialogModel model, Locale locale, StringLookup strings
    ) {
        container.removeAllViews();
        Style s = new Style(activity, strings);
        boolean hasBlock = false;

        if (!model.statTiles.isEmpty()) {
            if (model.statsSectionTitle != null) addSectionHeader(activity, container, model.statsSectionTitle, s, 0);
            addStatsGrid(activity, container, model.statTiles, s);
            hasBlock = true;
        }

        for (Section section : model.sections) {
            if (section.rows.isEmpty()) continue;
            addSectionHeader(activity, container, section.title, s, hasBlock ? s.sectionGap : 0);

            LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            int cardPadV = Theme.dpToPx(activity, 2f);
            card.setPadding(0, cardPadV, 0, cardPadV);
            card.setBackground(cardDrawable(s.cardBg, s.cardRadius, s.borderPx, s.divider));
            card.setClipToOutline(true);

            boolean rendered = false;
            for (int i = 0; i < section.rows.size(); ) {
                if (rendered) addRowSeparator(activity, card, s);
                Row row = section.rows.get(i);
                Row next = (i + 1 < section.rows.size()) ? section.rows.get(i + 1) : null;
                if (isPairableCompact(row) && isPairableCompact(next)) {
                    card.addView(createCompactPairRow(activity, row, next, s), matchWrap());
                    i += 2;
                } else {
                    card.addView(createDetailRow(activity, row, s, locale), matchWrap());
                    i += 1;
                }
                rendered = true;
            }
            container.addView(card, matchWrap());
            hasBlock = true;
        }

        if (model.allSectionsHiddenHint != null) {
            TextView hint = startText(activity, model.allSectionsHiddenHint, s.secondaryText, 12.5f, false,
                    View.TEXT_DIRECTION_LOCALE);
            hint.setPadding(s.padH, s.padH, s.padH, s.padH);
            hint.setBackground(cardDrawable(s.cardBg, s.cardRadius, s.borderPx, s.divider));
            LinearLayout.LayoutParams lp = matchWrap();
            lp.topMargin = hasBlock ? s.sectionGap : Theme.dpToPx(activity, 4f);
            container.addView(hint, lp);
        }
    }

    private static boolean isPairableCompact(Row row) {
        return row != null && row.compact && row.copyValue == null;
    }

    private static void addStatsGrid(Activity a, LinearLayout container, List<StatTile> tiles, Style s) {
        int cols = (tiles.size() == 2 || tiles.size() == 4) ? 2 : 3;
        int gap = Theme.dpToPx(a, 8f);
        int tilePadV = Theme.dpToPx(a, 10f);

        for (int rowStart = 0; rowStart < tiles.size(); rowStart += cols) {
            LinearLayout rowLayout = new LinearLayout(a);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            rowLayout.setBaselineAligned(false);
            int rowEnd = Math.min(rowStart + cols, tiles.size());

            for (int i = rowStart; i < rowEnd; i++) {
                StatTile tile = tiles.get(i);
                LinearLayout card = new LinearLayout(a);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setGravity(Gravity.CENTER);
                card.setPadding(gap, tilePadV, gap, tilePadV);
                card.setBackground(cardDrawable(s.cardBg, s.cardRadius, s.borderPx, s.divider));

                TextView val = centeredText(a, tile.value, tile.isStatus ? s.secondaryText : s.primaryText,
                        tile.isStatus ? 11.5f : 15.5f, !tile.isStatus, 2);
                card.addView(val, matchWrap());

                TextView lbl = centeredText(a, tile.label, s.secondaryText, 11.5f, false, 1);
                LinearLayout.LayoutParams lblLp = matchWrap();
                lblLp.topMargin = Theme.dpToPx(a, 2f);
                card.addView(lbl, lblLp);

                LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (i > rowStart) cardLp.setMarginStart(gap);
                rowLayout.addView(card, cardLp);
            }
            LinearLayout.LayoutParams rowLp = matchWrap();
            if (rowStart > 0) rowLp.topMargin = gap;
            container.addView(rowLayout, rowLp);
        }
    }

    private static View createCompactPairRow(Activity a, Row left, Row right, Style s) {
        LinearLayout pair = new LinearLayout(a);
        pair.setOrientation(LinearLayout.HORIZONTAL);
        pair.setBaselineAligned(false);
        pair.setPadding(s.padH, s.padV, s.padH, s.padV);

        pair.addView(createCompactCell(a, left, s), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View vDiv = new View(a);
        vDiv.setBackgroundColor(withAlpha(s.hairline, 110));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(s.hairlinePx, ViewGroup.LayoutParams.MATCH_PARENT);
        int colGap = Theme.dpToPx(a, 10f);
        int insetV = Theme.dpToPx(a, 2f);
        divLp.setMarginStart(colGap);
        divLp.setMarginEnd(colGap);
        divLp.topMargin = insetV;
        divLp.bottomMargin = insetV;
        pair.addView(vDiv, divLp);

        pair.addView(createCompactCell(a, right, s), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return pair;
    }

    private static LinearLayout createCompactCell(Activity a, Row row, Style s) {
        LinearLayout cell = new LinearLayout(a);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.addView(startText(a, row.label, s.secondaryText, 11.5f, false, View.TEXT_DIRECTION_LOCALE), matchWrap());
        TextView val = startText(a, row.value, s.primaryText, 13.5f, false,
                row.forceLtr ? View.TEXT_DIRECTION_LTR : View.TEXT_DIRECTION_FIRST_STRONG);
        val.setTextIsSelectable(true);
        LinearLayout.LayoutParams valLp = matchWrap();
        valLp.topMargin = Theme.dpToPx(a, 1.5f);
        cell.addView(val, valLp);
        return cell;
    }

    private static View createDetailRow(Activity a, Row row, Style s, Locale locale) {
        LinearLayout rowLayout = new LinearLayout(a);
        rowLayout.setOrientation(LinearLayout.VERTICAL);
        rowLayout.setPadding(s.padH, s.padV, s.padH, s.padV);

        LinearLayout labelRow = new LinearLayout(a);
        labelRow.setOrientation(LinearLayout.HORIZONTAL);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);
        labelRow.addView(startText(a, row.label, s.secondaryText, 11.5f, false, View.TEXT_DIRECTION_LOCALE),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        boolean copyable = row.copyValue != null;
        if (copyable) {
            TextView hint = new TextView(a);
            hint.setText(s.tapHint);
            hint.setTextColor(withAlpha(s.accent, 200));
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            hint.setSingleLine(true);
            LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hintLp.setMarginStart(Theme.dpToPx(a, 8f));
            labelRow.addView(hint, hintLp);
        }
        rowLayout.addView(labelRow, matchWrap());

        TextView val = startText(a, row.value, s.primaryText, 13.5f, false,
                row.forceLtr ? View.TEXT_DIRECTION_LTR : View.TEXT_DIRECTION_FIRST_STRONG);
        LinearLayout.LayoutParams valLp = matchWrap();
        valLp.topMargin = Theme.dpToPx(a, 1.5f);
        rowLayout.addView(val, valLp);

        if (copyable) {
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(Color.WHITE);
            rowLayout.setBackground(new RippleDrawable(ColorStateList.valueOf(s.ripple), null, mask));
            rowLayout.setClickable(true);
            rowLayout.setFocusable(true);
            rowLayout.setOnClickListener(v -> {
                String toastLabel = row.copyToastLabel != null ? row.copyToastLabel : row.label;
                String toastMsg = s.userIdLabel.equals(toastLabel)
                        ? s.copiedIdToast
                        : ProfileInfoModels.formatString(locale, s.copiedTpl, toastLabel);
                copyToClipboard(a, toastLabel, row.copyValue, toastMsg);
            });
        } else {
            val.setTextIsSelectable(true);
        }
        return rowLayout;
    }

    private static void addSectionHeader(Activity a, LinearLayout container, String title, Style s, int topMargin) {
        TextView header = startText(a, title, s.accent, 11.5f, true, View.TEXT_DIRECTION_LOCALE);
        header.setAllCaps(true);
        int padH = Theme.dpToPx(a, 6f);
        header.setPadding(padH, 0, padH, 0);
        LinearLayout.LayoutParams lp = matchWrap();
        lp.topMargin = topMargin;
        lp.bottomMargin = s.headerGap;
        container.addView(header, lp);
    }

    private static void addRowSeparator(Activity a, LinearLayout card, Style s) {
        View sep = new View(a);
        sep.setBackgroundColor(s.hairline);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, s.hairlinePx);
        lp.setMarginStart(s.padH);
        lp.setMarginEnd(s.padH);
        card.addView(sep, lp);
    }

    private static TextView startText(Activity a, String text, int color, float sp, boolean bold, int textDir) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.START);
        tv.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        tv.setTextDirection(textDir);
        return tv;
    }

    private static TextView centeredText(Activity a, String text, int color, float sp, boolean bold, int maxLines) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        tv.setGravity(Gravity.CENTER);
        tv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        tv.setMaxLines(maxLines);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        return tv;
    }

    private static GradientDrawable cardDrawable(int bg, int radius, int borderPx, int borderColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(radius);
        d.setStroke(borderPx, borderColor);
        return d;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static void applyDialogThemeColors(Activity activity, AlertDialog dialog) {
        Window window = dialog.getWindow();
        if (window != null) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Theme.surfaceContainerHigh(activity));
            bg.setCornerRadius(Theme.dpToPx(activity, 20f));
            window.setBackgroundDrawable(bg);
        }
        int accent = Theme.primaryAccent(activity);
        for (int btn : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE}) {
            TextView view = dialog.getButton(btn);
            if (view != null) view.setTextColor(accent);
        }
    }

    private static void copyToClipboard(Context context, String label, String value, String toastMessage) {
        try {
            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            clipboard.setPrimaryClip(ClipData.newPlainText(label, value));
            Utils.showToastShort(toastMessage);
        } catch (Throwable throwable) {
            Log.e(LOG_TAG, "Failed to copy value to clipboard (" + throwable.getClass().getSimpleName() + ")");
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
