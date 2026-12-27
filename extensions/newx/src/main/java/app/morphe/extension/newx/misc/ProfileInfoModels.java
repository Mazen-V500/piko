/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.shared.StringRef;

/**
 * Pure data models, visibility preferences, hardened JSON/URL parsing, derived metrics,
 * formatting, and dialog-model builders for "NewX: More information on profile".
 */
final class ProfileInfoModels {
    static final String SETTING_ENABLED = "newx.profile.more_profile_info";
    static final String SETTING_FETCH_EXTRA_STATS = "newx.profile.more_profile_info.fetch_extra_stats";
    static final String SETTING_ABOUT_ACCOUNT = "newx.profile.more_profile_info.about_account";
    static final String SETTING_SECTION_STATS = "newx.profile.more_profile_info.section_stats";
    static final String SETTING_SECTION_ACCOUNT = "newx.profile.more_profile_info.section_account";
    static final String SETTING_SECTION_RELATIONSHIP = "newx.profile.more_profile_info.section_relationship";
    static final String SETTING_SECTION_ACTIVITY = "newx.profile.more_profile_info.section_activity";
    static final String SETTING_SECTION_ADDITIONAL_COUNTS = "newx.profile.more_profile_info.section_additional_counts";
    static final String SETTING_SECTION_DETAILS = "newx.profile.more_profile_info.section_details";
    static final String SETTING_SECTION_SIGNALS = "newx.profile.more_profile_info.section_signals";
    static final String SETTING_SECTION_MEDIA_URLS = "newx.profile.more_profile_info.section_media_urls";

    static final int MAX_RESPONSE_BODY_BYTES = 256 * 1024;
    static final int MAX_FIELD_LENGTH = 512;
    static final int MAX_URL_LENGTH = 2048;
    static final int MAX_WITHHELD_COUNTRIES = 64;
    static final int MAX_PINNED_POST_IDS = 10;
    private static final long MAX_REASONABLE_EPOCH_MS = 7_258_118_400_000L; // 2200-01-01T00:00:00Z
    private static final String PINNED_POST_URL_PREFIX = "https://x.com/i/status/";

    private static final DateTimeFormatter TWITTER_V1_DATE_FORMATTER =
            DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss Z yyyy", Locale.ENGLISH);
    private static final Pattern REST_ID_PATTERN = Pattern.compile("^[0-9]{1,24}$");
    private static final Pattern SCREEN_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{1,30}$");
    private static final Pattern YEAR_PATTERN = Pattern.compile("\\byear=(\\d{4})");
    private static final Pattern DAY_PATTERN = Pattern.compile("\\bday=(\\d{1,2})");
    private static final Pattern MONTH_PATTERN = Pattern.compile("\\bmonth=([A-Z]+)");
    private static final Pattern AVATAR_SIZE_SUFFIX_PATTERN = Pattern.compile(
            "^(https?://.+?)(?:_normal|_bigger|_mini|_200x200|_400x400)(\\.[A-Za-z0-9]+)([?#].*)?$",
            Pattern.CASE_INSENSITIVE
    );

    interface StringLookup {
        String get(String key);
    }

    static final StringLookup ANDROID_STRINGS = key -> {
        try {
            String resolved = StringRef.str(key);
            if (resolved != null && !resolved.isEmpty()) return resolved;
        } catch (Throwable ignored) {
        }
        return key;
    };

    private ProfileInfoModels() {
    }

    static boolean isPatchEnabled() {
        return SettingsRegistry.getBooleanOrDefault(SETTING_ENABLED, true);
    }

    /**
     * Single source of truth for parent-child toggle dependencies in {@code Profile info} settings:
     * master switch controls all children; {@link #SETTING_SECTION_SIGNALS} additionally requires
     * {@link #SETTING_FETCH_EXTRA_STATS}; {@link #SETTING_ABOUT_ACCOUNT} is independent of REST fetch.
     */
    static boolean isSettingEffectivelyEnabled(
            String settingId,
            boolean masterEnabled,
            boolean fetchExtraStatsEnabled
    ) {
        if (SETTING_ENABLED.equals(settingId)) return true;
        if (!masterEnabled) return false;
        return !SETTING_SECTION_SIGNALS.equals(settingId) || fetchExtraStatsEnabled;
    }

    static VisibilityPrefs loadVisibilityPrefs() {
        return new VisibilityPrefs(
                SettingsRegistry.getBooleanOrDefault(SETTING_FETCH_EXTRA_STATS, true),
                SettingsRegistry.getBooleanOrDefault(SETTING_ABOUT_ACCOUNT, false),
                SettingsRegistry.getBooleanOrDefault(SETTING_SECTION_STATS, true),
                SettingsRegistry.getBooleanOrDefault(SETTING_SECTION_ACCOUNT, true),
                SettingsRegistry.getBooleanOrDefault(SETTING_SECTION_RELATIONSHIP, true),
                SettingsRegistry.getBooleanOrDefault(SETTING_SECTION_ACTIVITY, false),
                SettingsRegistry.getBooleanOrDefault(SETTING_SECTION_ADDITIONAL_COUNTS, false),
                SettingsRegistry.getBooleanOrDefault(SETTING_SECTION_DETAILS, false),
                SettingsRegistry.getBooleanOrDefault(SETTING_SECTION_SIGNALS, false),
                SettingsRegistry.getBooleanOrDefault(SETTING_SECTION_MEDIA_URLS, false)
        );
    }

    // -------------------------------------------------------------------------
    // Input Validation, JSON Parsing & URL Sanitization
    // -------------------------------------------------------------------------

    static boolean isValidRestId(String raw) {
        return raw != null && REST_ID_PATTERN.matcher(raw.trim()).matches();
    }

    static String sanitizeScreenName(String raw) {
        String clean = nonBlank(raw);
        if (clean == null) return null;
        if (clean.startsWith("@")) clean = clean.substring(1);
        return SCREEN_NAME_PATTERN.matcher(clean).matches() ? clean : null;
    }

