/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import org.junit.Test;

import java.time.Instant;
import java.time.ZoneOffset;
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

    private static final StringLookup TEST_STRINGS = createTestStrings();

    private static StringLookup createTestStrings() {
        Map<String, String> map = new HashMap<>();
        map.put("piko_newx_xchat_edit_history_summary_single", "1 edit · %1$d versions");
        map.put("piko_newx_xchat_edit_history_summary_plural", "%1$d edits · %2$d versions");
        map.put("piko_newx_xchat_edit_history_badge_original", "Original");
        map.put("piko_newx_xchat_edit_history_badge_edit", "Edit %1$d");
        map.put("piko_newx_xchat_edit_history_badge_current", "Current");
        map.put("piko_newx_xchat_edit_history_empty_text", "(No text)");
        map.put(
                "piko_newx_xchat_edit_history_no_previous_versions",
                "This message is marked as edited, but X did not store any previous versions locally."
        );
        map.put("piko_newx_xchat_edit_history_timestamp_with_relative", "%1$s (%2$s)");
        map.put("piko_newx_xchat_edit_history_rel_just_now", "just now");
        map.put("piko_newx_xchat_edit_history_rel_minutes_ago", "%1$dm ago");
        map.put("piko_newx_xchat_edit_history_rel_hours_ago", "%1$dh ago");
        map.put("piko_newx_xchat_edit_history_rel_days_ago", "%1$dd ago");
        map.put("piko_newx_xchat_edit_history_rel_months_ago", "%1$dmo ago");
        map.put("piko_newx_xchat_edit_history_rel_years_ago", "%1$dy ago");
        return key -> map.getOrDefault(key, key);
    }

    @Test
    public void singleEditProducesOriginalAndCurrentWithExactTimestamps() {
        long created = Instant.parse("2026-06-15T10:00:00Z").toEpochMilli();
        long edited = Instant.parse("2026-06-15T10:05:00Z").toEpochMilli();
        long now = Instant.parse("2026-06-15T10:10:00Z").toEpochMilli();

        EditHistoryModel model = XChatEditHistoryHelper.buildEditHistoryData(
                Collections.singletonList(new RawRevision("First draft", created)),
                "Final text",
                "Final text",
                created,
                edited,
                now,
                Locale.US,
                ZoneOffset.UTC,
                TEST_STRINGS
        );

        assertEquals("1 edit · 2 versions", model.summarySubtitle);
        assertEquals(2, model.revisions.size());

        EditRevision original = model.revisions.get(0);
        assertEquals("Original", original.badge);
        assertEquals("First draft", original.displayText);
        assertEquals("First draft", original.copyText);
        assertFalse(original.isCurrent);
        assertFalse(original.isEmptyPlaceholder);
        assertNotNull(original.timestampLine);
        assertTrue(original.timestampLine.contains("10m ago"));

        EditRevision current = model.revisions.get(1);
        assertEquals("Current", current.badge);
        assertEquals("Final text", current.displayText);
        assertEquals("Final text", current.copyText);
        assertTrue(current.isCurrent);
        assertFalse(current.isEmptyPlaceholder);
        assertNotNull(current.timestampLine);
        assertTrue(current.timestampLine.contains("5m ago"));

        assertTrue(model.copyAllText.contains("[Original] "));
        assertTrue(model.copyAllText.contains("\nFirst draft\n\n[Current] "));
        assertTrue(model.copyAllText.endsWith("\nFinal text"));
    }

    @Test
    public void multipleEditsPreserveChronologicalOrderAndEditNumbering() {
        long t0 = Instant.parse("2026-06-15T08:00:00Z").toEpochMilli();
        long t1 = Instant.parse("2026-06-15T09:00:00Z").toEpochMilli();
        long t2 = Instant.parse("2026-06-15T10:00:00Z").toEpochMilli();
        long t3 = Instant.parse("2026-06-15T10:59:30Z").toEpochMilli();
        long now = Instant.parse("2026-06-15T11:00:00Z").toEpochMilli();

        List<RawRevision> raw = Arrays.asList(
                new RawRevision("Version 0", t0),
                new RawRevision("Version 1", t1),
                new RawRevision("Version 2", t2)
        );

        EditHistoryModel model = XChatEditHistoryHelper.buildEditHistoryData(
                raw,
                "Version 3",
                "Version 3",
                t0,
                t3,
                now,
                Locale.US,
                ZoneOffset.UTC,
                TEST_STRINGS
        );

        assertEquals("3 edits · 4 versions", model.summarySubtitle);
        assertEquals(4, model.revisions.size());
        assertEquals("Original", model.revisions.get(0).badge);
        assertEquals("Version 0", model.revisions.get(0).displayText);
        assertTrue(model.revisions.get(0).timestampLine.contains("3h ago"));

        assertEquals("Edit 1", model.revisions.get(1).badge);
        assertEquals("Version 1", model.revisions.get(1).displayText);
        assertTrue(model.revisions.get(1).timestampLine.contains("2h ago"));

        assertEquals("Edit 2", model.revisions.get(2).badge);
        assertEquals("Version 2", model.revisions.get(2).displayText);
        assertTrue(model.revisions.get(2).timestampLine.contains("1h ago"));

        assertEquals("Current", model.revisions.get(3).badge);
        assertEquals("Version 3", model.revisions.get(3).displayText);
        assertTrue(model.revisions.get(3).isCurrent);
        assertTrue(model.revisions.get(3).timestampLine.contains("just now"));
    }

    @Test
    public void missingTimestampsFallBackCleanlyWithoutFabricatingCurrentEditTime() {
        long created = Instant.parse("2026-06-14T10:00:00Z").toEpochMilli();
        long now = Instant.parse("2026-06-15T10:00:00Z").toEpochMilli();

        EditHistoryModel model = XChatEditHistoryHelper.buildEditHistoryData(
                Collections.singletonList(new RawRevision("Original text", XChatEditHistoryHelper.NO_TIMESTAMP)),
                "Edited text",
                null,
                created,
                XChatEditHistoryHelper.NO_TIMESTAMP,
                now,
                Locale.US,
                ZoneOffset.UTC,
                TEST_STRINGS
        );

        assertEquals(2, model.revisions.size());
        assertNotNull(model.revisions.get(0).timestampLine);
        assertTrue(model.revisions.get(0).timestampLine.contains("1d ago"));
        assertNull(model.revisions.get(1).timestampLine);
    }

    @Test
    public void selectCurrentTextPrefersFullTextFallsBackToTextContentAndPlaceholder() {
        assertEquals("Full with https://x.com", XChatEditHistoryHelper.selectCurrentText(
                "Full with https://x.com", "Short"
        ));
        assertEquals("Short", XChatEditHistoryHelper.selectCurrentText("   ", "Short"));
        assertEquals("Short", XChatEditHistoryHelper.selectCurrentText(null, "Short"));
        assertNull(XChatEditHistoryHelper.selectCurrentText("", "   "));

        long t0 = Instant.parse("2026-06-15T09:00:00Z").toEpochMilli();
        long now = Instant.parse("2026-06-15T10:00:00Z").toEpochMilli();
        EditHistoryModel model = XChatEditHistoryHelper.buildEditHistoryData(
                Collections.singletonList(new RawRevision("   ", t0)),
                null,
                "",
                t0,
                t0,
                now,
                Locale.US,
                ZoneOffset.UTC,
                TEST_STRINGS
        );
        assertEquals("(No text)", model.revisions.get(0).displayText);
        assertNull(model.revisions.get(0).copyText);
        assertTrue(model.revisions.get(0).isEmptyPlaceholder);
        assertEquals("(No text)", model.revisions.get(1).displayText);
        assertNull(model.revisions.get(1).copyText);
        assertTrue(model.revisions.get(1).isEmptyPlaceholder);
    }

    @Test
    public void emptyOrNullEditHistoryReturnsEmptyModel() {
        EditHistoryModel empty = XChatEditHistoryHelper.buildEditHistoryData(
                Collections.emptyList(),
                "Unedited",
                "Unedited",
                1000L,
                1000L,
                2000L,
                Locale.US,
                ZoneOffset.UTC,
                TEST_STRINGS
        );
        assertNull(empty.summarySubtitle);
        assertTrue(empty.revisions.isEmpty());
        assertEquals("", empty.copyAllText);
    }

    @Test
    public void uneditedMessageDoesNotModifyMenuActions() {
        List<Object> existing = Collections.singletonList("replyAction");
        Object message = new Object();

        List<Object> resultNull = XChatEditHistoryHelper.appendActionIfEdited(existing, message, null, true);
        List<Object> resultEmpty = XChatEditHistoryHelper.appendActionIfEdited(
                existing, message, Collections.emptyList(), true
        );

        assertSame(existing, resultNull);
        assertSame(existing, resultEmpty);
    }

    @Test
    public void editedMessageAppendsActionOnceAndRespectsSettingToggle() {
        List<Object> existing = Collections.singletonList("replyAction");
        Object message = new Object();
        List<Object> editHistory = Collections.singletonList("edit1");

        // Disabled setting leaves menu untouched even for edited messages
        List<Object> whenDisabled = XChatEditHistoryHelper.appendActionIfEdited(existing, message, editHistory, false);
        assertSame(existing, whenDisabled);

        // Enabled setting appends XChatEditHistoryAction
        List<Object> whenEnabled = XChatEditHistoryHelper.appendActionIfEdited(existing, message, editHistory, true);
        assertEquals(2, whenEnabled.size());
        assertEquals("replyAction", whenEnabled.get(0));
        assertTrue(whenEnabled.get(1) instanceof XChatEditHistoryAction);
        assertSame(message, ((XChatEditHistoryAction) whenEnabled.get(1)).message);

        // Calling again does not duplicate the action
        List<Object> deduped = XChatEditHistoryHelper.appendActionIfEdited(whenEnabled, message, editHistory, true);
        assertSame(whenEnabled, deduped);
    }

    @Test
    public void relativeTimeFormattingCoversAllRangesAndFutureSkew() {
        long now = Instant.parse("2026-06-15T12:00:00Z").toEpochMilli();
        assertNull(XChatEditHistoryHelper.formatRelativeTime(now + 60_000L, now, Locale.US, TEST_STRINGS));
        assertEquals("just now", XChatEditHistoryHelper.formatRelativeTime(now - 30_000L, now, Locale.US, TEST_STRINGS));
        assertEquals("12m ago", XChatEditHistoryHelper.formatRelativeTime(now - 12L * 60_000L, now, Locale.US, TEST_STRINGS));
        assertEquals("5h ago", XChatEditHistoryHelper.formatRelativeTime(now - 5L * 3_600_000L, now, Locale.US, TEST_STRINGS));
        assertEquals("4d ago", XChatEditHistoryHelper.formatRelativeTime(now - 4L * 86_400_000L, now, Locale.US, TEST_STRINGS));
        assertEquals("3mo ago", XChatEditHistoryHelper.formatRelativeTime(now - 95L * 86_400_000L, now, Locale.US, TEST_STRINGS));
        assertEquals("2y ago", XChatEditHistoryHelper.formatRelativeTime(now - 740L * 86_400_000L, now, Locale.US, TEST_STRINGS));
    }

    @Test
    public void rtlAndMultilineTextPreservedVerbatim() {
        long t0 = Instant.parse("2026-06-15T10:00:00Z").toEpochMilli();
        long t1 = Instant.parse("2026-06-15T10:01:00Z").toEpochMilli();
        long now = Instant.parse("2026-06-15T10:02:00Z").toEpochMilli();

        String originalArabic = "مرحبا بالعالم\nالسطر الثاني";
        String editedArabic = "أهلاً وسهلاً\nتعديل الرسالة";

        EditHistoryModel model = XChatEditHistoryHelper.buildEditHistoryData(
                Collections.singletonList(new RawRevision(originalArabic, t0)),
                editedArabic,
                editedArabic,
                t0,
                t1,
                now,
                Locale.US,
                ZoneOffset.UTC,
                TEST_STRINGS
        );

        assertEquals(originalArabic, model.revisions.get(0).displayText);
        assertEquals(originalArabic, model.revisions.get(0).copyText);
        assertEquals(editedArabic, model.revisions.get(1).displayText);
        assertEquals(editedArabic, model.revisions.get(1).copyText);
        assertTrue(model.copyAllText.contains(originalArabic));
        assertTrue(model.copyAllText.contains(editedArabic));
    }

    @Test
    public void actionEqualityMatchesWrappedMessage() {
        Object msgA = new Object();
        Object msgB = new Object();
        XChatEditHistoryAction action1 = new XChatEditHistoryAction(msgA);
        XChatEditHistoryAction action2 = new XChatEditHistoryAction(msgA);
        XChatEditHistoryAction action3 = new XChatEditHistoryAction(msgB);

        assertEquals(action1, action2);
        assertEquals(action1.hashCode(), action2.hashCode());
        assertNotEquals(action1, action3);
    }

    @Test
    public void markedEditedWithoutLocalRevisionsStillAppendsActionAndShowsNotice() {
        List<Object> existing = Collections.singletonList("infoAction");
        Object message = new Object();

        List<Object> unedited = XChatEditHistoryHelper.appendActionIfEdited(
                existing, message, Collections.emptyList(), false, true
        );
        assertSame(existing, unedited);

        List<Object> editedFlagOnly = XChatEditHistoryHelper.appendActionIfEdited(
                existing, message, Collections.emptyList(), true, true
        );
        assertEquals(2, editedFlagOnly.size());
        assertTrue(editedFlagOnly.get(1) instanceof XChatEditHistoryAction);
        assertSame(message, ((XChatEditHistoryAction) editedFlagOnly.get(1)).message);

        long editedTs = Instant.parse("2026-06-15T10:05:00Z").toEpochMilli();
        long now = Instant.parse("2026-06-15T10:10:00Z").toEpochMilli();
        EditHistoryModel model = XChatEditHistoryHelper.buildEditHistoryData(
                Collections.emptyList(),
                "Current edited text",
                "Current edited text",
                XChatEditHistoryHelper.NO_TIMESTAMP,
                editedTs,
                now,
                true,
                Locale.US,
                ZoneOffset.UTC,
                TEST_STRINGS
        );
        assertNotNull(model.notice);
        assertTrue(model.notice.contains("marked as edited"));
        assertEquals(1, model.revisions.size());
        assertEquals("Current", model.revisions.get(0).badge);
        assertEquals("Current edited text", model.revisions.get(0).displayText);
        assertTrue(model.revisions.get(0).isCurrent);
        assertNotNull(model.revisions.get(0).timestampLine);
    }

    @Test
    public void nullRevisionEntriesAreIgnoredSafely() {
        long t0 = Instant.parse("2026-06-15T10:00:00Z").toEpochMilli();
        long t1 = Instant.parse("2026-06-15T10:05:00Z").toEpochMilli();
        long now = Instant.parse("2026-06-15T10:10:00Z").toEpochMilli();

        EditHistoryModel mixed = XChatEditHistoryHelper.buildEditHistoryData(
                Arrays.asList(null, new RawRevision("First draft", t0), null),
                "Final text",
                "Final text",
                t0,
                t1,
                now,
                true,
                Locale.US,
                ZoneOffset.UTC,
                TEST_STRINGS
        );
        assertEquals("1 edit · 2 versions", mixed.summarySubtitle);
        assertNull(mixed.notice);
        assertEquals(2, mixed.revisions.size());
        assertEquals("Original", mixed.revisions.get(0).badge);
        assertEquals("First draft", mixed.revisions.get(0).displayText);
        assertEquals("Current", mixed.revisions.get(1).badge);
        assertEquals("Final text", mixed.revisions.get(1).displayText);

        EditHistoryModel onlyNullsUnmarked = XChatEditHistoryHelper.buildEditHistoryData(
                Collections.singletonList(null),
                "Unedited",
                "Unedited",
                t0,
                XChatEditHistoryHelper.NO_TIMESTAMP,
                now,
                false,
                Locale.US,
                ZoneOffset.UTC,
                TEST_STRINGS
        );
        assertTrue(onlyNullsUnmarked.revisions.isEmpty());
        assertNull(onlyNullsUnmarked.notice);
    }
}
