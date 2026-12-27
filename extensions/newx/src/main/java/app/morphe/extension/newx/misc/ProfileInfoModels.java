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
 * Pure data models, visibility preferences, JSON parsing, derived metrics, formatting, and
 * dialog-model builders for the "NewX: More information on profile" patch.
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

    private static final String PINNED_POST_URL_PREFIX = "https://x.com/i/status/";

    private static final DateTimeFormatter TWITTER_V1_DATE_FORMATTER =
            DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss Z yyyy", Locale.ENGLISH);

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
            if (resolved != null && !resolved.isEmpty()) {
                return resolved;
            }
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
     * Single source of truth for parent-child toggle dependencies in {@code Profile info} settings.
     *
     * <ul>
     *   <li>{@link #SETTING_ENABLED} is the master switch and is always interactive.</li>
     *   <li>{@link #SETTING_SECTION_SIGNALS} requires both the master switch and
     *       {@link #SETTING_FETCH_EXTRA_STATS}, because its primary signal flags come from
     *       {@code 1.1/users/show.json}.</li>
     *   <li>{@link #SETTING_ABOUT_ACCOUNT} uses its own independent {@code AboutProfileQuery}
     *       request, so it depends only on the master switch.</li>
     *   <li>All other toggles depend only on the master switch.</li>
     * </ul>
     */
    static boolean isSettingEffectivelyEnabled(
            String settingId,
            boolean masterEnabled,
            boolean fetchExtraStatsEnabled
    ) {
        if (SETTING_ENABLED.equals(settingId)) {
            return true;
        }
        if (!masterEnabled) {
            return false;
        }
        if (SETTING_SECTION_SIGNALS.equals(settingId)) {
            return fetchExtraStatsEnabled;
        }
        return true;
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
    // JSON Parsing & URL Normalization
    // -------------------------------------------------------------------------

    static RestProfileData parseUsersShowResponse(String json) {
        if (json == null || json.isEmpty()) return RestProfileData.EMPTY;
        try {
            JSONObject root = new JSONObject(json);
            if (root.has("errors") && !root.has("id_str") && !root.has("id")) {
                return RestProfileData.EMPTY;
            }

            RestProfileData data = new RestProfileData();
            data.followingCount = optNonNegativeLong(root, "friends_count");
            data.followersCount = optNonNegativeLong(root, "followers_count");
            data.postsCount = optNonNegativeLong(root, "statuses_count");
            data.mediaCount = optNonNegativeLong(root, "media_count");
            data.likesCount = optNonNegativeLong(root, "favourites_count");
            data.listedCount = optNonNegativeLong(root, "listed_count");

            data.createdAtRaw = optNonBlankString(root, "created_at");
            JSONObject statusObj = root.optJSONObject("status");
            if (statusObj != null) {
                data.lastActivityRaw = optNonBlankString(statusObj, "created_at");
            }

            data.possiblySensitive = optNullableBoolean(root, "possibly_sensitive");
            data.profileInterstitialType = optNonBlankString(root, "profile_interstitial_type");
            data.withheldInCountries = optNonBlankStringList(root, "withheld_in_countries");
            data.defaultProfile = optNullableBoolean(root, "default_profile");
            data.defaultProfileImage = optNullableBoolean(root, "default_profile_image");
            data.translatorType = optNonBlankString(root, "translator_type");
            data.advertiserAccountType = optNonBlankString(root, "advertiser_account_type");

            data.following = optNullableBoolean(root, "following");
            data.blockedBy = optNullableBoolean(root, "blocked_by");
            data.blocking = optNullableBoolean(root, "blocking");
            data.muting = optNullableBoolean(root, "muting");
            data.wantRetweets = optNullableBoolean(root, "want_retweets");
            data.followRequestSent = optNullableBoolean(root, "follow_request_sent");
            data.notifications = optNullableBoolean(root, "notifications");

            String avatarHttps = optNonBlankString(root, "profile_image_url_https");
            data.profileImageUrlHttps = avatarHttps != null
                    ? avatarHttps
                    : optNonBlankString(root, "profile_image_url");
            data.profileBannerUrl = optNonBlankString(root, "profile_banner_url");

            return data.hasAnyUsefulData() ? data : RestProfileData.EMPTY;
        } catch (JSONException exception) {
            return RestProfileData.EMPTY;
        }
    }

    static RestProfileData mergeRestAndGraphQlData(RestProfileData restData, Long fallbackGraphQlMediaCount) {
        if (restData == null) restData = RestProfileData.EMPTY;
        if (restData.mediaCount != null || fallbackGraphQlMediaCount == null) {
            return restData;
        }
        RestProfileData merged = restData.copy();
        merged.mediaCount = fallbackGraphQlMediaCount;
        return merged;
    }

    static String upgradeProfileImageUrl(String url) {
        String normalized = normalizeHttpsUrl(url);
        if (normalized == null) return null;
        Matcher matcher = AVATAR_SIZE_SUFFIX_PATTERN.matcher(normalized);
        if (matcher.matches()) {
            String prefix = matcher.group(1);
            String extension = matcher.group(2);
            String suffix = matcher.group(3);
            return prefix + extension + (suffix != null ? suffix : "");
        }
        return normalized;
    }

    static String normalizeHttpsUrl(String url) {
        String clean = nonBlank(url);
        if (clean == null) return null;
        if (clean.regionMatches(true, 0, "http://", 0, 7)) {
            return "https://" + clean.substring(7);
        }
        return clean;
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
        return buildDialogModel(
                snapshot,
                restData,
                isLoadingExtra,
                null,
                false,
                prefs,
                locale,
                zoneId,
                now,
                strings
        );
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

        List<StatTile> statTiles = Collections.emptyList();
        String statsTitle = null;
        if (prefs.showStats) {
            statsTitle = strings.get("piko_newx_profile_info_section_stats");
            statTiles = buildStatTiles(snapshot, rest, isLoadingExtra, prefs.fetchExtraStats, locale, strings);
        }

        List<Section> sections = new ArrayList<>();

        if (prefs.showAccount) {
            List<Row> rows = buildAccountRows(snapshot, rest, locale, zoneId, now, strings);
            if (!rows.isEmpty()) {
                sections.add(new Section(strings.get("piko_newx_profile_info_section_account"), rows));
            }
        }

        if (prefs.showAboutAccount) {
            List<Row> rows = buildAboutAccountRows(about, isLoadingAbout, integerFormat, locale, zoneId, now, strings);
            if (!rows.isEmpty()) {
                sections.add(new Section(strings.get("piko_newx_profile_info_section_about"), rows));
            }
        }

        if (prefs.showRelationship) {
            List<Row> rows = buildRelationshipRows(snapshot, rest, strings);
            if (!rows.isEmpty()) {
                sections.add(new Section(strings.get("piko_newx_profile_info_section_relationship"), rows));
            }
        }

        if (prefs.showActivity) {
            List<Row> rows = buildActivityRows(
                    snapshot, rest, isLoadingExtra, prefs.fetchExtraStats, locale, zoneId, now, strings
            );
            if (!rows.isEmpty()) {
                sections.add(new Section(strings.get("piko_newx_profile_info_section_activity"), rows));
            }
        }

        if (prefs.showAdditionalCounts) {
            List<Row> rows = buildAdditionalCountsRows(snapshot, integerFormat, locale, strings);
            if (!rows.isEmpty()) {
                sections.add(new Section(strings.get("piko_newx_profile_info_section_additional_counts"), rows));
            }
        }

        if (prefs.showDetails) {
            List<Row> rows = buildDetailsRows(snapshot, locale, strings);
            if (!rows.isEmpty()) {
                sections.add(new Section(strings.get("piko_newx_profile_info_section_details"), rows));
            }
        }

        if (prefs.isSignalsEffectivelyEnabled()) {
            List<Row> rows = buildSignalsRows(snapshot, rest, strings);
            if (!rows.isEmpty()) {
                sections.add(new Section(strings.get("piko_newx_profile_info_section_signals"), rows));
            }
        }

        if (prefs.showMediaUrls) {
            List<Row> rows = buildMediaUrlRows(snapshot, rest, strings);
            if (!rows.isEmpty()) {
                sections.add(new Section(strings.get("piko_newx_profile_info_section_media_urls"), rows));
            }
        }

        return new DialogModel(statsTitle, statTiles, sections, null);
    }

    private static DialogModel buildAllSectionsHiddenFallback(ProfileSnapshot snapshot, StringLookup strings) {
        List<Row> rows = new ArrayList<>(2);
        if (snapshot.userId != null) {
            String label = strings.get("piko_newx_profile_info_label_user_id");
            rows.add(Row.copyableLtr(label, snapshot.userId, snapshot.userId, label));
        }
        if (snapshot.screenName != null) {
            String label = strings.get("piko_newx_profile_info_label_handle");
            String handle = "@" + snapshot.screenName;
            rows.add(Row.copyableLtr(label, handle, handle, label));
        }
        List<Section> sections = new ArrayList<>(1);
        if (!rows.isEmpty()) {
            sections.add(new Section(strings.get("piko_newx_profile_info_section_account"), rows));
        }
        String hint = strings.get("piko_newx_profile_info_all_sections_hidden_hint");
        return new DialogModel(null, Collections.emptyList(), sections, hint);
    }

    private static List<StatTile> buildStatTiles(
            ProfileSnapshot snapshot,
            RestProfileData rest,
            boolean isLoadingExtra,
            boolean fetchEnabled,
            Locale locale,
            StringLookup strings
    ) {
        NumberFormat numberFormat = NumberFormat.getIntegerInstance(locale);
        List<StatTile> tiles = new ArrayList<>(6);

        Long following = snapshot.hasRelationshipCounts ? snapshot.followingCount : rest.followingCount;
        Long followers = snapshot.hasRelationshipCounts ? snapshot.followersCount : rest.followersCount;
        Long posts = snapshot.postsCount != null ? snapshot.postsCount : rest.postsCount;

        if (following != null) {
            tiles.add(new StatTile(
                    strings.get("piko_newx_profile_info_label_following"),
                    numberFormat.format(following),
                    false
            ));
        }
        if (followers != null) {
            tiles.add(new StatTile(
                    strings.get("piko_newx_profile_info_label_followers"),
                    numberFormat.format(followers),
                    false
            ));
        }
        if (posts != null) {
            tiles.add(new StatTile(
                    strings.get("piko_newx_profile_info_label_posts"),
                    numberFormat.format(posts),
                    false
            ));
        }

        tiles.add(buildAsyncStatTile(
                strings.get("piko_newx_profile_info_label_media"),
                rest.mediaCount,
                isLoadingExtra && fetchEnabled,
                snapshot.isProtected,
                !fetchEnabled && rest.mediaCount == null,
                locale,
                strings
        ));
        tiles.add(buildAsyncStatTile(
                strings.get("piko_newx_profile_info_label_likes"),
                rest.likesCount,
                isLoadingExtra && fetchEnabled,
                snapshot.isProtected,
                !fetchEnabled && rest.likesCount == null,
                locale,
                strings
        ));
        if (rest.listedCount != null) {
            tiles.add(new StatTile(
                    strings.get("piko_newx_profile_info_label_listed"),
                    numberFormat.format(rest.listedCount),
                    false
            ));
        }
        return tiles;
    }

    private static StatTile buildAsyncStatTile(
            String label,
            Long value,
            boolean isLoading,
            boolean isProtected,
            boolean fetchDisabled,
            Locale locale,
            StringLookup strings
    ) {
        String formatted = formatStatValue(value, isLoading, isProtected, fetchDisabled, locale, strings);
        return new StatTile(label, formatted, value == null);
    }

    static String formatStatValue(
            Long value,
            boolean isLoading,
            boolean isProtected,
            boolean fetchDisabled,
            Locale locale,
            StringLookup strings
    ) {
        if (value != null) {
            return NumberFormat.getIntegerInstance(locale).format(value);
        }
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
        if (snapshot.userId != null) {
            String label = strings.get("piko_newx_profile_info_label_user_id");
            rows.add(Row.copyableLtr(label, snapshot.userId, snapshot.userId, label));
        }
        if (snapshot.screenName != null) {
            String label = strings.get("piko_newx_profile_info_label_handle");
            String handle = "@" + snapshot.screenName;
            rows.add(Row.copyableLtr(label, handle, handle, label));
        }
        if (snapshot.name != null) {
            rows.add(Row.plain(strings.get("piko_newx_profile_info_label_display_name"), snapshot.name));
        }

        String rawCreated = snapshot.createdAtIso != null ? snapshot.createdAtIso : rest.createdAtRaw;
        if (rawCreated != null) {
            String formattedCreated = formatCreatedAt(rawCreated, zoneId, locale);
            if (formattedCreated != null) {
                rows.add(Row.plain(strings.get("piko_newx_profile_info_label_created"), formattedCreated));
            }
            Instant createdInstant = parseTimestamp(rawCreated);
            if (createdInstant != null) {
                String age = formatPreciseAccountAge(createdInstant, now, zoneId, locale, strings);
                if (age != null) {
                    rows.add(Row.plain(strings.get("piko_newx_profile_info_label_account_age"), age));
                }
            }
        }

        String verification = formatVerifiedType(snapshot.verifiedType, strings);
        if (verification != null) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_verification"), verification));
        }

        rows.add(Row.compact(
                strings.get("piko_newx_profile_info_label_protected"),
                formatYesNo(snapshot.isProtected, strings)
        ));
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
            rows.add(Row.plain(
                    strings.get("piko_newx_profile_info_label_about_status"),
                    strings.get("piko_newx_profile_info_loading")
            ));
            return rows;
        }
        if (!about.hasAnyUsefulData()) {
            rows.add(Row.plain(
                    strings.get("piko_newx_profile_info_label_about_status"),
                    strings.get("piko_newx_profile_info_unavailable")
            ));
            return rows;
        }

        String yes = strings.get("piko_newx_profile_info_yes");
        String inaccurateNote = strings.get("piko_newx_profile_info_about_inaccurate_note");

        if (about.accountBasedIn != null) {
            String value = Boolean.FALSE.equals(about.locationAccurate)
                    ? formatString(locale, strings.get("piko_newx_profile_info_date_with_detail"), about.accountBasedIn, inaccurateNote)
                    : about.accountBasedIn;
            rows.add(Row.plain(strings.get("piko_newx_profile_info_label_about_based_in"), value));
        }

        if (about.createdCountry != null
                && (about.accountBasedIn == null || !about.createdCountry.equalsIgnoreCase(about.accountBasedIn))) {
            String value = Boolean.FALSE.equals(about.createdCountryAccurate)
                    ? formatString(locale, strings.get("piko_newx_profile_info_date_with_detail"), about.createdCountry, inaccurateNote)
                    : about.createdCountry;
            rows.add(Row.plain(strings.get("piko_newx_profile_info_label_about_created_in"), value));
        }

        if (about.source != null) {
            rows.add(Row.plain(strings.get("piko_newx_profile_info_label_about_source"), about.source));
        }

        if (about.verifiedSinceMs != null) {
            Instant verifiedInstant = Instant.ofEpochMilli(about.verifiedSinceMs);
            String formattedDate = formatMediumDate(verifiedInstant, zoneId, locale);
            String duration = formatPreciseAccountAge(verifiedInstant, now, zoneId, locale, strings);
            String value = duration != null
                    ? formatString(locale, strings.get("piko_newx_profile_info_date_with_detail"), formattedDate, duration)
                    : formattedDate;
            rows.add(Row.plain(strings.get("piko_newx_profile_info_label_about_verified_since"), value));
        } else if (about.overrideVerifiedYear != null && about.overrideVerifiedYear > 0) {
            rows.add(Row.plain(
                    strings.get("piko_newx_profile_info_label_about_verified_since"),
                    String.valueOf(about.overrideVerifiedYear)
            ));
        }

        if (about.usernameChangesCount != null) {
            String countText = integerFormat.format(about.usernameChangesCount);
            if (about.usernameLastChangedMs != null) {
                String lastDate = formatMediumDate(Instant.ofEpochMilli(about.usernameLastChangedMs), zoneId, locale);
                String lastChanged = formatString(
                        locale,
                        strings.get("piko_newx_profile_info_about_last_changed"),
                        lastDate
                );
                String combined = formatString(
                        locale,
                        strings.get("piko_newx_profile_info_date_with_detail"),
                        countText,
                        lastChanged
                );
                rows.add(Row.plain(strings.get("piko_newx_profile_info_label_about_username_changes"), combined));
            } else {
                rows.add(Row.compact(strings.get("piko_newx_profile_info_label_about_username_changes"), countText));
            }
        }

        String affiliateUrl = normalizeHttpsUrl(about.affiliateUrl);
        if (about.affiliateUsername != null || affiliateUrl != null) {
            String label = strings.get("piko_newx_profile_info_label_about_affiliated_with");
            String handleDisplay = null;
            if (about.affiliateUsername != null) {
                handleDisplay = about.affiliateUsername.startsWith("@")
                        ? about.affiliateUsername
                        : "@" + about.affiliateUsername;
            }
            String displayValue = handleDisplay != null ? handleDisplay : affiliateUrl;
            String copyValue = affiliateUrl != null ? affiliateUrl : handleDisplay;
            rows.add(Row.copyableLtr(label, displayValue, copyValue, label));
        }

        if (Boolean.TRUE.equals(about.isIdentityVerified)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_about_identity_verified"), yes));
        }

        if (Boolean.TRUE.equals(about.suspended)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_about_suspended"), yes));
        }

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
        if (following != null) {
            rows.add(Row.compact(
                    strings.get("piko_newx_profile_info_label_rel_following"),
                    formatYesNo(following, strings)
            ));
        }
        if (snapshot.followingMe != null) {
            rows.add(Row.compact(
                    strings.get("piko_newx_profile_info_label_rel_follows_you"),
                    formatYesNo(snapshot.followingMe, strings)
            ));
        }
        if (snapshot.canDm != null) {
            rows.add(Row.compact(
                    strings.get("piko_newx_profile_info_label_rel_can_dm"),
                    formatYesNo(snapshot.canDm, strings)
            ));
        }
        if (snapshot.canMediaTag != null) {
            rows.add(Row.compact(
                    strings.get("piko_newx_profile_info_label_rel_can_media_tag"),
                    formatYesNo(snapshot.canMediaTag, strings)
            ));
        }

        // Notable / non-default relationship flags only
        boolean isBlockedBy = Boolean.TRUE.equals(snapshot.blockingMe) || Boolean.TRUE.equals(rest.blockedBy);
        if (isBlockedBy) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_blocked_by"), yes));
        }
        boolean isBlocking = Boolean.TRUE.equals(snapshot.blockedByMe) || Boolean.TRUE.equals(rest.blocking);
        if (isBlocking) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_blocking"), yes));
        }
        boolean isMuting = Boolean.TRUE.equals(snapshot.mutedByMe) || Boolean.TRUE.equals(rest.muting);
        if (isMuting) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_muting"), yes));
        }
        if (Boolean.TRUE.equals(snapshot.mutingMe)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_muted_by"), yes));
        }
        boolean retweetsMuted = Boolean.TRUE.equals(following)
                && (Boolean.FALSE.equals(snapshot.wantRetweets) || Boolean.FALSE.equals(rest.wantRetweets));
        if (retweetsMuted) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_retweets_muted"), yes));
        }
        boolean followRequestSent = Boolean.TRUE.equals(snapshot.followRequestPending)
                || Boolean.TRUE.equals(rest.followRequestSent);
        if (followRequestSent) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_follow_request_sent"), yes));
        }

        String formattedNotifications = formatPostNotificationType(snapshot.postNotificationType, strings);
        if (formattedNotifications != null) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_notifications"), formattedNotifications));
        } else if (Boolean.TRUE.equals(rest.notifications)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_notifications"), yes));
        }

        if (Boolean.TRUE.equals(snapshot.dmBlockingMe)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_dm_blocked_by"), yes));
        }
        if (Boolean.TRUE.equals(snapshot.dmBlockedByMe)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_dm_blocking"), yes));
        }
        if (Boolean.TRUE.equals(snapshot.superFollowedByMe)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_subscribed"), yes));
        }
        if (Boolean.TRUE.equals(snapshot.superFollowingMe)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_subscriber"), yes));
        }
        if (Boolean.TRUE.equals(snapshot.superFollowEligible)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_subscriptions_eligible"), yes));
        }
        if (Boolean.TRUE.equals(snapshot.liveFollowedByMe)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_rel_live_followed"), yes));
        }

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
            String formattedLastActivity = formatLastActivity(rest.lastActivityRaw, zoneId, locale, now, strings);
            if (formattedLastActivity != null) {
                rows.add(Row.plain(strings.get("piko_newx_profile_info_label_last_activity"), formattedLastActivity));
            }
        } else if (isLoadingExtra && fetchEnabled) {
            rows.add(Row.plain(
                    strings.get("piko_newx_profile_info_label_last_activity"),
                    strings.get("piko_newx_profile_info_loading")
            ));
        }

        Long posts = snapshot.postsCount != null ? snapshot.postsCount : rest.postsCount;
        String rawCreated = snapshot.createdAtIso != null ? snapshot.createdAtIso : rest.createdAtRaw;
        String avgPosts = formatAvgPostsPerDay(posts, rawCreated, now, locale, strings);
        if (avgPosts != null) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_avg_posts_per_day"), avgPosts));
        }

        Long following = snapshot.hasRelationshipCounts ? snapshot.followingCount : rest.followingCount;
        Long followers = snapshot.hasRelationshipCounts ? snapshot.followersCount : rest.followersCount;
        String followRatio = formatFollowRatio(followers, following, locale, strings);
        if (followRatio != null) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_follow_ratio"), followRatio));
        }

        return rows;
    }

    private static List<Row> buildAdditionalCountsRows(
            ProfileSnapshot snapshot,
            NumberFormat integerFormat,
            Locale locale,
            StringLookup strings
    ) {
        List<Row> rows = new ArrayList<>();

        int pinnedSize = snapshot.pinnedPostIds.size();
        for (int i = 0; i < pinnedSize; i++) {
            String postId = snapshot.pinnedPostIds.get(i);
            String label = pinnedSize == 1
                    ? strings.get("piko_newx_profile_info_label_pinned_post")
                    : formatString(locale, strings.get("piko_newx_profile_info_label_pinned_post_numbered"), i + 1);
            rows.add(Row.copyableLtr(label, postId, PINNED_POST_URL_PREFIX + postId, label));
        }

        if (snapshot.hasHighlightsInfo && (snapshot.canHighlight || snapshot.highlightedPostsCount > 0)) {
            String value;
            if (snapshot.highlightedPostsCount > 0 && snapshot.canHighlight) {
                value = formatString(
                        locale,
                        strings.get("piko_newx_profile_info_highlights_count_enabled"),
                        integerFormat.format(snapshot.highlightedPostsCount)
                );
            } else if (snapshot.highlightedPostsCount > 0) {
                value = integerFormat.format(snapshot.highlightedPostsCount);
            } else {
                value = strings.get("piko_newx_profile_info_highlights_enabled");
            }
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_highlights"), value));
        }

        if (snapshot.publishedArticleCount != null && snapshot.publishedArticleCount > 0) {
            rows.add(Row.compact(
                    strings.get("piko_newx_profile_info_label_published_articles"),
                    integerFormat.format(snapshot.publishedArticleCount)
            ));
        }

        if (snapshot.hasRelationshipCounts) {
            if (snapshot.subscriptionsCount != null && snapshot.subscriptionsCount > 0) {
                rows.add(Row.compact(
                        strings.get("piko_newx_profile_info_label_creator_subscriptions"),
                        integerFormat.format(snapshot.subscriptionsCount)
                ));
            }
            if (snapshot.superFollowersCount != null && snapshot.superFollowersCount > 0) {
                rows.add(Row.compact(
                        strings.get("piko_newx_profile_info_label_subscribers"),
                        integerFormat.format(snapshot.superFollowersCount)
                ));
            }
        }

        if (snapshot.affiliateCount != null && snapshot.affiliateCount > 0) {
            rows.add(Row.compact(
                    strings.get("piko_newx_profile_info_label_affiliates"),
                    integerFormat.format(snapshot.affiliateCount)
            ));
        }

        return rows;
    }

    private static List<Row> buildDetailsRows(
            ProfileSnapshot snapshot,
            Locale locale,
            StringLookup strings
    ) {
        List<Row> rows = new ArrayList<>();
        String yes = strings.get("piko_newx_profile_info_yes");

        if (snapshot.location != null) {
            rows.add(Row.plain(strings.get("piko_newx_profile_info_label_location"), snapshot.location));
        }
        if (snapshot.website != null) {
            String label = strings.get("piko_newx_profile_info_label_website");
            rows.add(Row.copyableLtr(label, snapshot.website, snapshot.website, label));
        }
        if (snapshot.bioLanguage != null) {
            rows.add(Row.compact(
                    strings.get("piko_newx_profile_info_label_bio_language"),
                    formatLanguage(snapshot.bioLanguage, locale, strings)
            ));
        }
        String birthdate = formatBirthdate(snapshot.birthdateRaw, locale);
        if (birthdate != null) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_birthdate"), birthdate));
        }

        String professional = formatProfessional(snapshot.professionalType, snapshot.professionalCategory, locale, strings);
        if (professional != null) {
            rows.add(Row.plain(strings.get("piko_newx_profile_info_label_professional"), professional));
        }

        if ("AutomatedLabel".equals(snapshot.userLabelType)) {
            String value = snapshot.userLabelDescription != null ? snapshot.userLabelDescription : yes;
            rows.add(Row.plain(strings.get("piko_newx_profile_info_label_automated_label"), value));
        } else if (snapshot.userLabelDescription != null) {
            rows.add(Row.plain(
                    strings.get("piko_newx_profile_info_label_account_label"),
                    snapshot.userLabelDescription
            ));
        }

        String parody = formatParodyLabel(snapshot.parodyLabel, strings);
        if (parody != null) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_account_type"), parody));
        }

        if (Boolean.TRUE.equals(snapshot.canPay)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_can_pay"), yes));
        }
        if (snapshot.canReceiveGift) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_can_receive_gifts"), yes));
        }

        return rows;
    }

    private static List<Row> buildSignalsRows(
            ProfileSnapshot snapshot,
            RestProfileData rest,
            StringLookup strings
    ) {
        List<Row> rows = new ArrayList<>();
        String yes = strings.get("piko_newx_profile_info_yes");

        String interstitial = snapshot.interstitialType != null
                ? snapshot.interstitialType
                : rest.profileInterstitialType;
        if (interstitial != null && !"none".equalsIgnoreCase(interstitial)) {
            rows.add(Row.plain(strings.get("piko_newx_profile_info_label_interstitial"), interstitial));
        }

        if (!rest.withheldInCountries.isEmpty()) {
            rows.add(Row.plain(
                    strings.get("piko_newx_profile_info_label_withheld_countries"),
                    NewXUtils.joinValues(rest.withheldInCountries, ", ")
            ));
        }

        if (Boolean.TRUE.equals(rest.possiblySensitive)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_sensitive_media"), yes));
        }

        if (snapshot.isWithheld) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_withheld_policy"), yes));
        }

        if (Boolean.TRUE.equals(rest.defaultProfile)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_default_profile"), yes));
        }

        if (Boolean.TRUE.equals(rest.defaultProfileImage)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_default_avatar"), yes));
        }

        if (rest.translatorType != null && !"none".equalsIgnoreCase(rest.translatorType)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_translator_type"), rest.translatorType));
        }

        if (rest.advertiserAccountType != null && !"none".equalsIgnoreCase(rest.advertiserAccountType)) {
            rows.add(Row.compact(strings.get("piko_newx_profile_info_label_advertiser_type"), rest.advertiserAccountType));
        }

        return rows;
    }

    private static List<Row> buildMediaUrlRows(
            ProfileSnapshot snapshot,
            RestProfileData rest,
            StringLookup strings
    ) {
        List<Row> rows = new ArrayList<>(2);
        String rawAvatar = snapshot.profileImageUrl != null
                ? snapshot.profileImageUrl
                : rest.profileImageUrlHttps;
        String highResAvatar = upgradeProfileImageUrl(rawAvatar);
        if (highResAvatar != null) {
            String label = strings.get("piko_newx_profile_info_label_avatar_url");
            rows.add(Row.copyableLtr(label, highResAvatar, highResAvatar, label));
        }

        String rawBanner = snapshot.profileBannerUrl != null
                ? snapshot.profileBannerUrl
                : rest.profileBannerUrl;
        String bannerUrl = normalizeHttpsUrl(rawBanner);
        if (bannerUrl != null) {
            String label = strings.get("piko_newx_profile_info_label_banner_url");
            rows.add(Row.copyableLtr(label, bannerUrl, bannerUrl, label));
        }
        return rows;
    }

    static String buildCopySummaryText(DialogModel model) {
        if (model == null) return "";
        StringBuilder sb = new StringBuilder();
        if (!model.statTiles.isEmpty()) {
            if (model.statsSectionTitle != null) {
                sb.append(model.statsSectionTitle).append('\n');
            }
            for (int i = 0; i < model.statTiles.size(); i++) {
                StatTile tile = model.statTiles.get(i);
                sb.append(tile.label).append(": ").append(tile.value).append('\n');
            }
        }
        for (int sIdx = 0; sIdx < model.sections.size(); sIdx++) {
            Section section = model.sections.get(sIdx);
            if (section.rows.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(section.title).append('\n');
            for (int rIdx = 0; rIdx < section.rows.size(); rIdx++) {
                Row row = section.rows.get(rIdx);
                sb.append(row.label).append(": ").append(row.value).append('\n');
            }
        }
        return sb.toString().trim();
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
        ZonedDateTime local = instant.atZone(zoneId);
        DateTimeFormatter formatter = DateTimeFormatter
                .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.LONG)
                .withLocale(locale);
        return formatter.format(local);
    }

    private static String formatMediumDate(Instant instant, ZoneId zoneId, Locale locale) {
        ZonedDateTime local = instant.atZone(zoneId);
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(local);
    }

    /**
     * Formats exact calendar duration between {@code startInstant} and {@code now} down to
     * years, months, days, and hours (e.g. {@code 15y 7m 25d 23h}), omitting zero units.
     * Falls back to minutes (e.g. {@code 35 min}) or {@code < 1h} when under one hour.
     */
    static String formatPreciseAccountAge(
            Instant startInstant,
            Instant now,
            ZoneId zoneId,
            Locale locale,
            StringLookup strings
    ) {
        if (startInstant == null || now == null) return null;
        if (startInstant.isAfter(now)) {
            return strings.get("piko_newx_profile_info_age_under_hour");
        }

        ZonedDateTime start = startInstant.atZone(zoneId);
        ZonedDateTime end = now.atZone(zoneId);
        if (start.isAfter(end)) {
            return strings.get("piko_newx_profile_info_age_under_hour");
        }

        long years = Math.max(0L, ChronoUnit.YEARS.between(start, end));
        ZonedDateTime cursor = start.plusYears(years);
        while (cursor.isAfter(end) && years > 0L) {
            years--;
            cursor = start.plusYears(years);
        }

        long months = Math.max(0L, ChronoUnit.MONTHS.between(cursor, end));
        ZonedDateTime afterMonths = cursor.plusMonths(months);
        while (afterMonths.isAfter(end) && months > 0L) {
            months--;
            afterMonths = cursor.plusMonths(months);
        }
        cursor = afterMonths;

        long days = Math.max(0L, ChronoUnit.DAYS.between(cursor, end));
        ZonedDateTime afterDays = cursor.plusDays(days);
        while (afterDays.isAfter(end) && days > 0L) {
            days--;
            afterDays = cursor.plusDays(days);
        }
        cursor = afterDays;

        long hours = Math.max(0L, ChronoUnit.HOURS.between(cursor, end));

        List<String> parts = new ArrayList<>(4);
        if (years > 0L) {
            parts.add(formatString(locale, strings.get("piko_newx_profile_info_age_unit_years"), years));
        }
        if (months > 0L) {
            parts.add(formatString(locale, strings.get("piko_newx_profile_info_age_unit_months"), months));
        }
        if (days > 0L) {
            parts.add(formatString(locale, strings.get("piko_newx_profile_info_age_unit_days"), days));
        }
        if (hours > 0L) {
            parts.add(formatString(locale, strings.get("piko_newx_profile_info_age_unit_hours"), hours));
        }

        if (!parts.isEmpty()) {
            return NewXUtils.joinValues(parts, " ");
        }

        long minutes = ChronoUnit.MINUTES.between(start, end);
        if (minutes >= 1L) {
            return formatString(locale, strings.get("piko_newx_profile_info_age_unit_minutes"), minutes);
        }
        return strings.get("piko_newx_profile_info_age_under_hour");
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
        ZonedDateTime local = instant.atZone(zoneId);
        DateTimeFormatter formatter = DateTimeFormatter
                .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale);
        String formattedDate = formatter.format(local);
        String relative = formatRelativeTime(instant, now, locale, strings);
        if (relative == null) return formattedDate;
        return formatString(locale, strings.get("piko_newx_profile_info_date_with_detail"), formattedDate, relative);
    }

    static String formatRelativeTime(
            Instant timestamp,
            Instant now,
            Locale locale,
            StringLookup strings
    ) {
        if (timestamp == null || now == null) return null;
        long seconds = ChronoUnit.SECONDS.between(timestamp, now);
        if (seconds < 60L) {
            return strings.get("piko_newx_profile_info_rel_just_now");
        }
        long minutes = seconds / 60L;
        if (minutes < 60L) {
            return formatString(locale, strings.get("piko_newx_profile_info_rel_minutes_ago"), minutes);
        }
        long hours = minutes / 60L;
        if (hours < 24L) {
            return formatString(locale, strings.get("piko_newx_profile_info_rel_hours_ago"), hours);
        }
        long days = hours / 24L;
        if (days < 30L) {
            return formatString(locale, strings.get("piko_newx_profile_info_rel_days_ago"), days);
        }
        if (days < 365L) {
            long months = Math.max(1L, days / 30L);
            return formatString(locale, strings.get("piko_newx_profile_info_rel_months_ago"), months);
        }
        long years = Math.max(1L, days / 365L);
        return formatString(locale, strings.get("piko_newx_profile_info_rel_years_ago"), years);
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
        if (ageSeconds < 86_400L) return null; // Skip if age < 1 day
        double ageDays = ageSeconds / 86_400.0;
        double avg = postsCount / ageDays;
        String formattedNumber = formatMetricDecimal(avg, locale);
        return formatString(locale, strings.get("piko_newx_profile_info_posts_per_day_value"), formattedNumber);
    }

    static String formatFollowRatio(
            Long followersCount,
            Long followingCount,
            Locale locale,
            StringLookup strings
    ) {
        if (followersCount == null || followingCount == null || followingCount <= 0L) return null;
        double ratio = followersCount / (double) followingCount;
        String formattedNumber = formatMetricDecimal(ratio, locale);
        return formatString(locale, strings.get("piko_newx_profile_info_follow_ratio_value"), formattedNumber);
    }

    private static String formatMetricDecimal(double value, Locale locale) {
        NumberFormat format = NumberFormat.getNumberInstance(locale);
        format.setGroupingUsed(true);
        format.setRoundingMode(RoundingMode.HALF_UP);
        if (value > 0.0 && value < 0.1) {
            format.setMinimumFractionDigits(2);
            format.setMaximumFractionDigits(2);
        } else {
            format.setMinimumFractionDigits(1);
            format.setMaximumFractionDigits(1);
        }
        return format.format(Double.isFinite(value) ? BigDecimal.valueOf(value) : value);
    }

    static String formatBirthdate(String raw, Locale locale) {
        if (raw == null || raw.isEmpty()) return null;
        Matcher yearMatcher = YEAR_PATTERN.matcher(raw);
        Matcher dayMatcher = DAY_PATTERN.matcher(raw);
        Matcher monthMatcher = MONTH_PATTERN.matcher(raw);

        Integer year = yearMatcher.find() ? parsePositiveInt(yearMatcher.group(1)) : null;
        Integer day = dayMatcher.find() ? parsePositiveInt(dayMatcher.group(1)) : null;
        Month month = monthMatcher.find() ? parseMonth(monthMatcher.group(1)) : null;

        try {
            if (year != null && month != null && day != null) {
                LocalDate date = LocalDate.of(year, month, day);
                return DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(date);
            }
            if (month != null && day != null) {
                MonthDay monthDay = MonthDay.of(month, day);
                return DateTimeFormatter.ofPattern("MMMM d", locale).format(monthDay);
            }
            if (year != null) {
                return String.valueOf(year);
            }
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

    private static String formatProfessional(
            String type,
            String category,
            Locale locale,
            StringLookup strings
    ) {
        if (type != null && category != null) {
            return formatString(locale, strings.get("piko_newx_profile_info_date_with_detail"), type, category);
        }
        return category != null ? category : type;
    }

    private static String formatLanguage(String tag, Locale locale, StringLookup strings) {
        String display = Locale.forLanguageTag(tag).getDisplayLanguage(locale);
        if (display == null || display.isEmpty() || display.equalsIgnoreCase(tag)) {
            return tag;
        }
        return formatString(locale, strings.get("piko_newx_profile_info_date_with_detail"), display, tag);
    }

    private static String formatYesNo(boolean value, StringLookup strings) {
        return value
                ? strings.get("piko_newx_profile_info_yes")
                : strings.get("piko_newx_profile_info_no");
    }

    static String formatString(Locale locale, String template, Object... args) {
        try {
            return String.format(locale, template, args);
        } catch (RuntimeException ignored) {
            return template;
        }
    }

    static String nonBlank(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static Long parseEpochMillis(String raw) {
        String clean = nonBlank(raw);
        if (clean == null) return null;
        try {
            long value = Long.parseLong(clean);
            return value > 0L ? value : null;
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
        long value = obj.optLong(key, -1L);
        return value >= 0L ? value : null;
    }

    private static String optNonBlankString(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) return null;
        Object raw = obj.opt(key);
        if (raw instanceof String str) {
            return nonBlank(str);
        }
        return null;
    }

    private static Boolean optNullableBoolean(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) return null;
        Object raw = obj.opt(key);
        if (raw instanceof Boolean boolVal) {
            return boolVal;
        }
        return null;
    }

    private static List<String> optNonBlankStringList(JSONObject obj, String key) {
        JSONArray array = obj.optJSONArray(key);
        if (array == null || array.length() == 0) return Collections.emptyList();
        List<String> values = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            if (!array.isNull(i)) {
                String val = nonBlank(array.optString(i, null));
                if (val != null) values.add(val);
            }
        }
        return values.isEmpty() ? Collections.emptyList() : values;
    }

    // -------------------------------------------------------------------------
    // Data Classes
    // -------------------------------------------------------------------------

    static final class VisibilityPrefs {
        final boolean fetchExtraStats;
        final boolean showAboutAccount;
        final boolean showStats;
        final boolean showAccount;
        final boolean showRelationship;
        final boolean showActivity;
        final boolean showAdditionalCounts;
        final boolean showDetails;
        final boolean showSignals;
        final boolean showMediaUrls;

        VisibilityPrefs(
                boolean fetchExtraStats,
                boolean showAboutAccount,
                boolean showStats,
                boolean showAccount,
                boolean showRelationship,
                boolean showActivity,
                boolean showAdditionalCounts,
                boolean showDetails,
                boolean showSignals,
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

        boolean isSignalsEffectivelyEnabled() {
            return fetchExtraStats && showSignals;
        }

        boolean needsNetworkFetch() {
            return fetchExtraStats && (showStats || showActivity || showSignals || showMediaUrls);
        }

        boolean needsGraphQlMediaFallback() {
            return fetchExtraStats && showStats;
        }

        boolean needsAboutAccountFetch() {
            return showAboutAccount;
        }

        boolean hasAnySectionEnabled() {
            return showStats
                    || showAccount
                    || showAboutAccount
                    || showRelationship
                    || showActivity
                    || showAdditionalCounts
                    || showDetails
                    || isSignalsEffectivelyEnabled()
                    || showMediaUrls;
        }
    }

    static final class StatTile {
        final String label;
        final String value;
        final boolean isStatus;

        StatTile(String label, String value, boolean isStatus) {
            this.label = label;
            this.value = value;
            this.isStatus = isStatus;
        }
    }

    static final class Row {
        final String label;
        final String value;
        final String copyValue;
        final String copyToastLabel;
        final boolean forceLtr;
        final boolean compact;

        private Row(
                String label,
                String value,
                String copyValue,
                String copyToastLabel,
                boolean forceLtr,
                boolean compact
        ) {
            this.label = label;
            this.value = value;
            this.copyValue = copyValue;
            this.copyToastLabel = copyToastLabel;
            this.forceLtr = forceLtr;
            this.compact = compact;
        }

        static Row plain(String label, String value) {
            return new Row(label, value, null, null, false, false);
        }

        static Row compact(String label, String value) {
            return new Row(label, value, null, null, false, true);
        }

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
        final String statsSectionTitle;
        final List<StatTile> statTiles;
        final List<Section> sections;
        final String allSectionsHiddenHint;

        DialogModel(
                String statsSectionTitle,
                List<StatTile> statTiles,
                List<Section> sections,
                String allSectionsHiddenHint
        ) {
            this.statsSectionTitle = statsSectionTitle;
            this.statTiles = statTiles;
            this.sections = sections;
            this.allSectionsHiddenHint = allSectionsHiddenHint;
        }
    }

    static final class AboutAccountData {
        static final AboutAccountData EMPTY = new AboutAccountData();

        String accountBasedIn;
        Boolean locationAccurate;
        String createdCountry;
        Boolean createdCountryAccurate;
        String source;
        Long verifiedSinceMs;
        Integer overrideVerifiedYear;
        Integer usernameChangesCount;
        Long usernameLastChangedMs;
        Boolean isIdentityVerified;
        String affiliateUsername;
        String affiliateUrl;
        Boolean suspended;

        boolean hasAnyUsefulData() {
            return accountBasedIn != null
                    || createdCountry != null
                    || source != null
                    || verifiedSinceMs != null
                    || (overrideVerifiedYear != null && overrideVerifiedYear > 0)
                    || usernameChangesCount != null
                    || Boolean.TRUE.equals(isIdentityVerified)
                    || affiliateUsername != null
                    || affiliateUrl != null
                    || Boolean.TRUE.equals(suspended);
        }
    }

    static final class RestProfileData {
        static final RestProfileData EMPTY = new RestProfileData();

        Long followingCount;
        Long followersCount;
        Long postsCount;
        Long mediaCount;
        Long likesCount;
        Long listedCount;
        String createdAtRaw;
        String lastActivityRaw;
        Boolean possiblySensitive;
        String profileInterstitialType;
        List<String> withheldInCountries = Collections.emptyList();
        Boolean defaultProfile;
        Boolean defaultProfileImage;
        String translatorType;
        String advertiserAccountType;
        Boolean following;
        Boolean blockedBy;
        Boolean blocking;
        Boolean muting;
        Boolean wantRetweets;
        Boolean followRequestSent;
        Boolean notifications;
        String profileImageUrlHttps;
        String profileBannerUrl;

        boolean hasAnyUsefulData() {
            return followingCount != null
                    || followersCount != null
                    || postsCount != null
                    || mediaCount != null
                    || likesCount != null
                    || listedCount != null
                    || createdAtRaw != null
                    || lastActivityRaw != null
                    || possiblySensitive != null
                    || profileInterstitialType != null
                    || !withheldInCountries.isEmpty()
                    || defaultProfile != null
                    || defaultProfileImage != null
                    || translatorType != null
                    || advertiserAccountType != null
                    || following != null
                    || blockedBy != null
                    || blocking != null
                    || muting != null
                    || wantRetweets != null
                    || followRequestSent != null
                    || notifications != null
                    || profileImageUrlHttps != null
                    || profileBannerUrl != null;
        }

        boolean hasMediaAndLikes() {
            return mediaCount != null && likesCount != null;
        }

        RestProfileData copy() {
            RestProfileData c = new RestProfileData();
            c.followingCount = followingCount;
            c.followersCount = followersCount;
            c.postsCount = postsCount;
            c.mediaCount = mediaCount;
            c.likesCount = likesCount;
            c.listedCount = listedCount;
            c.createdAtRaw = createdAtRaw;
            c.lastActivityRaw = lastActivityRaw;
            c.possiblySensitive = possiblySensitive;
            c.profileInterstitialType = profileInterstitialType;
            c.withheldInCountries = withheldInCountries;
            c.defaultProfile = defaultProfile;
            c.defaultProfileImage = defaultProfileImage;
            c.translatorType = translatorType;
            c.advertiserAccountType = advertiserAccountType;
            c.following = following;
            c.blockedBy = blockedBy;
            c.blocking = blocking;
            c.muting = muting;
            c.wantRetweets = wantRetweets;
            c.followRequestSent = followRequestSent;
            c.notifications = notifications;
            c.profileImageUrlHttps = profileImageUrlHttps;
            c.profileBannerUrl = profileBannerUrl;
            return c;
        }
    }

    static final class ProfileSnapshot {
        String userId;
        String screenName;
        String name;
        String verifiedType;
        String userLabelType;
        String userLabelDescription;
        String profileImageUrl;
        String profileBannerUrl;
        boolean isProtected;
        String createdAtIso;
        String birthdateRaw;
        String location;
        String bioLanguage;
        String website;
        String professionalType;
        String professionalCategory;
        boolean hasRelationshipCounts;
        long followingCount;
        long followersCount;
        Long superFollowersCount;
        Long subscriptionsCount;
        Long affiliateCount;
        Long postsCount;
        Long publishedArticleCount;
        boolean hasHighlightsInfo;
        boolean canHighlight;
        int highlightedPostsCount;
        List<String> pinnedPostIds = Collections.emptyList();
        String interstitialType;
        boolean canReceiveGift;
        boolean isWithheld;
        Boolean canPay;
        String parodyLabel;
        boolean hasFriendship;
        Boolean followedByMe;
        Boolean followingMe;
        Boolean blockedByMe;
        Boolean blockingMe;
        Boolean mutedByMe;
        Boolean mutingMe;
        Boolean canDm;
        Boolean canMediaTag;
        Boolean wantRetweets;
        Boolean followRequestPending;
        String postNotificationType;
        Boolean dmBlockingMe;
        Boolean dmBlockedByMe;
        Boolean superFollowingMe;
        Boolean superFollowedByMe;
        Boolean superFollowEligible;
        Boolean liveFollowedByMe;

        boolean hasAnyFriendshipField() {
            return followedByMe != null
                    || followingMe != null
                    || blockedByMe != null
                    || blockingMe != null
                    || mutedByMe != null
                    || mutingMe != null
                    || canDm != null
                    || canMediaTag != null
                    || wantRetweets != null
                    || followRequestPending != null
                    || postNotificationType != null
                    || dmBlockingMe != null
                    || dmBlockedByMe != null
                    || superFollowingMe != null
                    || superFollowedByMe != null
                    || superFollowEligible != null
                    || liveFollowedByMe != null;
        }
    }
}
