/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import android.app.Activity;

import androidx.annotation.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.shared.ResourceType;
import app.morphe.extension.shared.ResourceUtils;
import app.morphe.extension.shared.StringRef;
import app.morphe.extension.shared.Utils;

/**
 * Runtime entry point, chronological revision builder, and zero-reflection patch bridge holder
 * for the "NewX: Show X Chat edit history" patch.
 *
 * <p>X Chat's own E2EE/decryption and event-processing pipeline already decrypts incoming edit
 * events and attaches every previous revision ({@code EditItem}) to the in-memory UI
 * {@code MessageItem.editHistory} list, while NewX's XDS message-details tray omits it. This
 * helper appends a "View edit history" item ONLY to the long-press action menu of edited messages
 * and renders every prior version plus the current version with exact timestamps in a native
 * themed dialog.
 */
@SuppressWarnings("unused")
public final class XChatEditHistoryHelper {
    static final String SETTING_SHOW_XCHAT_EDIT_HISTORY = "newx.content.xchat_edit_history";
    static final String MENU_LABEL_STRING_NAME = "piko_newx_xchat_view_edit_history";
    static final long NO_TIMESTAMP = Long.MIN_VALUE;

    private static volatile int cachedMenuLabelResId;

    interface StringLookup {
        String get(String key);
    }

    static final StringLookup ANDROID_STRINGS = key -> {
        try {
            return StringRef.str(key);
        } catch (Throwable ignored) {
            return key;
        }
    };

    static final class RawRevision {
        @Nullable
        final String previousText;
        final long timestampMillis;

        RawRevision(@Nullable String previousText, long timestampMillis) {
            this.previousText = previousText;
            this.timestampMillis = timestampMillis;
        }
    }

    static final class EditRevision {
        final String badge;
        @Nullable
        final String timestampLine;
        final String displayText;
        @Nullable
        final String copyText;
        final boolean isCurrent;
        final boolean isEmptyPlaceholder;

        EditRevision(
                String badge,
                @Nullable String timestampLine,
                String displayText,
                @Nullable String copyText,
                boolean isCurrent,
                boolean isEmptyPlaceholder
        ) {
            this.badge = badge;
            this.timestampLine = timestampLine;
            this.displayText = displayText;
            this.copyText = copyText;
            this.isCurrent = isCurrent;
            this.isEmptyPlaceholder = isEmptyPlaceholder;
        }
    }

    static final class EditHistoryModel {
        @Nullable
        final String summarySubtitle;
        @Nullable
        final String notice;
        final List<EditRevision> revisions;
        final String copyAllText;

        EditHistoryModel(
                @Nullable String summarySubtitle,
                @Nullable String notice,
                List<EditRevision> revisions,
                String copyAllText
        ) {
            this.summarySubtitle = summarySubtitle;
            this.notice = notice;
            this.revisions = revisions;
            this.copyAllText = copyAllText;
        }
    }

    private XChatEditHistoryHelper() {
    }

    /**
     * Hooked into every return site of NewX's {@code LongPress.buildActions()} method.
     * Appends {@link XChatEditHistoryAction} ONLY when the Piko toggle is enabled and the
     * target message either has non-empty {@code editHistory} or is flagged edited via
     * {@code MessageInfo.showEdited}.
     */
    @Nullable
    public static List<Object> appendEditHistoryAction(
            @Nullable Object longPressMenu,
            @Nullable List<Object> actions
    ) {
        if (longPressMenu == null || actions == null) {
            return actions;
        }
        try {
            if (!isEnabled()) {
                return actions;
            }
            Object message = getMessageFromLongPress(longPressMenu);
            if (message == null) {
                return actions;
            }
            List<?> editHistory = getEditHistory(message);
            boolean markedEdited = isMessageMarkedEdited(message);
            return appendActionIfEdited(actions, message, editHistory, markedEdited, true);
        } catch (Throwable t) {
            NewXLogger.printException(
                    () -> "Failed to append X Chat edit history menu action",
                    t
            );
            return actions;
        }
    }

    /**
     * Returns the compiled Android string resource ID for the injected menu item label
     * ("View edit history") so NewX's Compose menu renders it via {@code stringResource(id)}.
     */
    public static int getMenuActionLabelResId() {
        int id = cachedMenuLabelResId;
        if (id == 0) {
            id = ResourceUtils.getIdentifierOrThrow(ResourceType.STRING, MENU_LABEL_STRING_NAME);
            cachedMenuLabelResId = id;
        }
        return id;
    }

