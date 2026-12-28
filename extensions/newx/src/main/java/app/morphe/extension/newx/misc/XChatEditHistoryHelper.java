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
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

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
 * <p>Reads only locally decrypted {@code MessageItem.editHistory} data already held in memory by
 * X Chat's own pipeline — zero extra network calls, zero custom cryptography, and zero logging
 * of message content or identifiers.
 */
@SuppressWarnings("unused")
public final class XChatEditHistoryHelper {
    static final String SETTING_SHOW_XCHAT_EDIT_HISTORY = "newx.content.xchat_edit_history";
    static final String MENU_LABEL_STRING_NAME = "piko_newx_xchat_view_edit_history";
    static final long NO_TIMESTAMP = Long.MIN_VALUE;
    // Upper sanity bound (2200-01-01T00:00:00Z) to reject corrupt/nanosecond epoch values.
    static final long MAX_VALID_EPOCH_MILLIS = 7_258_118_400_000L;
    static final int MAX_RAW_REVISIONS = 500;
    static final int MAX_PREVIOUS_REVISIONS = 100;
    static final int MAX_DISPLAY_TEXT_CHARS = 4_000;
    static final int MAX_CLIPBOARD_CHARS = 200_000;
    static final long CLICK_DEBOUNCE_MS = 300L;

    private static volatile int cachedMenuLabelResId;
    private static final AtomicLong lastClickTimeMs = new AtomicLong(0L);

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
        @Nullable final String previousText;
        final long timestampMillis;

