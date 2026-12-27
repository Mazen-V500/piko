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
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import app.morphe.extension.newx.misc.ProfileInfoModels.AboutAccountData;
import app.morphe.extension.newx.misc.ProfileInfoModels.DialogModel;
import app.morphe.extension.newx.misc.ProfileInfoModels.ProfileSnapshot;
import app.morphe.extension.newx.misc.ProfileInfoModels.RestProfileData;
import app.morphe.extension.newx.misc.ProfileInfoModels.Row;
import app.morphe.extension.newx.misc.ProfileInfoModels.Section;
import app.morphe.extension.newx.misc.ProfileInfoModels.StringLookup;
import app.morphe.extension.newx.misc.ProfileInfoModels.VisibilityPrefs;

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
            String name = element.getAttribute("name");
            String text = element.getTextContent().replace("\\'", "'").replace("\\\"", "\"");
            map.put(name, text);
        }
        strings = key -> {
            String value = map.get(key);
            if (value == null) {
                throw new AssertionError("Missing string resource in values/newx/strings.xml: " + key);
            }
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

        // Disabling all REST-backed sections (Stats, Activity, Signals, Media URLs) skips REST
        VisibilityPrefs localOnly = new VisibilityPrefs(
                true,   // fetchExtraStats
                false,  // showAboutAccount
                false,  // showStats
                true,   // showAccount
                true,   // showRelationship
                false,  // showActivity
                true,   // showAdditionalCounts
                true,   // showDetails
                false,  // showSignals
                false   // showMediaUrls
        );
        assertFalse(localOnly.needsNetworkFetch());
        assertFalse(localOnly.needsGraphQlMediaFallback());
        assertFalse(localOnly.needsAboutAccountFetch());

        // Enabling any single REST-backed section re-enables REST fetch
        assertTrue(new VisibilityPrefs(true, false, false, false, false, true, false, false, false, false).needsNetworkFetch());
        assertTrue(new VisibilityPrefs(true, false, false, false, false, false, false, false, true, false).needsNetworkFetch());
        assertTrue(new VisibilityPrefs(true, false, false, false, false, false, false, false, false, true).needsNetworkFetch());
        // GraphQL fallback is only needed when Core Stats is enabled
        assertFalse(new VisibilityPrefs(true, false, false, false, false, true, false, false, true, true).needsGraphQlMediaFallback());

        // Disabling fetchExtraStats suppresses REST even when all sections are enabled,
        // while About account remains strictly controlled by its own toggle
        VisibilityPrefs fetchDisabledWithAbout = new VisibilityPrefs(false, true, true, true, true, true, true, true, true, true);
        assertFalse(fetchDisabledWithAbout.needsNetworkFetch());
        assertFalse(fetchDisabledWithAbout.needsGraphQlMediaFallback());
        assertTrue(fetchDisabledWithAbout.needsAboutAccountFetch());

        // Enabling only About account counts as an enabled section and triggers only AboutProfileQuery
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

        DialogModel defaultModel = ProfileInfoModels.buildDialogModel(
                snapshot, rest, false, about, false, VisibilityPrefs.defaults(), Locale.US, UTC, FIXED_NOW, strings
        );
        assertNull(defaultModel.allSectionsHiddenHint);
        assertEquals("Stats", defaultModel.statsSectionTitle);
        assertEquals(6, defaultModel.statTiles.size());
        assertEquals("Following", defaultModel.statTiles.get(0).label);
        assertEquals("200", defaultModel.statTiles.get(0).value);
        assertEquals("Followers", defaultModel.statTiles.get(1).label);
        assertEquals("12,760", defaultModel.statTiles.get(1).value);
        assertEquals("Posts", defaultModel.statTiles.get(2).label);
        assertEquals("3,650", defaultModel.statTiles.get(2).value);
        assertEquals("Media", defaultModel.statTiles.get(3).label);
        assertEquals("410", defaultModel.statTiles.get(3).value);
        assertEquals("Likes", defaultModel.statTiles.get(4).label);
        assertEquals("2,150", defaultModel.statTiles.get(4).value);
        assertEquals("Listed", defaultModel.statTiles.get(5).label);
        assertEquals("84", defaultModel.statTiles.get(5).value);

        // Only Account + Relationship & permissions rendered under default preset (About account OFF by default)
        assertEquals(2, defaultModel.sections.size());
        assertEquals("Account", defaultModel.sections.get(0).title);
        assertEquals("Relationship & permissions", defaultModel.sections.get(1).title);

        // Verify Created and Account age are separate rows under Account (Created has NO age suffix)
        Section account = defaultModel.sections.get(0);
        Row createdRow = requireRow(account, "Created");
        Row ageRow = requireRow(account, "Account age");
        assertFalse("Created row must not embed age suffix", createdRow.value.contains("("));
        assertFalse("Created row must be full-width", createdRow.compact);
        assertFalse("Account age row must be full-width", ageRow.compact);
        assertTrue("Account age should contain years and days: " + ageRow.value, ageRow.value.contains("2y"));
        assertEquals(
                "Account age must appear immediately after Created",
                account.rows.indexOf(createdRow) + 1,
                account.rows.indexOf(ageRow)
        );
        assertTrue("Verification should be compact for 2-column pairing", requireRow(account, "Verification").compact);
        assertTrue("Protected should be compact for 2-column pairing", requireRow(account, "Protected").compact);

        String defaultSummary = ProfileInfoModels.buildCopySummaryText(defaultModel);
        assertTrue(defaultSummary.contains("Media: 410"));
        assertTrue(defaultSummary.contains("User ID: 100003"));
        assertTrue(defaultSummary.contains("Account age: "));
        assertTrue(defaultSummary.contains("Can DM: Yes"));
        assertFalse("Default summary must omit disabled About account section", defaultSummary.contains("Account based in"));
        assertFalse("Default summary must omit hidden Activity section", defaultSummary.contains("Avg. posts/day"));
        assertFalse("Default summary must omit hidden Details section", defaultSummary.contains("Location:"));
        assertFalse("Default summary must omit hidden Signals section", defaultSummary.contains("Withheld countries:"));
        assertFalse("Default summary must omit hidden Media URLs section", defaultSummary.contains("High-res Avatar URL:"));

        // All sections enabled includes all 9 sections (grid + 8 detail cards)
        DialogModel fullModel = ProfileInfoModels.buildDialogModel(
                snapshot, rest, false, about, false, VisibilityPrefs.allEnabled(), Locale.US, UTC, FIXED_NOW, strings
        );
        assertEquals(6, fullModel.statTiles.size());
        assertEquals(8, fullModel.sections.size());
        assertEquals("Account", fullModel.sections.get(0).title);
        assertEquals("About account", fullModel.sections.get(1).title);
        assertEquals("Relationship & permissions", fullModel.sections.get(2).title);
        assertEquals("Activity & derived metrics", fullModel.sections.get(3).title);
        assertEquals("Additional counts & pinned posts", fullModel.sections.get(4).title);
        assertEquals("Profile details & labels", fullModel.sections.get(5).title);
        assertEquals("Account signals & restrictions", fullModel.sections.get(6).title);
        assertEquals("Profile media URLs", fullModel.sections.get(7).title);

        String fullSummary = ProfileInfoModels.buildCopySummaryText(fullModel);
        assertTrue(fullSummary.contains("About account\n"));
        assertTrue(fullSummary.contains("Account based in: Saudi Arabia (may not be accurate)"));
        assertTrue(fullSummary.contains("Connected via: Saudi Arabia Android App"));
        assertTrue(fullSummary.contains("Avg. posts/day:"));
        assertTrue(fullSummary.contains("Location: Riyadh"));
        assertTrue(fullSummary.contains("Withheld countries: DE, TR"));
        assertTrue(fullSummary.contains("High-res Avatar URL: https://pbs.twimg.com/profile_images/100003/avatar.jpg"));
    }

    @Test
    public void aboutAccountGatingRenderingDedupAndEdgeCases() {
        ProfileSnapshot snapshot = buildRichSnapshot();
        VisibilityPrefs aboutOnly = new VisibilityPrefs(
                false, true, false, false, false, false, false, false, false, false
        );

        // 1. Loading state
        DialogModel loadingModel = ProfileInfoModels.buildDialogModel(
                snapshot, RestProfileData.EMPTY, false, null, true, aboutOnly, Locale.US, UTC, FIXED_NOW, strings
        );
        assertEquals(1, loadingModel.sections.size());
        assertEquals("About account", loadingModel.sections.get(0).title);
        assertRow(loadingModel.sections.get(0), "Status", "Loading…", null);

        // 2. Loaded empty / unavailable state
        DialogModel unavailableModel = ProfileInfoModels.buildDialogModel(
                snapshot, RestProfileData.EMPTY, false, AboutAccountData.EMPTY, false, aboutOnly, Locale.US, UTC, FIXED_NOW, strings
        );
        assertEquals(1, unavailableModel.sections.size());
        assertRow(unavailableModel.sections.get(0), "Status", "Unavailable", null);

        // 3. Full AboutAccountData with inaccurate location, distinct created country, verified date,
        //    username changes + last changed date, affiliate, identity verified, suspended
        AboutAccountData rich = buildRichAboutData();
        DialogModel richModel = ProfileInfoModels.buildDialogModel(
                snapshot, RestProfileData.EMPTY, false, rich, false, aboutOnly, Locale.US, UTC, FIXED_NOW, strings
        );
        Section aboutSection = richModel.sections.get(0);
        assertRow(aboutSection, "Account based in", "Saudi Arabia (may not be accurate)", null);
        assertRow(aboutSection, "Created in", "United Kingdom (may not be accurate)", null);
        assertRow(aboutSection, "Connected via", "Saudi Arabia Android App", null);
        Row verifiedRow = requireRow(aboutSection, "Verified since");
        assertTrue("Expected formatted date + precise duration: " + verifiedRow.value,
                verifiedRow.value.contains("Apr 20, 2023") && verifiedRow.value.contains("3y 8m 6d"));
        assertFalse(verifiedRow.compact);
        Row changesRow = requireRow(aboutSection, "Username changes");
        assertTrue("Expected count + last changed date: " + changesRow.value,
                changesRow.value.startsWith("3 (last changed Jan 15, 2025)"));
        assertRow(aboutSection, "Affiliated with", "@example_org", "https://x.com/example_org");
        assertRow(aboutSection, "Identity verified", "Yes", null);
        assertTrue(requireRow(aboutSection, "Identity verified").compact);
        assertRow(aboutSection, "Account suspended", "Yes", null);
        assertTrue(requireRow(aboutSection, "Account suspended").compact);

        // 4. Same created_country as account_based_in (case-insensitive) is deduplicated,
        //    overrideVerifiedYear fallback works when verifiedSinceMs is null,
        //    usernameChangesCount == 0 without lastChangedMs renders as compact row
        AboutAccountData minimal = new AboutAccountData();
        minimal.accountBasedIn = "Japan";
        minimal.locationAccurate = Boolean.TRUE;
        minimal.createdCountry = "japan";
        minimal.createdCountryAccurate = Boolean.TRUE;
        minimal.overrideVerifiedYear = 2019;
        minimal.usernameChangesCount = 0;
        minimal.isIdentityVerified = Boolean.FALSE;
        minimal.suspended = Boolean.FALSE;

        DialogModel minimalModel = ProfileInfoModels.buildDialogModel(
                snapshot, RestProfileData.EMPTY, false, minimal, false, aboutOnly, Locale.US, UTC, FIXED_NOW, strings
        );
        Section minSection = minimalModel.sections.get(0);
        assertRow(minSection, "Account based in", "Japan", null);
        assertNoRow(minSection, "Created in");
        assertRow(minSection, "Verified since", "2019", null);
        assertRow(minSection, "Username changes", "0", null);
        assertTrue(requireRow(minSection, "Username changes").compact);
        assertNoRow(minSection, "Identity verified");
        assertNoRow(minSection, "Account suspended");
        assertNoRow(minSection, "Affiliated with");

        // 5. Numeric parsers used for AboutProfile string fields
        assertEquals(Long.valueOf(1681987200000L), ProfileInfoModels.parseEpochMillis(" 1681987200000 "));
        assertNull(ProfileInfoModels.parseEpochMillis("0"));
        assertNull(ProfileInfoModels.parseEpochMillis("-10"));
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
                snapshot, RestProfileData.EMPTY, false, VisibilityPrefs.allHidden(), Locale.US, UTC, FIXED_NOW, strings
        );
        assertTrue(model.statTiles.isEmpty());
        assertEquals(1, model.sections.size());
        assertEquals("Account", model.sections.get(0).title);
        assertRow(model.sections.get(0), "User ID", "100001", "100001");
        assertRow(model.sections.get(0), "Handle", "@example_public", "@example_public");
        assertNotNull(model.allSectionsHiddenHint);
        assertTrue(model.allSectionsHiddenHint.contains("Piko Settings"));

        String summary = ProfileInfoModels.buildCopySummaryText(model);
        assertTrue(summary.contains("User ID: 100001"));
        assertTrue(summary.contains("Handle: @example_public"));
        assertFalse(summary.contains("Piko Settings"));
    }

    @Test
    public void parsesFullUsersShowJsonForPublicAndProtectedAccountsAndEdgeCases() {
        String publicJson = """
                {
                  "id": 100001,
                  "id_str": "100001",
                  "screen_name": "example_public",
                  "protected": false,
                  "created_at": "Tue Mar 21 20:50:14 +0000 2006",
                  "followers_count": 320,
                  "friends_count": 180,
                  "statuses_count": 412,
                  "favourites_count": 142,
                  "media_count": 108,
                  "listed_count": 7,
                  "possibly_sensitive": true,
                  "profile_interstitial_type": "sensitive_media",
                  "withheld_in_countries": ["DE", "TR"],
                  "default_profile": false,
                  "default_profile_image": true,
                  "translator_type": "regular",
                  "advertiser_account_type": "promotable_user",
                  "following": true,
                  "blocked_by": false,
                  "blocking": false,
                  "muting": true,
                  "want_retweets": false,
                  "follow_request_sent": false,
                  "notifications": true,
                  "profile_image_url_https": "https://pbs.twimg.com/profile_images/100001/photo_normal.jpg",
                  "profile_banner_url": "https://pbs.twimg.com/profile_banners/100001/1700000000",
                  "status": {
                    "created_at": "Fri Dec 25 18:00:00 +0000 2026"
                  }
                }
                """;
        RestProfileData parsed = ProfileInfoModels.parseUsersShowResponse(publicJson);
        assertTrue(parsed.hasAnyUsefulData());
        assertEquals(Long.valueOf(180L), parsed.followingCount);
        assertEquals(Long.valueOf(320L), parsed.followersCount);
        assertEquals(Long.valueOf(412L), parsed.postsCount);
        assertEquals(Long.valueOf(108L), parsed.mediaCount);
        assertEquals(Long.valueOf(142L), parsed.likesCount);
        assertEquals(Long.valueOf(7L), parsed.listedCount);
        assertEquals("Tue Mar 21 20:50:14 +0000 2006", parsed.createdAtRaw);
        assertEquals("Fri Dec 25 18:00:00 +0000 2026", parsed.lastActivityRaw);
        assertEquals(Boolean.TRUE, parsed.possiblySensitive);
        assertEquals("sensitive_media", parsed.profileInterstitialType);
        assertEquals(Arrays.asList("DE", "TR"), parsed.withheldInCountries);
        assertEquals(Boolean.FALSE, parsed.defaultProfile);
        assertEquals(Boolean.TRUE, parsed.defaultProfileImage);
        assertEquals("regular", parsed.translatorType);
        assertEquals("promotable_user", parsed.advertiserAccountType);
        assertEquals(Boolean.TRUE, parsed.following);
        assertEquals(Boolean.TRUE, parsed.muting);
        assertEquals(Boolean.FALSE, parsed.wantRetweets);
        assertEquals(Boolean.TRUE, parsed.notifications);
        assertEquals("https://pbs.twimg.com/profile_images/100001/photo_normal.jpg", parsed.profileImageUrlHttps);
        assertEquals("https://pbs.twimg.com/profile_banners/100001/1700000000", parsed.profileBannerUrl);

        String protectedJson = """
                {
                  "id_str": "100002",
                  "screen_name": "example_protected",
                  "protected": true,
                  "favourites_count": 5616,
                  "media_count": 935,
                  "listed_count": 0
                }
                """;
        RestProfileData parsedProtected = ProfileInfoModels.parseUsersShowResponse(protectedJson);
        assertEquals(Long.valueOf(935L), parsedProtected.mediaCount);
        assertEquals(Long.valueOf(5616L), parsedProtected.likesCount);
        assertEquals(Long.valueOf(0L), parsedProtected.listedCount);
        assertNull(parsedProtected.lastActivityRaw);

        assertFalse(ProfileInfoModels.parseUsersShowResponse("{\"errors\":[{\"code\":50}]}").hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse("{\"favourites_count\":-1,\"media_count\":null}").hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse(null).hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse("").hasAnyUsefulData());
        assertFalse(ProfileInfoModels.parseUsersShowResponse("{malformed").hasAnyUsefulData());
    }

    @Test
    public void upgradesProfileImageUrlsAndNormalizesHttps() {
        assertEquals(
                "https://pbs.twimg.com/profile_images/100001/abc.jpg",
                ProfileInfoModels.upgradeProfileImageUrl("https://pbs.twimg.com/profile_images/100001/abc_normal.jpg")
        );
        assertEquals(
                "https://pbs.twimg.com/profile_images/100001/abc.png?name=orig",
                ProfileInfoModels.upgradeProfileImageUrl("http://pbs.twimg.com/profile_images/100001/abc_bigger.png?name=orig")
        );
        assertEquals(
                "https://pbs.twimg.com/profile_images/100001/abc.jpeg",
                ProfileInfoModels.upgradeProfileImageUrl("https://pbs.twimg.com/profile_images/100001/abc_400x400.jpeg")
        );
        assertEquals(
                "https://pbs.twimg.com/profile_images/100001/already_orig.jpg",
                ProfileInfoModels.upgradeProfileImageUrl("https://pbs.twimg.com/profile_images/100001/already_orig.jpg")
        );
        assertEquals(
                "https://pbs.twimg.com/profile_banners/100001/1700000000",
                ProfileInfoModels.normalizeHttpsUrl("http://pbs.twimg.com/profile_banners/100001/1700000000")
        );
        assertNull(ProfileInfoModels.upgradeProfileImageUrl("   "));
        assertNull(ProfileInfoModels.upgradeProfileImageUrl(null));
    }

    @Test
    public void computesPreciseCalendarAccountAgeAcrossEdgeCases() {
        // Multi-year down to exact hours
        assertEquals("15y 7m 25d 23h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2011-05-02T01:05:46Z"),
                Instant.parse("2026-12-28T00:05:46Z"),
                UTC,
                Locale.US,
                strings
        ));

        // Exact years omit zero months/days/hours
        assertEquals("3y", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2023-12-26T12:00:00Z"),
                FIXED_NOW,
                UTC,
                Locale.US,
                strings
        ));

        // Leap year: Feb 29 -> Mar 1 next year = 1y 1d 5h
        assertEquals("1y 1d 5h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2020-02-29T10:00:00Z"),
                Instant.parse("2021-03-01T15:00:00Z"),
                UTC,
                Locale.US,
                strings
        ));

        // Leap year: Feb 29 -> Feb 28 next year = 11m 30d 5h
        assertEquals("11m 30d 5h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2020-02-29T10:00:00Z"),
                Instant.parse("2021-02-28T15:00:00Z"),
                UTC,
                Locale.US,
                strings
        ));

        // Month-end boundary: Jan 31 -> Mar 2 (non-leap) = 1m 2d 6h
        assertEquals("1m 2d 6h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-01-31T08:00:00Z"),
                Instant.parse("2026-03-02T14:00:00Z"),
                UTC,
                Locale.US,
                strings
        ));

        // Days + hours (< 1 month)
        assertEquals("12d 6h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-14T06:00:00Z"),
                FIXED_NOW,
                UTC,
                Locale.US,
                strings
        ));

        // Hours only (< 1 day)
        assertEquals("6h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-26T06:00:00Z"),
                FIXED_NOW,
                UTC,
                Locale.US,
                strings
        ));

        // Minutes (< 1 hour)
        assertEquals("35 min", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-26T11:25:00Z"),
                FIXED_NOW,
                UTC,
                Locale.US,
                strings
        ));

        // Under 1 minute and future clock skew fall back to "< 1h"
        assertEquals("< 1h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-26T11:59:40Z"),
                FIXED_NOW,
                UTC,
                Locale.US,
                strings
        ));
        assertEquals("< 1h", ProfileInfoModels.formatPreciseAccountAge(
                Instant.parse("2026-12-26T12:05:00Z"),
                FIXED_NOW,
                UTC,
                Locale.US,
                strings
        ));
        assertNull(ProfileInfoModels.formatPreciseAccountAge(null, FIXED_NOW, UTC, Locale.US, strings));
    }

    @Test
    public void formatsTimestampsLastActivityAndBirthdate() {
        String createdOnly = ProfileInfoModels.formatCreatedAt("2024-03-26T12:00:00Z", UTC, Locale.US);
        assertNotNull(createdOnly);
        assertTrue("Expected 2024 in created date: " + createdOnly, createdOnly.contains("2024"));
        assertFalse("formatCreatedAt must not include age suffix", createdOnly.contains("("));

        // RFC 2822 last activity + relative time
        String lastAct = ProfileInfoModels.formatLastActivity(
                "Fri Dec 25 18:00:00 +0000 2026", UTC, Locale.US, FIXED_NOW, strings
        );
        assertNotNull(lastAct);
        assertTrue("Expected 18h ago: " + lastAct, lastAct.endsWith("(18h ago)"));

        assertEquals("just now", ProfileInfoModels.formatRelativeTime(
                Instant.parse("2026-12-26T11:59:30Z"), FIXED_NOW, Locale.US, strings
        ));
        assertEquals("25m ago", ProfileInfoModels.formatRelativeTime(
                Instant.parse("2026-12-26T11:35:00Z"), FIXED_NOW, Locale.US, strings
        ));
        assertEquals("6d ago", ProfileInfoModels.formatRelativeTime(
                Instant.parse("2026-12-20T12:00:00Z"), FIXED_NOW, Locale.US, strings
        ));
        assertEquals("3mo ago", ProfileInfoModels.formatRelativeTime(
                Instant.parse("2026-09-20T12:00:00Z"), FIXED_NOW, Locale.US, strings
        ));
        assertEquals("2y ago", ProfileInfoModels.formatRelativeTime(
                Instant.parse("2024-10-01T12:00:00Z"), FIXED_NOW, Locale.US, strings
        ));

        // Malformed timestamp falls back cleanly
        assertEquals("not-a-date", ProfileInfoModels.formatCreatedAt("not-a-date", UTC, Locale.US));
        assertNull(ProfileInfoModels.formatCreatedAt(null, UTC, Locale.US));

        // Birthdate variants
        assertEquals("March 21, 1995", ProfileInfoModels.formatBirthdate(
                "DayMonthYear(year=1995, dayAndMonth=BirthDayAndMonth(day=21, month=MARCH))", Locale.US
        ));
        assertEquals("July 4", ProfileInfoModels.formatBirthdate(
                "DayAndMonthOnly(dayAndMonth=BirthDayAndMonth(day=4, month=JULY))", Locale.US
        ));
        assertEquals("1990", ProfileInfoModels.formatBirthdate("YearOnly(year=1990)", Locale.US));
        assertNull(ProfileInfoModels.formatBirthdate("Unknown()", Locale.US));
    }

    @Test
    public void computesDerivedMetricsAndSkipsInvalidEdgeCases() {
        // 3650 posts over exactly 1000 days = 3.7 / day (3.65 rounded to 1 decimal)
        Instant thousandDaysAgo = FIXED_NOW.minusSeconds(1000L * 86_400L);
        assertEquals("3.7 / day", ProfileInfoModels.formatAvgPostsPerDay(
                3650L, thousandDaysAgo.toString(), FIXED_NOW, Locale.US, strings
        ));
        // Small non-zero rate uses 2 decimals
        assertEquals("0.05 / day", ProfileInfoModels.formatAvgPostsPerDay(
                50L, thousandDaysAgo.toString(), FIXED_NOW, Locale.US, strings
        ));
        // Skipped when age < 1 day or posts <= 0
        assertNull(ProfileInfoModels.formatAvgPostsPerDay(
                10L, FIXED_NOW.minusSeconds(3600L).toString(), FIXED_NOW, Locale.US, strings
        ));
        assertNull(ProfileInfoModels.formatAvgPostsPerDay(
                0L, thousandDaysAgo.toString(), FIXED_NOW, Locale.US, strings
        ));

        // Followers/Following ratio
        assertEquals("63.8x", ProfileInfoModels.formatFollowRatio(12760L, 200L, Locale.US, strings));
        assertEquals("0.05x", ProfileInfoModels.formatFollowRatio(5L, 100L, Locale.US, strings));
        assertNull(ProfileInfoModels.formatFollowRatio(100L, 0L, Locale.US, strings));
        assertNull(ProfileInfoModels.formatFollowRatio(null, 10L, Locale.US, strings));
    }

    @Test
    public void rendersNonDefaultFlagsOnlyAndSetsTapToCopyAndCompactMetadata() {
        ProfileSnapshot snapshot = buildRichSnapshot();
        RestProfileData rest = buildRichRestData();
        AboutAccountData about = buildRichAboutData();

        DialogModel model = ProfileInfoModels.buildDialogModel(
                snapshot, rest, false, about, false, VisibilityPrefs.allEnabled(), Locale.US, UTC, FIXED_NOW, strings
        );

        Section account = model.sections.get(0);
        assertRow(account, "User ID", "100003", "100003");
        assertRow(account, "Handle", "@example_creator", "@example_creator");
        assertRow(account, "Verification", "Verified (User)", null);
        assertRow(account, "Protected", "No", null);

        Section relationship = model.sections.get(2);
        assertRow(relationship, "Following", "Yes", null);
        assertRow(relationship, "Follows you", "No", null);
        assertRow(relationship, "Can DM", "Yes", null);
        assertRow(relationship, "Can tag in media", "Yes", null);
        assertRow(relationship, "Retweets muted", "Yes", null);
        assertRow(relationship, "Notifications", "All posts & replies", null);
        assertTrue(requireRow(relationship, "Following").compact);
        assertTrue(requireRow(relationship, "Follows you").compact);
        assertTrue(requireRow(relationship, "Can DM").compact);
        assertTrue(requireRow(relationship, "Can tag in media").compact);
        // Default/false flags are omitted
        assertNoRow(relationship, "Blocked by");
        assertNoRow(relationship, "Blocking");
        assertNoRow(relationship, "Muting");

        Section activity = model.sections.get(3);
        assertFalse(requireRow(activity, "Last activity").compact);
        assertTrue(requireRow(activity, "Avg. posts/day").compact);
        assertTrue(requireRow(activity, "Followers/Following ratio").compact);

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
        // Default false flags omitted
        assertNoRow(signals, "Default profile");
        assertNoRow(signals, "Default avatar");

        Section mediaUrls = model.sections.get(7);
        assertRow(
                mediaUrls,
                "High-res Avatar URL",
                "https://pbs.twimg.com/profile_images/100003/avatar.jpg",
                "https://pbs.twimg.com/profile_images/100003/avatar.jpg"
        );
        assertRow(
                mediaUrls,
                "Banner URL",
                "https://pbs.twimg.com/profile_banners/100003/1700000000",
                "https://pbs.twimg.com/profile_banners/100003/1700000000"
        );

        // Verify "none" translator/advertiser/interstitial values are omitted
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
                Locale.US, UTC, FIXED_NOW, strings
        );
        assertTrue("Signals section should be omitted when all signals are default/none", cleanModel.sections.isEmpty());
    }

    @Test
    public void cachesRestAndAboutAccountIndependentlyWithTtlAndLruEviction() {
        // Merge prefers REST media_count, falls back to GraphQL only when missing
        RestProfileData restPartial = new RestProfileData();
        restPartial.likesCount = 142L;
        RestProfileData merged = ProfileInfoModels.mergeRestAndGraphQlData(restPartial, 108L);
        assertEquals(Long.valueOf(108L), merged.mediaCount);
        assertEquals(Long.valueOf(142L), merged.likesCount);

        RestProfileData restFull = new RestProfileData();
        restFull.mediaCount = 50L;
        RestProfileData keptRest = ProfileInfoModels.mergeRestAndGraphQlData(restFull, 999L);
        assertEquals(Long.valueOf(50L), keptRest.mediaCount);

        // Loading, unavailable protected, unavailable public, and disabled stat tile strings
        assertEquals("Loading…", ProfileInfoModels.formatStatValue(null, true, false, false, Locale.US, strings));
        assertEquals("Unavailable (protected)", ProfileInfoModels.formatStatValue(null, false, true, false, Locale.US, strings));
        assertEquals("Unavailable", ProfileInfoModels.formatStatValue(null, false, false, false, Locale.US, strings));
        assertEquals("Disabled in settings", ProfileInfoModels.formatStatValue(null, false, true, true, Locale.US, strings));
        assertEquals("5,616", ProfileInfoModels.formatStatValue(5616L, true, true, true, Locale.US, strings));

        // URL builder
        assertEquals(
                "https://api.x.com/1.1/users/show.json?user_id=100001&include_entities=false",
                ProfileInfoHelper.buildUsersShowUrl(ProfileInfoHelper.PRIMARY_API_HOST, " 100001 ", "example_public")
        );
        assertEquals(
                "https://api.twitter.com/1.1/users/show.json?screen_name=example_protected&include_entities=false",
                ProfileInfoHelper.buildUsersShowUrl(ProfileInfoHelper.FALLBACK_API_HOST, null, "@example_protected")
        );
        assertNull(ProfileInfoHelper.buildUsersShowUrl(ProfileInfoHelper.PRIMARY_API_HOST, " ", ""));

        // Cache key normalization & independent restFetched / aboutFetched tracking
        assertEquals("id:100001", ProfileInfoHelper.normalizeCacheKey(" 100001 ", "@Example_Public"));
        assertEquals("handle:example_public", ProfileInfoHelper.normalizeCacheKey(null, "@Example_Public"));
        assertNull(ProfileInfoHelper.normalizeCacheKey(null, null));

        long t0 = 1_000_000L;
        ProfileInfoHelper.putCachedRestData("id:100002", merged, t0);
        assertSame(merged, ProfileInfoHelper.getCachedRestData("id:100002", t0));
        // About was NOT fetched yet -> cache miss so enabling About later fetches cleanly!
        assertNull(ProfileInfoHelper.getCachedAboutData("id:100002", t0));

        // Store About 60s later without clobbering REST
        AboutAccountData about = buildRichAboutData();
        long t1 = t0 + 60_000L;
        ProfileInfoHelper.putCachedAboutData("id:100002", about, t1);
        assertSame(merged, ProfileInfoHelper.getCachedRestData("id:100002", t1));
        assertSame(about, ProfileInfoHelper.getCachedAboutData("id:100002", t1));

        // REST expires after CACHE_TTL_MS from t0, while About (from t1) remains cached
        long afterRestExpiry = t0 + ProfileInfoHelper.CACHE_TTL_MS + 1L;
        assertNull(ProfileInfoHelper.getCachedRestData("id:100002", afterRestExpiry));
        assertSame(about, ProfileInfoHelper.getCachedAboutData("id:100002", afterRestExpiry));

        // About expires after CACHE_TTL_MS from t1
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

        // Secret redaction in Logcat snippets
        String leaky = "Authorization: Bearer AAAAAAAAAA1234567890, cookie=auth_token_val; oauth_token=secret123; kdt=mykdt";
        String sanitized = ProfileInfoHelper.sanitizeErrorSnippet(leaky);
        assertFalse(sanitized.contains("AAAAAAAAAA1234567890"));
        assertFalse(sanitized.contains("auth_token_val"));
        assertFalse(sanitized.contains("secret123"));
        assertFalse(sanitized.contains("mykdt"));
        assertTrue(sanitized.contains("<redacted>"));

        // Continuation & null guards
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
        List<String> allChildSettings = Arrays.asList(
                ProfileInfoModels.SETTING_FETCH_EXTRA_STATS,
                ProfileInfoModels.SETTING_ABOUT_ACCOUNT,
                ProfileInfoModels.SETTING_SECTION_STATS,
                ProfileInfoModels.SETTING_SECTION_ACCOUNT,
                ProfileInfoModels.SETTING_SECTION_RELATIONSHIP,
                ProfileInfoModels.SETTING_SECTION_ACTIVITY,
                ProfileInfoModels.SETTING_SECTION_ADDITIONAL_COUNTS,
                ProfileInfoModels.SETTING_SECTION_DETAILS,
                ProfileInfoModels.SETTING_SECTION_SIGNALS,
                ProfileInfoModels.SETTING_SECTION_MEDIA_URLS
        );

        // Master switch is always interactive regardless of current switch values.
        assertTrue(ProfileInfoModels.isSettingEffectivelyEnabled(ProfileInfoModels.SETTING_ENABLED, false, false));
        assertTrue(ProfileInfoModels.isSettingEffectivelyEnabled(ProfileInfoModels.SETTING_ENABLED, false, true));
        assertTrue(ProfileInfoModels.isSettingEffectivelyEnabled(ProfileInfoModels.SETTING_ENABLED, true, false));
        assertTrue(ProfileInfoModels.isSettingEffectivelyEnabled(ProfileInfoModels.SETTING_ENABLED, true, true));

        // When master switch is OFF, every child switch is disabled even if fetchExtraStats is ON.
        for (String childKey : allChildSettings) {
            assertFalse("Expected disabled when master=false, fetch=false: " + childKey,
                    ProfileInfoModels.isSettingEffectivelyEnabled(childKey, false, false));
            assertFalse("Expected disabled when master=false, fetch=true: " + childKey,
                    ProfileInfoModels.isSettingEffectivelyEnabled(childKey, false, true));
        }

        // When master switch is ON and fetchExtraStats is ON, every child switch is enabled.
        for (String childKey : allChildSettings) {
            assertTrue("Expected enabled when master=true, fetch=true: " + childKey,
                    ProfileInfoModels.isSettingEffectivelyEnabled(childKey, true, true));
        }

        // When master switch is ON and fetchExtraStats is OFF, ONLY Account signals & restrictions
        // is disabled; About account (independent AboutProfileQuery) and local/hybrid sections stay enabled.
        for (String childKey : allChildSettings) {
            boolean expected = !ProfileInfoModels.SETTING_SECTION_SIGNALS.equals(childKey);
            assertEquals("Unexpected state when master=true, fetch=false for " + childKey,
                    expected,
                    ProfileInfoModels.isSettingEffectivelyEnabled(childKey, true, false));
        }
    }

    @Test
    public void signalsOnlyWithFetchDisabledFallsBackToMinimalDialog() {
        VisibilityPrefs signalsOnlyNoFetch = new VisibilityPrefs(
                false,  // fetchExtraStats OFF
                false,  // showAboutAccount
                false,  // showStats
                false,  // showAccount
                false,  // showRelationship
                false,  // showActivity
                false,  // showAdditionalCounts
                false,  // showDetails
                true,   // showSignals ON (persisted from earlier, gated by fetchExtraStats)
                false   // showMediaUrls
        );

        assertFalse(signalsOnlyNoFetch.isSignalsEffectivelyEnabled());
        assertFalse(signalsOnlyNoFetch.hasAnySectionEnabled());
        assertFalse(signalsOnlyNoFetch.needsNetworkFetch());
        assertFalse(signalsOnlyNoFetch.needsAboutAccountFetch());

        // Even if cached RestProfileData exists, signals must not render when fetchExtraStats is OFF,
        // and the dialog must render the minimal fallback instead of an empty dialog.
        DialogModel model = ProfileInfoModels.buildDialogModel(
                buildRichSnapshot(),
                buildRichRestData(),
                false,
                AboutAccountData.EMPTY,
                false,
                signalsOnlyNoFetch,
                Locale.US,
                UTC,
                FIXED_NOW,
                strings
        );
        assertEquals(1, model.sections.size());
        assertEquals("Account", model.sections.get(0).title);
        assertNotNull(model.allSectionsHiddenHint);
        assertRow(model.sections.get(0), "User ID", "100003", "100003");
        assertRow(model.sections.get(0), "Handle", "@example_creator", "@example_creator");

        // Turning About account ON works independently even when fetchExtraStats is OFF.
        VisibilityPrefs aboutOnlyNoFetch = new VisibilityPrefs(
                false,  // fetchExtraStats OFF
                true,   // showAboutAccount ON
                false, false, false, false, false, false, false, false
        );
        assertFalse(aboutOnlyNoFetch.needsNetworkFetch());
        assertTrue(aboutOnlyNoFetch.needsAboutAccountFetch());
        assertTrue(aboutOnlyNoFetch.hasAnySectionEnabled());

        DialogModel aboutModel = ProfileInfoModels.buildDialogModel(
                buildRichSnapshot(),
                RestProfileData.EMPTY,
                false,
                buildRichAboutData(),
                false,
                aboutOnlyNoFetch,
                Locale.US,
                UTC,
                FIXED_NOW,
                strings
        );
        assertEquals(1, aboutModel.sections.size());
        assertEquals("About account", aboutModel.sections.get(0).title);
        assertNull(aboutModel.allSectionsHiddenHint);
        assertRow(aboutModel.sections.get(0), "Account based in", "Saudi Arabia (may not be accurate)", null);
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
        s.isProtected = false;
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
        s.hasFriendship = true;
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
            if (label.equals(row.label)) {
                return row;
            }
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
                throw new AssertionError("Expected row '" + label + "' to be omitted from section " + section.title);
            }
        }
    }
}