    static RestProfileData parseUsersShowResponse(String json) {
        if (json == null || json.isEmpty() || json.length() > MAX_RESPONSE_BODY_BYTES) {
            return RestProfileData.EMPTY;
        }
        try {
            JSONObject root = new JSONObject(json);
            if (root.has("errors")
                    && ((!root.has("id_str") && !root.has("id")) || (root.has("data") && root.isNull("data")))) {
                return RestProfileData.EMPTY;
            }

            RestProfileData d = new RestProfileData();
            d.followingCount = optNonNegativeLong(root, "friends_count");
            d.followersCount = optNonNegativeLong(root, "followers_count");
            d.postsCount = optNonNegativeLong(root, "statuses_count");
            d.mediaCount = optNonNegativeLong(root, "media_count");
            d.likesCount = optNonNegativeLong(root, "favourites_count");
            d.listedCount = optNonNegativeLong(root, "listed_count");
            d.createdAtRaw = optNonBlankString(root, "created_at");

            JSONObject statusObj = root.optJSONObject("status");
            if (statusObj != null) d.lastActivityRaw = optNonBlankString(statusObj, "created_at");

            d.possiblySensitive = optNullableBoolean(root, "possibly_sensitive");
            d.profileInterstitialType = optNonBlankString(root, "profile_interstitial_type");
            d.withheldInCountries = optNonBlankStringList(root, "withheld_in_countries");
            d.defaultProfile = optNullableBoolean(root, "default_profile");
            d.defaultProfileImage = optNullableBoolean(root, "default_profile_image");
            d.translatorType = optNonBlankString(root, "translator_type");
            d.advertiserAccountType = optNonBlankString(root, "advertiser_account_type");

            d.following = optNullableBoolean(root, "following");
            d.blockedBy = optNullableBoolean(root, "blocked_by");
            d.blocking = optNullableBoolean(root, "blocking");
            d.muting = optNullableBoolean(root, "muting");
            d.wantRetweets = optNullableBoolean(root, "want_retweets");
            d.followRequestSent = optNullableBoolean(root, "follow_request_sent");
            d.notifications = optNullableBoolean(root, "notifications");

            String avatarHttps = optUrlString(root, "profile_image_url_https");
            d.profileImageUrlHttps = avatarHttps != null ? avatarHttps : optUrlString(root, "profile_image_url");
            d.profileBannerUrl = optUrlString(root, "profile_banner_url");
            return d.hasAnyUsefulData() ? d : RestProfileData.EMPTY;
        } catch (JSONException exception) {
            return RestProfileData.EMPTY;
        }
    }

    static RestProfileData mergeRestAndGraphQlData(RestProfileData restData, Long fallbackGraphQlMediaCount) {
        if (restData == null) restData = RestProfileData.EMPTY;
        if (restData.mediaCount != null || fallbackGraphQlMediaCount == null || fallbackGraphQlMediaCount < 0L) {
            return restData;
        }
        return restData.withMediaCount(fallbackGraphQlMediaCount);
    }

    static String upgradeProfileImageUrl(String url) {
        String normalized = normalizeHttpsUrl(url);
        if (normalized == null) return null;
        Matcher m = AVATAR_SIZE_SUFFIX_PATTERN.matcher(normalized);
        if (m.matches()) {
            String suffix = m.group(3);
            return m.group(1) + m.group(2) + (suffix != null ? suffix : "");
        }
        return normalized;
    }

