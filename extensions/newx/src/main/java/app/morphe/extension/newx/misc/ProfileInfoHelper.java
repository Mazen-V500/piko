/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.content.Context;
import android.util.Log;

import java.io.Closeable;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import app.morphe.extension.newx.misc.ProfileInfoDialog.DialogHandle;
import app.morphe.extension.newx.misc.ProfileInfoModels.AboutAccountData;
import app.morphe.extension.newx.misc.ProfileInfoModels.DialogModel;
import app.morphe.extension.newx.misc.ProfileInfoModels.ProfileSnapshot;
import app.morphe.extension.newx.misc.ProfileInfoModels.RestProfileData;
import app.morphe.extension.newx.misc.ProfileInfoModels.VisibilityPrefs;
import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.shared.Utils;

/**
 * Runtime entry point, cache, network coordinator, and zero-reflection patch bridge holder for
 * the "NewX: More information on profile" patch.
 *
 * <p>Appends a native "Profile info" entry to the profile overflow menu when enabled, intercepts
 * its click event in the profile header presenter, opens a themed {@link ProfileInfoDialog}
 * immediately with in-memory {@code ProfileUser} data, and retrieves extended profile fields on
 * demand via NewX's own authenticated session:
 * <ol>
 *   <li>Primary (First-party authenticated REST via NewX's live {@code OkHttpClient}):
 *       {@code GET https://api.x.com/1.1/users/show.json?user_id={rest_id}&include_entities=false}
 *       (falling back to {@code https://api.twitter.com/1.1/users/show.json...}) for Media,
 *       Likes, Listed, last activity, account signals, relationship flags, and media URLs on
 *       both public and protected accounts when enabled.</li>
 *   <li>Secondary fallback (First-party authenticated Apollo GraphQL):
 *       {@code UserProfileLiveTimelineEntryIds} for {@code media_count} only if
 *       {@code 1.1/users/show.json} did not return it and Core Stats is enabled.</li>
 *   <li>Opt-in About Account (First-party authenticated Apollo GraphQL, OFF by default):
 *       {@code AboutProfileQuery} executed in parallel ONLY when {@code about_account} is enabled.</li>
 * </ol>
 */
@SuppressWarnings("unused")
public final class ProfileInfoHelper {
    private static final String LOG_TAG = "PikoProfileInfo";

    static final String PRIMARY_API_HOST = "https://api.x.com";
    static final String FALLBACK_API_HOST = "https://api.twitter.com";
    private static final String USERS_SHOW_PATH = "/1.1/users/show.json";
    private static final long NATIVE_GRAPHQL_TIMEOUT_MS = 5_000L;
    private static final int MAX_ERROR_SNIPPET_LENGTH = 160;

    static final int CACHE_MAX_ENTRIES = 100;
    static final long CACHE_TTL_MS = 5L * 60L * 1000L;

    private static final Pattern SECRET_KV_PATTERN = Pattern.compile(
            "(?i)\\b(authorization|cookie|set-cookie|oauth_token|oauth_signature|oauth_consumer_key|"
                    + "oauth_nonce|x-guest-token|x-attest-token|x-attest-signature|kdt)(\\s*[:=]\\s*)[^,\\s;\"'&}]+");
    private static final Pattern SECRET_SCHEME_PATTERN = Pattern.compile(
            "(?i)\\b(bearer|oauth|basic)\\s+[A-Za-z0-9._~+/=-]{8,}");