    /**
     * Hooked into NewX's {@code MessageActionClick} handler when {@link XChatEditHistoryAction}
     * is selected from the long-press menu. Extracts the in-memory revision history without any
     * network calls or logging of message text, then opens {@link XChatEditHistoryDialog} on the
     * Android main thread.
     */
    public static void onEditHistoryActionClicked(@Nullable Object action) {
        if (!(action instanceof XChatEditHistoryAction editHistoryAction)) {
            return;
        }
        try {
            Object message = editHistoryAction.message;
            if (message == null) {
                return;
            }
            Locale locale = Locale.getDefault();
            ZoneId zoneId = ZoneId.systemDefault();
            long nowMillis = System.currentTimeMillis();
            EditHistoryModel model = extractModelFromMessage(
                    message,
                    nowMillis,
                    locale,
                    zoneId,
                    ANDROID_STRINGS
            );
            Utils.runOnMainThreadNowOrLater(() -> showDialogOnMainThread(model, locale));
        } catch (Throwable t) {
            NewXLogger.printException(
                    () -> "Failed to open X Chat edit history dialog",
                    t
            );
        }
    }

    private static void showDialogOnMainThread(EditHistoryModel model, Locale locale) {
        try {
            Activity activity = NewXUtils.findUsableActivity(null);
            if (activity == null) {
                NewXLogger.printInfo(() -> "Skipping X Chat edit history dialog: no usable activity ("
                        + NewXUtils.describeTrackedActivities() + ")");
                return;
            }
            XChatEditHistoryDialog.show(activity, model, locale, ANDROID_STRINGS);
        } catch (Throwable t) {
            NewXLogger.printException(
                    () -> "Failed to render X Chat edit history dialog",
                    t
            );
        }
    }

    static List<Object> appendActionIfEdited(
            List<Object> actions,
            Object message,
            @Nullable List<?> editHistory,
            boolean enabled
    ) {
        return appendActionIfEdited(actions, message, editHistory, false, enabled);
    }

    static List<Object> appendActionIfEdited(
            List<Object> actions,
            Object message,
            @Nullable List<?> editHistory,
            boolean markedEdited,
            boolean enabled
    ) {
        boolean hasHistory = editHistory != null && !editHistory.isEmpty();
        if (!enabled || (!hasHistory && !markedEdited)) {
            return actions;
        }
        for (Object existing : actions) {
            if (existing instanceof XChatEditHistoryAction) {
                return actions;
            }
        }
        ArrayList<Object> updated = new ArrayList<>(actions.size() + 1);
        updated.addAll(actions);
        updated.add(new XChatEditHistoryAction(message));
        return updated;
    }

