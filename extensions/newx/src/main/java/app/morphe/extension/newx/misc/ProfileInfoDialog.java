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
 *
 * <p>Uses X-native {@link Theme} colors, a 2- or 3-column stat tile grid at the top, explicit
 * {@link View#TEXT_ALIGNMENT_VIEW_START} and BiDi text direction on every row so Arabic/RTL
 * values align cleanly with their labels, and tap-to-copy rows with Toast feedback.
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

        boolean dark = Theme.isDark(activity);
        int dialogTheme = dark
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;

        ScrollView scrollView = new ScrollView(activity);
        LinearLayout contentContainer = new LinearLayout(activity);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        int horizontalPad = Theme.dpToPx(activity, 20f);
        int topPad = Theme.dpToPx(activity, 10f);
        int bottomPad = Theme.dpToPx(activity, 12f);
        contentContainer.setPadding(horizontalPad, topPad, horizontalPad, bottomPad);
        scrollView.addView(
                contentContainer,
                new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        );

        DialogModel[] currentModel = new DialogModel[]{initialModel};
        populateContent(activity, contentContainer, initialModel, locale, strings);

        String title = strings.get("piko_newx_profile_info_dialog_title");
        String closeLabel = strings.get("piko_newx_profile_info_close");
        String copySummaryLabel = strings.get("piko_newx_profile_info_copy_summary");

        AlertDialog.Builder builder = new AlertDialog.Builder(activity, dialogTheme)
                .setTitle(title)
                .setView(scrollView)
                .setPositiveButton(closeLabel, null)
                .setNegativeButton(copySummaryLabel, (dialog, which) -> {
                    String summary = ProfileInfoModels.buildCopySummaryText(currentModel[0]);
                    if (!summary.isEmpty()) {
                        copyToClipboard(
                                activity,
                                copySummaryLabel,
                                summary,
                                strings.get("piko_newx_profile_info_copied_summary")
                        );
                    }
                });

        if (userIdForButton != null) {
            String copyIdLabel = strings.get("piko_newx_profile_info_copy_id");
            builder.setNeutralButton(copyIdLabel, (dialog, which) -> copyToClipboard(
                    activity,
                    strings.get("piko_newx_profile_info_label_user_id"),
                    userIdForButton,
                    strings.get("piko_newx_profile_info_copied_id")
            ));
        }

        AlertDialog dialog = builder.create();
        dialog.setCanceledOnTouchOutside(true);
        DialogHandle handle = new DialogHandle(activity, dialog, scrollView, contentContainer, currentModel, locale, strings);
        dialog.setOnDismissListener(ignored -> handle.markDismissed());
        dialog.show();
        applyDialogThemeColors(activity, dialog);

        return handle;
    }

    static final class DialogHandle {
        private final WeakReference<Activity> activityRef;
        private final WeakReference<AlertDialog> dialogRef;
        private final WeakReference<ScrollView> scrollViewRef;
        private final WeakReference<LinearLayout> contentContainerRef;
        private final DialogModel[] currentModel;
        private final Locale locale;
        private final StringLookup strings;
        private volatile boolean dismissed;

        DialogHandle(
                Activity activity,
                AlertDialog dialog,
                ScrollView scrollView,
                LinearLayout contentContainer,
                DialogModel[] currentModel,
                Locale locale,
                StringLookup strings
        ) {
            this.activityRef = new WeakReference<>(activity);
            this.dialogRef = new WeakReference<>(dialog);
            this.scrollViewRef = new WeakReference<>(scrollView);
            this.contentContainerRef = new WeakReference<>(contentContainer);
            this.currentModel = currentModel;
            this.locale = locale;
            this.strings = strings;
        }

        void markDismissed() {
            dismissed = true;
            activityRef.clear();
            dialogRef.clear();
            scrollViewRef.clear();
            contentContainerRef.clear();
        }

        boolean isAlive() {
            if (dismissed) return false;
            Activity activity = activityRef.get();
            AlertDialog dialog = dialogRef.get();
            return activity != null
                    && dialog != null
                    && !activity.isFinishing()
                    && !activity.isDestroyed();
        }

        void update(DialogModel updatedModel) {
            if (dismissed) return;
            Activity activity = activityRef.get();
            AlertDialog dialog = dialogRef.get();
            ScrollView scrollView = scrollViewRef.get();
            LinearLayout contentContainer = contentContainerRef.get();
            if (activity == null || dialog == null || scrollView == null || contentContainer == null) return;
            if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) return;
            int savedScrollY = scrollView.getScrollY();
            currentModel[0] = updatedModel;
            populateContent(activity, contentContainer, updatedModel, locale, strings);
            scrollView.post(() -> {
                if (!dismissed && dialog.isShowing()) {
                    scrollView.scrollTo(0, savedScrollY);
                }
            });
        }
    }

    private static void populateContent(
            Activity activity,
            LinearLayout container,
            DialogModel model,
            Locale locale,
            StringLookup strings
    ) {
        container.removeAllViews();

        int sectionGap = Theme.dpToPx(activity, 14f);
        int headerBottomGap = Theme.dpToPx(activity, 6f);
        int cardRadius = Theme.dpToPx(activity, 12f);
        int borderPx = Math.max(1, Theme.dpToPx(activity, 0.75f));
        int hairlinePx = Math.max(1, Theme.dpToPx(activity, 0.5f));

        int primaryText = Theme.primaryText(activity);
        int secondaryText = Theme.secondaryText(activity);
        int accentColor = Theme.primaryAccent(activity);
        int dividerColor = Theme.dividerColor(activity);
        int hairlineColor = withAlpha(dividerColor, 140);
        int cardBackground = Theme.surfaceVariant(activity);
        int rippleColor = Theme.rippleColor(activity);

        boolean hasRenderedBlock = false;

        // 1. Top Stats Tile Grid (2 or 3 columns)
        if (!model.statTiles.isEmpty()) {
            if (model.statsSectionTitle != null) {
                addSectionHeader(activity, container, model.statsSectionTitle, accentColor, 0, headerBottomGap);
            }
            addStatsGrid(activity, container, model.statTiles, primaryText, secondaryText, cardBackground, dividerColor);
            hasRenderedBlock = true;
        }

        // 2. Detail Sections inside rounded surface cards
        String tapToCopyHint = strings.get("piko_newx_profile_info_tap_to_copy");
        String copiedValueTemplate = strings.get("piko_newx_profile_info_copied_value");
        String userIdLabel = strings.get("piko_newx_profile_info_label_user_id");
        String copiedUserIdToast = strings.get("piko_newx_profile_info_copied_id");

        for (int sIdx = 0; sIdx < model.sections.size(); sIdx++) {
            Section section = model.sections.get(sIdx);
            if (section.rows.isEmpty()) continue;

            addSectionHeader(
                    activity,
                    container,
                    section.title,
                    accentColor,
                    hasRenderedBlock ? sectionGap : 0,
                    headerBottomGap
            );

            LinearLayout sectionCard = createSectionCard(activity, cardBackground, dividerColor, cardRadius, borderPx);
            boolean renderedRowInCard = false;
            int rIdx = 0;
            while (rIdx < section.rows.size()) {
                if (renderedRowInCard) {
                    addCardRowSeparator(activity, sectionCard, hairlineColor, hairlinePx);
                }

                Row row = section.rows.get(rIdx);
                Row nextRow = (rIdx + 1 < section.rows.size()) ? section.rows.get(rIdx + 1) : null;
                if (isPairableCompact(row) && isPairableCompact(nextRow)) {
                    View pairView = createCompactPairRow(
                            activity,
                            row,
                            nextRow,
                            primaryText,
                            secondaryText,
                            hairlineColor,
                            hairlinePx
                    );
                    sectionCard.addView(pairView, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                    ));
                    rIdx += 2;
                } else {
                    View rowView = createDetailRow(
                            activity,
                            row,
                            primaryText,
                            secondaryText,
                            accentColor,
                            rippleColor,
                            tapToCopyHint,
                            copiedValueTemplate,
                            userIdLabel,
                            copiedUserIdToast,
                            locale
                    );
                    sectionCard.addView(rowView, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                    ));
                    rIdx += 1;
                }
                renderedRowInCard = true;
            }

            container.addView(sectionCard, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));
            hasRenderedBlock = true;
        }

        // 3. Minimal hint banner when all sections are toggled off
        if (model.allSectionsHiddenHint != null) {
            TextView hintView = new TextView(activity);
            hintView.setText(model.allSectionsHiddenHint);
            hintView.setTextColor(secondaryText);
            hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            hintView.setGravity(Gravity.START);
            hintView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            hintView.setTextDirection(View.TEXT_DIRECTION_LOCALE);
            int pad = Theme.dpToPx(activity, 12f);
            hintView.setPadding(pad, pad, pad, pad);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(cardBackground);
            bg.setCornerRadius(cardRadius);
            bg.setStroke(borderPx, dividerColor);
            hintView.setBackground(bg);

            LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            hintParams.topMargin = hasRenderedBlock ? sectionGap : Theme.dpToPx(activity, 4f);
            container.addView(hintView, hintParams);
        }
    }

    private static boolean isPairableCompact(Row row) {
        return row != null && row.compact && row.copyValue == null;
    }

    private static LinearLayout createSectionCard(
            Activity activity,
            int backgroundColor,
            int borderColor,
            int cornerRadius,
            int borderPx
    ) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int padV = Theme.dpToPx(activity, 2f);
        card.setPadding(0, padV, 0, padV);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(backgroundColor);
        cardBg.setCornerRadius(cornerRadius);
        cardBg.setStroke(borderPx, borderColor);
        card.setBackground(cardBg);
        card.setClipToOutline(true);
        return card;
    }

    private static void addCardRowSeparator(
            Activity activity,
            LinearLayout card,
            int color,
            int heightPx
    ) {
        View separator = new View(activity);
        separator.setBackgroundColor(color);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
        );
        int inset = Theme.dpToPx(activity, 12f);
        params.setMarginStart(inset);
        params.setMarginEnd(inset);
        card.addView(separator, params);
    }

    private static void addStatsGrid(
            Activity activity,
            LinearLayout container,
            List<StatTile> tiles,
            int primaryText,
            int secondaryText,
            int tileBackground,
            int dividerColor
    ) {
        int columns = (tiles.size() == 2 || tiles.size() == 4) ? 2 : 3;
        int tileGap = Theme.dpToPx(activity, 8f);
        int tilePadH = Theme.dpToPx(activity, 8f);
        int tilePadV = Theme.dpToPx(activity, 10f);
        int tileRadius = Theme.dpToPx(activity, 12f);
        int borderPx = Math.max(1, Theme.dpToPx(activity, 0.75f));

        for (int rowStart = 0; rowStart < tiles.size(); rowStart += columns) {
            int rowEnd = Math.min(rowStart + columns, tiles.size());
            LinearLayout rowLayout = new LinearLayout(activity);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            rowLayout.setBaselineAligned(false);

            for (int i = rowStart; i < rowEnd; i++) {
                StatTile tile = tiles.get(i);
                LinearLayout card = new LinearLayout(activity);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setGravity(Gravity.CENTER);
                card.setPadding(tilePadH, tilePadV, tilePadH, tilePadV);

                GradientDrawable cardBg = new GradientDrawable();
                cardBg.setColor(tileBackground);
                cardBg.setCornerRadius(tileRadius);
                cardBg.setStroke(borderPx, dividerColor);
                card.setBackground(cardBg);

                TextView valueView = new TextView(activity);
                valueView.setText(tile.value);
                valueView.setGravity(Gravity.CENTER);
                valueView.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
                valueView.setMaxLines(2);
                valueView.setEllipsize(TextUtils.TruncateAt.END);
                if (tile.isStatus) {
                    valueView.setTextColor(secondaryText);
                    valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    valueView.setTypeface(Typeface.DEFAULT);
                } else {
                    valueView.setTextColor(primaryText);
                    valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
                    valueView.setTypeface(Typeface.DEFAULT_BOLD);
                }
                card.addView(valueView, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                ));

                TextView labelView = new TextView(activity);
                labelView.setText(tile.label);
                labelView.setTextColor(secondaryText);
                labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                labelView.setGravity(Gravity.CENTER);
                labelView.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
                labelView.setMaxLines(1);
                labelView.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                );
                labelParams.topMargin = Theme.dpToPx(activity, 2f);
                card.addView(labelView, labelParams);

                LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        1f
                );
                if (i > rowStart) {
                    cardParams.setMarginStart(tileGap);
                }
                rowLayout.addView(card, cardParams);
            }

            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (rowStart > 0) rowParams.topMargin = tileGap;
            container.addView(rowLayout, rowParams);
        }
    }

    private static View createCompactPairRow(
            Activity activity,
            Row leftRow,
            Row rightRow,
            int primaryText,
            int secondaryText,
            int dividerColor,
            int dividerWidthPx
    ) {
        LinearLayout pairLayout = new LinearLayout(activity);
        pairLayout.setOrientation(LinearLayout.HORIZONTAL);
        pairLayout.setBaselineAligned(false);
        int padH = Theme.dpToPx(activity, 12f);
        int padV = Theme.dpToPx(activity, 9f);
        pairLayout.setPadding(padH, padV, padH, padV);

        LinearLayout leftCell = createCompactCell(activity, leftRow, primaryText, secondaryText);
        pairLayout.addView(leftCell, new LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
        ));

        View verticalDivider = new View(activity);
        verticalDivider.setBackgroundColor(withAlpha(dividerColor, 110));
        LinearLayout.LayoutParams divParams = new LinearLayout.LayoutParams(
                dividerWidthPx,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
        int colGap = Theme.dpToPx(activity, 10f);
        int divInsetV = Theme.dpToPx(activity, 2f);
        divParams.setMarginStart(colGap);
        divParams.setMarginEnd(colGap);
        divParams.topMargin = divInsetV;
        divParams.bottomMargin = divInsetV;
        pairLayout.addView(verticalDivider, divParams);

        LinearLayout rightCell = createCompactCell(activity, rightRow, primaryText, secondaryText);
        pairLayout.addView(rightCell, new LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
        ));

        return pairLayout;
    }

    private static LinearLayout createCompactCell(
            Activity activity,
            Row row,
            int primaryText,
            int secondaryText
    ) {
        LinearLayout cell = new LinearLayout(activity);
        cell.setOrientation(LinearLayout.VERTICAL);

        TextView labelView = new TextView(activity);
        labelView.setText(row.label);
        labelView.setTextColor(secondaryText);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        labelView.setGravity(Gravity.START);
        labelView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        labelView.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        cell.addView(labelView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        TextView valueView = new TextView(activity);
        valueView.setText(row.value);
        valueView.setTextColor(primaryText);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        valueView.setGravity(Gravity.START);
        valueView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        valueView.setTextDirection(row.forceLtr ? View.TEXT_DIRECTION_LTR : View.TEXT_DIRECTION_FIRST_STRONG);
        valueView.setTextIsSelectable(true);

        LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        valueParams.topMargin = Theme.dpToPx(activity, 1.5f);
        cell.addView(valueView, valueParams);
        return cell;
    }

    private static View createDetailRow(
            Activity activity,
            Row row,
            int primaryText,
            int secondaryText,
            int accentColor,
            int rippleColor,
            String tapToCopyHint,
            String copiedValueTemplate,
            String userIdLabel,
            String copiedUserIdToast,
            Locale locale
    ) {
        LinearLayout rowLayout = new LinearLayout(activity);
        rowLayout.setOrientation(LinearLayout.VERTICAL);

        int padH = Theme.dpToPx(activity, 12f);
        int padV = Theme.dpToPx(activity, 9f);
        rowLayout.setPadding(padH, padV, padH, padV);

        LinearLayout labelRow = new LinearLayout(activity);
        labelRow.setOrientation(LinearLayout.HORIZONTAL);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView labelView = new TextView(activity);
        labelView.setText(row.label);
        labelView.setTextColor(secondaryText);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        labelView.setGravity(Gravity.START);
        labelView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        labelView.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        labelRow.addView(labelView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        boolean isCopyable = row.copyValue != null;
        if (isCopyable) {
            TextView hintView = new TextView(activity);
            hintView.setText(tapToCopyHint);
            hintView.setTextColor(withAlpha(accentColor, 200));
            hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            hintView.setSingleLine(true);
            LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            );
            hintParams.setMarginStart(Theme.dpToPx(activity, 8f));
            labelRow.addView(hintView, hintParams);
        }

        rowLayout.addView(labelRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        TextView valueView = new TextView(activity);
        valueView.setText(row.value);
        valueView.setTextColor(primaryText);
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        // Pin start alignment to the view's layout direction so Arabic/RTL text stays flush with
        // the label above it, while preserving natural BiDi run ordering.
        valueView.setGravity(Gravity.START);
        valueView.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        valueView.setTextDirection(row.forceLtr ? View.TEXT_DIRECTION_LTR : View.TEXT_DIRECTION_FIRST_STRONG);

        LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        valueParams.topMargin = Theme.dpToPx(activity, 1.5f);
        rowLayout.addView(valueView, valueParams);

        if (isCopyable) {
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(Color.WHITE);
            rowLayout.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask));
            rowLayout.setClickable(true);
            rowLayout.setFocusable(true);
            rowLayout.setOnClickListener(view -> {
                String toastLabel = row.copyToastLabel != null ? row.copyToastLabel : row.label;
                String toastMessage = userIdLabel.equals(toastLabel)
                        ? copiedUserIdToast
                        : ProfileInfoModels.formatString(locale, copiedValueTemplate, toastLabel);
                copyToClipboard(activity, toastLabel, row.copyValue, toastMessage);
            });
        } else {
            valueView.setTextIsSelectable(true);
        }

        return rowLayout;
    }

    private static void addSectionHeader(
            Activity activity,
            LinearLayout container,
            String title,
            int accentColor,
            int topMargin,
            int bottomMargin
    ) {
        TextView header = new TextView(activity);
        header.setText(title);
        header.setTextColor(accentColor);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setAllCaps(true);
        header.setGravity(Gravity.START);
        header.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        header.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        int padH = Theme.dpToPx(activity, 6f);
        header.setPadding(padH, 0, padH, 0);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        params.topMargin = topMargin;
        params.bottomMargin = bottomMargin;
        container.addView(header, params);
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
        if (positiveButton != null) positiveButton.setTextColor(accent);
        TextView neutralButton = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (neutralButton != null) neutralButton.setTextColor(accent);
        TextView negativeButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (negativeButton != null) negativeButton.setTextColor(accent);
    }

    private static void copyToClipboard(Context context, String label, String value, String toastMessage) {
        try {
            ClipboardManager clipboard =
                    (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard == null) return;
            clipboard.setPrimaryClip(ClipData.newPlainText(label, value));
            Utils.showToastShort(toastMessage);
        } catch (Throwable throwable) {
            Log.e(LOG_TAG, "Failed to copy value to clipboard", throwable);
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