    private static final ExecutorService STATS_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "PikoProfileInfoStats");
        thread.setDaemon(true);
        return thread;
    });

    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<String, CachedProfileEntry> PROFILE_CACHE =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedProfileEntry> eldest) {
                    return size() > CACHE_MAX_ENTRIES;
                }
            };

    private ProfileInfoHelper() {
    }

    /**
     * Hooked into {@code ProfileHeaderState.Success.<init>} right before storing {@code menuItems}.
     * Returns an immutable copy of {@code menuItems} with the "Profile info" item appended to
     * {@code overflowItems}, or returns {@code menuItems} unchanged if disabled or already present.
     */
    public static Object augmentMenuItems(Object menuItems) {
        if (menuItems == null) return null;
        try {
            if (!ProfileInfoModels.isPatchEnabled()) return menuItems;

            List<?> existing = getOverflowItems(menuItems);
            if (containsProfileInfoItem(existing)) return menuItems;

            String label = ProfileInfoModels.ANDROID_STRINGS.get("piko_newx_profile_info_menu_item");
            Object menuItem = createMenuItem(label);
            if (menuItem == null) return menuItems;

            Object updatedOverflow = appendImmutableItem(existing, menuItem);
            if (updatedOverflow == null) return menuItems;

            Object updatedMenu = copyMenuItemsWithOverflow(menuItems, updatedOverflow);
            return updatedMenu != null ? updatedMenu : menuItems;
        } catch (Throwable throwable) {
            logError("Failed to inject Profile info overflow menu item", throwable);
            return menuItems;
        }
    }

    /**
     * Hooked at the start of {@code ProfileHeaderPresenter}'s event dispatcher.
     * Returns {@code true} when {@code event} is {@link ProfileInfoMenuEvent#INSTANCE} so the
     * host presenter returns early instead of falling through its exhaustive {@code when}.
     */
    public static boolean handleHeaderEvent(Object presenter, Object event) {
        if (event != ProfileInfoMenuEvent.INSTANCE) return false;
        try {
            Object profileUser = extractProfileUserFromPresenter(presenter);
            if (profileUser == null) {
                Log.w(LOG_TAG, "Profile info tapped while header state had no ProfileUser");
                return true;
            }
            Context presenterContext = extractContextFromPresenter(presenter);
            Activity activity = NewXUtils.findUsableActivity(presenterContext);
            if (activity == null) {
                Log.w(LOG_TAG, "No usable Activity available for Profile info dialog ("
                        + NewXUtils.describeTrackedActivities() + ")");
                return true;
            }
            ProfileSnapshot snapshot = captureSnapshot(profileUser);
            VisibilityPrefs prefs = ProfileInfoModels.loadVisibilityPrefs();

            boolean wantRestOrMedia = prefs.needsNetworkFetch();
            boolean wantAbout = prefs.needsAboutAccountFetch();

            Object graphQlClient = null;
            Object callFactory = null;
            Object coroutineContext = null;
            if (wantRestOrMedia || wantAbout) {
                graphQlClient = extractGraphQlClientFromPresenter(presenter);
                if (wantRestOrMedia) {
                    callFactory = extractCallFactoryFromGraphQlClient(graphQlClient);
                    logExtractionDiagnosticsIfNeeded(presenter, graphQlClient, callFactory);
                }
                if (prefs.needsGraphQlMediaFallback() || wantAbout) {
                    coroutineContext = extractCoroutineContextFromPresenter(presenter);
                    if (coroutineContext == null) {
                        coroutineContext = getEmptyCoroutineContext();
                    }
                }
            }

            Object finalCallFactory = callFactory;
            Object finalGraphQlClient = graphQlClient;
            Object finalCoroutineContext = coroutineContext;
            NewXUtils.runOnUiThread(() -> showProfileInfoDialog(
                    activity,
                    snapshot,
                    prefs,
                    finalCallFactory,
                    finalGraphQlClient,
                    finalCoroutineContext
            ));
        } catch (Throwable throwable) {
            logError("Failed to handle Profile info menu click", throwable);
        }
        return true;
    }

    private static boolean containsProfileInfoItem(List<?> items) {
        if (items == null) return false;
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            if (item != null && getMenuItemClickEvent(item) == ProfileInfoMenuEvent.INSTANCE) {
                return true;
            }
        }
        return false;
    }

    private static Object appendImmutableItem(List<?> existing, Object newItem) {
        if (existing != null && isPersistentList(existing)) {
            return addToPersistentList(existing, newItem);
        }
        Object acc = emptyPersistentList();
        if (acc == null) return null;
        if (existing != null) {
            for (int i = 0; i < existing.size(); i++) {
                acc = addToPersistentList(acc, existing.get(i));
                if (acc == null) return null;
            }
        }
        return addToPersistentList(acc, newItem);
    }

    static ProfileSnapshot captureSnapshot(Object profileUser) {
        ProfileSnapshot s = new ProfileSnapshot();

        Object idObj = getUserId(profileUser);
        s.userId = ProfileInfoModels.nonBlank(idObj != null ? idObj.toString() : null);
        s.screenName = ProfileInfoModels.nonBlank(getUserScreenName(profileUser));
        s.name = ProfileInfoModels.nonBlank(getUserName(profileUser));

        Object verifiedObj = getUserVerifiedType(profileUser);
        s.verifiedType = enumNameOrString(verifiedObj);

        Object labelObj = getUserLabel(profileUser);
        if (labelObj != null) {
            s.userLabelType = enumNameOrString(getUserLabelType(labelObj));
            s.userLabelDescription = ProfileInfoModels.nonBlank(getUserLabelDescription(labelObj));
        }

        s.profileImageUrl = ProfileInfoModels.nonBlank(getUserProfileImageUrl(profileUser));
        s.profileBannerUrl = ProfileInfoModels.nonBlank(getUserProfileBannerUrl(profileUser));
        s.isProtected = getUserIsProtected(profileUser);

        Object createdAtObj = getUserCreatedAt(profileUser);
        s.createdAtIso = ProfileInfoModels.nonBlank(createdAtObj != null ? createdAtObj.toString() : null);

        Object birthdateObj = getUserBirthdate(profileUser);
        s.birthdateRaw = ProfileInfoModels.nonBlank(birthdateObj != null ? birthdateObj.toString() : null);

        s.location = ProfileInfoModels.nonBlank(getUserLocation(profileUser));
        s.bioLanguage = ProfileInfoModels.nonBlank(getUserBioLanguage(profileUser));

        Object websiteObj = getUserWebsite(profileUser);
        if (websiteObj != null) {
            String expanded = ProfileInfoModels.nonBlank(getWebsiteExpandedUrl(websiteObj));
            String display = ProfileInfoModels.nonBlank(getWebsiteDisplayUrl(websiteObj));
            s.website = expanded != null ? expanded : display;
        }

        Object professionalObj = getUserProfessional(profileUser);
        if (professionalObj != null) {
            s.professionalType = enumNameOrString(getProfessionalType(professionalObj));
            s.professionalCategory = ProfileInfoModels.nonBlank(getProfessionalCategory(professionalObj));
        }

        Object countsObj = getUserRelationshipCounts(profileUser);
        if (countsObj != null) {
            s.hasRelationshipCounts = true;
            s.followingCount = getCountsFollowing(countsObj);
            s.followersCount = getCountsFollowers(countsObj);
            s.superFollowersCount = asLong(getCountsSuperFollowers(countsObj));
            s.subscriptionsCount = asLong(getCountsSubscriptions(countsObj));
        }

        s.affiliateCount = asLong(getUserAffiliateCount(profileUser));
        s.postsCount = asLong(getUserTweetCounts(profileUser));
        s.publishedArticleCount = asLong(getUserPublishedArticleCount(profileUser));

        Object highlightsObj = getUserHighlightsInfo(profileUser);
        if (highlightsObj != null) {
            Boolean canHighlight = getHighlightsCanHighlight(highlightsObj);
            Integer highlightsCount = getHighlightsCount(highlightsObj);
            if (canHighlight != null || highlightsCount != null) {
                s.hasHighlightsInfo = true;
                s.canHighlight = Boolean.TRUE.equals(canHighlight);
                s.highlightedPostsCount = highlightsCount != null ? highlightsCount : 0;
            }
        }

        Object pinnedObj = getUserPinnedPostIds(profileUser);
        if (pinnedObj instanceof List<?> pinnedList && !pinnedList.isEmpty()) {
            List<String> ids = new ArrayList<>(pinnedList.size());
            for (int i = 0; i < pinnedList.size(); i++) {
                Object entry = pinnedList.get(i);
                if (entry != null) {
                    String text = ProfileInfoModels.nonBlank(entry.toString());
                    if (text != null) ids.add(text);
                }
            }
            s.pinnedPostIds = ids;
        }

        s.interstitialType = ProfileInfoModels.nonBlank(getUserInterstitialType(profileUser));
        s.canReceiveGift = Boolean.TRUE.equals(getUserCanReceiveGift(profileUser));
        s.isWithheld = Boolean.TRUE.equals(getUserIsWithheld(profileUser));

        Object canPayObj = getUserCanPay(profileUser);
        if (canPayObj instanceof Boolean boolVal) {
            s.canPay = boolVal;
        }

        Object parodyObj = getUserParodyLabel(profileUser);
        s.parodyLabel = enumNameOrString(parodyObj);

        Object friendshipObj = getUserFriendship(profileUser);
        if (friendshipObj != null) {
            s.followedByMe = getFriendshipFollowedByMe(friendshipObj);
            s.followingMe = getFriendshipFollowingMe(friendshipObj);
            s.blockedByMe = getFriendshipBlockedByMe(friendshipObj);
            s.blockingMe = getFriendshipBlockingMe(friendshipObj);
            s.mutedByMe = getFriendshipMutedByMe(friendshipObj);
            s.mutingMe = getFriendshipMutingMe(friendshipObj);
            s.canDm = getFriendshipCanDm(friendshipObj);
            s.canMediaTag = getFriendshipCanMediaTag(friendshipObj);
            s.wantRetweets = getFriendshipWantRetweets(friendshipObj);
            s.followRequestPending = getFriendshipFollowRequestPending(friendshipObj);
            s.postNotificationType = enumNameOrString(getFriendshipPostNotificationType(friendshipObj));
            s.dmBlockingMe = getFriendshipDmBlockingMe(friendshipObj);
            s.dmBlockedByMe = getFriendshipDmBlockedByMe(friendshipObj);
            s.superFollowingMe = getFriendshipSuperFollowingMe(friendshipObj);
            s.superFollowedByMe = getFriendshipSuperFollowedByMe(friendshipObj);
            s.superFollowEligible = getFriendshipSuperFollowEligible(friendshipObj);
            s.liveFollowedByMe = getFriendshipLiveFollowedByMe(friendshipObj);
            s.hasFriendship = s.hasAnyFriendshipField();
        }

        return s;
    }

    // -------------------------------------------------------------------------
    // Dialog Lifecycle & On-Demand Parallel Authenticated Fetch
    // -------------------------------------------------------------------------

    private static void showProfileInfoDialog(
            Activity activity,
            ProfileSnapshot snapshot,
            VisibilityPrefs prefs,
            Object callFactory,
            Object graphQlClient,
            Object coroutineContext
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            Locale locale = Locale.getDefault();
            ZoneId zoneId = ZoneId.systemDefault();
            Instant now = Instant.now();
            long nowMs = System.currentTimeMillis();

            String cacheKey = normalizeCacheKey(snapshot.userId, snapshot.screenName);
            RestProfileData cachedRest = prefs.needsNetworkFetch()
                    ? getCachedRestData(cacheKey, nowMs)
                    : null;
            AboutAccountData cachedAbout = prefs.needsAboutAccountFetch()
                    ? getCachedAboutData(cacheKey, nowMs)
                    : null;

            boolean canFetchRest = prefs.needsNetworkFetch()
                    && callFactory != null
                    && (snapshot.userId != null || snapshot.screenName != null);
            boolean canFetchGraphQlFallback = prefs.needsGraphQlMediaFallback()
                    && graphQlClient != null
                    && coroutineContext != null
                    && snapshot.userId != null;
            boolean needRestFetch = cachedRest == null && (canFetchRest || canFetchGraphQlFallback);

            boolean needAboutFetch = prefs.needsAboutAccountFetch()
                    && cachedAbout == null
                    && graphQlClient != null
                    && coroutineContext != null
                    && snapshot.userId != null;

            DialogModel initialModel = ProfileInfoModels.buildDialogModel(
                    snapshot,
                    cachedRest,
                    needRestFetch,
                    cachedAbout,
                    needAboutFetch,
                    prefs,
                    locale,
                    zoneId,
                    now,
                    ProfileInfoModels.ANDROID_STRINGS
            );

            DialogHandle handle = ProfileInfoDialog.show(
                    activity,
                    initialModel,
                    snapshot.userId,
                    locale,
                    ProfileInfoModels.ANDROID_STRINGS
            );
            if (handle == null) return;

            if (needRestFetch || needAboutFetch) {
                launchAsyncFetches(
                        handle,
                        snapshot,
                        prefs,
                        cacheKey,
                        cachedRest,
                        cachedAbout,
                        callFactory,
                        graphQlClient,
                        coroutineContext,
                        needRestFetch,
                        canFetchRest,
                        canFetchGraphQlFallback,
                        needAboutFetch,
                        locale,
                        zoneId
                );
            }
        } catch (Throwable throwable) {
            logError("Failed to display Profile info dialog", throwable);
        }
    }

    private static void launchAsyncFetches(
            DialogHandle handle,
            ProfileSnapshot snapshot,
            VisibilityPrefs prefs,
            String cacheKey,
            RestProfileData initialRest,
            AboutAccountData initialAbout,
            Object callFactory,
            Object graphQlClient,
            Object coroutineContext,
            boolean needRestFetch,
            boolean canFetchRest,
            boolean canFetchGraphQlFallback,
            boolean needAboutFetch,
            Locale locale,
            ZoneId zoneId
    ) {
        AsyncFetchState state = new AsyncFetchState(
                initialRest != null ? initialRest : RestProfileData.EMPTY,
                needRestFetch,
                initialAbout != null ? initialAbout : AboutAccountData.EMPTY,
                needAboutFetch
        );

        if (needRestFetch) {
            STATS_EXECUTOR.execute(() -> {
                RestProfileData resolved = RestProfileData.EMPTY;
                try {
                    RestProfileData restData = canFetchRest
                            ? fetchAuthenticatedUsersShow(callFactory, snapshot.userId, snapshot.screenName)
                            : RestProfileData.EMPTY;

                    Long fallbackMediaCount = null;
                    if (restData.mediaCount == null && canFetchGraphQlFallback) {
                        fallbackMediaCount = fetchNativeMediaCount(graphQlClient, coroutineContext, snapshot.userId);
                    }

                    resolved = ProfileInfoModels.mergeRestAndGraphQlData(restData, fallbackMediaCount);
                    if (resolved.hasAnyUsefulData()) {
                        putCachedRestData(cacheKey, resolved, System.currentTimeMillis());
                    }
                    if (prefs.showStats && !resolved.hasMediaAndLikes()) {
                        Log.d(LOG_TAG, "Extended profile stats incomplete ("
                                + "session=" + sanitizeErrorSnippet(getSessionBridgeStatus())
                                + ", okhttp=" + sanitizeErrorSnippet(getOkHttpBridgeStatus())
                                + ", gqlFallback=" + sanitizeErrorSnippet(getGraphQlFallbackBridgeStatus()) + ")");
                    }
                } catch (Throwable throwable) {
                    logError("Async extended profile fetch failed", throwable);
                }

                RestProfileData restSnap;
                boolean loadingRestSnap;
                AboutAccountData aboutSnap;
                boolean loadingAboutSnap;
                synchronized (state) {
                    state.restData = resolved;
                    state.loadingRest = false;
                    restSnap = state.restData;
                    loadingRestSnap = state.loadingRest;
                    aboutSnap = state.aboutData;
                    loadingAboutSnap = state.loadingAbout;
                }
                postDialogUpdate(handle, snapshot, restSnap, loadingRestSnap, aboutSnap, loadingAboutSnap, prefs, locale, zoneId);
            });
        }

        if (needAboutFetch) {
            STATS_EXECUTOR.execute(() -> {
                AboutAccountData resolvedAbout = AboutAccountData.EMPTY;
                try {
                    resolvedAbout = fetchAboutAccount(graphQlClient, coroutineContext, snapshot.userId);
                    if (resolvedAbout.hasAnyUsefulData()) {
                        putCachedAboutData(cacheKey, resolvedAbout, System.currentTimeMillis());
                    } else {
                        Log.d(LOG_TAG, "AboutProfileQuery returned no fields (about="
                                + sanitizeErrorSnippet(getAboutProfileBridgeStatus()) + ")");
                    }
                } catch (Throwable throwable) {
                    logError("Async AboutProfileQuery fetch failed", throwable);
                }

                RestProfileData restSnap;
                boolean loadingRestSnap;
                AboutAccountData aboutSnap;
                boolean loadingAboutSnap;
                synchronized (state) {
                    state.aboutData = resolvedAbout;
                    state.loadingAbout = false;
                    restSnap = state.restData;
                    loadingRestSnap = state.loadingRest;
                    aboutSnap = state.aboutData;
                    loadingAboutSnap = state.loadingAbout;
                }
                postDialogUpdate(handle, snapshot, restSnap, loadingRestSnap, aboutSnap, loadingAboutSnap, prefs, locale, zoneId);
            });
        }
    }

    private static void postDialogUpdate(
            DialogHandle handle,
            ProfileSnapshot snapshot,
            RestProfileData restData,
            boolean loadingRest,
            AboutAccountData aboutData,
            boolean loadingAbout,
            VisibilityPrefs prefs,
            Locale locale,
            ZoneId zoneId
    ) {
        if (!handle.isAlive()) return;
        NewXUtils.runOnUiThread(() -> {
            if (!handle.isAlive()) return;
            try {
                DialogModel updated = ProfileInfoModels.buildDialogModel(
                        snapshot,
                        restData,
                        loadingRest,
                        aboutData,
                        loadingAbout,
                        prefs,
                        locale,
                        zoneId,
                        Instant.now(),
                        ProfileInfoModels.ANDROID_STRINGS
                );
                handle.update(updated);
            } catch (Throwable throwable) {
                logError("Failed to update Profile info dialog after async fetch", throwable);
            }
        });
    }

    // -------------------------------------------------------------------------
    // Cache, URL Builders & Authenticated Requests
    // -------------------------------------------------------------------------

    static String normalizeCacheKey(String userId, String screenName) {
        String cleanId = ProfileInfoModels.nonBlank(userId);
        if (cleanId != null) {
            return "id:" + cleanId;
        }
        String cleanHandle = ProfileInfoModels.nonBlank(screenName);
        if (cleanHandle != null) {
            if (cleanHandle.startsWith("@")) cleanHandle = cleanHandle.substring(1);
            return "handle:" + cleanHandle.toLowerCase(Locale.ROOT);
        }
        return null;
    }

    static RestProfileData getCachedRestData(String cacheKey, long nowMs) {
        if (cacheKey == null) return null;
        synchronized (CACHE_LOCK) {
            CachedProfileEntry entry = PROFILE_CACHE.get(cacheKey);
            if (entry == null || !entry.restFetched) return null;
            if (nowMs - entry.restStoredAtMs > CACHE_TTL_MS) {
                entry.restData = null;
                entry.restFetched = false;
                entry.restStoredAtMs = 0L;
                pruneIfEmptyLocked(cacheKey, entry);
                return null;
            }
            return entry.restData;
        }
    }

    static void putCachedRestData(String cacheKey, RestProfileData data, long nowMs) {
        if (cacheKey == null || data == null || !data.hasAnyUsefulData()) return;
        synchronized (CACHE_LOCK) {
            CachedProfileEntry entry = PROFILE_CACHE.get(cacheKey);
            if (entry == null) {
                entry = new CachedProfileEntry();
                PROFILE_CACHE.put(cacheKey, entry);
            }
            entry.restData = data;
            entry.restFetched = true;
            entry.restStoredAtMs = nowMs;
        }
    }

    static AboutAccountData getCachedAboutData(String cacheKey, long nowMs) {
        if (cacheKey == null) return null;
        synchronized (CACHE_LOCK) {
            CachedProfileEntry entry = PROFILE_CACHE.get(cacheKey);
            if (entry == null || !entry.aboutFetched) return null;
            if (nowMs - entry.aboutStoredAtMs > CACHE_TTL_MS) {
                entry.aboutData = null;
                entry.aboutFetched = false;
                entry.aboutStoredAtMs = 0L;
                pruneIfEmptyLocked(cacheKey, entry);
                return null;
            }
            return entry.aboutData;
        }
    }

    static void putCachedAboutData(String cacheKey, AboutAccountData data, long nowMs) {
        if (cacheKey == null || data == null || !data.hasAnyUsefulData()) return;
        synchronized (CACHE_LOCK) {
            CachedProfileEntry entry = PROFILE_CACHE.get(cacheKey);
            if (entry == null) {
                entry = new CachedProfileEntry();
                PROFILE_CACHE.put(cacheKey, entry);
            }
            entry.aboutData = data;
            entry.aboutFetched = true;
            entry.aboutStoredAtMs = nowMs;
        }
    }

    static void clearRestDataCache() {
        synchronized (CACHE_LOCK) {
            PROFILE_CACHE.clear();
        }
    }

    private static void pruneIfEmptyLocked(String cacheKey, CachedProfileEntry entry) {
        if (!entry.restFetched && !entry.aboutFetched) {
            PROFILE_CACHE.remove(cacheKey);
        }
    }

    static String buildUsersShowUrl(String host, String userId, String screenName) {
        if (host == null || host.isEmpty()) return null;
        String cleanId = ProfileInfoModels.nonBlank(userId);
        if (cleanId != null) {
            return host + USERS_SHOW_PATH + "?user_id=" + urlEncode(cleanId) + "&include_entities=false";
        }
        String cleanHandle = ProfileInfoModels.nonBlank(screenName);
        if (cleanHandle != null) {
            if (cleanHandle.startsWith("@")) cleanHandle = cleanHandle.substring(1);
            if (!cleanHandle.isEmpty()) {
                return host + USERS_SHOW_PATH + "?screen_name=" + urlEncode(cleanHandle)
                        + "&include_entities=false";
            }
        }
        return null;
    }

    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (IOException ignored) {
            return value;
        }
    }

    static String sanitizeErrorSnippet(String raw) {
        if (raw == null || raw.isEmpty()) return "<empty>";
        String redacted = SECRET_SCHEME_PATTERN.matcher(raw).replaceAll("$1 <redacted>");
        redacted = SECRET_KV_PATTERN.matcher(redacted).replaceAll("$1$2<redacted>");
        StringBuilder sb = new StringBuilder(Math.min(redacted.length(), MAX_ERROR_SNIPPET_LENGTH));
        boolean prevSpace = false;
        for (int i = 0; i < redacted.length() && sb.length() < MAX_ERROR_SNIPPET_LENGTH; i++) {
            char c = redacted.charAt(i);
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
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? "<empty>" : cleaned;
    }

    private static void logExtractionDiagnosticsIfNeeded(
            Object presenter,
            Object graphQlClient,
            Object callFactory
    ) {
        if (callFactory != null) return;
        String sessionStatus = sanitizeErrorSnippet(getSessionBridgeStatus());
        String okHttpStatus = sanitizeErrorSnippet(getOkHttpBridgeStatus());
        if (!"ok".equals(sessionStatus) || !"ok".equals(okHttpStatus)) {
            Log.w(LOG_TAG, "OkHttp bridge unavailable (session=" + sessionStatus + ", okhttp=" + okHttpStatus + ")");
            return;
        }
        if (graphQlClient == null) {
            Log.w(LOG_TAG, "graphQlClient was null for presenter " + shortClassName(presenter));
            return;
        }
        Object networkTransport = extractNetworkTransportFromGraphQlClient(graphQlClient);
        if (networkTransport == null) {
            Log.w(LOG_TAG, "networkTransport was null for client " + shortClassName(graphQlClient));
            return;
        }
        Object httpEngine = extractHttpEngineFromNetworkTransport(networkTransport);
        if (httpEngine == null) {
            Log.w(LOG_TAG, "httpEngine was null for transport " + shortClassName(networkTransport));
            return;
        }
        Log.w(LOG_TAG, "callFactory was null for httpEngine " + shortClassName(httpEngine));
    }

    private static RestProfileData fetchAuthenticatedUsersShow(
            Object callFactory,
            String userId,
            String screenName
    ) {
        if (callFactory == null || !Utils.isNetworkConnected()) {
            return RestProfileData.EMPTY;
        }
        RestProfileData primary = fetchUsersShowFromHost(callFactory, PRIMARY_API_HOST, userId, screenName);
        if (primary.hasAnyUsefulData()) {
            return primary;
        }
        return fetchUsersShowFromHost(callFactory, FALLBACK_API_HOST, userId, screenName);
    }

    private static RestProfileData fetchUsersShowFromHost(
            Object callFactory,
            String host,
            String userId,
            String screenName
    ) {
        String url = buildUsersShowUrl(host, userId, screenName);
        if (url == null) return RestProfileData.EMPTY;

        Object response = null;
        try {
            response = executeAuthenticatedGet(callFactory, url);
            if (response == null) {
                Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") returned null response");
                return RestProfileData.EMPTY;
            }
            int code = getHttpResponseCode(response);
            String body = readHttpResponseBody(response);
            if (code >= 200 && code < 300) {
                RestProfileData parsed = ProfileInfoModels.parseUsersShowResponse(body);
                if (parsed.hasAnyUsefulData()) {
                    return parsed;
                }
                Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") HTTP " + code
                        + " returned no usable fields: " + sanitizeErrorSnippet(body));
                return RestProfileData.EMPTY;
            }
            Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") HTTP " + code
                    + ": " + sanitizeErrorSnippet(body));
            return RestProfileData.EMPTY;
        } catch (Throwable throwable) {
            String err = sanitizeErrorSnippet(
                    throwable.getClass().getSimpleName() + ": " + throwable.getMessage());
            Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") failed: " + err);
            return RestProfileData.EMPTY;
        } finally {
            closeQuietly(response);
        }
    }

    private static Long fetchNativeMediaCount(
            Object graphQlClient,
            Object coroutineContext,
            String userId
    ) {
        if (graphQlClient == null || coroutineContext == null || userId == null) return null;
        try {
            ProfileInfoContinuation continuation = new ProfileInfoContinuation(coroutineContext);
            Object directResult = executeMediaCountQuery(graphQlClient, userId, continuation);
            Object resolvedResult;
            if (isCoroutineSuspended(directResult)) {
                if (!continuation.await(NATIVE_GRAPHQL_TIMEOUT_MS)) {
                    Log.w(LOG_TAG, "Fallback media_count GraphQL query timed out");
                    return null;
                }
                resolvedResult = continuation.getResult();
            } else {
                resolvedResult = directResult;
            }
            return extractMediaCountFromResult(resolvedResult);
        } catch (Throwable throwable) {
            logError("Fallback media_count GraphQL query failed", throwable);
            return null;
        }
    }

    private static AboutAccountData fetchAboutAccount(
            Object graphQlClient,
            Object coroutineContext,
            String userId
    ) {
        if (graphQlClient == null || coroutineContext == null || userId == null || !Utils.isNetworkConnected()) {
            return AboutAccountData.EMPTY;
        }
        try {
            ProfileInfoContinuation continuation = new ProfileInfoContinuation(coroutineContext);
            Object directResult = executeAboutProfileQuery(graphQlClient, userId, continuation);
            Object resolvedResult;
            if (isCoroutineSuspended(directResult)) {
                if (!continuation.await(NATIVE_GRAPHQL_TIMEOUT_MS)) {
                    Log.w(LOG_TAG, "AboutProfileQuery timed out");
                    return AboutAccountData.EMPTY;
                }
                resolvedResult = continuation.getResult();
            } else {
                resolvedResult = directResult;
            }
            Object aboutUser = extractAboutProfileUserFromResult(resolvedResult);
            return captureAboutAccountData(aboutUser);
        } catch (Throwable throwable) {
            logError("AboutProfileQuery failed", throwable);
            return AboutAccountData.EMPTY;
        }
    }

    private static AboutAccountData captureAboutAccountData(Object aboutUser) {
        if (aboutUser == null) return AboutAccountData.EMPTY;
        AboutAccountData data = new AboutAccountData();

        Object aboutProfile = extractAboutProfileFromAboutUser(aboutUser);
        if (aboutProfile != null) {
            data.accountBasedIn = ProfileInfoModels.nonBlank(getAboutAccountBasedIn(aboutProfile));
            data.locationAccurate = getAboutLocationAccurate(aboutProfile);
            data.createdCountry = ProfileInfoModels.nonBlank(getAboutCreatedCountry(aboutProfile));
            data.createdCountryAccurate = getAboutCreatedCountryAccurate(aboutProfile);
            data.source = ProfileInfoModels.nonBlank(getAboutSource(aboutProfile));
            data.verifiedSinceMs = ProfileInfoModels.parseEpochMillis(getAboutVerifiedSinceMsec(aboutProfile));

            Object usernameChanges = getAboutUsernameChanges(aboutProfile);
            if (usernameChanges != null) {
                data.usernameChangesCount = ProfileInfoModels.parseNonNegativeInt(
                        getAboutUsernameChangesCount(usernameChanges));
                data.usernameLastChangedMs = ProfileInfoModels.parseEpochMillis(
                        getAboutUsernameChangesLastChangedMsec(usernameChanges));
            }

            data.affiliateUsername = ProfileInfoModels.nonBlank(getAboutAffiliateUsername(aboutProfile));
            data.affiliateUrl = ProfileInfoModels.nonBlank(getAboutAffiliateUrl(aboutProfile));
        }

        Object verificationInfo = getAboutVerificationInfo(aboutUser);
        if (verificationInfo != null) {
            data.isIdentityVerified = getAboutIsIdentityVerified(verificationInfo);
            Object reason = getAboutVerificationReason(verificationInfo);
            if (reason != null) {
                data.overrideVerifiedYear = getAboutOverrideVerifiedYear(reason);
            }
        }

        Object privacy = getAboutPrivacy(aboutUser);
        if (privacy != null) {
            data.suspended = getAboutIsSuspended(privacy);
        }

        return data.hasAnyUsefulData() ? data : AboutAccountData.EMPTY;
    }

    private static void closeQuietly(Object maybeCloseable) {
        if (maybeCloseable instanceof Closeable closeable) {
            try {
                closeable.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String shortClassName(Object value) {
        return value == null ? "null" : value.getClass().getName();
    }

    private static String enumNameOrString(Object value) {
        if (value == null) return null;
        if (value instanceof Enum<?> enumValue) return enumValue.name();
        return ProfileInfoModels.nonBlank(value.toString());
    }

    private static Long asLong(Object value) {
        if (value instanceof Number number) return number.longValue();
        return null;
    }

    private static void logError(String message, Throwable throwable) {
        Log.e(LOG_TAG, message, throwable);
        NewXLogger.printException(() -> LOG_TAG + ": " + message, throwable);
    }

    private static final class AsyncFetchState {
        RestProfileData restData;
        boolean loadingRest;
        AboutAccountData aboutData;
        boolean loadingAbout;

        AsyncFetchState(
                RestProfileData restData,
                boolean loadingRest,
                AboutAccountData aboutData,
                boolean loadingAbout
        ) {
            this.restData = restData;
            this.loadingRest = loadingRest;
            this.aboutData = aboutData;
            this.loadingAbout = loadingAbout;
        }
    }

    private static final class CachedProfileEntry {
        RestProfileData restData;
        boolean restFetched;
        long restStoredAtMs;

        AboutAccountData aboutData;
        boolean aboutFetched;
        long aboutStoredAtMs;
    }

    // -------------------------------------------------------------------------
    // Patch-populated zero-reflection bridge stubs (replaced by MoreProfileInfoPatch)
    // -------------------------------------------------------------------------

    private static Object createMenuItem(String text) {
        return null;
    }

    private static Object getMenuItemClickEvent(Object menuItem) {
        return null;
    }

    private static List<?> getOverflowItems(Object menuItems) {
        return null;
    }

    private static Object copyMenuItemsWithOverflow(Object menuItems, Object overflowItems) {
        return menuItems;
    }

    private static Object emptyPersistentList() {
        return null;
    }

    private static boolean isPersistentList(Object value) {
        return false;
    }

    private static Object addToPersistentList(Object persistentList, Object item) {
        return null;
    }

    private static Object extractProfileUserFromPresenter(Object presenter) {
        return null;
    }

    private static Context extractContextFromPresenter(Object presenter) {
        return null;
    }

    // Patch-time bridge diagnostic status getters (for Logcat only)
    private static String getSessionBridgeStatus() {
        return "unpatched";
    }

    private static String getOkHttpBridgeStatus() {
        return "unpatched";
    }

    private static String getGraphQlFallbackBridgeStatus() {
        return "unpatched";
    }

    private static String getAboutProfileBridgeStatus() {
        return "unpatched";
    }

    // First-party authenticated session & OkHttp bridges (1.1/users/show.json)
    private static Object extractGraphQlClientFromPresenter(Object presenter) {
        return null;
    }

    private static Object extractCoroutineContextFromPresenter(Object presenter) {
        return null;
    }

    private static Object extractNetworkTransportFromGraphQlClient(Object graphQlClient) {
        return null;
    }

    private static Object extractHttpEngineFromNetworkTransport(Object networkTransport) {
        return null;
    }

    private static Object extractCallFactoryFromGraphQlClient(Object graphQlClient) {
        return null;
    }

    private static Object executeAuthenticatedGet(Object callFactory, String url) throws IOException {
        return null;
    }

    private static int getHttpResponseCode(Object response) {
        return -1;
    }

    private static String readHttpResponseBody(Object response) throws IOException {
        return null;
    }

    // Shared coroutine runtime & secondary GraphQL fallback bridges
    private static Object getEmptyCoroutineContext() {
        return null;
    }

    private static Object executeMediaCountQuery(
            Object graphQlClient,
            String userId,
            Object continuation
    ) {
        return null;
    }

    private static boolean isCoroutineSuspended(Object value) {
        return false;
    }

    private static Long extractMediaCountFromResult(Object result) {
        return null;
    }

    // Optional AboutProfileQuery bridges (invoked only when about_account is enabled)
    private static Object executeAboutProfileQuery(
            Object graphQlClient,
            String userId,
            Object continuation
    ) {
        return null;
    }

    private static Object extractAboutProfileUserFromResult(Object result) {
        return null;
    }

    private static Object extractAboutProfileFromAboutUser(Object aboutUser) {
        return null;
    }

    private static String getAboutAccountBasedIn(Object aboutProfile) {
        return null;
    }

    private static Boolean getAboutLocationAccurate(Object aboutProfile) {
        return null;
    }

    private static String getAboutCreatedCountry(Object aboutProfile) {
        return null;
    }

    private static Boolean getAboutCreatedCountryAccurate(Object aboutProfile) {
        return null;
    }

    private static String getAboutSource(Object aboutProfile) {
        return null;
    }

    private static String getAboutVerifiedSinceMsec(Object aboutProfile) {
        return null;
    }

    private static Object getAboutUsernameChanges(Object aboutProfile) {
        return null;
    }

    private static String getAboutUsernameChangesCount(Object usernameChanges) {
        return null;
    }

    private static String getAboutUsernameChangesLastChangedMsec(Object usernameChanges) {
        return null;
    }

    private static String getAboutAffiliateUsername(Object aboutProfile) {
        return null;
    }

    private static String getAboutAffiliateUrl(Object aboutProfile) {
        return null;
    }

    private static Object getAboutVerificationInfo(Object aboutUser) {
        return null;
    }

    private static Boolean getAboutIsIdentityVerified(Object verificationInfo) {
        return null;
    }

    private static Object getAboutVerificationReason(Object verificationInfo) {
        return null;
    }

    private static Integer getAboutOverrideVerifiedYear(Object reason) {
        return null;
    }

    private static Object getAboutPrivacy(Object aboutUser) {
        return null;
    }

    private static Boolean getAboutIsSuspended(Object privacy) {
        return null;
    }

    // ProfileUser fields
    private static Object getUserId(Object user) {
        return null;
    }

    private static String getUserScreenName(Object user) {
        return null;
    }

    private static String getUserName(Object user) {
        return null;
    }

    private static Object getUserVerifiedType(Object user) {
        return null;
    }

    private static Object getUserLabel(Object user) {
        return null;
    }

    private static String getUserProfileImageUrl(Object user) {
        return null;
    }

    private static String getUserProfileBannerUrl(Object user) {
        return null;
    }

    private static boolean getUserIsProtected(Object user) {
        return false;
    }

    private static Object getUserFriendship(Object user) {
        return null;
    }

    private static Object getUserCreatedAt(Object user) {
        return null;
    }

    private static Object getUserBirthdate(Object user) {
        return null;
    }

    private static String getUserLocation(Object user) {
        return null;
    }

    private static String getUserBioLanguage(Object user) {
        return null;
    }

    private static Object getUserWebsite(Object user) {
        return null;
    }

    private static Object getUserProfessional(Object user) {
        return null;
    }

    private static Object getUserRelationshipCounts(Object user) {
        return null;
    }

    private static Object getUserAffiliateCount(Object user) {
        return null;
    }

    private static Object getUserTweetCounts(Object user) {
        return null;
    }

    private static Object getUserHighlightsInfo(Object user) {
        return null;
    }

    private static Object getUserPublishedArticleCount(Object user) {
        return null;
    }

    private static Object getUserPinnedPostIds(Object user) {
        return null;
    }

    private static String getUserInterstitialType(Object user) {
        return null;
    }

    private static Boolean getUserCanReceiveGift(Object user) {
        return null;
    }

    private static Boolean getUserIsWithheld(Object user) {
        return null;
    }

    private static Object getUserCanPay(Object user) {
        return null;
    }

    private static Object getUserParodyLabel(Object user) {
        return null;
    }

    // RelationshipCounts fields
    private static long getCountsFollowing(Object counts) {
        return 0L;
    }

    private static long getCountsFollowers(Object counts) {
        return 0L;
    }

    private static Object getCountsSuperFollowers(Object counts) {
        return null;
    }

    private static Object getCountsSubscriptions(Object counts) {
        return null;
    }

    // Friendship fields (boxed Boolean / Object so optional fields absent on older/newer builds return null)
    private static Boolean getFriendshipFollowedByMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipFollowingMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipBlockedByMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipBlockingMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipMutedByMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipMutingMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipCanDm(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipCanMediaTag(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipWantRetweets(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipFollowRequestPending(Object friendship) {
        return null;
    }

    private static Object getFriendshipPostNotificationType(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipDmBlockingMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipDmBlockedByMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipSuperFollowingMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipSuperFollowedByMe(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipSuperFollowEligible(Object friendship) {
        return null;
    }

    private static Boolean getFriendshipLiveFollowedByMe(Object friendship) {
        return null;
    }

    // HighlightsInfo fields
    private static Boolean getHighlightsCanHighlight(Object highlights) {
        return null;
    }

    private static Integer getHighlightsCount(Object highlights) {
        return null;
    }

    // Professional, UrlEntity, UserLabel fields
    private static Object getProfessionalType(Object professional) {
        return null;
    }

    private static String getProfessionalCategory(Object professional) {
        return null;
    }

    private static String getWebsiteExpandedUrl(Object website) {
        return null;
    }

    private static String getWebsiteDisplayUrl(Object website) {
        return null;
    }

    private static Object getUserLabelType(Object userLabel) {
        return null;
    }

    private static String getUserLabelDescription(Object userLabel) {
        return null;
    }
}
