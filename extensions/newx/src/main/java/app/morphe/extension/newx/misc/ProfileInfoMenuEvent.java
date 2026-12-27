/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

/**
 * Marker event dispatched when the user taps the injected "Profile info" item in the
 * NewX profile overflow menu. At patch time, {@code MoreProfileInfoPatch} adds NewX's
 * resolved {@code ProfileHeaderEvent} interface to this class so it can be placed directly
 * inside {@code ProfileMenuItem.clickEvent} and intercepted in {@code ProfileHeaderPresenter}.
 */
@SuppressWarnings("unused")
public final class ProfileInfoMenuEvent {
    public static final ProfileInfoMenuEvent INSTANCE = new ProfileInfoMenuEvent();

    private ProfileInfoMenuEvent() {
    }
}
