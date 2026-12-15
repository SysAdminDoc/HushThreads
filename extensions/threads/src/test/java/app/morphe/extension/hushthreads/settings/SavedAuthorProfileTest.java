/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.net.Uri;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import app.morphe.extension.shared.L10n;
import app.morphe.extension.shared.SettingsContextRule;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, qualifiers = "en")
public class SavedAuthorProfileTest {
    @Rule public final SettingsContextRule settingsContext = new SettingsContextRule();

    @Test public void tapOpensOnlyTheReboundAuthorsPublicPageAndBackClosesIt() {
        ActivityController<Activity> window = Robolectric.buildActivity(Activity.class).setup();
        ContextThemeWrapper host = new ContextThemeWrapper(window.get(), ScreenColors.THEME);
        SavedPostView.Comments comments = new SavedPostView.Comments(host);
        comments.setPost(SavedPostView.Post.parse("Replies\n- @first: A\n- @A.2_b: B\n- Anonymous\n"));
        ListView list = new ListView(host);
        SavedPostView.ReplyRow row = (SavedPostView.ReplyRow) comments.getView(0, null, list);
        window.get().setContentView(row);
        comments.getView(1, row, list);
        assertEquals("Open Threads profile for " + L10n.isolate("@A.2_b"), row.icon.getContentDescription());
        AccessibilityNodeInfo button = row.icon.createAccessibilityNodeInfo();
        assertEquals(Button.class.getName(), button.getClassName());
        assertTrue(button.isClickable());
        assertTrue(row.icon.performClick());
        SavedProfilePage page = (SavedProfilePage) ShadowDialog.getLatestDialog();
        WebView web = webIn(page.findViewById(android.R.id.content));
        String address = "https://www.threads.com/@A.2_b";
        assertEquals(address, Shadows.shadowOf(web).getLastLoadedUrl());
        assertTrue(page.accepts(Uri.parse(address + "/")));
        web.getWebViewClient().doUpdateVisitedHistory(web, "https://www.threads.com/%40A.2_b/?hl=en#profile", false);
        assertEquals(View.VISIBLE, web.getVisibility());
        for (String blocked : new String[]{"http://www.threads.com/@A.2_b", "https://www.threads.com.evil/@A.2_b",
                "https://www.threads.com@login.invalid/@A.2_b", "https://www.threads.com/login", address + "/post/1",
                "https://www.threads.com/@first", "intent://login", "content://local/post", "file:///post"}) {
            assertFalse(blocked, page.accepts(Uri.parse(blocked)));
        }
        // An SPA navigation must not reveal unrelated account/sign-in pages inside this window.
        web.getWebViewClient().doUpdateVisitedHistory(web, "https://www.threads.com/login", false);
        assertEquals(View.GONE, web.getVisibility());
        page.onBackPressed();
        assertFalse(page.isShowing());
        assertNull(Shadows.shadowOf(window.get()).getNextStartedActivity());
        assertTrue(row.name.performClick());
        ((SavedProfilePage) ShadowDialog.getLatestDialog()).onBackPressed();
        comments.getView(2, row, list);
        assertFalse(row.icon.performClick());
        assertFalse(row.icon.isFocusable());
        assertNull(row.icon.getContentDescription());
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, row.icon.getImportantForAccessibility());
        assertFalse(row.name.performClick());
        window.pause().stop().destroy();
    }

    private static WebView webIn(View root) {
        if (root instanceof WebView) return (WebView) root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            WebView found = webIn(((ViewGroup) root).getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }

    @Test public void unmarkedNamesAndMalformedHandlesNeverBecomeDestinations() {
        ActivityController<Activity> window = Robolectric.buildActivity(Activity.class).setup();
        TextView avatar = new TextView(window.get());
        for (String unsafe : new String[]{null, "", "@", "alex", "@two names", "@../other", "@foo%2fbar",
                "@alice?name=bob", "@alice#bob", "@@bob", "@alice@elsewhere.example", "@alice\n", "@a\u202Eb",
                "@.", "@a..b", "@1234567890123456789012345678901"}) {
            SavedAuthorProfile.bind(avatar, new TextView(window.get()), unsafe);
            assertFalse(unsafe, avatar.performClick());
            assertNull(unsafe, avatar.getContentDescription());
        }
        window.pause().stop().destroy();
    }
}
