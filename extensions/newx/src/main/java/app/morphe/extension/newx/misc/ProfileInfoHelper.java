/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import android.app.Activity;
import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import app.morphe.extension.newx.misc.ProfileInfoDialog.DialogHandle;
import app.morphe.extension.newx.misc.ProfileInfoModels.AboutAccountData;
import app.morphe.extension.newx.misc.ProfileInfoModels.DialogModel;
import app.morphe.extension.newx.misc.ProfileInfoModels.ProfileSnapshot;
import app.morphe.extension.newx.misc.ProfileInfoModels.RestProfileData;
import app.morphe.extension.newx.misc.ProfileInfoModels.VisibilityPrefs;
import app.morphe.extension.newx.utils.NewXUtils;
import app.morphe.extension.shared.Utils;

/**
 * Runtime entry point, cache, hardened network coordinator, and zero-reflection patch bridge
 * holder for "NewX: More information on profile".
 */
@SuppressWarnings("unused")
public final class ProfileInfoHelper {
    private static final String LOG_TAG = "PikoProfileInfo";

    static final String PRIMARY_API_HOST = "https://api.x.com";
    static final String FALLBACK_API_HOST = "https://api.twitter.com";
    private static final String USERS_SHOW_PATH = "/1.1/users/show.json";

    static final String ENDPOINT_REST = "rest";
    static final String ENDPOINT_GQL_MEDIA = "gql_media";
    static final String ENDPOINT_ABOUT = "about";

    static final long HTTP_CALL_TIMEOUT_MS = 8_000L;
    private static final long NATIVE_GRAPHQL_TIMEOUT_MS = 5_000L;
    static final long MIN_COOLDOWN_MS = 5_000L;
    static final long DEFAULT_429_COOLDOWN_MS = 60_000L;
    static final long MAX_COOLDOWN_MS = 300_000L;
    private static final int MAX_ERROR_SNIPPET_LENGTH = 160;

    static final int CACHE_MAX_ENTRIES = 100;
    static final long CACHE_TTL_MS = 5L * 60L * 1000L;

    private static final Pattern SECRET_KV_PATTERN = Pattern.compile(
            "(?i)\\b(authorization|cookie|set-cookie|x-csrf-token|ct0|auth_token|oauth_token|"
                    + "oauth_signature|oauth_consumer_key|oauth_nonce|x-guest-token|x-attest-token|"
                    + "x-attest-signature|kdt)(\\s*[:=]\\s*)[^,\\s;\"'&}]+");
    private static final Pattern SECRET_SCHEME_PATTERN = Pattern.compile(
            "(?i)\\b(bearer|oauth|basic)\\s+[A-Za-z0-9._~+/=-]{8,}");

    private static final ThreadFactory DAEMON_FACTORY = runnable -> {
        Thread thread = new Thread(runnable, "PikoProfileInfoStats");
        thread.setDaemon(true);
        return thread;
    };