    /**
     * Validates and normalizes an external HTTP(S) URL. Rejects non-HTTP(S) schemes (such as
     * {@code javascript:}, {@code file:}, {@code intent:}, {@code data:}), control characters,
     * whitespace, missing host authority, and oversized URLs.
     */
    static String normalizeHttpsUrl(String url) {
        if (url == null) return null;
        String trimmed = url.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_URL_LENGTH) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x20 || c == 0x7F) return null;
        }
        String normalized;
        if (trimmed.regionMatches(true, 0, "https://", 0, 8)) {
            normalized = "https://" + trimmed.substring(8);
        } else if (trimmed.regionMatches(true, 0, "http://", 0, 7)) {
            normalized = "https://" + trimmed.substring(7);
        } else {
            return null;
        }
        int authorityStart = 8;
        if (authorityStart >= normalized.length()) return null;
        int pathIdx = normalized.length();
        for (int i = authorityStart; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                pathIdx = i;
                break;
            }
        }
        String authority = normalized.substring(authorityStart, pathIdx);
        if (authority.isEmpty() || authority.contains("@") || authority.startsWith(".")) return null;
        return normalized;
    }

    static String sanitizeWebsite(String expandedUrl, String displayUrl) {
        String normalized = normalizeHttpsUrl(expandedUrl);
        if (normalized != null) return normalized;
        String display = nonBlank(displayUrl);
        if (display == null) return null;
        int colon = display.indexOf(':');
        int slash = display.indexOf('/');
        if (colon >= 0 && (slash < 0 || colon < slash)) {
            // Contains a scheme prefix: only allow safe http(s) schemes.
            return normalizeHttpsUrl(display);
        }
        return display;
    }

    // -------------------------------------------------------------------------
    // Dialog Model & Copy Summary Builders
    // -------------------------------------------------------------------------

    static DialogModel buildDialogModel(
            ProfileSnapshot snapshot,
            RestProfileData restData,
            boolean isLoadingExtra,
            VisibilityPrefs prefs,
            Locale locale,
            ZoneId zoneId,
            Instant now,
            StringLookup strings
    ) {
        return buildDialogModel(snapshot, restData, isLoadingExtra, null, false, prefs, locale, zoneId, now, strings);
    }

    static DialogModel buildDialogModel(
            ProfileSnapshot snapshot,
            RestProfileData restData,
            boolean isLoadingExtra,
            AboutAccountData aboutData,
            boolean isLoadingAbout,
            VisibilityPrefs prefs,
            Locale locale,
            ZoneId zoneId,
            Instant now,
            StringLookup strings
    ) {
        RestProfileData rest = restData != null ? restData : RestProfileData.EMPTY;
        AboutAccountData about = aboutData != null ? aboutData : AboutAccountData.EMPTY;
        NumberFormat integerFormat = NumberFormat.getIntegerInstance(locale);

        if (!prefs.hasAnySectionEnabled()) {
            return buildAllSectionsHiddenFallback(snapshot, strings);
        }

        String statsTitle = prefs.showStats ? strings.get("piko_newx_profile_info_section_stats") : null;
        List<StatTile> statTiles = prefs.showStats
                ? buildStatTiles(snapshot, rest, isLoadingExtra, prefs.fetchExtraStats, integerFormat, strings)
                : Collections.emptyList();

        List<Section> sections = new ArrayList<>();
        if (prefs.showAccount) {
            addSectionIfNonEmpty(sections, "piko_newx_profile_info_section_account",
                    buildAccountRows(snapshot, rest, locale, zoneId, now, strings), strings);
        }
        if (prefs.showAboutAccount) {
            addSectionIfNonEmpty(sections, "piko_newx_profile_info_section_about",
                    buildAboutAccountRows(about, isLoadingAbout, integerFormat, locale, zoneId, now, strings), strings);
        }
        if (prefs.showRelationship) {
            addSectionIfNonEmpty(sections, "piko_newx_profile_info_section_relationship",
                    buildRelationshipRows(snapshot, rest, strings), strings);
        }
        if (prefs.showActivity) {
            addSectionIfNonEmpty(sections, "piko_newx_profile_info_section_activity",
                    buildActivityRows(snapshot, rest, isLoadingExtra, prefs.fetchExtraStats, locale, zoneId, now, strings), strings);
        }
        if (prefs.showAdditionalCounts) {
            addSectionIfNonEmpty(sections, "piko_newx_profile_info_section_additional_counts",
                    buildAdditionalCountsRows(snapshot, integerFormat, locale, strings), strings);
        }
        if (prefs.showDetails) {
            addSectionIfNonEmpty(sections, "piko_newx_profile_info_section_details",
                    buildDetailsRows(snapshot, locale, strings), strings);
        }
        if (prefs.isSignalsEffectivelyEnabled()) {
            addSectionIfNonEmpty(sections, "piko_newx_profile_info_section_signals",
                    buildSignalsRows(snapshot, rest, strings), strings);
        }
        if (prefs.showMediaUrls) {
            addSectionIfNonEmpty(sections, "piko_newx_profile_info_section_media_urls",
                    buildMediaUrlRows(snapshot, rest, strings), strings);
        }
        return new DialogModel(statsTitle, statTiles, sections, null);
    }

    private static DialogModel buildAllSectionsHiddenFallback(ProfileSnapshot snapshot, StringLookup strings) {
        List<Row> rows = new ArrayList<>(2);
        addCopyable(rows, "piko_newx_profile_info_label_user_id", snapshot.userId, snapshot.userId, strings);
        if (snapshot.screenName != null) {
            String handle = "@" + snapshot.screenName;
            addCopyable(rows, "piko_newx_profile_info_label_handle", handle, handle, strings);
        }
        List<Section> sections = new ArrayList<>(1);
        addSectionIfNonEmpty(sections, "piko_newx_profile_info_section_account", rows, strings);
        return new DialogModel(null, Collections.emptyList(), sections,
                strings.get("piko_newx_profile_info_all_sections_hidden_hint"));
    }

    private static List<StatTile> buildStatTiles(
            ProfileSnapshot snapshot,
            RestProfileData rest,
            boolean isLoadingExtra,
            boolean fetchEnabled,
            NumberFormat numberFormat,
            StringLookup strings
    ) {
        List<StatTile> tiles = new ArrayList<>(6);
        addCountTile(tiles, "piko_newx_profile_info_label_following",
                snapshot.hasRelationshipCounts ? snapshot.followingCount : rest.followingCount, numberFormat, strings);
        addCountTile(tiles, "piko_newx_profile_info_label_followers",
                snapshot.hasRelationshipCounts ? snapshot.followersCount : rest.followersCount, numberFormat, strings);
        addCountTile(tiles, "piko_newx_profile_info_label_posts",
                snapshot.postsCount != null ? snapshot.postsCount : rest.postsCount, numberFormat, strings);

        tiles.add(new StatTile(
                strings.get("piko_newx_profile_info_label_media"),
                formatStatValue(rest.mediaCount, isLoadingExtra && fetchEnabled, snapshot.isProtected,
                        !fetchEnabled && rest.mediaCount == null, numberFormat, strings),
                rest.mediaCount == null
        ));
        tiles.add(new StatTile(
                strings.get("piko_newx_profile_info_label_likes"),
                formatStatValue(rest.likesCount, isLoadingExtra && fetchEnabled, snapshot.isProtected,
                        !fetchEnabled && rest.likesCount == null, numberFormat, strings),
                rest.likesCount == null
        ));
        addCountTile(tiles, "piko_newx_profile_info_label_listed", rest.listedCount, numberFormat, strings);
        return tiles;
    }

    private static void addCountTile(
            List<StatTile> tiles,
            String key,
            Long value,
            NumberFormat numberFormat,
            StringLookup strings
    ) {
        if (value != null) tiles.add(new StatTile(strings.get(key), numberFormat.format(value), false));
    }

    static String formatStatValue(
            Long value,
            boolean isLoading,
            boolean isProtected,
            boolean fetchDisabled,
            Locale locale,
            StringLookup strings
    ) {
        return formatStatValue(value, isLoading, isProtected, fetchDisabled, NumberFormat.getIntegerInstance(locale), strings);
    }

    private static String formatStatValue(
            Long value,
            boolean isLoading,
            boolean isProtected,
            boolean fetchDisabled,
            NumberFormat integerFormat,
            StringLookup strings
    ) {
        if (value != null) return integerFormat.format(value);
        if (isLoading) return strings.get("piko_newx_profile_info_loading");
        if (fetchDisabled) return strings.get("piko_newx_profile_info_disabled");
        if (isProtected) return strings.get("piko_newx_profile_info_unavailable_protected");
        return strings.get("piko_newx_profile_info_unavailable");
    }

    private static List<Row> buildAccountRows(
            ProfileSnapshot snapshot,
            RestProfileData rest,
            Locale locale,
            ZoneId zoneId,
            Instant now,
            StringLookup strings
    ) {
        List<Row> rows = new ArrayList<>();
        addCopyable(rows, "piko_newx_profile_info_label_user_id", snapshot.userId, snapshot.userId, strings);
        if (snapshot.screenName != null) {
            String handle = "@" + snapshot.screenName;
            addCopyable(rows, "piko_newx_profile_info_label_handle", handle, handle, strings);
        }
        addPlain(rows, "piko_newx_profile_info_label_display_name", snapshot.name, strings);

        String rawCreated = snapshot.createdAtIso != null ? snapshot.createdAtIso : rest.createdAtRaw;
        if (rawCreated != null) {
            addPlain(rows, "piko_newx_profile_info_label_created", formatCreatedAt(rawCreated, zoneId, locale), strings);
            Instant createdInstant = parseTimestamp(rawCreated);
            if (createdInstant != null) {
                addPlain(rows, "piko_newx_profile_info_label_account_age",
                        formatPreciseAccountAge(createdInstant, now, zoneId, locale, strings), strings);
            }
        }
        addCompact(rows, "piko_newx_profile_info_label_verification", formatVerifiedType(snapshot.verifiedType, strings), strings);
        addCompact(rows, "piko_newx_profile_info_label_protected", formatYesNo(snapshot.isProtected, strings), strings);
        return rows;
    }

    private static List<Row> buildAboutAccountRows(
            AboutAccountData about,
            boolean isLoadingAbout,
            NumberFormat integerFormat,
            Locale locale,
            ZoneId zoneId,
            Instant now,
            StringLookup strings
    ) {
        List<Row> rows = new ArrayList<>();
        if (isLoadingAbout) {
            addPlain(rows, "piko_newx_profile_info_label_about_status", strings.get("piko_newx_profile_info_loading"), strings);
            return rows;
        }
        if (!about.hasAnyUsefulData()) {
            addPlain(rows, "piko_newx_profile_info_label_about_status", strings.get("piko_newx_profile_info_unavailable"), strings);
            return rows;
        }

        String yes = strings.get("piko_newx_profile_info_yes");
        String detailTpl = strings.get("piko_newx_profile_info_date_with_detail");
        String inaccurate = strings.get("piko_newx_profile_info_about_inaccurate_note");

        if (about.accountBasedIn != null) {
            String val = Boolean.FALSE.equals(about.locationAccurate)
                    ? formatString(locale, detailTpl, about.accountBasedIn, inaccurate)
                    : about.accountBasedIn;
            addPlain(rows, "piko_newx_profile_info_label_about_based_in", val, strings);
        }
        if (about.createdCountry != null
                && (about.accountBasedIn == null || !about.createdCountry.equalsIgnoreCase(about.accountBasedIn))) {
            String val = Boolean.FALSE.equals(about.createdCountryAccurate)
                    ? formatString(locale, detailTpl, about.createdCountry, inaccurate)
                    : about.createdCountry;
            addPlain(rows, "piko_newx_profile_info_label_about_created_in", val, strings);
        }
        addPlain(rows, "piko_newx_profile_info_label_about_source", about.source, strings);

        if (about.verifiedSinceMs != null) {
            Instant verified = Instant.ofEpochMilli(about.verifiedSinceMs);
            String date = formatMediumDate(verified, zoneId, locale);
            String duration = formatPreciseAccountAge(verified, now, zoneId, locale, strings);
            addPlain(rows, "piko_newx_profile_info_label_about_verified_since",
                    duration != null ? formatString(locale, detailTpl, date, duration) : date, strings);
        } else if (about.overrideVerifiedYear != null && about.overrideVerifiedYear > 0) {
            addPlain(rows, "piko_newx_profile_info_label_about_verified_since",
                    String.valueOf(about.overrideVerifiedYear), strings);
        }

        if (about.usernameChangesCount != null) {
            String countText = integerFormat.format(about.usernameChangesCount);
            if (about.usernameLastChangedMs != null) {
                String lastDate = formatMediumDate(Instant.ofEpochMilli(about.usernameLastChangedMs), zoneId, locale);
                String lastChanged = formatString(locale, strings.get("piko_newx_profile_info_about_last_changed"), lastDate);
                addPlain(rows, "piko_newx_profile_info_label_about_username_changes",
                        formatString(locale, detailTpl, countText, lastChanged), strings);
            } else {
                addCompact(rows, "piko_newx_profile_info_label_about_username_changes", countText, strings);
            }
        }

        String affiliateUrl = normalizeHttpsUrl(about.affiliateUrl);
        if (about.affiliateUsername != null || affiliateUrl != null) {
            String handle = about.affiliateUsername == null ? null
                    : (about.affiliateUsername.startsWith("@") ? about.affiliateUsername : "@" + about.affiliateUsername);
            addCopyable(rows, "piko_newx_profile_info_label_about_affiliated_with",
                    handle != null ? handle : affiliateUrl,
                    affiliateUrl != null ? affiliateUrl : handle,
                    strings);
        }
        addYesFlag(rows, Boolean.TRUE.equals(about.isIdentityVerified), "piko_newx_profile_info_label_about_identity_verified", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(about.suspended), "piko_newx_profile_info_label_about_suspended", yes, strings);
        return rows;
    }

    private static List<Row> buildRelationshipRows(
            ProfileSnapshot snapshot,
            RestProfileData rest,
            StringLookup strings
    ) {
        List<Row> rows = new ArrayList<>();
        String yes = strings.get("piko_newx_profile_info_yes");

        Boolean following = snapshot.followedByMe != null ? snapshot.followedByMe : rest.following;
        if (following != null) addCompact(rows, "piko_newx_profile_info_label_rel_following", formatYesNo(following, strings), strings);
        if (snapshot.followingMe != null) addCompact(rows, "piko_newx_profile_info_label_rel_follows_you", formatYesNo(snapshot.followingMe, strings), strings);
        if (snapshot.canDm != null) addCompact(rows, "piko_newx_profile_info_label_rel_can_dm", formatYesNo(snapshot.canDm, strings), strings);
        if (snapshot.canMediaTag != null) addCompact(rows, "piko_newx_profile_info_label_rel_can_media_tag", formatYesNo(snapshot.canMediaTag, strings), strings);

        addYesFlag(rows, Boolean.TRUE.equals(snapshot.blockingMe) || Boolean.TRUE.equals(rest.blockedBy),
                "piko_newx_profile_info_label_rel_blocked_by", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.blockedByMe) || Boolean.TRUE.equals(rest.blocking),
                "piko_newx_profile_info_label_rel_blocking", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.mutedByMe) || Boolean.TRUE.equals(rest.muting),
                "piko_newx_profile_info_label_rel_muting", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.mutingMe),
                "piko_newx_profile_info_label_rel_muted_by", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(following)
                        && (Boolean.FALSE.equals(snapshot.wantRetweets) || Boolean.FALSE.equals(rest.wantRetweets)),
                "piko_newx_profile_info_label_rel_retweets_muted", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.followRequestPending) || Boolean.TRUE.equals(rest.followRequestSent),
                "piko_newx_profile_info_label_rel_follow_request_sent", yes, strings);

        String notifications = formatPostNotificationType(snapshot.postNotificationType, strings);
        if (notifications != null) {
            addCompact(rows, "piko_newx_profile_info_label_rel_notifications", notifications, strings);
        } else {
            addYesFlag(rows, Boolean.TRUE.equals(rest.notifications), "piko_newx_profile_info_label_rel_notifications", yes, strings);
        }
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.dmBlockingMe), "piko_newx_profile_info_label_rel_dm_blocked_by", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.dmBlockedByMe), "piko_newx_profile_info_label_rel_dm_blocking", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.superFollowedByMe), "piko_newx_profile_info_label_rel_subscribed", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.superFollowingMe), "piko_newx_profile_info_label_rel_subscriber", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.superFollowEligible), "piko_newx_profile_info_label_rel_subscriptions_eligible", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.liveFollowedByMe), "piko_newx_profile_info_label_rel_live_followed", yes, strings);
        return rows;
    }

    private static List<Row> buildActivityRows(
            ProfileSnapshot snapshot,
            RestProfileData rest,
            boolean isLoadingExtra,
            boolean fetchEnabled,
            Locale locale,
            ZoneId zoneId,
            Instant now,
            StringLookup strings
    ) {
        List<Row> rows = new ArrayList<>(3);
        if (rest.lastActivityRaw != null) {
            addPlain(rows, "piko_newx_profile_info_label_last_activity",
                    formatLastActivity(rest.lastActivityRaw, zoneId, locale, now, strings), strings);
        } else if (isLoadingExtra && fetchEnabled) {
            addPlain(rows, "piko_newx_profile_info_label_last_activity", strings.get("piko_newx_profile_info_loading"), strings);
        }
        Long posts = snapshot.postsCount != null ? snapshot.postsCount : rest.postsCount;
        String rawCreated = snapshot.createdAtIso != null ? snapshot.createdAtIso : rest.createdAtRaw;
        addCompact(rows, "piko_newx_profile_info_label_avg_posts_per_day",
                formatAvgPostsPerDay(posts, rawCreated, now, locale, strings), strings);

        Long following = snapshot.hasRelationshipCounts ? snapshot.followingCount : rest.followingCount;
        Long followers = snapshot.hasRelationshipCounts ? snapshot.followersCount : rest.followersCount;
        addCompact(rows, "piko_newx_profile_info_label_follow_ratio",
                formatFollowRatio(followers, following, locale, strings), strings);
        return rows;
    }

    private static List<Row> buildAdditionalCountsRows(
            ProfileSnapshot snapshot,
            NumberFormat integerFormat,
            Locale locale,
            StringLookup strings
    ) {
        List<Row> rows = new ArrayList<>();
        List<String> validPinned = new ArrayList<>();
        for (int i = 0; i < snapshot.pinnedPostIds.size() && validPinned.size() < MAX_PINNED_POST_IDS; i++) {
            String postId = snapshot.pinnedPostIds.get(i);
            if (isValidRestId(postId)) validPinned.add(postId.trim());
        }
        for (int i = 0; i < validPinned.size(); i++) {
            String postId = validPinned.get(i);
            String label = validPinned.size() == 1
                    ? strings.get("piko_newx_profile_info_label_pinned_post")
                    : formatString(locale, strings.get("piko_newx_profile_info_label_pinned_post_numbered"), i + 1);
            rows.add(Row.copyableLtr(label, postId, PINNED_POST_URL_PREFIX + postId, label));
        }

        if (snapshot.hasHighlightsInfo && (snapshot.canHighlight || snapshot.highlightedPostsCount > 0)) {
            String val = snapshot.highlightedPostsCount > 0
                    ? (snapshot.canHighlight
                            ? formatString(locale, strings.get("piko_newx_profile_info_highlights_count_enabled"),
                                    integerFormat.format(snapshot.highlightedPostsCount))
                            : integerFormat.format(snapshot.highlightedPostsCount))
                    : strings.get("piko_newx_profile_info_highlights_enabled");
            addCompact(rows, "piko_newx_profile_info_label_highlights", val, strings);
        }
        addPositiveCount(rows, "piko_newx_profile_info_label_published_articles", snapshot.publishedArticleCount, integerFormat, strings);
        if (snapshot.hasRelationshipCounts) {
            addPositiveCount(rows, "piko_newx_profile_info_label_creator_subscriptions", snapshot.subscriptionsCount, integerFormat, strings);
            addPositiveCount(rows, "piko_newx_profile_info_label_subscribers", snapshot.superFollowersCount, integerFormat, strings);
        }
        addPositiveCount(rows, "piko_newx_profile_info_label_affiliates", snapshot.affiliateCount, integerFormat, strings);
        return rows;
    }

    private static List<Row> buildDetailsRows(ProfileSnapshot snapshot, Locale locale, StringLookup strings) {
        List<Row> rows = new ArrayList<>();
        String yes = strings.get("piko_newx_profile_info_yes");
        addPlain(rows, "piko_newx_profile_info_label_location", snapshot.location, strings);
        String safeWebsite = sanitizeWebsite(snapshot.website, snapshot.website);
        addCopyable(rows, "piko_newx_profile_info_label_website", safeWebsite, safeWebsite, strings);
        if (snapshot.bioLanguage != null) {
            addCompact(rows, "piko_newx_profile_info_label_bio_language",
                    formatLanguage(snapshot.bioLanguage, locale, strings), strings);
        }
        addCompact(rows, "piko_newx_profile_info_label_birthdate", formatBirthdate(snapshot.birthdateRaw, locale), strings);
        addPlain(rows, "piko_newx_profile_info_label_professional",
                formatProfessional(snapshot.professionalType, snapshot.professionalCategory, locale, strings), strings);

        if ("AutomatedLabel".equals(snapshot.userLabelType)) {
            addPlain(rows, "piko_newx_profile_info_label_automated_label",
                    snapshot.userLabelDescription != null ? snapshot.userLabelDescription : yes, strings);
        } else {
            addPlain(rows, "piko_newx_profile_info_label_account_label", snapshot.userLabelDescription, strings);
        }
        addCompact(rows, "piko_newx_profile_info_label_account_type", formatParodyLabel(snapshot.parodyLabel, strings), strings);
        addYesFlag(rows, Boolean.TRUE.equals(snapshot.canPay), "piko_newx_profile_info_label_can_pay", yes, strings);
        addYesFlag(rows, snapshot.canReceiveGift, "piko_newx_profile_info_label_can_receive_gifts", yes, strings);
        return rows;
    }

    private static List<Row> buildSignalsRows(ProfileSnapshot snapshot, RestProfileData rest, StringLookup strings) {
        List<Row> rows = new ArrayList<>();
        String yes = strings.get("piko_newx_profile_info_yes");
        String interstitial = snapshot.interstitialType != null ? snapshot.interstitialType : rest.profileInterstitialType;
        if (interstitial != null && !"none".equalsIgnoreCase(interstitial)) {
            addPlain(rows, "piko_newx_profile_info_label_interstitial", interstitial, strings);
        }
        if (!rest.withheldInCountries.isEmpty()) {
            addPlain(rows, "piko_newx_profile_info_label_withheld_countries",
                    NewXUtils.joinValues(rest.withheldInCountries, ", "), strings);
        }
        addYesFlag(rows, Boolean.TRUE.equals(rest.possiblySensitive), "piko_newx_profile_info_label_sensitive_media", yes, strings);
        addYesFlag(rows, snapshot.isWithheld, "piko_newx_profile_info_label_withheld_policy", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(rest.defaultProfile), "piko_newx_profile_info_label_default_profile", yes, strings);
        addYesFlag(rows, Boolean.TRUE.equals(rest.defaultProfileImage), "piko_newx_profile_info_label_default_avatar", yes, strings);
        if (rest.translatorType != null && !"none".equalsIgnoreCase(rest.translatorType)) {
            addCompact(rows, "piko_newx_profile_info_label_translator_type", rest.translatorType, strings);
        }
        if (rest.advertiserAccountType != null && !"none".equalsIgnoreCase(rest.advertiserAccountType)) {
            addCompact(rows, "piko_newx_profile_info_label_advertiser_type", rest.advertiserAccountType, strings);
        }
        return rows;
    }

    private static List<Row> buildMediaUrlRows(ProfileSnapshot snapshot, RestProfileData rest, StringLookup strings) {
        List<Row> rows = new ArrayList<>(2);
        String highResAvatar = upgradeProfileImageUrl(
                snapshot.profileImageUrl != null ? snapshot.profileImageUrl : rest.profileImageUrlHttps);
        addCopyable(rows, "piko_newx_profile_info_label_avatar_url", highResAvatar, highResAvatar, strings);

        String bannerUrl = normalizeHttpsUrl(
                snapshot.profileBannerUrl != null ? snapshot.profileBannerUrl : rest.profileBannerUrl);
        addCopyable(rows, "piko_newx_profile_info_label_banner_url", bannerUrl, bannerUrl, strings);
        return rows;
    }

    static String buildCopySummaryText(DialogModel model) {
        if (model == null) return "";
        StringBuilder sb = new StringBuilder();
        if (!model.statTiles.isEmpty()) {
            if (model.statsSectionTitle != null) sb.append(model.statsSectionTitle).append('\n');
            for (StatTile tile : model.statTiles) {
                sb.append(tile.label).append(": ").append(tile.value).append('\n');
            }
        }
        for (Section section : model.sections) {
            if (section.rows.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(section.title).append('\n');
            for (Row row : section.rows) {
                sb.append(row.label).append(": ").append(row.value).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private static void addSectionIfNonEmpty(List<Section> sections, String titleKey, List<Row> rows, StringLookup strings) {
        if (!rows.isEmpty()) sections.add(new Section(strings.get(titleKey), rows));
    }

    private static void addPlain(List<Row> rows, String labelKey, String value, StringLookup strings) {
        if (value != null) rows.add(Row.plain(strings.get(labelKey), value));
    }

    private static void addCompact(List<Row> rows, String labelKey, String value, StringLookup strings) {
        if (value != null) rows.add(Row.compact(strings.get(labelKey), value));
    }

    private static void addYesFlag(List<Row> rows, boolean condition, String labelKey, String yes, StringLookup strings) {
        if (condition) rows.add(Row.compact(strings.get(labelKey), yes));
    }

    private static void addPositiveCount(
            List<Row> rows,
            String labelKey,
            Long count,
            NumberFormat integerFormat,
            StringLookup strings
    ) {
        if (count != null && count > 0L) rows.add(Row.compact(strings.get(labelKey), integerFormat.format(count)));
    }

    private static void addCopyable(List<Row> rows, String labelKey, String display, String copyVal, StringLookup strings) {
        if (display != null && copyVal != null) {
            String label = strings.get(labelKey);
            rows.add(Row.copyableLtr(label, display, copyVal, label));
        }
    }

    // -------------------------------------------------------------------------
    // Date, Age, Relative Time & Metric Formatters
    // -------------------------------------------------------------------------

    static Instant parseTimestamp(String raw) {
        String clean = nonBlank(raw);
        if (clean == null) return null;
        try {
            return Instant.parse(clean);
        } catch (RuntimeException ignored) {
        }
        try {
            return ZonedDateTime.parse(clean, TWITTER_V1_DATE_FORMATTER).toInstant();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static String formatCreatedAt(String rawTimestamp, ZoneId zoneId, Locale locale) {
        String clean = nonBlank(rawTimestamp);
        if (clean == null) return null;
        Instant instant = parseTimestamp(clean);
        if (instant == null) return clean;
        return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.LONG)
                .withLocale(locale).format(instant.atZone(zoneId));
    }

    private static String formatMediumDate(Instant instant, ZoneId zoneId, Locale locale) {
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(instant.atZone(zoneId));
    }

    static String formatPreciseAccountAge(
            Instant startInstant,
            Instant now,
            ZoneId zoneId,
            Locale locale,
            StringLookup strings
    ) {
        if (startInstant == null || now == null) return null;
        if (startInstant.isAfter(now)) return strings.get("piko_newx_profile_info_age_under_hour");

        ZonedDateTime start = startInstant.atZone(zoneId);
        ZonedDateTime end = now.atZone(zoneId);
        if (start.isAfter(end)) return strings.get("piko_newx_profile_info_age_under_hour");

        long years = clampedBetween(start, end, ChronoUnit.YEARS);
        ZonedDateTime cursor = start.plusYears(years);
        long months = clampedBetween(cursor, end, ChronoUnit.MONTHS);
        cursor = cursor.plusMonths(months);
        long days = clampedBetween(cursor, end, ChronoUnit.DAYS);
        cursor = cursor.plusDays(days);
        long hours = Math.max(0L, ChronoUnit.HOURS.between(cursor, end));

        List<String> parts = new ArrayList<>(4);
        if (years > 0L) parts.add(formatString(locale, strings.get("piko_newx_profile_info_age_unit_years"), years));
        if (months > 0L) parts.add(formatString(locale, strings.get("piko_newx_profile_info_age_unit_months"), months));
        if (days > 0L) parts.add(formatString(locale, strings.get("piko_newx_profile_info_age_unit_days"), days));
        if (hours > 0L) parts.add(formatString(locale, strings.get("piko_newx_profile_info_age_unit_hours"), hours));
        if (!parts.isEmpty()) return NewXUtils.joinValues(parts, " ");

        long minutes = ChronoUnit.MINUTES.between(start, end);
        return minutes >= 1L
                ? formatString(locale, strings.get("piko_newx_profile_info_age_unit_minutes"), minutes)
                : strings.get("piko_newx_profile_info_age_under_hour");
    }

    private static long clampedBetween(ZonedDateTime start, ZonedDateTime end, ChronoUnit unit) {
        long count = Math.max(0L, unit.between(start, end));
        while (count > 0L && start.plus(count, unit).isAfter(end)) {
            count--;
        }
        return count;
    }

    static String formatLastActivity(
            String rawTimestamp,
            ZoneId zoneId,
            Locale locale,
            Instant now,
            StringLookup strings
    ) {
        String clean = nonBlank(rawTimestamp);
        if (clean == null) return null;
        Instant instant = parseTimestamp(clean);
        if (instant == null) return clean;
        String formattedDate = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale).format(instant.atZone(zoneId));
        String relative = formatRelativeTime(instant, now, locale, strings);
        return relative == null
                ? formattedDate
                : formatString(locale, strings.get("piko_newx_profile_info_date_with_detail"), formattedDate, relative);
    }

    static String formatRelativeTime(Instant timestamp, Instant now, Locale locale, StringLookup strings) {
        if (timestamp == null || now == null) return null;
        long seconds = ChronoUnit.SECONDS.between(timestamp, now);
        if (seconds < -60L) return null;
        if (seconds < 60L) return strings.get("piko_newx_profile_info_rel_just_now");
        long minutes = seconds / 60L;
        if (minutes < 60L) return formatString(locale, strings.get("piko_newx_profile_info_rel_minutes_ago"), minutes);
        long hours = minutes / 60L;
        if (hours < 24L) return formatString(locale, strings.get("piko_newx_profile_info_rel_hours_ago"), hours);
        long days = hours / 24L;
        if (days < 30L) return formatString(locale, strings.get("piko_newx_profile_info_rel_days_ago"), days);
        if (days < 365L) return formatString(locale, strings.get("piko_newx_profile_info_rel_months_ago"), Math.max(1L, days / 30L));
        return formatString(locale, strings.get("piko_newx_profile_info_rel_years_ago"), Math.max(1L, days / 365L));
    }

    static String formatAvgPostsPerDay(
            Long postsCount,
            String rawCreatedAt,
            Instant now,
            Locale locale,
            StringLookup strings
    ) {
        if (postsCount == null || postsCount <= 0L || now == null) return null;
        Instant createdAt = parseTimestamp(rawCreatedAt);
        if (createdAt == null) return null;
        long ageSeconds = ChronoUnit.SECONDS.between(createdAt, now);
        if (ageSeconds < 86_400L) return null;
        String num = formatMetricDecimal(postsCount / (ageSeconds / 86_400.0), locale);
        return formatString(locale, strings.get("piko_newx_profile_info_posts_per_day_value"), num);
    }

    static String formatFollowRatio(Long followersCount, Long followingCount, Locale locale, StringLookup strings) {
        if (followersCount == null || followingCount == null || followingCount <= 0L) return null;
        String num = formatMetricDecimal(followersCount / (double) followingCount, locale);
        return formatString(locale, strings.get("piko_newx_profile_info_follow_ratio_value"), num);
    }

    private static String formatMetricDecimal(double value, Locale locale) {
        NumberFormat format = NumberFormat.getNumberInstance(locale);
        format.setGroupingUsed(true);
        format.setRoundingMode(RoundingMode.HALF_UP);
        int digits = (value > 0.0 && value < 0.1) ? 2 : 1;
        format.setMinimumFractionDigits(digits);
        format.setMaximumFractionDigits(digits);
        return format.format(Double.isFinite(value) ? BigDecimal.valueOf(value) : value);
    }

    static String formatBirthdate(String raw, Locale locale) {
        if (raw == null || raw.isEmpty()) return null;
        Matcher ym = YEAR_PATTERN.matcher(raw);
        Matcher dm = DAY_PATTERN.matcher(raw);
        Matcher mm = MONTH_PATTERN.matcher(raw);
        Integer year = ym.find() ? parsePositiveInt(ym.group(1)) : null;
        Integer day = dm.find() ? parsePositiveInt(dm.group(1)) : null;
        Month month = mm.find() ? parseMonth(mm.group(1)) : null;
        try {
            if (year != null && month != null && day != null) {
                return DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
                        .format(LocalDate.of(year, month, day));
            }
            if (month != null && day != null) {
                return DateTimeFormatter.ofPattern("MMMM d", locale).format(MonthDay.of(month, day));
            }
            if (year != null) return String.valueOf(year);
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static Integer parsePositiveInt(String text) {
        try {
            int val = Integer.parseInt(text);
            return val > 0 ? val : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Month parseMonth(String upperMonth) {
        if (upperMonth == null || upperMonth.isEmpty()) return null;
        try {
            return Month.valueOf(upperMonth.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String formatVerifiedType(String raw, StringLookup strings) {
        if (raw == null || raw.isEmpty()) return null;
        return switch (raw) {
            case "NotVerified" -> strings.get("piko_newx_profile_info_verified_none");
            case "User" -> strings.get("piko_newx_profile_info_verified_user");
            case "Business" -> strings.get("piko_newx_profile_info_verified_business");
            case "Government" -> strings.get("piko_newx_profile_info_verified_government");
            case "Unknown" -> strings.get("piko_newx_profile_info_verified_unknown");
            default -> raw;
        };
    }

    private static String formatParodyLabel(String raw, StringLookup strings) {
        if (raw == null || raw.isEmpty() || "None".equals(raw)) return null;
        return switch (raw) {
            case "Parody" -> strings.get("piko_newx_profile_info_parody_parody");
            case "Commentary" -> strings.get("piko_newx_profile_info_parody_commentary");
            case "Fan" -> strings.get("piko_newx_profile_info_parody_fan");
            default -> raw;
        };
    }

    private static String formatPostNotificationType(String raw, StringLookup strings) {
        if (raw == null || raw.isEmpty() || "Off".equals(raw)) return null;
        return switch (raw) {
            case "AllPosts" -> strings.get("piko_newx_profile_info_notif_all_posts");
            case "AllPostsAndReplies" -> strings.get("piko_newx_profile_info_notif_all_posts_and_replies");
            case "OnlySubscriptionPosts" -> strings.get("piko_newx_profile_info_notif_subscriptions");
            case "OnlyLivePosts" -> strings.get("piko_newx_profile_info_notif_live");
            default -> raw;
        };
    }

    private static String formatProfessional(String type, String category, Locale locale, StringLookup strings) {
        if (type != null && category != null) {
            return formatString(locale, strings.get("piko_newx_profile_info_date_with_detail"), type, category);
        }
        return category != null ? category : type;
    }

    private static String formatLanguage(String tag, Locale locale, StringLookup strings) {
        String display = Locale.forLanguageTag(tag).getDisplayLanguage(locale);
        if (display == null || display.isEmpty() || display.equalsIgnoreCase(tag)) return tag;
        return formatString(locale, strings.get("piko_newx_profile_info_date_with_detail"), display, tag);
    }

    private static String formatYesNo(boolean value, StringLookup strings) {
        return strings.get(value ? "piko_newx_profile_info_yes" : "piko_newx_profile_info_no");
    }

    static String formatString(Locale locale, String template, Object... args) {
        try {
            return String.format(locale, template, args);
        } catch (RuntimeException ignored) {
            return template;
        }
    }

    static String nonBlank(String value) {
        return sanitizeSingleLine(value, MAX_FIELD_LENGTH);
    }

    static String sanitizeSingleLine(String value, int maxLen) {
        if (value == null || value.isEmpty()) return null;
        int limit = Math.min(value.length(), maxLen);
        StringBuilder sb = new StringBuilder(limit);
        boolean prevSpace = false;
        for (int i = 0; i < value.length() && sb.length() < maxLen; i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                if (!prevSpace && sb.length() > 0) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else {
                sb.append(c);
                prevSpace = Character.isWhitespace(c);
            }
        }
        String trimmed = sb.toString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static Long parseEpochMillis(String raw) {
        String clean = nonBlank(raw);
        if (clean == null) return null;
        try {
            long value = Long.parseLong(clean);
            return (value > 0L && value <= MAX_REASONABLE_EPOCH_MS) ? value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static Integer parseNonNegativeInt(String raw) {
        String clean = nonBlank(raw);
        if (clean == null) return null;
        try {
            int value = Integer.parseInt(clean);
            return value >= 0 ? value : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Long optNonNegativeLong(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) return null;
        Object raw = obj.opt(key);
        if (raw instanceof Integer || raw instanceof Long) {
            long value = ((Number) raw).longValue();
            return value >= 0L ? value : null;
        }
        if (raw instanceof Number number) {
            double d = number.doubleValue();
            if (!Double.isFinite(d) || d < 0.0 || d > Long.MAX_VALUE || Math.rint(d) != d) return null;
            return (long) d;
        }
        if (raw instanceof String str && isValidRestId(str)) {
            try {
                return Long.parseLong(str.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String optNonBlankString(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) return null;
        Object raw = obj.opt(key);
        return raw instanceof String str ? nonBlank(str) : null;
    }

    private static String optUrlString(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) return null;
        Object raw = obj.opt(key);
        return raw instanceof String str ? normalizeHttpsUrl(str) : null;
    }

    private static Boolean optNullableBoolean(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) return null;
        Object raw = obj.opt(key);
        return raw instanceof Boolean boolVal ? boolVal : null;
    }

    private static List<String> optNonBlankStringList(JSONObject obj, String key) {
        JSONArray array = obj.optJSONArray(key);
        if (array == null || array.length() == 0) return Collections.emptyList();
        int count = Math.min(array.length(), MAX_WITHHELD_COUNTRIES);
        List<String> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Object raw = array.opt(i);
            if (raw instanceof String str) {
                String val = nonBlank(str);
                if (val != null) values.add(val);
            }
        }
        return values.isEmpty() ? Collections.emptyList() : values;
    }

    // -------------------------------------------------------------------------
    // Data Classes
    // -------------------------------------------------------------------------

    static final class VisibilityPrefs {
        final boolean fetchExtraStats, showAboutAccount, showStats, showAccount, showRelationship;
        final boolean showActivity, showAdditionalCounts, showDetails, showSignals, showMediaUrls;

        VisibilityPrefs(
                boolean fetchExtraStats, boolean showAboutAccount, boolean showStats,
                boolean showAccount, boolean showRelationship, boolean showActivity,
                boolean showAdditionalCounts, boolean showDetails, boolean showSignals,
                boolean showMediaUrls
        ) {
            this.fetchExtraStats = fetchExtraStats;
            this.showAboutAccount = showAboutAccount;
            this.showStats = showStats;
            this.showAccount = showAccount;
            this.showRelationship = showRelationship;
            this.showActivity = showActivity;
            this.showAdditionalCounts = showAdditionalCounts;
            this.showDetails = showDetails;
            this.showSignals = showSignals;
            this.showMediaUrls = showMediaUrls;
        }

        static VisibilityPrefs defaults() {
            return new VisibilityPrefs(true, false, true, true, true, false, false, false, false, false);
        }

        static VisibilityPrefs allEnabled() {
            return new VisibilityPrefs(true, true, true, true, true, true, true, true, true, true);
        }

        static VisibilityPrefs allHidden() {
            return new VisibilityPrefs(true, false, false, false, false, false, false, false, false, false);
        }

        boolean isSignalsEffectivelyEnabled() { return fetchExtraStats && showSignals; }
        boolean needsNetworkFetch() { return fetchExtraStats && (showStats || showActivity || showSignals || showMediaUrls); }
        boolean needsGraphQlMediaFallback() { return fetchExtraStats && showStats; }
        boolean needsAboutAccountFetch() { return showAboutAccount; }

        boolean hasAnySectionEnabled() {
            return showStats || showAccount || showAboutAccount || showRelationship
                    || showActivity || showAdditionalCounts || showDetails
                    || isSignalsEffectivelyEnabled() || showMediaUrls;
        }
    }

    static final class StatTile {
        final String label, value;
        final boolean isStatus;

        StatTile(String label, String value, boolean isStatus) {
            this.label = label;
            this.value = value;
            this.isStatus = isStatus;
        }
    }

    static final class Row {
        final String label, value, copyValue, copyToastLabel;
        final boolean forceLtr, compact;

        private Row(String label, String value, String copyValue, String copyToastLabel, boolean forceLtr, boolean compact) {
            this.label = label;
            this.value = value;
            this.copyValue = copyValue;
            this.copyToastLabel = copyToastLabel;
            this.forceLtr = forceLtr;
            this.compact = compact;
        }

        static Row plain(String label, String value) { return new Row(label, value, null, null, false, false); }
        static Row compact(String label, String value) { return new Row(label, value, null, null, false, true); }
        static Row copyableLtr(String label, String value, String copyValue, String copyToastLabel) {
            return new Row(label, value, copyValue, copyToastLabel, true, false);
        }
    }

    static final class Section {
        final String title;
        final List<Row> rows;

        Section(String title, List<Row> rows) {
            this.title = title;
            this.rows = rows;
        }
    }

    static final class DialogModel {
        final String statsSectionTitle, allSectionsHiddenHint;
        final List<StatTile> statTiles;
        final List<Section> sections;

        DialogModel(String statsSectionTitle, List<StatTile> statTiles, List<Section> sections, String allSectionsHiddenHint) {
            this.statsSectionTitle = statsSectionTitle;
            this.statTiles = statTiles;
            this.sections = sections;
            this.allSectionsHiddenHint = allSectionsHiddenHint;
        }
    }

    static final class AboutAccountData {
        static final AboutAccountData EMPTY = new AboutAccountData();

        String accountBasedIn, createdCountry, source, affiliateUsername, affiliateUrl;
        Boolean locationAccurate, createdCountryAccurate, isIdentityVerified, suspended;
        Long verifiedSinceMs, usernameLastChangedMs;
        Integer overrideVerifiedYear, usernameChangesCount;

        boolean hasAnyUsefulData() {
            return accountBasedIn != null || createdCountry != null || source != null
                    || verifiedSinceMs != null || (overrideVerifiedYear != null && overrideVerifiedYear > 0)
                    || usernameChangesCount != null || Boolean.TRUE.equals(isIdentityVerified)
                    || affiliateUsername != null || affiliateUrl != null || Boolean.TRUE.equals(suspended);
        }
    }

    static final class RestProfileData implements Cloneable {
        static final RestProfileData EMPTY = new RestProfileData();

        Long followingCount, followersCount, postsCount, mediaCount, likesCount, listedCount;
        String createdAtRaw, lastActivityRaw, profileInterstitialType, translatorType, advertiserAccountType;
        String profileImageUrlHttps, profileBannerUrl;
        List<String> withheldInCountries = Collections.emptyList();
        Boolean possiblySensitive, defaultProfile, defaultProfileImage;
        Boolean following, blockedBy, blocking, muting, wantRetweets, followRequestSent, notifications;

        boolean hasAnyUsefulData() {
            return followingCount != null || followersCount != null || postsCount != null
                    || mediaCount != null || likesCount != null || listedCount != null
                    || createdAtRaw != null || lastActivityRaw != null || possiblySensitive != null
                    || profileInterstitialType != null || !withheldInCountries.isEmpty()
                    || defaultProfile != null || defaultProfileImage != null || translatorType != null
                    || advertiserAccountType != null || following != null || blockedBy != null
                    || blocking != null || muting != null || wantRetweets != null
                    || followRequestSent != null || notifications != null
                    || profileImageUrlHttps != null || profileBannerUrl != null;
        }

        boolean hasMediaAndLikes() { return mediaCount != null && likesCount != null; }

        RestProfileData withMediaCount(long count) {
            try {
                RestProfileData copy = (RestProfileData) clone();
                copy.mediaCount = count;
                return copy;
            } catch (CloneNotSupportedException impossible) {
                throw new AssertionError(impossible);
            }
        }
    }

    static final class ProfileSnapshot {
        String userId, screenName, name, verifiedType, userLabelType, userLabelDescription;
        String profileImageUrl, profileBannerUrl, createdAtIso, birthdateRaw, location, bioLanguage;
        String website, professionalType, professionalCategory, interstitialType, parodyLabel, postNotificationType;
        boolean isProtected, hasRelationshipCounts, hasHighlightsInfo, canHighlight, canReceiveGift, isWithheld;
        long followingCount, followersCount;
        int highlightedPostsCount;
        Long superFollowersCount, subscriptionsCount, affiliateCount, postsCount, publishedArticleCount;
        List<String> pinnedPostIds = Collections.emptyList();
        Boolean canPay, followedByMe, followingMe, blockedByMe, blockingMe, mutedByMe, mutingMe;
        Boolean canDm, canMediaTag, wantRetweets, followRequestPending, dmBlockingMe, dmBlockedByMe;
        Boolean superFollowingMe, superFollowedByMe, superFollowEligible, liveFollowedByMe;
    }
}