    private static boolean isMessageMarkedEdited(@Nullable Object message) {
        if (message == null) {
            return false;
        }
        try {
            Object messageInfo = getMessageInfo(message);
            return messageInfo != null && getMessageInfoShowEdited(messageInfo);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static EditHistoryModel extractModelFromMessage(
            Object message,
            long nowEpochMillis,
            Locale locale,
            ZoneId zoneId,
            StringLookup strings
    ) {
        List<?> editItems = getEditHistory(message);
        List<RawRevision> rawRevisions = new ArrayList<>();
        if (editItems != null) {
            for (Object item : editItems) {
                if (item == null) {
                    continue;
                }
                String previousText = getEditItemPreviousText(item);
                long timestampMillis = extractEpochMillisSafe(getEditItemTimestamp(item));
                rawRevisions.add(new RawRevision(previousText, timestampMillis));
            }
        }

        long createdEpochMillis = extractEpochMillisSafe(getMessageCreatedInstant(message));
        Object messageInfo = getMessageInfo(message);
        boolean markedEdited = messageInfo != null && isMessageInfoMarkedEditedSafe(messageInfo);
        long latestEditEpochMillis = messageInfo != null
                ? extractEpochMillisSafe(getMessageInfoShowTimestamp(messageInfo))
                : NO_TIMESTAMP;
        String fullText = getMessageFullText(message);
        String textContent = getMessageTextContent(message);

        return buildEditHistoryData(
                rawRevisions,
                fullText,
                textContent,
                createdEpochMillis,
                latestEditEpochMillis,
                nowEpochMillis,
                markedEdited,
                locale,
                zoneId,
                strings
        );
    }

    private static boolean isMessageInfoMarkedEditedSafe(Object messageInfo) {
        try {
            return getMessageInfoShowEdited(messageInfo);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static EditHistoryModel buildEditHistoryData(
            @Nullable List<RawRevision> previousRevisions,
            @Nullable String currentFullText,
            @Nullable String currentTextContent,
            long createdEpochMillis,
            long latestEditEpochMillis,
            long nowEpochMillis,
            Locale locale,
            ZoneId zoneId,
            StringLookup strings
    ) {
        return buildEditHistoryData(
                previousRevisions,
                currentFullText,
                currentTextContent,
                createdEpochMillis,
                latestEditEpochMillis,
                nowEpochMillis,
                false,
                locale,
                zoneId,
                strings
        );
    }

    static EditHistoryModel buildEditHistoryData(
            @Nullable List<RawRevision> previousRevisions,
            @Nullable String currentFullText,
            @Nullable String currentTextContent,
            long createdEpochMillis,
            long latestEditEpochMillis,
            long nowEpochMillis,
            boolean markedEdited,
            Locale locale,
            ZoneId zoneId,
            StringLookup strings
    ) {
        String currentBadge = strings.get("piko_newx_xchat_edit_history_badge_current");
        String emptyTextPlaceholder = strings.get("piko_newx_xchat_edit_history_empty_text");

        ArrayList<RawRevision> validPrevious = new ArrayList<>();
        if (previousRevisions != null) {
            for (int i = 0; i < previousRevisions.size(); i++) {
                RawRevision raw = previousRevisions.get(i);
                if (raw != null) {
                    validPrevious.add(raw);
                }
            }
        }

        if (validPrevious.isEmpty()) {
            if (!markedEdited) {
                return new EditHistoryModel(null, null, Collections.emptyList(), "");
            }
            String currentText = selectCurrentText(currentFullText, currentTextContent);
            long effectiveTimestamp = latestEditEpochMillis != NO_TIMESTAMP
                    ? latestEditEpochMillis
                    : createdEpochMillis;
            String currentTimestampLine = formatTimestampWithRelative(
                    effectiveTimestamp,
                    nowEpochMillis,
                    locale,
                    zoneId,
                    strings
            );
            List<EditRevision> onlyCurrent = Collections.singletonList(
                    createRevision(
                            currentBadge,
                            currentTimestampLine,
                            currentText,
                            emptyTextPlaceholder,
                            true
                    )
            );
            String notice = strings.get("piko_newx_xchat_edit_history_no_previous_versions");
            return new EditHistoryModel(null, notice, onlyCurrent, buildCopyAllText(onlyCurrent));
        }

        String originalBadge = strings.get("piko_newx_xchat_edit_history_badge_original");
        String editBadgeTemplate = strings.get("piko_newx_xchat_edit_history_badge_edit");

        ArrayList<EditRevision> revisions = new ArrayList<>(validPrevious.size() + 1);
        for (int index = 0; index < validPrevious.size(); index++) {
            RawRevision raw = validPrevious.get(index);
            String badge = index == 0
                    ? originalBadge
                    : formatString(locale, editBadgeTemplate, index);
            long effectiveTimestamp = raw.timestampMillis;
            if (effectiveTimestamp == NO_TIMESTAMP && index == 0) {
                effectiveTimestamp = createdEpochMillis;
            }
            String timestampLine = formatTimestampWithRelative(
                    effectiveTimestamp,
                    nowEpochMillis,
                    locale,
                    zoneId,
                    strings
            );
            revisions.add(createRevision(
                    badge,
                    timestampLine,
                    raw.previousText,
                    emptyTextPlaceholder,
                    false
            ));
        }

        String currentText = selectCurrentText(currentFullText, currentTextContent);
        String currentTimestampLine = formatTimestampWithRelative(
                latestEditEpochMillis,
                nowEpochMillis,
                locale,
                zoneId,
                strings
        );
        revisions.add(createRevision(
                currentBadge,
                currentTimestampLine,
                currentText,
                emptyTextPlaceholder,
                true
        ));

        int editCount = validPrevious.size();
        int versionCount = revisions.size();
        String summaryTemplate = editCount == 1
                ? strings.get("piko_newx_xchat_edit_history_summary_single")
                : strings.get("piko_newx_xchat_edit_history_summary_plural");
        String summarySubtitle = editCount == 1
                ? formatString(locale, summaryTemplate, versionCount)
                : formatString(locale, summaryTemplate, editCount, versionCount);

        String copyAllText = buildCopyAllText(revisions);
        return new EditHistoryModel(summarySubtitle, null, Collections.unmodifiableList(revisions), copyAllText);
    }

    private static EditRevision createRevision(
            String badge,
            @Nullable String timestampLine,
            @Nullable String rawText,
            String emptyTextPlaceholder,
            boolean isCurrent
    ) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return new EditRevision(badge, timestampLine, emptyTextPlaceholder, null, isCurrent, true);
        }
        return new EditRevision(badge, timestampLine, rawText, rawText, isCurrent, false);
    }

    @Nullable
    static String selectCurrentText(@Nullable String fullText, @Nullable String textContent) {
        if (fullText != null && !fullText.trim().isEmpty()) {
            return fullText;
        }
        if (textContent != null && !textContent.trim().isEmpty()) {
            return textContent;
        }
        return null;
    }

    @Nullable
    static String formatTimestampWithRelative(
            long epochMillis,
            long nowEpochMillis,
            Locale locale,
            ZoneId zoneId,
            StringLookup strings
    ) {
        if (epochMillis == NO_TIMESTAMP || epochMillis <= 0L) {
            return null;
        }
        ZonedDateTime zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId);
        DateTimeFormatter formatter = DateTimeFormatter
                .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.MEDIUM)
                .withLocale(locale);
        String formattedDate = formatter.format(zoned);

        String relative = formatRelativeTime(epochMillis, nowEpochMillis, locale, strings);
        if (relative == null) {
            return formattedDate;
        }
        return formatString(
                locale,
                strings.get("piko_newx_xchat_edit_history_timestamp_with_relative"),
                formattedDate,
                relative
        );
    }

