/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import androidx.annotation.Nullable;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.newx.settings.NewXLogger;

/**
 * Prevents NewX tweet deep links and tweet notifications from injecting posts into the Home
 * ("For You") timeline so they route directly to the standalone Post Detail screen instead.
 */
public final class StandalonePostDeeplinkHelper {
    static final String SETTING_STANDALONE_TWEET_DEEPLINKS = "newx.links.standalone_tweet_deeplinks";
    static final String SETTING_STANDALONE_TWEET_NOTIFICATIONS = "newx.links.standalone_tweet_notifications";

    static final String REFERRER_LINK = "LINK";
    static final String REFERRER_PUSH = "PUSH";

    private StandalonePostDeeplinkHelper() {
    }

    /**
     * Filters the {@code HomeInjectionReferrer} passed into NewX's post-detail deep-link route
     * builder. Returning {@code null} bypasses Home-timeline status injection and routes directly
     * to standalone {@code PostDetailArgs.FromId} (or standalone video playback for {@code /video/1}
     * links without pushing a Home-injected wrapper underneath).
     */
    @Nullable
    public static Object filterHomeInjectionReferrer(@Nullable Object referrer) {
        if (referrer == null) {
            return null;
        }
        try {
            return filterHomeInjectionReferrer(
                    referrer,
                    isStandaloneDeeplinksEnabled(),
                    isStandaloneNotificationsEnabled()
            );
        } catch (Throwable t) {
            NewXLogger.printException(
                    () -> "Failed to evaluate standalone post deep-link setting",
                    t
            );
            return referrer;
        }
    }

    @Nullable
    static Object filterHomeInjectionReferrer(
            @Nullable Object referrer,
            boolean standaloneDeeplinksEnabled,
            boolean standaloneNotificationsEnabled
    ) {
        if (referrer == null) {
            return null;
        }
        String referrerName = extractReferrerName(referrer);
        boolean suppress = shouldSuppressHomeInjection(
                referrerName,
                standaloneDeeplinksEnabled,
                standaloneNotificationsEnabled
        );
        return suppress ? null : referrer;
    }

    /**
     * Fallback gate for older NewX builds whose post-detail deep-link route builder accepts a
     * {@code boolean} home-injection flag instead of {@code HomeInjectionReferrer}.
     */
    public static boolean filterLegacyHomeInjectionFlag(boolean shouldInjectIntoHome) {
        if (!shouldInjectIntoHome) {
            return false;
        }
        try {
            return filterLegacyHomeInjectionFlag(shouldInjectIntoHome, isStandaloneDeeplinksEnabled());
        } catch (Throwable t) {
            NewXLogger.printException(
                    () -> "Failed to evaluate legacy standalone post deep-link setting",
                    t
            );
            return shouldInjectIntoHome;
        }
    }

    static boolean filterLegacyHomeInjectionFlag(
            boolean shouldInjectIntoHome,
            boolean standaloneDeeplinksEnabled
    ) {
        return shouldInjectIntoHome && !standaloneDeeplinksEnabled;
    }

    @Nullable
    static String extractReferrerName(@Nullable Object referrer) {
        if (referrer instanceof Enum<?> enumReferrer) {
            return enumReferrer.name();
        }
        return null;
    }

    static boolean shouldSuppressHomeInjection(
            @Nullable String referrerName,
            boolean standaloneDeeplinksEnabled,
            boolean standaloneNotificationsEnabled
    ) {
        if (REFERRER_PUSH.equals(referrerName)) {
            return standaloneNotificationsEnabled;
        }
        if (REFERRER_LINK.equals(referrerName)) {
            return standaloneDeeplinksEnabled;
        }
        // Any future non-null HomeInjectionReferrer value follows the external deep-link toggle so
        // new referrers cannot silently re-enable Home injection.
        return standaloneDeeplinksEnabled;
    }

    private static boolean isStandaloneDeeplinksEnabled() {
        return SettingsRegistry.getBooleanOrDefault(SETTING_STANDALONE_TWEET_DEEPLINKS, true);
    }

    private static boolean isStandaloneNotificationsEnabled() {
        return SettingsRegistry.getBooleanOrDefault(SETTING_STANDALONE_TWEET_NOTIFICATIONS, true);
    }
}
