/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.newx.misc;

import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * Marker message action injected into NewX's X Chat long-press action menu for edited messages.
 *
 * <p>At patch time, {@code XChatEditHistoryPatch} rewrites this class's superclass from
 * {@code java.lang.Object} to NewX's resolved {@code MessageAction} abstract base class (and
 * retargets the constructor's {@code super()} call) so instances can live directly inside the
 * native {@code List<MessageAction>} rendered by both the XDS bottom-sheet tray and the legacy
 * message action menu.
 */
@SuppressWarnings("unused")
public final class XChatEditHistoryAction {
    @Nullable
    public final Object message;

    public XChatEditHistoryAction(@Nullable Object message) {
        this.message = message;
    }

    @Override
    public boolean equals(@Nullable Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof XChatEditHistoryAction action)) {
            return false;
        }
        return Objects.equals(message, action.message);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(message);
    }
}
