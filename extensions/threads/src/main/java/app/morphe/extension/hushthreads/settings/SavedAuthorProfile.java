/*
 * Copyright 2026 HushThreads contributors
 * https://github.com/SysAdminDoc/HushThreads
 */
package app.morphe.extension.hushthreads.settings;

import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;

import java.util.Locale;
import java.util.regex.Pattern;

import app.morphe.extension.shared.L10n;

/** A tap opens the public address saved for this author. Binding never looks up a profile. */
final class SavedAuthorProfile {
    private static final Pattern HANDLE = Pattern.compile("@[a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)*");
    private static final View.AccessibilityDelegate BUTTON = new View.AccessibilityDelegate() {
        @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(host, info);
            info.setClassName(Button.class.getName());
        }
    };

    private SavedAuthorProfile() {}

    static boolean validHandle(String author) {
        // Both archive writers include the @. A display name must never become a guessed handle.
        return author != null && author.length() <= 31 && HANDLE.matcher(author).matches();
    }

    /** Also returns the case-insensitive lookup key, without changing the spelling of the link. */
    static String bind(View avatar, View name, String author) {
        boolean valid = validHandle(author);
        View.OnClickListener click = valid ? v -> SavedProfilePage.open(v, author) : null;
        String label = valid ? L10n.f(avatar.getContext(), "Open Threads profile for %1$s", L10n.isolate(author)) : null;
        bindLink(avatar, click, label, View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        bindLink(name, click, label, View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        return valid ? author.toLowerCase(Locale.ROOT) : null;
    }

    private static void bindLink(View view, View.OnClickListener click, String label, int whenPlain) {
        view.setOnClickListener(click);
        view.setClickable(click != null); // Clearing a listener doesn't clear the recycled click action.
        view.setFocusable(click != null);
        view.setContentDescription(label);
        view.setAccessibilityDelegate(click == null ? null : BUTTON);
        view.setImportantForAccessibility(click == null ? whenPlain : View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }
}