        RawRevision(@Nullable String previousText, long timestampMillis) {
            this.previousText = previousText;
            this.timestampMillis = timestampMillis;
        }
    }

    static final class EditRevision {
        final String badge;
        @Nullable final String timestampLine;
        final String displayText;
        @Nullable final String copyText;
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
        @Nullable final String summarySubtitle;
        @Nullable final String notice;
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

    /** Hooked at every return of {@code LongPress.buildActions()} for edited messages only. */
    @Nullable
    public static List<Object> appendEditHistoryAction(
            @Nullable Object longPressMenu,
            @Nullable List<Object> actions
    ) {
        if (longPressMenu == null || actions == null) return actions;
        try {
            if (!isEnabled()) return actions;
            Object message = getMessageFromLongPress(longPressMenu);
            if (message == null) return actions;
            return appendActionIfEdited(actions, message, getEditHistory(message), isMessageMarkedEdited(message), true);
        } catch (Throwable t) {
            logErrorSafe("Failed to append X Chat edit history menu action", t);
            return actions;
        }
    }

    /** Returns the compiled string resource ID for the injected "View edit history" label. */
    public static int getMenuActionLabelResId() {
        int id = cachedMenuLabelResId;
        if (id == 0) {
            id = ResourceUtils.getIdentifierOrThrow(ResourceType.STRING, MENU_LABEL_STRING_NAME);
            cachedMenuLabelResId = id;
        }
        return id;
    }

    /** Hooked into NewX's {@code MessageActionClick} handler for {@link XChatEditHistoryAction}. */
    public static void onEditHistoryActionClicked(@Nullable Object action) {
        if (!(action instanceof XChatEditHistoryAction editHistoryAction) || editHistoryAction.message == null) {
            return;
        }
        long nowMillis = System.currentTimeMillis();
        if (!tryAcquireClick(nowMillis)) return;
        try {
            Locale locale = Locale.getDefault();
            EditHistoryModel model = extractModelFromMessage(
                    editHistoryAction.message, nowMillis, locale, ZoneId.systemDefault(), ANDROID_STRINGS
            );
            Utils.runOnMainThreadNowOrLater(() -> showDialogOnMainThread(model, locale));
        } catch (Throwable t) {
            resetClickDebounce();
            logErrorSafe("Failed to open X Chat edit history dialog", t);
        }
    }

    static boolean tryAcquireClick(long nowMillis) {
        long previous = lastClickTimeMs.get();
        if (previous != 0L && nowMillis >= previous && (nowMillis - previous) < CLICK_DEBOUNCE_MS) {
            return false;
        }
        return lastClickTimeMs.compareAndSet(previous, nowMillis);
    }

    static void resetClickDebounce() {
        lastClickTimeMs.set(0L);
    }

    private static void showDialogOnMainThread(EditHistoryModel model, Locale locale) {
        try {
            Activity activity = NewXUtils.findUsableActivity(null);
            if (activity == null) {
                resetClickDebounce();
                logInfoSafe("Skipping X Chat edit history dialog: no usable activity");
                return;
            }
            XChatEditHistoryDialog.show(activity, model, locale, ANDROID_STRINGS);
        } catch (Throwable t) {
            resetClickDebounce();
            logErrorSafe("Failed to render X Chat edit history dialog", t);
        }
    }

    static List<Object> appendActionIfEdited(
            List<Object> actions, Object message, @Nullable List<?> editHistory, boolean enabled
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
        boolean hasHistory = hasNonNullEntry(editHistory);
        if (!enabled || (!hasHistory && !markedEdited)) return actions;
        for (Object existing : actions) {
            if (existing instanceof XChatEditHistoryAction) return actions;
        }
        ArrayList<Object> updated = new ArrayList<>(actions.size() + 1);
        updated.addAll(actions);
        updated.add(new XChatEditHistoryAction(message));
        return updated;
    }

    private static boolean hasNonNullEntry(@Nullable List<?> editHistory) {
        if (editHistory == null || editHistory.isEmpty()) return false;
        int limit = Math.min(editHistory.size(), MAX_RAW_REVISIONS);
        for (int i = 0; i < limit; i++) {
            if (editHistory.get(i) != null) return true;
        }
        return false;
    }

    private static boolean isMessageMarkedEdited(@Nullable Object message) {
        if (message == null) return false;
        try {
            Object messageInfo = getMessageInfo(message);
            return messageInfo != null && getMessageInfoShowEdited(messageInfo);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static EditHistoryModel extractModelFromMessage(
            Object message, long nowEpochMillis, Locale locale, ZoneId zoneId, StringLookup strings
    ) {
        List<RawRevision> rawRevisions = new ArrayList<>();
        try {
            List<?> editItems = getEditHistory(message);
            if (editItems != null) {
                int limit = Math.min(editItems.size(), MAX_RAW_REVISIONS);
                for (int i = 0; i < limit; i++) {
                    Object item = editItems.get(i);
                    if (item == null) continue;
                    try {
                        String previousText = getEditItemPreviousText(item);
                        long ts = extractEpochMillisSafe(getEditItemTimestamp(item));
                        rawRevisions.add(new RawRevision(previousText, ts));
                    } catch (Throwable ignored) {
                        // Skip malformed/unexpected entries without aborting valid revisions.
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        long createdEpochMillis = safeTimestamp(() -> getMessageCreatedInstant(message));
        Object messageInfo = safeCall(() -> getMessageInfo(message));
        boolean markedEdited = messageInfo != null && Boolean.TRUE.equals(safeCall(() -> getMessageInfoShowEdited(messageInfo)));
        long latestEditEpochMillis = messageInfo != null
                ? safeTimestamp(() -> getMessageInfoShowTimestamp(messageInfo))
                : NO_TIMESTAMP;
        String fullText = safeCall(() -> getMessageFullText(message));
        String textContent = safeCall(() -> getMessageTextContent(message));

        return buildEditHistoryData(
                rawRevisions, fullText, textContent, createdEpochMillis, latestEditEpochMillis,
                nowEpochMillis, markedEdited, locale, zoneId, strings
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
        String emptyPlaceholder = strings.get("piko_newx_xchat_edit_history_empty_text");
        long safeCreated = sanitizeTimestamp(createdEpochMillis);
        long safeLatestEdit = sanitizeTimestamp(latestEditEpochMillis);
        String currentText = selectCurrentText(currentFullText, currentTextContent);

        List<RawRevision> normalizedPrevious = normalizePreviousRevisions(previousRevisions, currentText, safeLatestEdit);

        if (normalizedPrevious.isEmpty()) {
            if (!markedEdited) {
                return new EditHistoryModel(null, null, Collections.emptyList(), "");
            }
            long effectiveTs = safeLatestEdit != NO_TIMESTAMP ? safeLatestEdit : safeCreated;
            String currentTs = formatTimestampWithRelative(effectiveTs, nowEpochMillis, locale, zoneId, strings);
            List<EditRevision> onlyCurrent = Collections.singletonList(
                    createRevision(currentBadge, currentTs, currentText, emptyPlaceholder, true)
            );
            String notice = strings.get("piko_newx_xchat_edit_history_no_previous_versions");
            return new EditHistoryModel(null, notice, onlyCurrent, buildCopyAllText(onlyCurrent));
        }

        int totalEditCount = normalizedPrevious.size();
        // Bound rendered cards for extreme edit counts while preserving Original + most recent edits.
        int[] editNumbers;
        List<RawRevision> displayedPrevious;
        if (totalEditCount > MAX_PREVIOUS_REVISIONS) {
            displayedPrevious = new ArrayList<>(MAX_PREVIOUS_REVISIONS);
            editNumbers = new int[MAX_PREVIOUS_REVISIONS];
            displayedPrevious.add(normalizedPrevious.get(0));
            editNumbers[0] = 0;
            int tailStart = totalEditCount - (MAX_PREVIOUS_REVISIONS - 1);
            for (int i = tailStart; i < totalEditCount; i++) {
                int outIdx = 1 + (i - tailStart);
                displayedPrevious.add(normalizedPrevious.get(i));
                editNumbers[outIdx] = i;
            }
        } else {
            displayedPrevious = normalizedPrevious;
            editNumbers = new int[totalEditCount];
            for (int i = 0; i < totalEditCount; i++) editNumbers[i] = i;
        }

        String originalBadge = strings.get("piko_newx_xchat_edit_history_badge_original");
        String editBadgeTpl = strings.get("piko_newx_xchat_edit_history_badge_edit");
        ArrayList<EditRevision> revisions = new ArrayList<>(displayedPrevious.size() + 1);

        for (int i = 0; i < displayedPrevious.size(); i++) {
            RawRevision raw = displayedPrevious.get(i);
            int editNum = editNumbers[i];
            String badge = editNum == 0 ? originalBadge : formatString(locale, editBadgeTpl, editNum);
            long effectiveTs = raw.timestampMillis;
            if (effectiveTs == NO_TIMESTAMP && editNum == 0) effectiveTs = safeCreated;
            String tsLine = formatTimestampWithRelative(effectiveTs, nowEpochMillis, locale, zoneId, strings);
            revisions.add(createRevision(badge, tsLine, raw.previousText, emptyPlaceholder, false));
        }

        String currentTsLine = formatTimestampWithRelative(safeLatestEdit, nowEpochMillis, locale, zoneId, strings);
        revisions.add(createRevision(currentBadge, currentTsLine, currentText, emptyPlaceholder, true));

        int totalVersionCount = totalEditCount + 1;
        String summarySubtitle = totalEditCount == 1
                ? formatString(locale, strings.get("piko_newx_xchat_edit_history_summary_single"), totalVersionCount)
                : formatString(locale, strings.get("piko_newx_xchat_edit_history_summary_plural"), totalEditCount, totalVersionCount);

        return new EditHistoryModel(
                summarySubtitle, null, Collections.unmodifiableList(revisions), buildCopyAllText(revisions)
        );
    }

    /**
     * Filters null entries, sanitizes timestamps, stably sorts out-of-order timestamped revisions
     * chronologically (keeping timestamp-less slots in place without violating comparator
     * transitivity), and collapses consecutive duplicate revisions.
     */
    private static List<RawRevision> normalizePreviousRevisions(
            @Nullable List<RawRevision> previousRevisions,
            @Nullable String currentText,
            long safeLatestEdit
    ) {
        if (previousRevisions == null || previousRevisions.isEmpty()) return Collections.emptyList();

        ArrayList<RawRevision> clean = new ArrayList<>(Math.min(previousRevisions.size(), MAX_RAW_REVISIONS));
        int limit = Math.min(previousRevisions.size(), MAX_RAW_REVISIONS);
        for (int i = 0; i < limit; i++) {
            RawRevision raw = previousRevisions.get(i);
            if (raw != null) {
                clean.add(new RawRevision(raw.previousText, sanitizeTimestamp(raw.timestampMillis)));
            }
        }
        if (clean.isEmpty()) return Collections.emptyList();

        // Stably sort only valid-timestamp entries across their slots so comparator is a total preorder.
        ArrayList<Integer> tsSlots = new ArrayList<>();
        ArrayList<RawRevision> tsItems = new ArrayList<>();
        for (int i = 0; i < clean.size(); i++) {
            RawRevision r = clean.get(i);
            if (r.timestampMillis != NO_TIMESTAMP) {
                tsSlots.add(i);
                tsItems.add(r);
            }
        }
        if (tsItems.size() > 1) {
            tsItems.sort(Comparator.comparingLong(r -> r.timestampMillis));
            for (int i = 0; i < tsSlots.size(); i++) {
                clean.set(tsSlots.get(i), tsItems.get(i));
            }
        }

        // Collapse consecutive identical revisions (duplicate sync/edit replay events).
        ArrayList<RawRevision> deduped = new ArrayList<>(clean.size());
        for (RawRevision rev : clean) {
            if (!deduped.isEmpty()) {
                RawRevision last = deduped.get(deduped.size() - 1);
                if (isConsecutiveDuplicate(last, rev)) {
                    if (last.timestampMillis == NO_TIMESTAMP && rev.timestampMillis != NO_TIMESTAMP) {
                        deduped.set(deduped.size() - 1, new RawRevision(last.previousText, rev.timestampMillis));
                    }
                    continue;
                }
            }
            deduped.add(rev);
        }

        // Drop a trailing previous entry only if it is an exact duplicate of Current (same text + same timestamp).
        if (deduped.size() > 1 && currentText != null && safeLatestEdit != NO_TIMESTAMP) {
            RawRevision last = deduped.get(deduped.size() - 1);
            if (last.timestampMillis == safeLatestEdit && currentText.equals(last.previousText)) {
                deduped.remove(deduped.size() - 1);
            }
        }
        return deduped;
    }

    private static boolean isConsecutiveDuplicate(RawRevision prev, RawRevision next) {
        boolean prevBlank = prev.previousText == null || prev.previousText.trim().isEmpty();
        boolean nextBlank = next.previousText == null || next.previousText.trim().isEmpty();
        if (!prevBlank && !nextBlank) {
            return prev.previousText.equals(next.previousText);
        }
        return prevBlank && nextBlank
                && prev.timestampMillis != NO_TIMESTAMP
                && prev.timestampMillis == next.timestampMillis;
    }

    private static EditRevision createRevision(
            String badge,
            @Nullable String timestampLine,
            @Nullable String rawText,
            String emptyPlaceholder,
            boolean isCurrent
    ) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return new EditRevision(badge, timestampLine, emptyPlaceholder, null, isCurrent, true);
        }
        String display = truncateSurrogateSafe(rawText, MAX_DISPLAY_TEXT_CHARS, "…");
        String copy = truncateForClipboard(rawText);
        return new EditRevision(badge, timestampLine, display, copy, isCurrent, false);
    }

    @Nullable
    static String selectCurrentText(@Nullable String fullText, @Nullable String textContent) {
        if (fullText != null && !fullText.trim().isEmpty()) return fullText;
        if (textContent != null && !textContent.trim().isEmpty()) return textContent;
        return null;
    }

    static long sanitizeTimestamp(long epochMillis) {
        return (epochMillis > 0L && epochMillis <= MAX_VALID_EPOCH_MILLIS) ? epochMillis : NO_TIMESTAMP;
    }

    static String truncateForClipboard(@Nullable String text) {
        if (text == null) return "";
        return truncateSurrogateSafe(text, MAX_CLIPBOARD_CHARS, "…");
    }

    static String truncateSurrogateSafe(String text, int maxChars, String suffix) {
        if (text.length() <= maxChars) return text;
        int cut = Math.max(0, maxChars - suffix.length());
        if (cut > 0 && Character.isHighSurrogate(text.charAt(cut - 1))) {
            cut--;
        }
        return text.substring(0, cut) + suffix;
    }

    @Nullable
    static String formatTimestampWithRelative(
            long epochMillis, long nowEpochMillis, Locale locale, ZoneId zoneId, StringLookup strings
    ) {
        long safeEpoch = sanitizeTimestamp(epochMillis);
        if (safeEpoch == NO_TIMESTAMP) return null;
        String formattedDate;
        try {
            ZonedDateTime zoned = Instant.ofEpochMilli(safeEpoch).atZone(zoneId);
            formattedDate = DateTimeFormatter
                    .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.MEDIUM)
                    .withLocale(locale)
                    .format(zoned);
        } catch (Throwable ignored) {
            return null;
        }
        String relative = formatRelativeTime(safeEpoch, nowEpochMillis, locale, strings);
        if (relative == null) return formattedDate;
        return formatString(
                locale, strings.get("piko_newx_xchat_edit_history_timestamp_with_relative"), formattedDate, relative
        );
    }

    @Nullable
    static String formatRelativeTime(long epochMillis, long nowEpochMillis, Locale locale, StringLookup strings) {
        long safeEpoch = sanitizeTimestamp(epochMillis);
        if (safeEpoch == NO_TIMESTAMP) return null;
        long deltaMillis = nowEpochMillis - safeEpoch;
        if (deltaMillis < 0L) return null;
        long seconds = deltaMillis / 1_000L;
        if (seconds < 60L) return strings.get("piko_newx_xchat_edit_history_rel_just_now");
        long minutes = seconds / 60L;
        if (minutes < 60L) return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_minutes_ago"), minutes);
        long hours = minutes / 60L;
        if (hours < 24L) return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_hours_ago"), hours);
        long days = hours / 24L;
        if (days < 30L) return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_days_ago"), days);
        long months = days / 30L;
        if (months < 12L) return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_months_ago"), months);
        long years = days / 365L;
        return formatString(locale, strings.get("piko_newx_xchat_edit_history_rel_years_ago"), Math.max(1L, years));
    }

    static String buildCopyAllText(List<EditRevision> revisions) {
        if (revisions == null || revisions.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < revisions.size(); i++) {
            EditRevision rev = revisions.get(i);
            if (i > 0) sb.append("\n\n");
            sb.append('[').append(rev.badge).append(']');
            if (rev.timestampLine != null && !rev.timestampLine.isEmpty()) {
                sb.append(' ').append(rev.timestampLine);
            }
            sb.append('\n').append(rev.copyText != null ? rev.copyText : rev.displayText);
            if (sb.length() > MAX_CLIPBOARD_CHARS) break;
        }
        return truncateForClipboard(sb.toString());
    }

    static String formatString(Locale locale, String template, Object... args) {
        try {
            return String.format(locale, template, args);
        } catch (Throwable ignored) {
            return template;
        }
    }

    static void logErrorSafe(String context, Throwable t) {
        try {
            String errType = t != null ? t.getClass().getSimpleName() : "Throwable";
            NewXLogger.printInfo(() -> context + " (" + errType + ")");
        } catch (Throwable ignored) {
        }
    }

    private static void logInfoSafe(String message) {
        try {
            NewXLogger.printInfo(() -> message);
        } catch (Throwable ignored) {
        }
    }

    private interface CheckedSupplier<T> {
        @Nullable T get();
    }

    @Nullable
    private static <T> T safeCall(CheckedSupplier<T> supplier) {
        try {
            return supplier.get();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long safeTimestamp(CheckedSupplier<Object> supplier) {
        return extractEpochMillisSafe(safeCall(supplier));
    }

    private static long extractEpochMillisSafe(@Nullable Object instant) {
        if (instant == null) return NO_TIMESTAMP;
        try {
            return sanitizeTimestamp(getInstantEpochMillis(instant));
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

    @Nullable static Object getMessageFromLongPress(@Nullable Object longPressMenu) { return null; }
    @Nullable static List<?> getEditHistory(@Nullable Object message) { return null; }
    @Nullable static Object getMessageCreatedInstant(@Nullable Object message) { return null; }
    @Nullable static String getMessageFullText(@Nullable Object message) { return null; }
    @Nullable static String getMessageTextContent(@Nullable Object message) { return null; }
    @Nullable static Object getMessageInfo(@Nullable Object message) { return null; }
    @Nullable static Object getMessageInfoShowTimestamp(@Nullable Object messageInfo) { return null; }
    static boolean getMessageInfoShowEdited(@Nullable Object messageInfo) { return false; }
    @Nullable static String getEditItemPreviousText(@Nullable Object editItem) { return null; }
    @Nullable static Object getEditItemTimestamp(@Nullable Object editItem) { return null; }
    static long getInstantEpochMillis(@Nullable Object instant) { return NO_TIMESTAMP; }
}