    private static final ExecutorService STATS_EXECUTOR = createStatsExecutor();
    private static final ScheduledExecutorService TIMEOUT_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "PikoProfileInfoTimeout");
                thread.setDaemon(true);
                return thread;
            });

    private static ExecutorService createStatsExecutor() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                2, 4, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(32),
                DAEMON_FACTORY, new ThreadPoolExecutor.DiscardPolicy());
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<String, CachedProfileEntry> PROFILE_CACHE =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedProfileEntry> eldest) {
                    return size() > CACHE_MAX_ENTRIES;
                }
            };

    private static final ConcurrentHashMap<String, Long> ENDPOINT_COOLDOWNS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CompletableFuture<RestProfileData>> IN_FLIGHT_REST =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CompletableFuture<AboutAccountData>> IN_FLIGHT_ABOUT =
            new ConcurrentHashMap<>();

    private ProfileInfoHelper() {
    }

    public static Object augmentMenuItems(Object menuItems) {
        if (menuItems == null) return null;
        try {
            if (!ProfileInfoModels.isPatchEnabled()) return menuItems;
            List<?> existing = getOverflowItems(menuItems);
            if (containsProfileInfoItem(existing)) return menuItems;

            Object menuItem = createMenuItem(ProfileInfoModels.ANDROID_STRINGS.get("piko_newx_profile_info_menu_item"));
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

    public static boolean handleHeaderEvent(Object presenter, Object event) {
        if (event != ProfileInfoMenuEvent.INSTANCE) return false;
        try {
            Object profileUser = extractProfileUserFromPresenter(presenter);
            if (profileUser == null) {
                Log.w(LOG_TAG, "Profile info tapped while header state had no ProfileUser");
                return true;
            }
            Activity activity = NewXUtils.findUsableActivity(extractContextFromPresenter(presenter));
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
                    if (callFactory == null) {
                        Log.w(LOG_TAG, "OkHttp callFactory unavailable (session="
                                + sanitizeErrorSnippet(getSessionBridgeStatus())
                                + ", okhttp=" + sanitizeErrorSnippet(getOkHttpBridgeStatus()) + ")");
                    }
                }
                if (prefs.needsGraphQlMediaFallback() || wantAbout) {
                    coroutineContext = extractCoroutineContextFromPresenter(presenter);
                    if (coroutineContext == null) coroutineContext = getEmptyCoroutineContext();
                }
            }

            Object finalCallFactory = callFactory;
            Object finalGraphQlClient = graphQlClient;
            Object finalCoroutineContext = coroutineContext;
            NewXUtils.runOnUiThread(() -> showProfileInfoDialog(
                    activity, snapshot, prefs, finalCallFactory, finalGraphQlClient, finalCoroutineContext));
        } catch (Throwable throwable) {
            logError("Failed to handle Profile info menu click", throwable);
        }
        return true;
    }

    private static boolean containsProfileInfoItem(List<?> items) {
        if (items == null) return false;
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            if (item != null && getMenuItemClickEvent(item) == ProfileInfoMenuEvent.INSTANCE) return true;
        }
        return false;
    }

    private static Object appendImmutableItem(List<?> existing, Object newItem) {
        if (existing != null && isPersistentList(existing)) return addToPersistentList(existing, newItem);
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
        s.verifiedType = enumNameOrString(getUserVerifiedType(profileUser));

        Object labelObj = getUserLabel(profileUser);
        if (labelObj != null) {
            s.userLabelType = enumNameOrString(getUserLabelType(labelObj));
            s.userLabelDescription = ProfileInfoModels.nonBlank(getUserLabelDescription(labelObj));
        }

        s.profileImageUrl = ProfileInfoModels.normalizeHttpsUrl(getUserProfileImageUrl(profileUser));
        s.profileBannerUrl = ProfileInfoModels.normalizeHttpsUrl(getUserProfileBannerUrl(profileUser));
        s.isProtected = getUserIsProtected(profileUser);

        Object createdAtObj = getUserCreatedAt(profileUser);
        s.createdAtIso = ProfileInfoModels.nonBlank(createdAtObj != null ? createdAtObj.toString() : null);
        Object birthdateObj = getUserBirthdate(profileUser);
        s.birthdateRaw = ProfileInfoModels.nonBlank(birthdateObj != null ? birthdateObj.toString() : null);
        s.location = ProfileInfoModels.nonBlank(getUserLocation(profileUser));
        s.bioLanguage = ProfileInfoModels.nonBlank(getUserBioLanguage(profileUser));

        Object websiteObj = getUserWebsite(profileUser);
        if (websiteObj != null) {
            s.website = ProfileInfoModels.sanitizeWebsite(getWebsiteExpandedUrl(websiteObj), getWebsiteDisplayUrl(websiteObj));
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
            int limit = Math.min(pinnedList.size(), ProfileInfoModels.MAX_PINNED_POST_IDS);
            List<String> ids = new ArrayList<>(limit);
            for (int i = 0; i < pinnedList.size() && ids.size() < limit; i++) {
                Object entry = pinnedList.get(i);
                if (entry != null) {
                    String text = ProfileInfoModels.nonBlank(entry.toString());
                    if (ProfileInfoModels.isValidRestId(text)) ids.add(text);
                }
            }
            s.pinnedPostIds = ids;
        }

        s.interstitialType = ProfileInfoModels.nonBlank(getUserInterstitialType(profileUser));
        s.canReceiveGift = Boolean.TRUE.equals(getUserCanReceiveGift(profileUser));
        s.isWithheld = Boolean.TRUE.equals(getUserIsWithheld(profileUser));
        Object canPayObj = getUserCanPay(profileUser);
        if (canPayObj instanceof Boolean boolVal) s.canPay = boolVal;
        s.parodyLabel = enumNameOrString(getUserParodyLabel(profileUser));

        Object f = getUserFriendship(profileUser);
        if (f != null) {
            s.followedByMe = getFriendshipFollowedByMe(f);
            s.followingMe = getFriendshipFollowingMe(f);
            s.blockedByMe = getFriendshipBlockedByMe(f);
            s.blockingMe = getFriendshipBlockingMe(f);
            s.mutedByMe = getFriendshipMutedByMe(f);
            s.mutingMe = getFriendshipMutingMe(f);
            s.canDm = getFriendshipCanDm(f);
            s.canMediaTag = getFriendshipCanMediaTag(f);
            s.wantRetweets = getFriendshipWantRetweets(f);
            s.followRequestPending = getFriendshipFollowRequestPending(f);
            s.postNotificationType = enumNameOrString(getFriendshipPostNotificationType(f));
            s.dmBlockingMe = getFriendshipDmBlockingMe(f);
            s.dmBlockedByMe = getFriendshipDmBlockedByMe(f);
            s.superFollowingMe = getFriendshipSuperFollowingMe(f);
            s.superFollowedByMe = getFriendshipSuperFollowedByMe(f);
            s.superFollowEligible = getFriendshipSuperFollowEligible(f);
            s.liveFollowedByMe = getFriendshipLiveFollowedByMe(f);
        }
        return s;
    }

    // -------------------------------------------------------------------------
    // Dialog Lifecycle & On-Demand Coalesced Async Fetch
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
            RestProfileData cachedRest = prefs.needsNetworkFetch() ? getCachedRestData(cacheKey, nowMs) : null;
            AboutAccountData cachedAbout = prefs.needsAboutAccountFetch() ? getCachedAboutData(cacheKey, nowMs) : null;

            boolean validRestTarget = ProfileInfoModels.isValidRestId(snapshot.userId)
                    || ProfileInfoModels.sanitizeScreenName(snapshot.screenName) != null;
            boolean validGqlTarget = ProfileInfoModels.isValidRestId(snapshot.userId)
                    && graphQlClient != null && coroutineContext != null;

            boolean canFetchRest = prefs.needsNetworkFetch() && callFactory != null && validRestTarget
                    && !isInCooldown(ENDPOINT_REST, nowMs);
            boolean canFetchGraphQlFallback = prefs.needsGraphQlMediaFallback() && validGqlTarget
                    && !isInCooldown(ENDPOINT_GQL_MEDIA, nowMs);
            boolean needRestFetch = cachedRest == null && (canFetchRest || canFetchGraphQlFallback);

            boolean needAboutFetch = prefs.needsAboutAccountFetch() && cachedAbout == null && validGqlTarget
                    && !isInCooldown(ENDPOINT_ABOUT, nowMs);

            DialogModel initialModel = ProfileInfoModels.buildDialogModel(
                    snapshot, cachedRest, needRestFetch, cachedAbout, needAboutFetch,
                    prefs, locale, zoneId, now, ProfileInfoModels.ANDROID_STRINGS
            );
            DialogHandle handle = ProfileInfoDialog.show(
                    activity, initialModel, snapshot.userId, locale, ProfileInfoModels.ANDROID_STRINGS);
            if (handle == null || (!needRestFetch && !needAboutFetch)) return;

            AsyncFetchState state = new AsyncFetchState(
                    cachedRest != null ? cachedRest : RestProfileData.EMPTY, needRestFetch,
                    cachedAbout != null ? cachedAbout : AboutAccountData.EMPTY, needAboutFetch);

            if (needRestFetch) {
                STATS_EXECUTOR.execute(() -> {
                    RestProfileData resolved = coalesceInFlight(IN_FLIGHT_REST, cacheKey, () -> {
                        RestProfileData fresh = getCachedRestData(cacheKey, System.currentTimeMillis());
                        if (fresh != null) return fresh;
                        RestProfileData rest = canFetchRest
                                ? fetchAuthenticatedUsersShow(callFactory, snapshot.userId, snapshot.screenName)
                                : RestProfileData.EMPTY;
                        Long fallbackMedia = (rest.mediaCount == null && canFetchGraphQlFallback)
                                ? fetchNativeMediaCount(graphQlClient, coroutineContext, snapshot.userId)
                                : null;
                        RestProfileData merged = ProfileInfoModels.mergeRestAndGraphQlData(rest, fallbackMedia);
                        if (merged.hasAnyUsefulData()) putCachedRestData(cacheKey, merged, System.currentTimeMillis());
                        return merged;
                    }, RestProfileData.EMPTY);
                    if (prefs.showStats && !resolved.hasMediaAndLikes()) {
                        Log.d(LOG_TAG, "Extended profile stats incomplete (session="
                                + sanitizeErrorSnippet(getSessionBridgeStatus())
                                + ", okhttp=" + sanitizeErrorSnippet(getOkHttpBridgeStatus())
                                + ", gqlFallback=" + sanitizeErrorSnippet(getGraphQlFallbackBridgeStatus()) + ")");
                    }
                    state.finishRest(resolved);
                    postDialogUpdate(handle, snapshot, state, prefs, locale, zoneId);
                });
            }

            if (needAboutFetch) {
                STATS_EXECUTOR.execute(() -> {
                    AboutAccountData resolvedAbout = coalesceInFlight(IN_FLIGHT_ABOUT, cacheKey, () -> {
                        AboutAccountData fresh = getCachedAboutData(cacheKey, System.currentTimeMillis());
                        if (fresh != null) return fresh;
                        AboutAccountData fetched = fetchAboutAccount(graphQlClient, coroutineContext, snapshot.userId);
                        if (fetched.hasAnyUsefulData()) {
                            putCachedAboutData(cacheKey, fetched, System.currentTimeMillis());
                        } else {
                            Log.d(LOG_TAG, "AboutProfileQuery returned no fields (about="
                                    + sanitizeErrorSnippet(getAboutProfileBridgeStatus()) + ")");
                        }
                        return fetched;
                    }, AboutAccountData.EMPTY);
                    state.finishAbout(resolvedAbout);
                    postDialogUpdate(handle, snapshot, state, prefs, locale, zoneId);
                });
            }
        } catch (Throwable throwable) {
            logError("Failed to display Profile info dialog", throwable);
        }
    }

    private static void postDialogUpdate(
            DialogHandle handle,
            ProfileSnapshot snapshot,
            AsyncFetchState state,
            VisibilityPrefs prefs,
            Locale locale,
            ZoneId zoneId
    ) {
        if (!handle.isAlive()) return;
        RestProfileData restSnap;
        boolean loadingRestSnap;
        AboutAccountData aboutSnap;
        boolean loadingAboutSnap;
        synchronized (state) {
            restSnap = state.restData;
            loadingRestSnap = state.loadingRest;
            aboutSnap = state.aboutData;
            loadingAboutSnap = state.loadingAbout;
        }
        NewXUtils.runOnUiThread(() -> {
            if (!handle.isAlive()) return;
            try {
                handle.update(ProfileInfoModels.buildDialogModel(
                        snapshot, restSnap, loadingRestSnap, aboutSnap, loadingAboutSnap,
                        prefs, locale, zoneId, Instant.now(), ProfileInfoModels.ANDROID_STRINGS
                ));
            } catch (Throwable throwable) {
                logError("Failed to update Profile info dialog after async fetch", throwable);
            }
        });
    }

    // -------------------------------------------------------------------------
    // Cache, In-Flight Coalescing & Rate-Limit Cooldowns
    // -------------------------------------------------------------------------

    static <T> T coalesceInFlight(
            ConcurrentHashMap<String, CompletableFuture<T>> inFlightMap,
            String key,
            Supplier<T> loader,
            T fallback
    ) {
        if (key == null) {
            try {
                T value = loader.get();
                return value != null ? value : fallback;
            } catch (Throwable t) {
                logError("Async profile info fetch failed", t);
                return fallback;
            }
        }
        CompletableFuture<T> mine = new CompletableFuture<>();
        CompletableFuture<T> existing = inFlightMap.putIfAbsent(key, mine);
        if (existing != null) {
            try {
                T shared = existing.get(HTTP_CALL_TIMEOUT_MS + NATIVE_GRAPHQL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                return shared != null ? shared : fallback;
            } catch (Throwable ignored) {
                return fallback;
            }
        }
        T result = fallback;
        try {
            T loaded = loader.get();
            if (loaded != null) result = loaded;
        } catch (Throwable t) {
            logError("Async profile info fetch failed", t);
        } finally {
            mine.complete(result);
            inFlightMap.remove(key, mine);
        }
        return result;
    }

    static boolean isInCooldown(String endpoint, long nowMs) {
        Long until = ENDPOINT_COOLDOWNS.get(endpoint);
        if (until == null) return false;
        if (nowMs >= until) {
            ENDPOINT_COOLDOWNS.remove(endpoint, until);
            return false;
        }
        return true;
    }

    static void recordCooldown(String endpoint, long durationMs, long nowMs) {
        long clamped = Math.max(MIN_COOLDOWN_MS, Math.min(MAX_COOLDOWN_MS, durationMs));
        ENDPOINT_COOLDOWNS.put(endpoint, nowMs + clamped);
    }

    static long parseRetryAfterMs(String retryAfterHeader, String rateLimitResetHeader, long nowMs) {
        String retry = ProfileInfoModels.nonBlank(retryAfterHeader);
        if (retry != null) {
            try {
                long secs = Long.parseLong(retry);
                return clampCooldown(secs * 1000L);
            } catch (NumberFormatException ignored) {
            }
            try {
                long targetMs = ZonedDateTime.parse(retry, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli();
                return clampCooldown(targetMs - nowMs);
            } catch (RuntimeException ignored) {
            }
        }
        String reset = ProfileInfoModels.nonBlank(rateLimitResetHeader);
        if (reset != null) {
            try {
                long resetEpochSec = Long.parseLong(reset);
                long deltaMs = (resetEpochSec * 1000L) - nowMs;
                if (deltaMs > 0L) return clampCooldown(deltaMs);
            } catch (NumberFormatException ignored) {
            }
        }
        return DEFAULT_429_COOLDOWN_MS;
    }

    private static long clampCooldown(long durationMs) {
        if (durationMs <= 0L) return MIN_COOLDOWN_MS;
        return Math.max(MIN_COOLDOWN_MS, Math.min(MAX_COOLDOWN_MS, durationMs));
    }

    static String normalizeCacheKey(String userId, String screenName) {
        if (ProfileInfoModels.isValidRestId(userId)) return "id:" + userId.trim();
        String handle = ProfileInfoModels.sanitizeScreenName(screenName);
        return handle != null ? "handle:" + handle.toLowerCase(Locale.ROOT) : null;
    }

    static RestProfileData getCachedRestData(String cacheKey, long nowMs) {
        return getCachedSlot(cacheKey, true, nowMs);
    }

    static void putCachedRestData(String cacheKey, RestProfileData data, long nowMs) {
        if (data != null && data.hasAnyUsefulData()) putCachedSlot(cacheKey, true, data, nowMs);
    }

    static AboutAccountData getCachedAboutData(String cacheKey, long nowMs) {
        return getCachedSlot(cacheKey, false, nowMs);
    }

    static void putCachedAboutData(String cacheKey, AboutAccountData data, long nowMs) {
        if (data != null && data.hasAnyUsefulData()) putCachedSlot(cacheKey, false, data, nowMs);
    }

    @SuppressWarnings("unchecked")
    private static <T> T getCachedSlot(String cacheKey, boolean isRest, long nowMs) {
        if (cacheKey == null) return null;
        synchronized (CACHE_LOCK) {
            CachedProfileEntry entry = PROFILE_CACHE.get(cacheKey);
            if (entry == null) return null;
            CacheSlot<T> slot = (CacheSlot<T>) (isRest ? entry.rest : entry.about);
            if (!slot.fetched) return null;
            if (nowMs - slot.storedAtMs > CACHE_TTL_MS) {
                slot.clear();
                if (!entry.rest.fetched && !entry.about.fetched) PROFILE_CACHE.remove(cacheKey);
                return null;
            }
            return slot.value;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> void putCachedSlot(String cacheKey, boolean isRest, T data, long nowMs) {
        if (cacheKey == null) return;
        synchronized (CACHE_LOCK) {
            CachedProfileEntry entry = PROFILE_CACHE.computeIfAbsent(cacheKey, k -> new CachedProfileEntry());
            CacheSlot<T> slot = (CacheSlot<T>) (isRest ? entry.rest : entry.about);
            slot.set(data, nowMs);
        }
    }

    static void clearRestDataCache() {
        synchronized (CACHE_LOCK) {
            PROFILE_CACHE.clear();
        }
        ENDPOINT_COOLDOWNS.clear();
        IN_FLIGHT_REST.clear();
        IN_FLIGHT_ABOUT.clear();
    }

    // -------------------------------------------------------------------------
    // Hardened Authenticated Requests & Bounded Body Reader
    // -------------------------------------------------------------------------

    static String buildUsersShowUrl(String host, String userId, String screenName) {
        if (host == null || host.isEmpty()) return null;
        if (ProfileInfoModels.isValidRestId(userId)) {
            return host + USERS_SHOW_PATH + "?user_id=" + urlEncode(userId.trim()) + "&include_entities=false";
        }
        String handle = ProfileInfoModels.sanitizeScreenName(screenName);
        if (handle != null) {
            return host + USERS_SHOW_PATH + "?screen_name=" + urlEncode(handle) + "&include_entities=false";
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

    static String readBoundedUtf8(InputStream stream, int maxBytes) throws IOException {
        if (stream == null) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[8192];
        int total = 0;
        int read;
        while ((read = stream.read(buf)) != -1) {
            total += read;
            if (total > maxBytes) return null;
            out.write(buf, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static String sanitizeErrorSnippet(String raw) {
        if (raw == null || raw.isEmpty()) return "<empty>";
        String redacted = SECRET_SCHEME_PATTERN.matcher(raw).replaceAll("$1 <redacted>");
        redacted = SECRET_KV_PATTERN.matcher(redacted).replaceAll("$1$2<redacted>");
        String cleaned = ProfileInfoModels.sanitizeSingleLine(redacted, MAX_ERROR_SNIPPET_LENGTH);
        return cleaned != null ? cleaned : "<empty>";
    }

    private static RestProfileData fetchAuthenticatedUsersShow(Object callFactory, String userId, String screenName) {
        long nowMs = System.currentTimeMillis();
        if (callFactory == null || !Utils.isNetworkConnected() || isInCooldown(ENDPOINT_REST, nowMs)) {
            return RestProfileData.EMPTY;
        }
        HttpAttempt primary = fetchUsersShowFromHost(callFactory, PRIMARY_API_HOST, userId, screenName);
        if (primary.data.hasAnyUsefulData() || !primary.allowFallbackHost) {
            return primary.data;
        }
        if (isInCooldown(ENDPOINT_REST, System.currentTimeMillis())) {
            return RestProfileData.EMPTY;
        }
        return fetchUsersShowFromHost(callFactory, FALLBACK_API_HOST, userId, screenName).data;
    }

    private static HttpAttempt fetchUsersShowFromHost(Object callFactory, String host, String userId, String screenName) {
        String url = buildUsersShowUrl(host, userId, screenName);
        if (url == null) return new HttpAttempt(RestProfileData.EMPTY, false);

        Object call = null;
        Object response = null;
        ScheduledFuture<?> timeoutTask = null;
        try {
            call = createAuthenticatedCall(callFactory, url);
            if (call == null) return new HttpAttempt(RestProfileData.EMPTY, false);

            Object finalCall = call;
            timeoutTask = TIMEOUT_SCHEDULER.schedule(() -> {
                try {
                    cancelHttpCall(finalCall);
                } catch (Throwable ignored) {
                }
            }, HTTP_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);

            response = executeHttpCall(call);
            if (response == null) {
                Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") returned null response");
                return new HttpAttempt(RestProfileData.EMPTY, true);
            }

            int code = getHttpResponseCode(response);
            if (code == 429) {
                long nowMs = System.currentTimeMillis();
                long cooldownMs = parseRetryAfterMs(
                        getHttpResponseHeader(response, "Retry-After"),
                        getHttpResponseHeader(response, "x-rate-limit-reset"),
                        nowMs
                );
                recordCooldown(ENDPOINT_REST, cooldownMs, nowMs);
                Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") HTTP 429; cooling down for " + (cooldownMs / 1000L) + "s");
                return new HttpAttempt(RestProfileData.EMPTY, false);
            }
            if (code == 401 || code == 403 || code == 404) {
                Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") HTTP " + code);
                return new HttpAttempt(RestProfileData.EMPTY, false);
            }
            if (code < 200 || code >= 300) {
                Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") HTTP " + code);
                return new HttpAttempt(RestProfileData.EMPTY, code >= 500);
            }

            String body = readResponseBodyBounded(response);
            if (body == null) {
                Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") body empty or exceeded size cap");
                return new HttpAttempt(RestProfileData.EMPTY, false);
            }
            RestProfileData parsed = ProfileInfoModels.parseUsersShowResponse(body);
            if (!parsed.hasAnyUsefulData()) {
                Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") HTTP " + code + " returned no usable fields");
            }
            return new HttpAttempt(parsed, false);
        } catch (Throwable throwable) {
            Log.w(LOG_TAG, "1.1/users/show.json (" + host + ") failed: " + throwable.getClass().getSimpleName());
            return new HttpAttempt(RestProfileData.EMPTY, true);
        } finally {
            if (timeoutTask != null) timeoutTask.cancel(false);
            closeQuietly(response);
        }
    }

    private static String readResponseBodyBounded(Object response) throws IOException {
        InputStream stream = openHttpResponseBodyStream(response);
        if (stream != null) {
            try {
                return readBoundedUtf8(stream, ProfileInfoModels.MAX_RESPONSE_BODY_BYTES);
            } finally {
                closeQuietly(stream);
            }
        }
        String fallback = readHttpResponseBody(response);
        if (fallback == null || fallback.length() > ProfileInfoModels.MAX_RESPONSE_BODY_BYTES) return null;
        return fallback;
    }

    private static Long fetchNativeMediaCount(Object graphQlClient, Object coroutineContext, String userId) {
        if (graphQlClient == null || coroutineContext == null || !ProfileInfoModels.isValidRestId(userId)
                || isInCooldown(ENDPOINT_GQL_MEDIA, System.currentTimeMillis())) {
            return null;
        }
        try {
            Object resolved = invokeGraphQlSuspend(
                    coroutineContext,
                    cont -> executeMediaCountQuery(graphQlClient, userId.trim(), cont),
                    "Fallback media_count GraphQL query"
            );
            return resolved != null ? extractMediaCountFromResult(resolved) : null;
        } catch (Throwable throwable) {
            maybeRecordGraphQlRateLimit(ENDPOINT_GQL_MEDIA, throwable);
            logError("Fallback media_count GraphQL query failed", throwable);
            return null;
        }
    }

    private static AboutAccountData fetchAboutAccount(Object graphQlClient, Object coroutineContext, String userId) {
        if (graphQlClient == null || coroutineContext == null || !ProfileInfoModels.isValidRestId(userId)
                || !Utils.isNetworkConnected() || isInCooldown(ENDPOINT_ABOUT, System.currentTimeMillis())) {
            return AboutAccountData.EMPTY;
        }
        try {
            Object resolved = invokeGraphQlSuspend(
                    coroutineContext,
                    cont -> executeAboutProfileQuery(graphQlClient, userId.trim(), cont),
                    "AboutProfileQuery"
            );
            return resolved != null ? captureAboutAccountData(extractAboutProfileUserFromResult(resolved)) : AboutAccountData.EMPTY;
        } catch (Throwable throwable) {
            maybeRecordGraphQlRateLimit(ENDPOINT_ABOUT, throwable);
            logError("AboutProfileQuery failed", throwable);
            return AboutAccountData.EMPTY;
        }
    }

    private interface GraphQlInvoker {
        Object invoke(ProfileInfoContinuation continuation);
    }

    private static Object invokeGraphQlSuspend(Object coroutineContext, GraphQlInvoker invoker, String label) {
        ProfileInfoContinuation continuation = new ProfileInfoContinuation(coroutineContext);
        Object direct = invoker.invoke(continuation);
        if (!isCoroutineSuspended(direct)) return direct;
        if (!continuation.await(NATIVE_GRAPHQL_TIMEOUT_MS)) {
            Log.w(LOG_TAG, label + " timed out");
            return null;
        }
        return continuation.getResult();
    }

    private static void maybeRecordGraphQlRateLimit(String endpoint, Throwable throwable) {
        String msg = throwable != null ? throwable.getMessage() : null;
        if (msg == null) return;
        String lower = msg.toLowerCase(Locale.ROOT);
        if (lower.contains("429") || lower.contains("rate limit") || lower.contains("too many requests")) {
            recordCooldown(endpoint, DEFAULT_429_COOLDOWN_MS, System.currentTimeMillis());
        }
    }

    private static AboutAccountData captureAboutAccountData(Object aboutUser) {
        if (aboutUser == null) return AboutAccountData.EMPTY;
        AboutAccountData d = new AboutAccountData();
        Object p = extractAboutProfileFromAboutUser(aboutUser);
        if (p != null) {
            d.accountBasedIn = ProfileInfoModels.nonBlank(getAboutAccountBasedIn(p));
            d.locationAccurate = getAboutLocationAccurate(p);
            d.createdCountry = ProfileInfoModels.nonBlank(getAboutCreatedCountry(p));
            d.createdCountryAccurate = getAboutCreatedCountryAccurate(p);
            d.source = ProfileInfoModels.nonBlank(getAboutSource(p));
            d.verifiedSinceMs = ProfileInfoModels.parseEpochMillis(getAboutVerifiedSinceMsec(p));
            Object uc = getAboutUsernameChanges(p);
            if (uc != null) {
                d.usernameChangesCount = ProfileInfoModels.parseNonNegativeInt(getAboutUsernameChangesCount(uc));
                d.usernameLastChangedMs = ProfileInfoModels.parseEpochMillis(getAboutUsernameChangesLastChangedMsec(uc));
            }
            d.affiliateUsername = ProfileInfoModels.nonBlank(getAboutAffiliateUsername(p));
            d.affiliateUrl = ProfileInfoModels.normalizeHttpsUrl(getAboutAffiliateUrl(p));
        }
        Object vi = getAboutVerificationInfo(aboutUser);
        if (vi != null) {
            d.isIdentityVerified = getAboutIsIdentityVerified(vi);
            Object reason = getAboutVerificationReason(vi);
            if (reason != null) d.overrideVerifiedYear = getAboutOverrideVerifiedYear(reason);
        }
        Object privacy = getAboutPrivacy(aboutUser);
        if (privacy != null) d.suspended = getAboutIsSuspended(privacy);
        return d.hasAnyUsefulData() ? d : AboutAccountData.EMPTY;
    }

    private static void closeQuietly(Object maybeCloseable) {
        if (maybeCloseable instanceof Closeable closeable) {
            try {
                closeable.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String enumNameOrString(Object value) {
        if (value == null) return null;
        return value instanceof Enum<?> enumValue ? enumValue.name() : ProfileInfoModels.nonBlank(value.toString());
    }

    private static Long asLong(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    private static void logError(String message, Throwable throwable) {
        String detail = throwable == null
                ? "unknown"
                : throwable.getClass().getSimpleName() + ": " + sanitizeErrorSnippet(throwable.getMessage());
        try {
            Log.e(LOG_TAG, message + " (" + detail + ")");
        } catch (Throwable ignored) {
        }
    }

    private static final class HttpAttempt {
        final RestProfileData data;
        final boolean allowFallbackHost;

        HttpAttempt(RestProfileData data, boolean allowFallbackHost) {
            this.data = data;
            this.allowFallbackHost = allowFallbackHost;
        }
    }

    private static final class AsyncFetchState {
        RestProfileData restData;
        boolean loadingRest;
        AboutAccountData aboutData;
        boolean loadingAbout;

        AsyncFetchState(RestProfileData restData, boolean loadingRest, AboutAccountData aboutData, boolean loadingAbout) {
            this.restData = restData;
            this.loadingRest = loadingRest;
            this.aboutData = aboutData;
            this.loadingAbout = loadingAbout;
        }

        synchronized void finishRest(RestProfileData data) {
            this.restData = data;
            this.loadingRest = false;
        }

        synchronized void finishAbout(AboutAccountData data) {
            this.aboutData = data;
            this.loadingAbout = false;
        }
    }

    private static final class CacheSlot<T> {
        T value;
        boolean fetched;
        long storedAtMs;

        void set(T value, long nowMs) {
            this.value = value;
            this.fetched = true;
            this.storedAtMs = nowMs;
        }

        void clear() {
            this.value = null;
            this.fetched = false;
            this.storedAtMs = 0L;
        }
    }

    private static final class CachedProfileEntry {
        final CacheSlot<RestProfileData> rest = new CacheSlot<>();
        final CacheSlot<AboutAccountData> about = new CacheSlot<>();
    }

    // -------------------------------------------------------------------------
    // Patch-populated zero-reflection bridge stubs (replaced by MoreProfileInfoPatch)
    // -------------------------------------------------------------------------

    private static Object createMenuItem(String text) { return null; }
    private static Object getMenuItemClickEvent(Object menuItem) { return null; }
    private static List<?> getOverflowItems(Object menuItems) { return null; }
    private static Object copyMenuItemsWithOverflow(Object menuItems, Object overflowItems) { return menuItems; }
    private static Object emptyPersistentList() { return null; }
    private static boolean isPersistentList(Object value) { return false; }
    private static Object addToPersistentList(Object persistentList, Object item) { return null; }
    private static Object extractProfileUserFromPresenter(Object presenter) { return null; }
    private static Context extractContextFromPresenter(Object presenter) { return null; }

    // Patch-time bridge diagnostic status getters (Logcat only)
    private static String getSessionBridgeStatus() { return "unpatched"; }
    private static String getOkHttpBridgeStatus() { return "unpatched"; }
    private static String getGraphQlFallbackBridgeStatus() { return "unpatched"; }
    private static String getAboutProfileBridgeStatus() { return "unpatched"; }

    // First-party authenticated session & OkHttp bridges
    private static Object extractGraphQlClientFromPresenter(Object presenter) { return null; }
    private static Object extractCoroutineContextFromPresenter(Object presenter) { return null; }
    private static Object extractCallFactoryFromGraphQlClient(Object graphQlClient) { return null; }
    private static Object createAuthenticatedCall(Object callFactory, String url) { return null; }
    private static Object executeHttpCall(Object call) throws IOException { return null; }
    private static void cancelHttpCall(Object call) { }
    private static int getHttpResponseCode(Object response) { return -1; }
    private static String getHttpResponseHeader(Object response, String name) { return null; }
    private static InputStream openHttpResponseBodyStream(Object response) { return null; }
    private static String readHttpResponseBody(Object response) throws IOException { return null; }

    // Coroutine runtime & secondary GraphQL media_count fallback bridges
    private static Object getEmptyCoroutineContext() { return null; }
    private static Object executeMediaCountQuery(Object graphQlClient, String userId, Object continuation) { return null; }
    private static boolean isCoroutineSuspended(Object value) { return false; }
    private static Long extractMediaCountFromResult(Object result) { return null; }

    // Optional AboutProfileQuery bridges (invoked only when about_account is enabled)
    private static Object executeAboutProfileQuery(Object graphQlClient, String userId, Object continuation) { return null; }
    private static Object extractAboutProfileUserFromResult(Object result) { return null; }
    private static Object extractAboutProfileFromAboutUser(Object aboutUser) { return null; }
    private static String getAboutAccountBasedIn(Object aboutProfile) { return null; }
    private static Boolean getAboutLocationAccurate(Object aboutProfile) { return null; }
    private static String getAboutCreatedCountry(Object aboutProfile) { return null; }
    private static Boolean getAboutCreatedCountryAccurate(Object aboutProfile) { return null; }
    private static String getAboutSource(Object aboutProfile) { return null; }
    private static String getAboutVerifiedSinceMsec(Object aboutProfile) { return null; }
    private static Object getAboutUsernameChanges(Object aboutProfile) { return null; }
    private static String getAboutUsernameChangesCount(Object usernameChanges) { return null; }
    private static String getAboutUsernameChangesLastChangedMsec(Object usernameChanges) { return null; }
    private static String getAboutAffiliateUsername(Object aboutProfile) { return null; }
    private static String getAboutAffiliateUrl(Object aboutProfile) { return null; }
    private static Object getAboutVerificationInfo(Object aboutUser) { return null; }
    private static Boolean getAboutIsIdentityVerified(Object verificationInfo) { return null; }
    private static Object getAboutVerificationReason(Object verificationInfo) { return null; }
    private static Integer getAboutOverrideVerifiedYear(Object reason) { return null; }
    private static Object getAboutPrivacy(Object aboutUser) { return null; }
    private static Boolean getAboutIsSuspended(Object privacy) { return null; }

    // ProfileUser & sub-model field bridges
    private static Object getUserId(Object user) { return null; }
    private static String getUserScreenName(Object user) { return null; }
    private static String getUserName(Object user) { return null; }
    private static Object getUserVerifiedType(Object user) { return null; }
    private static Object getUserLabel(Object user) { return null; }
    private static String getUserProfileImageUrl(Object user) { return null; }
    private static String getUserProfileBannerUrl(Object user) { return null; }
    private static boolean getUserIsProtected(Object user) { return false; }
    private static Object getUserFriendship(Object user) { return null; }
    private static Object getUserCreatedAt(Object user) { return null; }
    private static Object getUserBirthdate(Object user) { return null; }
    private static String getUserLocation(Object user) { return null; }
    private static String getUserBioLanguage(Object user) { return null; }
    private static Object getUserWebsite(Object user) { return null; }
    private static Object getUserProfessional(Object user) { return null; }
    private static Object getUserRelationshipCounts(Object user) { return null; }
    private static Object getUserAffiliateCount(Object user) { return null; }
    private static Object getUserTweetCounts(Object user) { return null; }
    private static Object getUserHighlightsInfo(Object user) { return null; }
    private static Object getUserPublishedArticleCount(Object user) { return null; }
    private static Object getUserPinnedPostIds(Object user) { return null; }
    private static String getUserInterstitialType(Object user) { return null; }
    private static Boolean getUserCanReceiveGift(Object user) { return null; }
    private static Boolean getUserIsWithheld(Object user) { return null; }
    private static Object getUserCanPay(Object user) { return null; }
    private static Object getUserParodyLabel(Object user) { return null; }

    private static long getCountsFollowing(Object counts) { return 0L; }
    private static long getCountsFollowers(Object counts) { return 0L; }
    private static Object getCountsSuperFollowers(Object counts) { return null; }
    private static Object getCountsSubscriptions(Object counts) { return null; }

    private static Boolean getFriendshipFollowedByMe(Object f) { return null; }
    private static Boolean getFriendshipFollowingMe(Object f) { return null; }
    private static Boolean getFriendshipBlockedByMe(Object f) { return null; }
    private static Boolean getFriendshipBlockingMe(Object f) { return null; }
    private static Boolean getFriendshipMutedByMe(Object f) { return null; }
    private static Boolean getFriendshipMutingMe(Object f) { return null; }
    private static Boolean getFriendshipCanDm(Object f) { return null; }
    private static Boolean getFriendshipCanMediaTag(Object f) { return null; }
    private static Boolean getFriendshipWantRetweets(Object f) { return null; }
    private static Boolean getFriendshipFollowRequestPending(Object f) { return null; }
    private static Object getFriendshipPostNotificationType(Object f) { return null; }
    private static Boolean getFriendshipDmBlockingMe(Object f) { return null; }
    private static Boolean getFriendshipDmBlockedByMe(Object f) { return null; }
    private static Boolean getFriendshipSuperFollowingMe(Object f) { return null; }
    private static Boolean getFriendshipSuperFollowedByMe(Object f) { return null; }
    private static Boolean getFriendshipSuperFollowEligible(Object f) { return null; }
    private static Boolean getFriendshipLiveFollowedByMe(Object f) { return null; }

    private static Boolean getHighlightsCanHighlight(Object highlights) { return null; }
    private static Integer getHighlightsCount(Object highlights) { return null; }
    private static Object getProfessionalType(Object professional) { return null; }
    private static String getProfessionalCategory(Object professional) { return null; }
    private static String getWebsiteExpandedUrl(Object website) { return null; }
    private static String getWebsiteDisplayUrl(Object website) { return null; }
    private static Object getUserLabelType(Object userLabel) { return null; }
    private static String getUserLabelDescription(Object userLabel) { return null; }
}
