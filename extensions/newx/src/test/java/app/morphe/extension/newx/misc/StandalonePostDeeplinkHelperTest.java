/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import app.morphe.extension.crimera.settings.SettingsRegistry;
import app.morphe.extension.shared.settings.BooleanSetting;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Map;

public final class StandalonePostDeeplinkHelperTest {
    private enum TestHomeInjectionReferrer {
        PUSH,
        LINK,
        WIDGET,
    }

    @Before
    public void clearSettingsBefore() throws ReflectiveOperationException {
        clearSettings();
    }

    @After
    public void clearSettingsAfter() throws ReflectiveOperationException {
        clearSettings();
    }

    @Test
    public void suppressesBothLinkAndPushByDefaultWhenUnregistered() {
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.LINK));
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.PUSH));
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(null));
        assertFalse(StandalonePostDeeplinkHelper.filterLegacyHomeInjectionFlag(true));
        assertFalse(StandalonePostDeeplinkHelper.filterLegacyHomeInjectionFlag(false));
    }

    @Test
    public void suppressesBothLinkAndPushWhenBothTogglesEnabled() throws ReflectiveOperationException {
        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_DEEPLINKS, true);
        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_NOTIFICATIONS, true);

        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.LINK));
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.PUSH));
        assertFalse(StandalonePostDeeplinkHelper.filterLegacyHomeInjectionFlag(true));
    }

    @Test
    public void respectsIndependentLinkAndNotificationToggles() throws ReflectiveOperationException {
        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_DEEPLINKS, true);
        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_NOTIFICATIONS, false);

        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.LINK));
        assertSame(
                TestHomeInjectionReferrer.PUSH,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.PUSH)
        );

        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_DEEPLINKS, false);
        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_NOTIFICATIONS, true);

        assertSame(
                TestHomeInjectionReferrer.LINK,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.LINK)
        );
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.PUSH));
    }

    @Test
    public void preservesStockBehaviorWhenBothTogglesDisabled() throws ReflectiveOperationException {
        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_DEEPLINKS, false);
        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_NOTIFICATIONS, false);

        assertSame(
                TestHomeInjectionReferrer.LINK,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.LINK)
        );
        assertSame(
                TestHomeInjectionReferrer.PUSH,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.PUSH)
        );
        assertTrue(StandalonePostDeeplinkHelper.filterLegacyHomeInjectionFlag(true));
        assertFalse(StandalonePostDeeplinkHelper.filterLegacyHomeInjectionFlag(false));
    }

    @Test
    public void handlesFutureEnumValuesAndNonEnumObjectsSafely() throws ReflectiveOperationException {
        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_DEEPLINKS, true);
        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_NOTIFICATIONS, false);

        Object nonEnum = new Object();
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.WIDGET));
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(nonEnum));
        assertEquals("WIDGET", StandalonePostDeeplinkHelper.extractReferrerName(TestHomeInjectionReferrer.WIDGET));
        assertNull(StandalonePostDeeplinkHelper.extractReferrerName(nonEnum));
        assertNull(StandalonePostDeeplinkHelper.extractReferrerName(null));

        putBooleanSetting(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_DEEPLINKS, false);
        assertSame(
                TestHomeInjectionReferrer.WIDGET,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.WIDGET)
        );
        assertSame(nonEnum, StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(nonEnum));
    }

    @Test
    public void decisionTruthTableMatchesExpectedBehavior() {
        assertTrue(StandalonePostDeeplinkHelper.shouldSuppressHomeInjection("LINK", true, false));
        assertFalse(StandalonePostDeeplinkHelper.shouldSuppressHomeInjection("LINK", false, true));
        assertTrue(StandalonePostDeeplinkHelper.shouldSuppressHomeInjection("PUSH", false, true));
        assertFalse(StandalonePostDeeplinkHelper.shouldSuppressHomeInjection("PUSH", true, false));
        assertTrue(StandalonePostDeeplinkHelper.shouldSuppressHomeInjection("FUTURE", true, false));
        assertFalse(StandalonePostDeeplinkHelper.shouldSuppressHomeInjection("FUTURE", false, true));
        assertTrue(StandalonePostDeeplinkHelper.shouldSuppressHomeInjection(null, true, false));
        assertFalse(StandalonePostDeeplinkHelper.shouldSuppressHomeInjection(null, false, true));
    }

    private static void clearSettings() throws ReflectiveOperationException {
        settings().remove(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_DEEPLINKS);
        settings().remove(StandalonePostDeeplinkHelper.SETTING_STANDALONE_TWEET_NOTIFICATIONS);
    }

    private static void putBooleanSetting(String key, boolean value) throws ReflectiveOperationException {
        BooleanSetting setting = new BooleanSetting(key, true, false);
        settings().put(key, setting);
        setting.save(value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> settings() throws ReflectiveOperationException {
        Field field = SettingsRegistry.class.getDeclaredField("SETTINGS");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(null);
    }
}
