/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import org.junit.Before;
import org.junit.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import app.morphe.extension.newx.misc.XChatEditHistoryHelper.EditHistoryModel;
import app.morphe.extension.newx.misc.XChatEditHistoryHelper.EditRevision;
import app.morphe.extension.newx.misc.XChatEditHistoryHelper.RawRevision;
import app.morphe.extension.newx.misc.XChatEditHistoryHelper.StringLookup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class XChatEditHistoryHelperTest {

    private static final StringLookup STRINGS = createTestStrings();
    private static final long BASE_NOW = ts("2026-06-15T11:00:00Z");

    private static StringLookup createTestStrings() {
        Map<String, String> m = new HashMap<>();
        m.put("piko_newx_xchat_edit_history_summary_single", "1 edit · %1$d versions");
        m.put("piko_newx_xchat_edit_history_summary_plural", "%1$d edits · %2$d versions");
        m.put("piko_newx_xchat_edit_history_badge_original", "Original");
        m.put("piko_newx_xchat_edit_history_badge_edit", "Edit %1$d");
        m.put("piko_newx_xchat_edit_history_badge_current", "Current");
        m.put("piko_newx_xchat_edit_history_empty_text", "(No text)");
        m.put("piko_newx_xchat_edit_history_no_previous_versions",
                "This message is marked as edited, but X did not store any previous versions locally.");
        m.put("piko_newx_xchat_edit_history_timestamp_with_relative", "%1$s (%2$s)");
        m.put("piko_newx_xchat_edit_history_rel_just_now", "just now");
        m.put("piko_newx_xchat_edit_history_rel_minutes_ago", "%1$dm ago");
        m.put("piko_newx_xchat_edit_history_rel_hours_ago", "%1$dh ago");
        m.put("piko_newx_xchat_edit_history_rel_days_ago", "%1$dd ago");
        m.put("piko_newx_xchat_edit_history_rel_months_ago", "%1$dmo ago");
        m.put("piko_newx_xchat_edit_history_rel_years_ago", "%1$dy ago");
        return key -> m.getOrDefault(key, key);
    }

    private static long ts(String iso) {
        return Instant.parse(iso).toEpochMilli();
    }

    private static RawRevision rev(String text, long epochMillis) {
        return new RawRevision(text, epochMillis);
    }

    private static EditHistoryModel build(
            List<RawRevision> previous, String fullText, String textContent,
            long created, long latestEdit, long now, boolean markedEdited
    ) {
        return XChatEditHistoryHelper.buildEditHistoryData(
                previous, fullText, textContent, created, latestEdit, now,
                markedEdited, Locale.US, ZoneOffset.UTC, STRINGS
        );
    }

    private static EditHistoryModel build(
            List<RawRevision> previous, String currentText, long created, long latestEdit, long now
    ) {
        return build(previous, currentText, currentText, created, latestEdit, now, false);
    }

    @Before
    public void resetState() {
        XChatEditHistoryHelper.resetClickDebounce();
    }

    @Test
    public void singleEditProducesOriginalAndCurrentWithExactTimestamps() {
        long created = ts("2026-06-15T10:00:00Z");
        long edited = ts("2026-06-15T10:05:00Z");
        long now = ts("2026-06-15T10:10:00Z");

        EditHistoryModel model = build(Collections.singletonList(rev("First draft", created)), "Final text", created, edited, now);

        assertEquals("1 edit · 2 versions", model.summarySubtitle);
        assertEquals(2, model.revisions.size());

        EditRevision original = model.revisions.get(0);
        assertEquals("Original", original.badge);
        assertEquals("First draft", original.displayText);
        assertEquals("First draft", original.copyText);
        assertFalse(original.isCurrent);
        assertFalse(original.isEmptyPlaceholder);
        assertTrue(original.timestampLine.contains("10m ago"));

        EditRevision current = model.revisions.get(1);
        assertEquals("Current", current.badge);
        assertEquals("Final text", current.displayText);
        assertTrue(current.isCurrent);
        assertTrue(current.timestampLine.contains("5m ago"));

        assertTrue(model.copyAllText.contains("[Original] "));
        assertTrue(model.copyAllText.contains("\nFirst draft\n\n[Current] "));
        assertTrue(model.copyAllText.endsWith("\nFinal text"));
    }

    @Test
    public void multipleEditsPreserveChronologicalOrderAndEditNumbering() {
        long t0 = ts("2026-06-15T08:00:00Z");
        long t1 = ts("2026-06-15T09:00:00Z");
        long t2 = ts("2026-06-15T10:00:00Z");
        long t3 = ts("2026-06-15T10:59:30Z");

        EditHistoryModel model = build(
                Arrays.asList(rev("Version 0", t0), rev("Version 1", t1), rev("Version 2", t2)),
                "Version 3", t0, t3, BASE_NOW
        );

        assertEquals("3 edits · 4 versions", model.summarySubtitle);
        assertEquals(4, model.revisions.size());
        assertEquals("Original", model.revisions.get(0).badge);
        assertTrue(model.revisions.get(0).timestampLine.contains("3h ago"));
        assertEquals("Edit 1", model.revisions.get(1).badge);
        assertTrue(model.revisions.get(1).timestampLine.contains("2h ago"));
        assertEquals("Edit 2", model.revisions.get(2).badge);
        assertTrue(model.revisions.get(2).timestampLine.contains("1h ago"));
        assertEquals("Current", model.revisions.get(3).badge);
        assertTrue(model.revisions.get(3).isCurrent);
        assertTrue(model.revisions.get(3).timestampLine.contains("just now"));
    }

    @Test
    public void outOfOrderAndMixedTimestamplessRevisionsSortChronologically() {
        long t0 = ts("2026-06-15T08:00:00Z");
        long t1 = ts("2026-06-15T09:00:00Z");
        long t2 = ts("2026-06-15T10:00:00Z");
        long t3 = ts("2026-06-15T10:30:00Z");

        EditHistoryModel reversed = build(
                Arrays.asList(rev("V2", t2), rev("V0", t0), rev("V1", t1)), "V3", t0, t3, BASE_NOW
        );
        assertEquals("V0", reversed.revisions.get(0).displayText);
        assertEquals("V1", reversed.revisions.get(1).displayText);
        assertEquals("V2", reversed.revisions.get(2).displayText);
        assertEquals("V3", reversed.revisions.get(3).displayText);

        // Mixed valid + missing timestamps must stay transitive and keep timestampless slots in place.
        EditHistoryModel mixed = build(
                Arrays.asList(rev("NoTsStart", XChatEditHistoryHelper.NO_TIMESTAMP), rev("Late", t2), rev("Early", t1)),
                "Final", t0, t3, BASE_NOW
        );
        assertEquals("NoTsStart", mixed.revisions.get(0).displayText);
        assertNotNull(mixed.revisions.get(0).timestampLine); // falls back to created
        assertEquals("Early", mixed.revisions.get(1).displayText);
        assertEquals("Late", mixed.revisions.get(2).displayText);
    }

    @Test
    public void consecutiveDuplicatesCollapsedWhileNonConsecutiveRepeatsKept() {
        long t0 = ts("2026-06-15T08:00:00Z");
        long t1 = ts("2026-06-15T09:00:00Z");
        long t2 = ts("2026-06-15T10:00:00Z");
        long t3 = ts("2026-06-15T10:30:00Z");

        EditHistoryModel model = build(
                Arrays.asList(
                        rev("A", XChatEditHistoryHelper.NO_TIMESTAMP),
                        rev("A", t0),
                        rev("B", t1),
                        rev("A", t2),
                        rev("Final", t3) // exact duplicate of Current (same text + timestamp)
                ),
                "Final", t0, t3, BASE_NOW
        );

        assertEquals("3 edits · 4 versions", model.summarySubtitle);
        assertEquals(4, model.revisions.size());
        assertEquals("A", model.revisions.get(0).displayText);
        assertNotNull(model.revisions.get(0).timestampLine); // inherited t0 from collapsed duplicate
        assertEquals("B", model.revisions.get(1).displayText);
        assertEquals("A", model.revisions.get(2).displayText); // non-consecutive revert kept
        assertEquals("Final", model.revisions.get(3).displayText);
    }

    @Test
    public void missingAndCorruptTimestampsDegradeGracefully() {
        long created = ts("2026-06-14T10:00:00Z");
        long now = ts("2026-06-15T10:00:00Z");

        EditHistoryModel model = build(
                Arrays.asList(
                        rev("Original text", XChatEditHistoryHelper.NO_TIMESTAMP),
                        rev("Negative ts", -5_000L),
                        rev("Zero ts", 0L),
                        rev("Corrupt huge ts", Long.MAX_VALUE),
                        rev("Nanosecond ts", 1_750_000_000_000_000L)
                ),
                "Edited text", null, created, XChatEditHistoryHelper.NO_TIMESTAMP, now, false
        );

        assertEquals(6, model.revisions.size());
        assertTrue(model.revisions.get(0).timestampLine.contains("1d ago"));
        for (int i = 1; i < 6; i++) {
            assertNull(model.revisions.get(i).timestampLine);
        }

        // Future timestamp (clock skew) still formats date cleanly without relative suffix.
        String futureFormatted = XChatEditHistoryHelper.formatTimestampWithRelative(
                now + 120_000L, now, Locale.US, ZoneOffset.UTC, STRINGS
        );
        assertNotNull(futureFormatted);
        assertFalse(futureFormatted.contains("("));
    }

    @Test
    public void selectCurrentTextPrefersFullTextFallsBackToTextContentAndPlaceholder() {
        assertEquals("Full with https://x.com", XChatEditHistoryHelper.selectCurrentText("Full with https://x.com", "Short"));
        assertEquals("Short", XChatEditHistoryHelper.selectCurrentText("   ", "Short"));
        assertEquals("Short", XChatEditHistoryHelper.selectCurrentText(null, "Short"));
        assertNull(XChatEditHistoryHelper.selectCurrentText("", "   "));

        long t0 = ts("2026-06-15T09:00:00Z");
        EditHistoryModel model = build(
                Collections.singletonList(rev("   ", t0)), null, "", t0, t0, ts("2026-06-15T10:00:00Z"), false
        );
        assertEquals("(No text)", model.revisions.get(0).displayText);
        assertNull(model.revisions.get(0).copyText);
        assertTrue(model.revisions.get(0).isEmptyPlaceholder);
        assertEquals("(No text)", model.revisions.get(1).displayText);
        assertNull(model.revisions.get(1).copyText);
        assertTrue(model.revisions.get(1).isEmptyPlaceholder);
    }

    @Test
    public void emptyNullAndUnmarkedEditHistoryHandledSafely() {
        EditHistoryModel empty = build(Collections.emptyList(), "Unedited", 1000L, 1000L, 2000L);
        assertNull(empty.summarySubtitle);
        assertTrue(empty.revisions.isEmpty());
        assertEquals("", empty.copyAllText);

        long t0 = ts("2026-06-15T10:00:00Z");
        EditHistoryModel mixedNulls = build(
                Arrays.asList(null, rev("First draft", t0), null), "Final", "Final", t0, t0 + 60_000L, BASE_NOW, true
        );
        assertEquals("1 edit · 2 versions", mixedNulls.summarySubtitle);
        assertNull(mixedNulls.notice);
        assertEquals(2, mixedNulls.revisions.size());

        EditHistoryModel onlyNulls = build(
                Collections.singletonList(null), "Unedited", "Unedited", t0, XChatEditHistoryHelper.NO_TIMESTAMP, BASE_NOW, false
        );
        assertTrue(onlyNulls.revisions.isEmpty());
        assertNull(onlyNulls.notice);
    }

    @Test
    public void menuActionAppendingRespectsToggleNullListsAndDeduplication() {
        List<Object> existing = Collections.singletonList("replyAction");
        Object message = new Object();
        List<Object> editHistory = Collections.singletonList("edit1");

        assertSame(existing, XChatEditHistoryHelper.appendActionIfEdited(existing, message, null, true));
        assertSame(existing, XChatEditHistoryHelper.appendActionIfEdited(existing, message, Collections.emptyList(), true));
        assertSame(existing, XChatEditHistoryHelper.appendActionIfEdited(existing, message, Collections.singletonList(null), false, true));
        assertSame(existing, XChatEditHistoryHelper.appendActionIfEdited(existing, message, editHistory, false));

        List<Object> appended = XChatEditHistoryHelper.appendActionIfEdited(existing, message, editHistory, true);
        assertEquals(2, appended.size());
        assertTrue(appended.get(1) instanceof XChatEditHistoryAction);
        assertSame(message, ((XChatEditHistoryAction) appended.get(1)).message);
        assertSame(appended, XChatEditHistoryHelper.appendActionIfEdited(appended, message, editHistory, true));

        // Null hook entry guards must never throw.
        assertNull(XChatEditHistoryHelper.appendEditHistoryAction(null, null));
        assertSame(existing, XChatEditHistoryHelper.appendEditHistoryAction(null, existing));
    }

    @Test
    public void markedEditedWithoutLocalRevisionsStillAppendsActionAndShowsNotice() {
        List<Object> existing = Collections.singletonList("infoAction");
        Object message = new Object();

        List<Object> editedFlagOnly = XChatEditHistoryHelper.appendActionIfEdited(
                existing, message, Collections.emptyList(), true, true
        );
        assertEquals(2, editedFlagOnly.size());

        EditHistoryModel model = build(
                Collections.emptyList(), "Current edited text", "Current edited text",
                XChatEditHistoryHelper.NO_TIMESTAMP, ts("2026-06-15T10:05:00Z"), ts("2026-06-15T10:10:00Z"), true
        );
        assertNotNull(model.notice);
        assertTrue(model.notice.contains("marked as edited"));
        assertEquals(1, model.revisions.size());
        assertEquals("Current", model.revisions.get(0).badge);
        assertTrue(model.revisions.get(0).isCurrent);
    }

    @Test
    public void relativeTimeFormattingCoversAllRangesAndFutureSkew() {
        long now = ts("2026-06-15T12:00:00Z");
        assertNull(XChatEditHistoryHelper.formatRelativeTime(now + 60_000L, now, Locale.US, STRINGS));
        assertNull(XChatEditHistoryHelper.formatRelativeTime(-1L, now, Locale.US, STRINGS));
        assertEquals("just now", XChatEditHistoryHelper.formatRelativeTime(now - 30_000L, now, Locale.US, STRINGS));
        assertEquals("12m ago", XChatEditHistoryHelper.formatRelativeTime(now - 12L * 60_000L, now, Locale.US, STRINGS));
        assertEquals("5h ago", XChatEditHistoryHelper.formatRelativeTime(now - 5L * 3_600_000L, now, Locale.US, STRINGS));
        assertEquals("4d ago", XChatEditHistoryHelper.formatRelativeTime(now - 4L * 86_400_000L, now, Locale.US, STRINGS));
        assertEquals("3mo ago", XChatEditHistoryHelper.formatRelativeTime(now - 95L * 86_400_000L, now, Locale.US, STRINGS));
        assertEquals("2y ago", XChatEditHistoryHelper.formatRelativeTime(now - 740L * 86_400_000L, now, Locale.US, STRINGS));
    }

    @Test
    public void rtlAndMultilineTextPreservedVerbatim() {
        long t0 = ts("2026-06-15T10:00:00Z");
        String orig = "مرحبا بالعالم\nالسطر الثاني";
        String edited = "أهلاً وسهلاً\nتعديل الرسالة";

        EditHistoryModel model = build(Collections.singletonList(rev(orig, t0)), edited, t0, t0 + 60_000L, t0 + 120_000L);
        assertEquals(orig, model.revisions.get(0).displayText);
        assertEquals(orig, model.revisions.get(0).copyText);
        assertEquals(edited, model.revisions.get(1).displayText);
        assertTrue(model.copyAllText.contains(orig) && model.copyAllText.contains(edited));
    }

    @Test
    public void longTextAndHighEditCountsBoundedWithoutSplittingSurrogates() {
        // Long text with trailing emoji at exact truncation boundary must not leave an unpaired high surrogate.
        StringBuilder longMsg = new StringBuilder();
        for (int i = 0; i < 2_500; i++) longMsg.append("\uD83D\uDE00"); // 5,000 chars of surrogate pairs
        long t0 = ts("2026-06-15T10:00:00Z");
        EditHistoryModel longModel = build(Collections.singletonList(rev(longMsg.toString(), t0)), "Short", t0, t0 + 1000L, BASE_NOW);
        String displayed = longModel.revisions.get(0).displayText;
        assertTrue(displayed.length() <= XChatEditHistoryHelper.MAX_DISPLAY_TEXT_CHARS);
        assertTrue(displayed.endsWith("…"));
        assertFalse(Character.isHighSurrogate(displayed.charAt(displayed.length() - 2)));
        assertEquals(5_000, longModel.revisions.get(0).copyText.length());

        // Oversized clipboard payload is capped below Android Binder TransactionTooLargeException limits.
        StringBuilder huge = new StringBuilder(250_000);
        for (int i = 0; i < 250_000; i++) huge.append('x');
        String capped = XChatEditHistoryHelper.truncateForClipboard(huge.toString());
        assertEquals(XChatEditHistoryHelper.MAX_CLIPBOARD_CHARS, capped.length());
        assertTrue(capped.endsWith("…"));

        // High edit counts (> 100) are bounded to MAX_PREVIOUS_REVISIONS + Current while preserving Original + recent indices.
        List<RawRevision> many = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            many.add(rev("Msg #" + i, t0 + i * 1_000L));
        }
        EditHistoryModel manyModel = build(many, "Final", t0, t0 + 150_000L, BASE_NOW);
        assertEquals("150 edits · 151 versions", manyModel.summarySubtitle);
        assertEquals(XChatEditHistoryHelper.MAX_PREVIOUS_REVISIONS + 1, manyModel.revisions.size());
        assertEquals("Original", manyModel.revisions.get(0).badge);
        assertEquals("Msg #0", manyModel.revisions.get(0).displayText);
        assertEquals("Edit 51", manyModel.revisions.get(1).badge);
        assertEquals("Msg #51", manyModel.revisions.get(1).displayText);
        assertEquals("Edit 149", manyModel.revisions.get(99).badge);
        assertEquals("Current", manyModel.revisions.get(100).badge);
    }

    @Test
    public void clickDebounceAndActionEqualityWorkCleanly() {
        assertTrue(XChatEditHistoryHelper.tryAcquireClick(1_000L));
        assertFalse(XChatEditHistoryHelper.tryAcquireClick(1_100L));
        assertFalse(XChatEditHistoryHelper.tryAcquireClick(1_299L));
        assertTrue(XChatEditHistoryHelper.tryAcquireClick(1_300L));
        XChatEditHistoryHelper.resetClickDebounce();
        assertTrue(XChatEditHistoryHelper.tryAcquireClick(1_350L));

        // Null / invalid action clicks no-op safely.
        XChatEditHistoryHelper.onEditHistoryActionClicked(null);
        XChatEditHistoryHelper.onEditHistoryActionClicked("not-an-action");
        XChatEditHistoryHelper.onEditHistoryActionClicked(new XChatEditHistoryAction(null));

        Object msgA = new Object();
        Object msgB = new Object();
        XChatEditHistoryAction a1 = new XChatEditHistoryAction(msgA);
        XChatEditHistoryAction a2 = new XChatEditHistoryAction(msgA);
        XChatEditHistoryAction a3 = new XChatEditHistoryAction(msgB);
        assertEquals(a1, a2);
        assertEquals(a1.hashCode(), a2.hashCode());
        assertNotEquals(a1, a3);
    }
}