    @Nullable
    static String formatRelativeTime(
            long epochMillis,
            long nowEpochMillis,
            Locale locale,
            StringLookup strings
    ) {
        long deltaMillis = nowEpochMillis - epochMillis;
        if (deltaMillis < 0L) {
            return null;
        }
        long seconds = deltaMillis / 1_000L;
        if (seconds < 60L) {
            return strings.get("piko_newx_xchat_edit_history_rel_just_now");
        }
        long minutes = seconds / 60L;
        if (minutes < 60L) {
            return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_minutes_ago"), minutes);
        }
        long hours = minutes / 60L;
        if (hours < 24L) {
            return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_hours_ago"), hours);
        }
        long days = hours / 24L;
        if (days < 30L) {
            return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_days_ago"), days);
        }
        long months = days / 30L;
        if (months < 12L) {
            return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_months_ago"), months);
        }
        long years = days / 365L;
        return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_years_ago"), Math.max(1L, years));
    }

    static String buildCopyAllText(List<EditRevision> revisions) {
        if (revisions == null || revisions.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < revisions.size(); i++) {
            EditRevision rev = revisions.get(i);
            if (i > 0) {
                sb.append("\n\n");
            }
            sb.append('[').append(rev.badge).append(']');
            if (rev.timestampLine != null && !rev.timestampLine.isEmpty()) {
                sb.append(' ').append(rev.timestampLine);
            }
            sb.append('\n').append(rev.displayText);
        }
        return sb.toString();
    }

    static String formatString(Locale locale, String template, Object... args) {
        try {
            return String.format(locale, template, args);
        } catch (Throwable ignored) {
            return template;
        }
    }

    private static long extractEpochMillisSafe(@Nullable Object instant) {
        if (instant == null) {
            return NO_TIMESTAMP;
        }
        try {
            return getInstantEpochMillis(instant);
        } catch (Throwable ignored) {
            return NO_TIMESTAMP;
        }
    }

    static boolean isEnabled() {
        return SettingsRegistry.getBooleanOrDefault(SETTING_SHOW_XCHAT_EDIT_HISTORY, true);
    }

    // -------------------------------------------------------------------------
    // Zero-reflection bytecode bridges (populated at patch time)
    // -------------------------------------------------------------------------

    @Nullable
    static Object getMessageFromLongPress(@Nullable Object longPressMenu) {
        return null;
    }

    @Nullable
    static List<?> getEditHistory(@Nullable Object message) {
        return null;
    }

    @Nullable
    static Object getMessageCreatedInstant(@Nullable Object message) {
        return null;
    }

    @Nullable
    static String getMessageFullText(@Nullable Object message) {
        return null;
    }

    @Nullable
    static String getMessageTextContent(@Nullable Object message) {
        return null;
    }

    @Nullable
    static Object getMessageInfo(@Nullable Object message) {
        return null;
    }

    @Nullable
    static Object getMessageInfoShowTimestamp(@Nullable Object messageInfo) {
        return null;
    }

    static boolean getMessageInfoShowEdited(@Nullable Object messageInfo) {
        return false;
    }

    @Nullable
    static String getEditItemPreviousText(@Nullable Object editItem) {
        return null;
    }

    @Nullable
    static Object getEditItemTimestamp(@Nullable Object editItem) {
        return null;
    }

    static long getInstantEpochMillis(@Nullable Object instant) {
        return NO_TIMESTAMP;
    }
}
