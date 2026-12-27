/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.xml.parsers.DocumentBuilderFactory;

import app.morphe.extension.newx.misc.ProfileInfoModels.AboutAccountData;
import app.morphe.extension.newx.misc.ProfileInfoModels.DialogModel;
import app.morphe.extension.newx.misc.ProfileInfoModels.ProfileSnapshot;
import app.morphe.extension.newx.misc.ProfileInfoModels.RestProfileData;
import app.morphe.extension.newx.misc.ProfileInfoModels.Row;
import app.morphe.extension.newx.misc.ProfileInfoModels.Section;
import app.morphe.extension.newx.misc.ProfileInfoModels.StringLookup;
import app.morphe.extension.newx.misc.ProfileInfoModels.VisibilityPrefs;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public final class ProfileInfoHelperTest {
    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final Instant FIXED_NOW = Instant.parse("2026-12-26T12:00:00Z");

    private static StringLookup strings;

    @BeforeClass
    public static void loadNewXStringResources() throws Exception {
        Path repoRoot = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (repoRoot != null && !Files.exists(repoRoot.resolve("patches/src/main/resources/addresources/values/newx/strings.xml"))) {
            repoRoot = repoRoot.getParent();
        }
        assertNotNull("Could not locate repository root containing NewX strings.xml", repoRoot);
        Path stringsXml = repoRoot.resolve("patches/src/main/resources/addresources/values/newx/strings.xml");
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(stringsXml.toFile());
        NodeList nodes = doc.getElementsByTagName("string");
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            map.put(element.getAttribute("name"),
                    element.getTextContent().replace("\\'", "'").replace("\\\"", "\""));
        }
        strings = key -> {
            String value = map.get(key);
            if (value == null) throw new AssertionError("Missing string resource: " + key);
            return value;
        };
    }

    @Before
    @After
    public void resetCache() {
        ProfileInfoHelper.clearRestDataCache();
    }

    @Test
    public void defaultsHideNonEssentialSectionsAndGateNetworkRequests() {
        VisibilityPrefs defaults = VisibilityPrefs.defaults();
        assertTrue(defaults.fetchExtraStats);
        assertFalse(defaults.showAboutAccount);
        assertTrue(defaults.showStats);
        assertTrue(defaults.showAccount);
        assertTrue(defaults.showRelationship);
        assertFalse(defaults.showActivity);
        assertFalse(defaults.showAdditionalCounts);
        assertFalse(defaults.showDetails);
        assertFalse(defaults.showSignals);
        assertFalse(defaults.showMediaUrls);
        assertTrue(defaults.needsNetworkFetch());
        assertTrue(defaults.needsGraphQlMediaFallback());
        assertFalse(defaults.needsAboutAccountFetch());
        assertTrue(defaults.hasAnySectionEnabled());

        // Disabling all REST-backed sections skips REST
        VisibilityPrefs localOnly = new VisibilityPrefs(true, false, false, true, true, false, true, true, false, false);
        assertFalse(localOnly.needsNetworkFetch());
        assertFalse(localOnly.needsGraphQlMediaFallback());
        assertFalse(localOnly.needsAboutAccountFetch());

        // Enabling any single REST-backed section re-enables REST fetch
        assertTrue(new VisibilityPrefs(true, false, false, false, false, true, false, false, false, false).needsNetworkFetch());
        assertTrue(new VisibilityPrefs(true, false, false, false, false, false, false, false, true, false).needsNetworkFetch());
        assertTrue(new VisibilityPrefs(true, false, false, false, false, false, false, false, false, true).needsNetworkFetch());
        assertFalse(new VisibilityPrefs(true, false, false, false, false, true, false, false, true, true).needsGraphQlMediaFallback());

        // fetchExtraStats OFF suppresses REST while About account stays independent
        VisibilityPrefs fetchOffWithAbout = new VisibilityPrefs(false, true, true, true, true, true, true, true, true, true);
        assertFalse(fetchOffWithAbout.needsNetworkFetch());
        assertFalse(fetchOffWithAbout.needsGraphQlMediaFallback());
        assertTrue(fetchOffWithAbout.needsAboutAccountFetch());

        VisibilityPrefs aboutOnly = new VisibilityPrefs(true, true, false, false, false, false, false, false, false, false);
        assertTrue(aboutOnly.hasAnySectionEnabled());
        assertFalse(aboutOnly.needsNetworkFetch());
        assertTrue(aboutOnly.needsAboutAccountFetch());
    }

    @Test
    public void defaultPresetShowsOnlyEssentialSectionsAndCopySummaryHonorsVisibility() {
        ProfileSnapshot snapshot = buildRichSnapshot();
        RestProfileData rest = buildRichRestData();
        AboutAccountData about = buildRichAboutData();

        DialogModel def = buildModel(snapshot, rest, false, about, false, VisibilityPrefs.defaults());
        assertNull(def.allSectionsHiddenHint);
        assertEquals("Stats", def.statsSectionTitle);
        assertEquals(6, def.statTiles.size());
        assertEquals(Arrays.asList("Following=200", "Followers=12,760", "Posts=3,650", "Media=410", "Likes=2,150", "Listed=84"),
                def.statTiles.stream().map(t -> t.label + "=" + t.value).toList());

        assertEquals(Arrays.asList("Account", "Relationship & permissions"),
                def.sections.stream().map(sec -> sec.title).toList());

        Section account = def.sections.get(0);
        Row createdRow = requireRow(account, "Created");
        Row ageRow = requireRow(account, "Account age");
        assertFalse(createdRow.value.contains("("));
        assertFalse(createdRow.compact);
        assertFalse(ageRow.compact);
        assertTrue(ageRow.value.contains("2y"));
        assertEquals(account.rows.indexOf(createdRow) + 1, account.rows.indexOf(ageRow));
        assertTrue(requireRow(account, "Verification").compact);
        assertTrue(requireRow(account, "Protected").compact);

        String defSummary = ProfileInfoModels.buildCopySummaryText(def);
        assertTrue(defSummary.contains("Media: 410") && defSummary.contains("User ID: 100003")
                && defSummary.contains("Account age: ") && defSummary.contains("Can DM: Yes"));
        assertFalse(defSummary.contains("Account based in"));
        assertFalse(defSummary.contains("Avg. posts/day"));
        assertFalse(defSummary.contains("Location:"));
        assertFalse(defSummary.contains("Withheld countries:"));
        assertFalse(defSummary.contains("High-res Avatar URL:"));

        DialogModel full = buildModel(snapshot, rest, false, about, false, VisibilityPrefs.allEnabled());
        assertEquals(6, full.statTiles.size());
        assertEquals(Arrays.asList(
                "Account", "About account", "Relationship & permissions", "Activity & derived metrics",
                "Additional counts & pinned posts", "Profile details & labels",
                "Account signals & restrictions", "Profile media URLs"),
                full.sections.stream().map(sec -> sec.title).toList());

        String fullSummary = ProfileInfoModels.buildCopySummaryText(full);
        assertTrue(fullSummary.contains("About account\n")
                && fullSummary.contains("Account based in: Saudi Arabia (may not be accurate)")
                && fullSummary.contains("Connected via: Saudi Arabia Android App")
                && fullSummary.contains("Avg. posts/day:")
                && fullSummary.contains("Location: Riyadh")
                && fullSummary.contains("Withheld countries: DE, TR")
                && fullSummary.contains("High-res Avatar URL: https://pbs.twimg.com/profile_images/100003/avatar.jpg"));
    }

    @Test
    public void aboutAccountGatingRenderingDedupAndEdgeCases() {
        ProfileSnapshot snapshot = buildRichSnapshot();
        VisibilityPrefs aboutOnly = new VisibilityPrefs(false, true, false, false, false, false, false, false, false, false);

        DialogModel loading = buildModel(snapshot, RestProfileData.EMPTY, false, null, true, aboutOnly);
        assertEquals(1, loading.sections.size());
        assertEquals("About account", loading.sections.get(0).title);
        assertRow(loading.sections.get(0), "Status", "Loading…", null);

        DialogModel unavailable = buildModel(snapshot, RestProfileData.EMPTY, false, AboutAccountData.EMPTY, false, aboutOnly);
        assertRow(unavailable.sections.get(0), "Status", "Unavailable", null);

        Section richSec = buildModel(snapshot, RestProfileData.EMPTY, false, buildRichAboutData(), false, aboutOnly).sections.get(0);
        assertRow(richSec, "Account based in", "Saudi Arabia (may not be accurate)", null);
        assertRow(richSec, "Created in", "United Kingdom (may not be accurate)", null);
        assertRow(richSec, "Connected via", "Saudi Arabia Android App", null);
        Row verifiedRow = requireRow(richSec, "Verified since");
        assertTrue(verifiedRow.value.contains("Apr 20, 2023") && verifiedRow.value.contains("3y 8m 6d"));
        assertFalse(verifiedRow.compact);
        assertTrue(requireRow(richSec, "Username changes").value.startsWith("3 (last changed Jan 15, 2025)"));
        assertRow(richSec, "Affiliated with", "@example_org", "https://x.com/example_org");
        assertRow(richSec, "Identity verified", "Yes", null);
        assertTrue(requireRow(richSec, "Identity verified").compact);
        assertRow(richSec, "Account suspended", "Yes", null);
        assertTrue(requireRow(richSec, "Account suspended").compact);

        AboutAccountData minimal = new AboutAccountData();
        minimal.accountBasedIn = "Japan";
        minimal.locationAccurate = Boolean.TRUE;
        minimal.createdCountry = "japan";
        minimal.createdCountryAccurate = Boolean.TRUE;
        minimal.overrideVerifiedYear = 2019;
        minimal.usernameChangesCount = 0;
        minimal.isIdentityVerified = Boolean.FALSE;
        minimal.suspended = Boolean.FALSE;

        Section minSec = buildModel(snapshot, RestProfileData.EMPTY, false, minimal, false, aboutOnly).sections.get(0);
        assertRow(minSec, "Account based in", "Japan", null);
        assertNoRow(minSec, "Created in");
        assertRow(minSec, "Verified since", "2019", null);
        assertRow(minSec, "Username changes", "0", null);
        assertTrue(requireRow(minSec, "Username changes").compact);
        assertNoRow(minSec, "Identity verified");
        assertNoRow(minSec, "Account suspended");
        assertNoRow(minSec, "Affiliated with");

        // Epoch bounds & non-negative int parsing
        assertEquals(Long.valueOf(1681987200000L), ProfileInfoModels.parseEpochMillis(" 1681987200000 "));
        assertNull(ProfileInfoModels.parseEpochMillis("0"));
        assertNull(ProfileInfoModels.parseEpochMillis("-10"));
        assertNull(ProfileInfoModels.parseEpochMillis("9999999999999999")); // > year 2200 overflow rejected
        assertNull(ProfileInfoModels.parseEpochMillis("invalid"));
        assertEquals(Integer.valueOf(0), ProfileInfoModels.parseNonNegativeInt("0"));
        assertEquals(Integer.valueOf(5), ProfileInfoModels.parseNonNegativeInt(" 5 "));
        assertNull(ProfileInfoModels.parseNonNegativeInt("-1"));
        assertNull(ProfileInfoModels.parseNonNegativeInt("abc"));
    }

    @Test
    public void allSectionsHiddenRendersMinimalFallbackAndSettingsHint() {
        ProfileSnapshot snapshot = new ProfileSnapshot();
        snapshot.userId = "100001";
        snapshot.screenName = "example_public";

        DialogModel model = ProfileInfoModels.buildDialogModel(
                snapshot, RestProfileData.EMPTY, false, VisibilityPrefs.allHidden(), Locale.US, UTC, FIXED_NOW, strings);
        assertTrue(model.statTiles.isEmpty());
        assertEquals(1, model.sections.size());
        assertEquals("Account", model.sections.get(0).title);
        assertRow(model.sections.get(0), "User ID", "100001", "100001");
        assertRow(model.sections.get(0), "Handle", "@example_public", "@example_public");
        assertNotNull(model.allSectionsHiddenHint);
        assertTrue(model.allSectionsHiddenHint.contains("Piko Settings"));

        String summary = ProfileInfoModels.buildCopySummaryText(model);
        assertTrue(summary.contains("User ID: 100001") && summary.contains("Handle: @example_public"));
        assertFalse(summary.contains("Piko Settings"));
    }

    @Test
    public void parsesUsersShowJsonAndRejectsMalformedTypeConfusedAndOversizedPayloads() {
        String publicJson = "{\"id\":100001,\"id_str\":\"100001\",\"screen_name\":\"example_public\","
                + "\"created_at\":\"Tue Mar 21 20:50:14 +0000 2006\",\"followers_count\":320,\"friends_count\":180,"
                + "\"statuses_count\":412,\"favourites_count\":142,\"media_count\":108,\"listed_count\":7,"
                + "\"possibly_sensitive\":true,\"profile_interstitial_type\":\"sensitive_media\","
                + "\"withheld_in_countries\":[\"DE\",\"TR\",null,42],\"default_profile\":false,\"default_profile_image\":true,"
                + "\"translator_type\":\"regular\",\"advertiser_account_type\":\"promotable_user\","
                + "\"following\":true,\"muting\":true,\"want_retweets\":false,\"notifications\":true,"
                + "\"profile_image_url_https\":\"https://pbs.twimg.com/profile_images/100001/photo_normal.jpg\","
                + "\"profile_banner_url\":\"https://pbs.twimg.com/profile_banners/100001/1700000000\","
                + "\"status\":{\"created_at\":\"Fri Dec 25 18:00:00 +0000 2026\"}}";
        RestProfileData parsed = ProfileInfoModels.parseUsersShowResponse(publicJson);
        assertTrue(parsed.hasAnyUsefulData());
        assertEquals(Long.valueOf(180L), parsed.followingCount);
        assertEquals(Long.valueOf(320L), parsed.followersCount);
        assertEquals(Long.valueOf(412L), parsed.postsCount);
        assertEquals(Long.valueOf(108L), parsed.mediaCount);
        assertEquals(Long.valueOf(142L), parsed.likesCount);
        assertEquals(Long.valueOf(7L), parsed.listedCount);
        assertEquals("Fri Dec 25 18:00:00 +0000 2026", parsed.lastActivityRaw);
        assertEquals(Arrays.asList("DE", "TR"), parsed.withheldInCountries);
        assertEquals(Boolean.TRUE, parsed.possiblySensitive);
        assertEquals(Boolean.TRUE, parsed.defaultProfileImage);
        assertEquals("regular", parsed.translatorType);

        RestProfileData prot = ProfileInfoModels.parseUsersShowResponse(
                "{\"id_str\":\"100002\",\"protected\":true,\"favourites_count\":5616,\"media_count\":935,\"listed_count\":0}");
        assertEquals(Long.valueOf(935L), prot.mediaCount);
        assertEquals(Long.valueOf(5616L), prot.likesCount);
        assertEquals(Long.valueOf(0L), prot.listedCount);
        assertNull(prot.lastActivityRaw);

        // Malformed, error, GraphQL error, type-confused, negative, and oversized payloads
        assertFalse(ProfileInfoModels.parseUsersShowResponse("{\"errors\":[{\"code\":50}]}").hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse("{\"errors\":[{\"message\":\"Rate limit\"}],\"data\":null,\"id\":1}").hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse("{\"favourites_count\":-1,\"media_count\":null}").hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse("{\"media_count\":true,\"favourites_count\":\"not-a-num\",\"listed_count\":12.5}").hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse("{\"profile_image_url_https\":\"javascript:alert(1)\",\"profile_banner_url\":\"file:///etc/passwd\"}").hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse(null).hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse("").hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse("{truncated").hasAnyUsefulData());

        // Oversized JSON (> 256 KiB) rejected cleanly
        String huge = "{\"id_str\":\"1\",\"translator_type\":\"" + "a".repeat(ProfileInfoModels.MAX_RESPONSE_BODY_BYTES + 16) + "\"}";
        assertFalse(ProfileInfoModels.parseUsersShowResponse(huge).hasAnyUsefulData());
    }

    @Test
    public void sanitizesUrlsProfileImagesWebsitesAndInputIdentifiers() {
        assertEquals("https://pbs.twimg.com/profile_images/100001/abc.jpg",
                ProfileInfoModels.upgradeProfileImageUrl("https://pbs.twimg.com/profile_images/100001/abc_normal.jpg"));
        assertEquals("https://pbs.twimg.com/profile_images/100001/abc.png?name=orig",
                ProfileInfoModels.upgradeProfileImageUrl("http://pbs.twimg.com/profile_images/100001/abc_bigger.png?name=orig"));
        assertEquals("https://pbs.twimg.com/profile_images/100001/abc.jpeg",
                ProfileInfoModels.upgradeProfileImageUrl("https://pbs.twimg.com/profile_images/100001/abc_400x400.jpeg"));
        assertEquals("https://pbs.twimg.com/profile_images/100001/already_orig.jpg",
                ProfileInfoModels.upgradeProfileImageUrl("https://pbs.twimg.com/profile_images/100001/already_orig.jpg"));
        assertEquals("https://pbs.twimg.com/profile_banners/100001/1700000000",
                ProfileInfoModels.normalizeHttpsUrl("http://pbs.twimg.com/profile_banners/100001/1700000000"));

        // Reject dangerous schemes, missing host, userinfo, control chars, whitespace, and oversized URLs
        assertNull(ProfileInfoModels.normalizeHttpsUrl("javascript:alert(1)"));
        assertNull(ProfileInfoModels.normalizeHttpsUrl("file:///etc/passwd"));
        assertNull(ProfileInfoModels.normalizeHttpsUrl("intent://scan/#Intent;end"));
        assertNull(ProfileInfoModels.normalizeHttpsUrl("data:text/html,<script>"));
        assertNull(ProfileInfoModels.normalizeHttpsUrl("https://"));
        assertNull(ProfileInfoModels.normalizeHttpsUrl("https://user@evil.example/a"));
        assertNull(ProfileInfoModels.normalizeHttpsUrl("https://example.org/a\r\nInjected: 1"));
        assertNull(ProfileInfoModels.normalizeHttpsUrl("https://example.org/" + "a".repeat(2100)));
        assertNull(ProfileInfoModels.upgradeProfileImageUrl("   "));
        assertNull(ProfileInfoModels.upgradeProfileImageUrl(null));

        // Website sanitization allows bare domains and https, blocks dangerous schemes
        assertEquals("https://example.org", ProfileInfoModels.sanitizeWebsite("http://example.org", "example.org"));
        assertEquals("example.org/docs", ProfileInfoModels.sanitizeWebsite(null, "example.org/docs"));
        assertNull(ProfileInfoModels.sanitizeWebsite("javascript:alert(1)", "javascript:alert(1)"));

        // Input identifier & URL builder injection guards
        assertEquals("https://api.x.com/1.1/users/show.json?user_id=100001&include_entities=false",
                ProfileInfoHelper.buildUsersShowUrl(ProfileInfoHelper.PRIMARY_API_HOST, " 100001 ", "example_public"));
        assertEquals("https://api.twitter.com/1.1/users/show.json?screen_name=example_protected&include_entities=false",
                ProfileInfoHelper.buildUsersShowUrl(ProfileInfoHelper.FALLBACK_API_HOST, null, "@example_protected"));
        assertNull(ProfileInfoHelper.buildUsersShowUrl(ProfileInfoHelper.PRIMARY_API_HOST, "123&admin=true", null));
        assertNull(ProfileInfoHelper.buildUsersShowUrl(ProfileInfoHelper.PRIMARY_API_HOST, null, "bad handle/../../x"));
        assertNull(ProfileInfoHelper.buildUsersShowUrl(ProfileInfoHelper.PRIMARY_API_HOST, " ", ""));
    }

    @Test
    public void computesPreciseCalendarAccountAgeAndFormatsDatesAndMetrics() {
        assertEquals("15y 7m 25d 23h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2011-05-02T01:05:46Z"), Instant.parse("2026-12-28T00:05:46Z"), UTC, Locale.US, strings));
        assertEquals("3y", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2023-12-26T12:00:00Z"), FIXED_NOW, UTC, Locale.US, strings));
        assertEquals("1y 1d 5h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2020-02-29T10:00:00Z"), Instant.parse("2021-03-01T15:00:00Z"), UTC, Locale.US, strings));
        assertEquals("11m 30d 5h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2020-02-29T10:00:00Z"), Instant.parse("2021-02-28T15:00:00Z"), UTC, Locale.US, strings));
        assertEquals("1m 2d 6h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-01-31T08:00:00Z"), Instant.parse("2026-03-02T14:00:00Z"), UTC, Locale.US, strings));
        assertEquals("12d 6h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-14T06:00:00Z"), FIXED_NOW, UTC, Locale.US, strings));
        assertEquals("6h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-26T06:00:00Z"), FIXED_NOW, UTC, Locale.US, strings));
        assertEquals("35 min", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-26T11:25:00Z"), FIXED_NOW, UTC, Locale.US, strings));
        assertEquals("< 1h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-26T11:59:40Z"), FIXED_NOW, UTC, Locale.US, strings));
        assertEquals("< 1h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-26T12:05:00Z"), FIXED_NOW, UTC, Locale.US, strings));
        assertNull(ProfileInfoModels.formatPreciseAccountAge(null, FIXED_NOW, UTC, Locale.US, strings));

        // Created, Last activity, relative time (including future skew), and birthdate
        String createdOnly = ProfileInfoModels.formatCreatedAt("2024-03-26T12:00:00Z", UTC, Locale.US);
        assertTrue(createdOnly.contains("2024") && !createdOnly.contains("("));
        assertEquals("not-a-date", ProfileInfoModels.formatCreatedAt("not-a-date", UTC, Locale.US));
        assertNull(ProfileInfoModels.formatCreatedAt(null, UTC, Locale.US));

        assertTrue(ProfileInfoModels.formatLastActivity("Fri Dec 25 18:00:00 +0000 2026", UTC, Locale.US, FIXED_NOW, strings)
                .endsWith("(18h ago)"));
        assertEquals("just now", ProfileInfoModels.formatRelativeTime(Instant.parse("2026-12-26T11:59:30Z"), FIXED_NOW, Locale.US, strings));
        assertEquals("25m ago", ProfileInfoModels.formatRelativeTime(Instant.parse("2026-12-26T11:35:00Z"), FIXED_NOW, Locale.US, strings));
        assertEquals("6d ago", ProfileInfoModels.formatRelativeTime(Instant.parse("2026-12-20T12:00:00Z"), FIXED_NOW, Locale.US, strings));
        assertEquals("3mo ago", ProfileInfoModels.formatRelativeTime(Instant.parse("2026-09-20T12:00:00Z"), FIXED_NOW, Locale.US, strings));
        assertEquals("2y ago", ProfileInfoModels.formatRelativeTime(Instant.parse("2024-10-01T12:00:00Z"), FIXED_NOW, Locale.US, strings));
        assertNull("Far-future timestamps should omit relative time",
                ProfileInfoModels.formatRelativeTime(FIXED_NOW.plusSeconds(300L), FIXED_NOW, Locale.US, strings));

        assertEquals("March 21, 1995", ProfileInfoModels.formatBirthdate(
                "DayMonthYear(year=1995, dayAndMonth=BirthDayAndMonth(day=21, month=MARCH))", Locale.US));
        assertEquals("July 4", ProfileInfoModels.formatBirthdate(
                "DayAndMonthOnly(dayAndMonth=BirthDayAndMonth(day=4, month=JULY))", Locale.US));
        assertEquals("1990", ProfileInfoModels.formatBirthdate("YearOnly(year=1990)", Locale.US));
        assertNull(ProfileInfoModels.formatBirthdate("Unknown()", Locale.US));

        // Derived metrics
        Instant thousandDaysAgo = FIXED_NOW.minusSeconds(1000L * 86_400L);
        assertEquals("3.7 / day", ProfileInfoModels.formatAvgPostsPerDay(3650L, thousandDaysAgo.toString(), FIXED_NOW, Locale.US, strings));
        assertEquals("0.05 / day", ProfileInfoModels.formatAvgPostsPerDay(50L, thousandDaysAgo.toString(), FIXED_NOW, Locale.US, strings));
        assertNull(ProfileInfoModels.formatAvgPostsPerDay(10L, FIXED_NOW.minusSeconds(3600L).toString(), FIXED_NOW, Locale.US, strings));
        assertNull(ProfileInfoModels.formatAvgPostsPerDay(0L, thousandDaysAgo.toString(), FIXED_NOW, Locale.US, strings));

        assertEquals("63.8x", ProfileInfoModels.formatFollowRatio(12760L, 200L, Locale.US, strings));
        assertEquals("0.05x", ProfileInfoModels.formatFollowRatio(5L, 100L, Locale.US, strings));
        assertNull(ProfileInfoModels.formatFollowRatio(100L, 0L, Locale.US, strings));
        assertNull(ProfileInfoModels.formatFollowRatio(null, 10L, Locale.US, strings));
    }

    @Test
    public void rendersNonDefaultFlagsOnlyAndSetsTapToCopyAndCompactMetadata() {
        ProfileSnapshot snapshot = buildRichSnapshot();
        // Inject an invalid pinned post ID to prove filtering keeps numbering exact
        snapshot.pinnedPostIds = Arrays.asList("bad-id", "9001", "9002");
        DialogModel model = buildModel(snapshot, buildRichRestData(), false, buildRichAboutData(), false, VisibilityPrefs.allEnabled());

        assertRow(model.sections.get(0), "User ID", "100003", "100003");
        assertRow(model.sections.get(0), "Verification", "Verified (User)", null);
        assertRow(model.sections.get(0), "Protected", "No", null);

        Section rel = model.sections.get(2);
        assertRow(rel, "Following", "Yes", null);
        assertRow(rel, "Follows you", "No", null);
        assertRow(rel, "Can DM", "Yes", null);
        assertRow(rel, "Can tag in media", "Yes", null);
        assertRow(rel, "Retweets muted", "Yes", null);
        assertRow(rel, "Notifications", "All posts & replies", null);
        assertTrue(requireRow(rel, "Following").compact && requireRow(rel, "Can DM").compact);
        assertNoRow(rel, "Blocked by");
        assertNoRow(rel, "Blocking");
        assertNoRow(rel, "Muting");

        Section activity = model.sections.get(3);
        assertFalse(requireRow(activity, "Last activity").compact);
        assertTrue(requireRow(activity, "Avg. posts/day").compact && requireRow(activity, "Followers/Following ratio").compact);

        Section additional = model.sections.get(4);
        assertRow(additional, "Pinned post #1", "9001", "https://x.com/i/status/9001");
        assertRow(additional, "Pinned post #2", "9002", "https://x.com/i/status/9002");
        assertRow(additional, "Highlights", "5 (enabled)", null);
        assertRow(additional, "Published articles", "3", null);
        assertRow(additional, "Creator subscriptions", "4", null);
        assertRow(additional, "Subscribers", "120", null);
        assertRow(additional, "Affiliates", "2", null);

        Section details = model.sections.get(5);
        assertRow(details, "Location", "Riyadh", null);
        assertRow(details, "Website", "https://example.org", "https://example.org");
        assertRow(details, "Bio language", "English (en)", null);
        assertRow(details, "Professional", "Business (Software)", null);
        assertRow(details, "Automated account", "Automated by @example_owner", null);
        assertRow(details, "Account type", "Parody", null);

        Section signals = model.sections.get(6);
        assertRow(signals, "Sensitive media", "Yes", null);
        assertRow(signals, "Withheld countries", "DE, TR", null);
        assertRow(signals, "Translator type", "regular", null);
        assertRow(signals, "Advertiser type", "promotable_user", null);
        assertNoRow(signals, "Default profile");
        assertNoRow(signals, "Default avatar");

        Section mediaUrls = model.sections.get(7);
        assertRow(mediaUrls, "High-res Avatar URL",
                "https://pbs.twimg.com/profile_images/100003/avatar.jpg",
                "https://pbs.twimg.com/profile_images/100003/avatar.jpg");
        assertRow(mediaUrls, "Banner URL",
                "https://pbs.twimg.com/profile_banners/100003/1700000000",
                "https://pbs.twimg.com/profile_banners/100003/1700000000");

        // All default/none signals omit the section completely
        RestProfileData cleanSignals = new RestProfileData();
        cleanSignals.translatorType = "none";
        cleanSignals.advertiserAccountType = "none";
        cleanSignals.profileInterstitialType = "none";
        cleanSignals.defaultProfile = Boolean.FALSE;
        cleanSignals.defaultProfileImage = Boolean.FALSE;
        cleanSignals.possiblySensitive = Boolean.FALSE;
        ProfileSnapshot cleanSnap = new ProfileSnapshot();
        cleanSnap.userId = "100009";
        DialogModel cleanModel = ProfileInfoModels.buildDialogModel(
                cleanSnap, cleanSignals, false,
                new VisibilityPrefs(true, false, false, false, false, false, false, false, true, false),
                Locale.US, UTC, FIXED_NOW, strings);
        assertTrue(cleanModel.sections.isEmpty());
    }

    @Test
    public void enforcesRateLimitCooldownsBoundedReadsAndSecretRedaction() throws Exception {
        long nowMs = Instant.parse("2026-12-26T12:00:00Z").toEpochMilli();

        // Retry-After delta seconds, clamping floor (5s) and ceiling (300s)
        assertEquals(45_000L, ProfileInfoHelper.parseRetryAfterMs("45", null, nowMs));
        assertEquals(ProfileInfoHelper.MIN_COOLDOWN_MS, ProfileInfoHelper.parseRetryAfterMs("1", null, nowMs));
        assertEquals(ProfileInfoHelper.MAX_COOLDOWN_MS, ProfileInfoHelper.parseRetryAfterMs("9999", null, nowMs));

        // Retry-After RFC-1123 HTTP-date
        assertEquals(90_000L, ProfileInfoHelper.parseRetryAfterMs("Sat, 26 Dec 2026 12:01:30 GMT", null, nowMs));

        // x-rate-limit-reset epoch seconds fallback
        long resetSec = (nowMs / 1000L) + 120L;
        assertEquals(120_000L, ProfileInfoHelper.parseRetryAfterMs(null, String.valueOf(resetSec), nowMs));

        // Missing or unparseable headers default to 60s
        assertEquals(ProfileInfoHelper.DEFAULT_429_COOLDOWN_MS, ProfileInfoHelper.parseRetryAfterMs("bad", "bad", nowMs));
        assertEquals(ProfileInfoHelper.DEFAULT_429_COOLDOWN_MS, ProfileInfoHelper.parseRetryAfterMs(null, null, nowMs));

        // Cooldown lifecycle & expiry
        assertFalse(ProfileInfoHelper.isInCooldown(ProfileInfoHelper.ENDPOINT_REST, nowMs));
        ProfileInfoHelper.recordCooldown(ProfileInfoHelper.ENDPOINT_REST, 30_000L, nowMs);
        assertTrue(ProfileInfoHelper.isInCooldown(ProfileInfoHelper.ENDPOINT_REST, nowMs + 15_000L));
        assertFalse(ProfileInfoHelper.isInCooldown(ProfileInfoHelper.ENDPOINT_ABOUT, nowMs + 15_000L));
        assertFalse(ProfileInfoHelper.isInCooldown(ProfileInfoHelper.ENDPOINT_REST, nowMs + 30_000L));

        // Bounded UTF-8 body reader: accepts <= maxBytes, rejects > maxBytes
        byte[] okBytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        assertEquals("{\"ok\":true}", ProfileInfoHelper.readBoundedUtf8(new ByteArrayInputStream(okBytes), okBytes.length));
        assertNull(ProfileInfoHelper.readBoundedUtf8(new ByteArrayInputStream(new byte[1025]), 1024));
        assertNull(ProfileInfoHelper.readBoundedUtf8(null, 1024));

        // Secret redaction covers Bearer, OAuth, cookies, CSRF/ct0, auth_token, kdt, and control chars
        String leaky = "Authorization: Bearer AAAAAAAAAA1234567890\nct0=csrf_secret_99; auth_token=tok_val; cookie=ck; kdt=mykdt";
        String sanitized = ProfileInfoHelper.sanitizeErrorSnippet(leaky);
        assertFalse(sanitized.contains("AAAAAAAAAA1234567890"));
        assertFalse(sanitized.contains("csrf_secret_99"));
        assertFalse(sanitized.contains("tok_val"));
        assertFalse(sanitized.contains("mykdt"));
        assertFalse(sanitized.contains("\n"));
        assertTrue(sanitized.contains("<redacted>"));
    }

    @Test
    public void cachesIndependentlyAndDeduplicatesConcurrentInFlightRequests() throws Exception {
        RestProfileData restPartial = new RestProfileData();
        restPartial.likesCount = 142L;
        RestProfileData merged = ProfileInfoModels.mergeRestAndGraphQlData(restPartial, 108L);
        assertEquals(Long.valueOf(108L), merged.mediaCount);
        assertEquals(Long.valueOf(142L), merged.likesCount);
        assertEquals(Long.valueOf(108L), ProfileInfoModels.mergeRestAndGraphQlData(merged, 999L).mediaCount);
        assertSame(restPartial, ProfileInfoModels.mergeRestAndGraphQlData(restPartial, -5L));

        assertEquals("Loading…", ProfileInfoModels.formatStatValue(null, true, false, false, Locale.US, strings));
        assertEquals("Unavailable (protected)", ProfileInfoModels.formatStatValue(null, false, true, false, Locale.US, strings));
        assertEquals("Unavailable", ProfileInfoModels.formatStatValue(null, false, false, false, Locale.US, strings));
        assertEquals("Disabled in settings", ProfileInfoModels.formatStatValue(null, false, true, true, Locale.US, strings));
        assertEquals("5,616", ProfileInfoModels.formatStatValue(5616L, true, true, true, Locale.US, strings));

        assertEquals("id:100001", ProfileInfoHelper.normalizeCacheKey(" 100001 ", "@Example_Public"));
        assertEquals("handle:example_public", ProfileInfoHelper.normalizeCacheKey(null, "@Example_Public"));
        assertNull(ProfileInfoHelper.normalizeCacheKey("bad_id", "bad handle!"));
        assertNull(ProfileInfoHelper.normalizeCacheKey(null, null));

        // Independent REST & About TTL tracking
        long t0 = 1_000_000L;
        ProfileInfoHelper.putCachedRestData("id:100002", merged, t0);
        assertSame(merged, ProfileInfoHelper.getCachedRestData("id:100002", t0));
        assertNull(ProfileInfoHelper.getCachedAboutData("id:100002", t0));

        AboutAccountData about = buildRichAboutData();
        long t1 = t0 + 60_000L;
        ProfileInfoHelper.putCachedAboutData("id:100002", about, t1);
        assertSame(merged, ProfileInfoHelper.getCachedRestData("id:100002", t1));
        assertSame(about, ProfileInfoHelper.getCachedAboutData("id:100002", t1));

        long afterRestExpiry = t0 + ProfileInfoHelper.CACHE_TTL_MS + 1L;
        assertNull(ProfileInfoHelper.getCachedRestData("id:100002", afterRestExpiry));
        assertSame(about, ProfileInfoHelper.getCachedAboutData("id:100002", afterRestExpiry));
        assertNull(ProfileInfoHelper.getCachedAboutData("id:100002", t1 + ProfileInfoHelper.CACHE_TTL_MS + 1L));

        // LRU eviction honors access order
        ProfileInfoHelper.clearRestDataCache();
        for (int i = 0; i < ProfileInfoHelper.CACHE_MAX_ENTRIES; i++) {
            RestProfileData item = new RestProfileData();
            item.mediaCount = (long) i;
            ProfileInfoHelper.putCachedRestData("id:" + i, item, t0);
        }
        assertNotNull(ProfileInfoHelper.getCachedRestData("id:0", t0));
        RestProfileData overflow = new RestProfileData();
        overflow.mediaCount = 999L;
        ProfileInfoHelper.putCachedRestData("id:overflow", overflow, t0);
        assertNotNull(ProfileInfoHelper.getCachedRestData("id:0", t0));
        assertNull(ProfileInfoHelper.getCachedRestData("id:1", t0));

        // Concurrent in-flight request deduplication: 8 threads -> loader executes exactly ONCE
        ConcurrentHashMap<String, CompletableFuture<String>> map = new ConcurrentHashMap<>();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> ProfileInfoHelper.coalesceInFlight(map, "id:42", () -> {
                    calls.incrementAndGet();
                    entered.countDown();
                    try {
                        release.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    return "shared-result";
                }, "fallback")));
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            Thread.sleep(30L);
            release.countDown();
            for (Future<String> f : futures) {
                assertEquals("shared-result", f.get(2, TimeUnit.SECONDS));
            }
            assertEquals("Concurrent requests for same key must fire once", 1, calls.get());
            assertTrue("In-flight map must clean up after completion", map.isEmpty());

            // Exception cleans up cleanly and returns fallback
            assertEquals("fallback", ProfileInfoHelper.coalesceInFlight(map, "id:err", () -> {
                throw new RuntimeException("boom");
            }, "fallback"));
            assertTrue(map.isEmpty());
        } finally {
            pool.shutdownNow();
        }

        // Continuation & null entry guards
        Object ctx = new Object();
        ProfileInfoContinuation cont = new ProfileInfoContinuation(ctx);
        assertSame(ctx, cont.context);
        assertFalse(cont.await(5L));
        Object first = new Object();
        cont.resumeWith(first);
        cont.resumeWith(new Object());
        assertTrue(cont.await(100L));
        assertSame(first, cont.getResult());
        assertFalse(ProfileInfoHelper.handleHeaderEvent(new Object(), new Object()));
        assertNull(ProfileInfoHelper.augmentMenuItems(null));
    }

    @Test
    public void settingsDependencyGatingMatchesRuntimeBehavior() {
        List<String> allChildren = Arrays.asList(
                ProfileInfoModels.SETTING_FETCH_EXTRA_STATS, ProfileInfoModels.SETTING_ABOUT_ACCOUNT,
                ProfileInfoModels.SETTING_SECTION_STATS, ProfileInfoModels.SETTING_SECTION_ACCOUNT,
                ProfileInfoModels.SETTING_SECTION_RELATIONSHIP, ProfileInfoModels.SETTING_SECTION_ACTIVITY,
                ProfileInfoModels.SETTING_SECTION_ADDITIONAL_COUNTS, ProfileInfoModels.SETTING_SECTION_DETAILS,
                ProfileInfoModels.SETTING_SECTION_SIGNALS, ProfileInfoModels.SETTING_SECTION_MEDIA_URLS);

        for (boolean m : new boolean[]{false, true}) {
            for (boolean f : new boolean[]{false, true}) {
                assertTrue(ProfileInfoModels.isSettingEffectivelyEnabled(ProfileInfoModels.SETTING_ENABLED, m, f));
            }
        }
        for (String key : allChildren) {
            assertFalse(ProfileInfoModels.isSettingEffectivelyEnabled(key, false, false));
            assertFalse(ProfileInfoModels.isSettingEffectivelyEnabled(key, false, true));
            assertTrue(ProfileInfoModels.isSettingEffectivelyEnabled(key, true, true));
            assertEquals(!ProfileInfoModels.SETTING_SECTION_SIGNALS.equals(key),
                    ProfileInfoModels.isSettingEffectivelyEnabled(key, true, false));
        }

        // Persisted showSignals=true with fetchExtraStats=false falls back to minimal dialog
        VisibilityPrefs signalsOnlyNoFetch = new VisibilityPrefs(
                false, false, false, false, false, false, false, false, true, false);
        assertFalse(signalsOnlyNoFetch.isSignalsEffectivelyEnabled());
        assertFalse(signalsOnlyNoFetch.hasAnySectionEnabled());
        assertFalse(signalsOnlyNoFetch.needsNetworkFetch());
        DialogModel fallback = buildModel(buildRichSnapshot(), buildRichRestData(), false, AboutAccountData.EMPTY, false, signalsOnlyNoFetch);
        assertEquals(1, fallback.sections.size());
        assertEquals("Account", fallback.sections.get(0).title);
        assertNotNull(fallback.allSectionsHiddenHint);

        // About account stays independent when fetchExtraStats=false
        VisibilityPrefs aboutOnlyNoFetch = new VisibilityPrefs(
                false, true, false, false, false, false, false, false, false, false);
        assertFalse(aboutOnlyNoFetch.needsNetworkFetch());
        assertTrue(aboutOnlyNoFetch.needsAboutAccountFetch());
        DialogModel aboutModel = buildModel(buildRichSnapshot(), RestProfileData.EMPTY, false, buildRichAboutData(), false, aboutOnlyNoFetch);
        assertEquals(1, aboutModel.sections.size());
        assertEquals("About account", aboutModel.sections.get(0).title);
        assertNull(aboutModel.allSectionsHiddenHint);
    }

    private static DialogModel buildModel(
            ProfileSnapshot snapshot, RestProfileData rest, boolean loadingRest,
            AboutAccountData about, boolean loadingAbout, VisibilityPrefs prefs
    ) {
        return ProfileInfoModels.buildDialogModel(
                snapshot, rest, loadingRest, about, loadingAbout, prefs, Locale.US, UTC, FIXED_NOW, strings);
    }

    private static ProfileSnapshot buildRichSnapshot() {
        ProfileSnapshot s = new ProfileSnapshot();
        s.userId = "100003";
        s.screenName = "example_creator";
        s.name = "Example Creator";
        s.createdAtIso = FIXED_NOW.minusSeconds(1000L * 86_400L).toString();
        s.verifiedType = "User";
        s.userLabelType = "AutomatedLabel";
        s.userLabelDescription = "Automated by @example_owner";
        s.profileImageUrl = "https://pbs.twimg.com/profile_images/100003/avatar_normal.jpg";
        s.profileBannerUrl = "https://pbs.twimg.com/profile_banners/100003/1700000000";
        s.hasRelationshipCounts = true;
        s.followingCount = 200L;
        s.followersCount = 12760L;
        s.superFollowersCount = 120L;
        s.subscriptionsCount = 4L;
        s.affiliateCount = 2L;
        s.postsCount = 3650L;
        s.publishedArticleCount = 3L;
        s.hasHighlightsInfo = true;
        s.canHighlight = true;
        s.highlightedPostsCount = 5;
        s.pinnedPostIds = Arrays.asList("9001", "9002");
        s.location = "Riyadh";
        s.bioLanguage = "en";
        s.website = "https://example.org";
        s.professionalType = "Business";
        s.professionalCategory = "Software";
        s.parodyLabel = "Parody";
        s.followedByMe = Boolean.TRUE;
        s.followingMe = Boolean.FALSE;
        s.canDm = Boolean.TRUE;
        s.canMediaTag = Boolean.TRUE;
        s.wantRetweets = Boolean.FALSE;
        s.postNotificationType = "AllPostsAndReplies";
        return s;
    }

    private static RestProfileData buildRichRestData() {
        RestProfileData r = new RestProfileData();
        r.mediaCount = 410L;
        r.likesCount = 2150L;
        r.listedCount = 84L;
        r.lastActivityRaw = "Fri Dec 25 18:00:00 +0000 2026";
        r.possiblySensitive = Boolean.TRUE;
        r.withheldInCountries = Arrays.asList("DE", "TR");
        r.defaultProfile = Boolean.FALSE;
        r.defaultProfileImage = Boolean.FALSE;
        r.translatorType = "regular";
        r.advertiserAccountType = "promotable_user";
        r.profileImageUrlHttps = "https://pbs.twimg.com/profile_images/100003/avatar_normal.jpg";
        r.profileBannerUrl = "https://pbs.twimg.com/profile_banners/100003/1700000000";
        return r;
    }

    private static AboutAccountData buildRichAboutData() {
        AboutAccountData a = new AboutAccountData();
        a.accountBasedIn = "Saudi Arabia";
        a.locationAccurate = Boolean.FALSE;
        a.createdCountry = "United Kingdom";
        a.createdCountryAccurate = Boolean.FALSE;
        a.source = "Saudi Arabia Android App";
        a.verifiedSinceMs = Instant.parse("2023-04-20T10:00:00Z").toEpochMilli();
        a.usernameChangesCount = 3;
        a.usernameLastChangedMs = Instant.parse("2025-01-15T08:00:00Z").toEpochMilli();
        a.isIdentityVerified = Boolean.TRUE;
        a.affiliateUsername = "example_org";
        a.affiliateUrl = "https://x.com/example_org";
        a.suspended = Boolean.TRUE;
        return a;
    }

    private static Row requireRow(Section section, String label) {
        for (Row row : section.rows) {
            if (label.equals(row.label)) return row;
        }
        throw new AssertionError("Missing row '" + label + "' in section " + section.title);
    }

    private static void assertRow(Section section, String label, String expectedValue, String expectedCopyValue) {
        Row row = requireRow(section, label);
        assertEquals("Row value mismatch for " + label, expectedValue, row.value);
        assertEquals("Row copyValue mismatch for " + label, expectedCopyValue, row.copyValue);
    }

    private static void assertNoRow(Section section, String label) {
        for (Row row : section.rows) {
            if (label.equals(row.label)) {
                throw new AssertionError("Expected row '" + label + "' omitted from " + section.title);
            }
        }
    }
}
