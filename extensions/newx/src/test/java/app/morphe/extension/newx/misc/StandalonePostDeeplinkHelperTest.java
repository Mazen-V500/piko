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

import org.junit.Test;

public final class StandalonePostDeeplinkHelperTest {
    private enum TestHomeInjectionReferrer {
        PUSH,
        LINK,
        WIDGET,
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
    public void suppressesBothLinkAndPushWhenBothTogglesEnabled() {
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.LINK, true, true));
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.PUSH, true, true));
        assertFalse(StandalonePostDeeplinkHelper.filterLegacyHomeInjectionFlag(true, true));
    }

    @Test
    public void respectsIndependentLinkAndNotificationToggles() {
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.LINK, true, false));
        assertSame(
                TestHomeInjectionReferrer.PUSH,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.PUSH, true, false)
        );

        assertSame(
                TestHomeInjectionReferrer.LINK,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.LINK, false, true)
        );
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.PUSH, false, true));
    }

    @Test
    public void preservesStockBehaviorWhenBothTogglesDisabled() {
        assertSame(
                TestHomeInjectionReferrer.LINK,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.LINK, false, false)
        );
        assertSame(
                TestHomeInjectionReferrer.PUSH,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.PUSH, false, false)
        );
        assertTrue(StandalonePostDeeplinkHelper.filterLegacyHomeInjectionFlag(true, false));
        assertFalse(StandalonePostDeeplinkHelper.filterLegacyHomeInjectionFlag(false, false));
    }

    @Test
    public void handlesFutureEnumValuesAndNonEnumObjectsSafely() {
        Object nonEnum = new Object();
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.WIDGET, true, false));
        assertNull(StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(nonEnum, true, false));
        assertEquals("WIDGET", StandalonePostDeeplinkHelper.extractReferrerName(TestHomeInjectionReferrer.WIDGET));
        assertNull(StandalonePostDeeplinkHelper.extractReferrerName(nonEnum));
        assertNull(StandalonePostDeeplinkHelper.extractReferrerName(null));

        assertSame(
                TestHomeInjectionReferrer.WIDGET,
                StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(TestHomeInjectionReferrer.WIDGET, false, false)
        );
        assertSame(nonEnum, StandalonePostDeeplinkHelper.filterHomeInjectionReferrer(nonEnum, false, false));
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
}
