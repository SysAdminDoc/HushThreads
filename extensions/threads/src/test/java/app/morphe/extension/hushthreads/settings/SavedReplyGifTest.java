/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.function.Consumer;

import app.morphe.extension.shared.SettingsContextRule;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, qualifiers = "en")
public class SavedReplyGifTest {
    @Rule public final SettingsContextRule settingsContext = new SettingsContextRule();
    private static final String FIRST = "https://media.giphy.com/media/cat/giphy.gif";
    private static final String SECOND = "https://media.tenor.com/second/cat.webp?x=2%2F1";

    @Test public void onlyDirectMediaLinksInCommentTextBecomePreviews() {
        SavedReplyGif.Preview preview = SavedReplyGif.preview("Look at https://giphy.com/search/cats then (" + SECOND + ").", null);
        assertEquals(SECOND, preview.url);
        assertEquals("Look at https://giphy.com/search/cats then.", preview.caption);
        assertEquals("", SavedReplyGif.preview(FIRST, null).caption);
        assertEquals("before\nafter", SavedReplyGif.preview("before\n" + FIRST + "\nafter", null).caption);
        assertEquals("before after " + SECOND, SavedReplyGif.preview("before " + FIRST + " after " + SECOND, null).caption);
        assertEquals("same", SavedReplyGif.preview(FIRST + " same " + FIRST, FIRST).caption);
        assertNull(SavedReplyGif.preview("https://bad.test/redirect?to=" + FIRST, null));
        assertNull(SavedReplyGif.preview("https://giphy.com/gifs/cat https://tenor.com/view/cat-123", null));
        assertNull(SavedReplyGif.preview("https://media.tenor.com/an-opaque-path", null));
    }

    @Test public void scrollingStartsVisibleGifWithoutTapAndStopsItWhenClippedOrDetached() {
        try (Screen s = new Screen()) {
            s.attach();
            assertEquals(0, s.requests.size()); // Bound and attached, but below the viewport.
            s.showGif();
            assertEquals(1, s.requests.size());
            Playback first = new Playback();
            s.requests.get(0).done.accept(first);
            s.gif.bind(FIRST);
            s.layout();
            assertEquals(1, s.requests.size());
            assertTrue(first.isRunning());
            s.scroll(0);
            assertFalse(first.isRunning());
            s.showGif();
            assertEquals(2, s.requests.size());
            Request clipped = s.requests.get(1);
            s.root.removeView(s.scroll);
            assertTrue(clipped.cancelled);
            Playback late = new Playback();
            clipped.done.accept(late);
            assertFalse(late.isRunning());
        }
    }

    @Test public void narrowAndWideGifsStartAtCaptionEdgeAndFitTheReplyColumn() {
        try (Screen s = new Screen()) {
            s.attach();
            s.showGif();
            for (int width : new int[]{50, 500}) {
                if (width == 500) {
                    s.gif.bind(SECOND);
                    s.layout();
                }
                s.requests.get(s.requests.size() - 1).done.accept(new Playback() {
                    @Override public int getIntrinsicWidth() { return width; }
                    @Override public int getIntrinsicHeight() { return 100; }
                });
                s.layout();
                ImageView image = (ImageView) s.visibleDescription("Animated GIF");
                assertEquals(0, image.getLeft());
                assertEquals(Math.min(s.gif.getWidth(), Math.round(image.getHeight() * width / 100f)), image.getWidth());
                android.graphics.RectF pixels = new android.graphics.RectF(0, 0, width, 100);
                image.getImageMatrix().mapRect(pixels);
                assertEquals(0f, pixels.left, 0.5f);
                assertEquals(image.getWidth(), pixels.right, 0.5f);
                assertEquals(width / 100f, pixels.width() / pixels.height(), 0.01f);
            }
        }
    }

    @Test public void previewsOffShowsOnlyTheSourceAndNeverStartsTheLoader() {
        Settings.SAVED_AUTO_GIFS.save(false);
        try (Screen s = new Screen()) {
            s.attach();
            s.showGif();
            assertTrue(s.requests.isEmpty());
            assertEquals(1, s.visibleText(FIRST).size());
            assertTrue(s.visibleText("GIF couldn’t load. Retry").isEmpty());
            Settings.SAVED_AUTO_GIFS.save(true);
            s.gif.bind(FIRST);
            s.layout();
            assertEquals(1, s.requests.size());
            assertTrue(s.visibleText(FIRST).isEmpty());
            Settings.SAVED_AUTO_GIFS.save(false);
            s.gif.bind(FIRST);
            assertTrue(s.requests.get(0).cancelled);
            Playback late = new Playback();
            s.requests.get(0).done.accept(late);
            assertFalse(late.isRunning());
            assertEquals(1, s.visibleText(FIRST).size());
        } finally {
            Settings.SAVED_AUTO_GIFS.resetToDefault();
        }
    }

    @Test public void recycledRowsIgnoreLateCompletionAndFailuresRequireExplicitRetry() {
        try (Screen s = new Screen()) {
            s.attach();
            s.showGif();
            Request old = s.requests.get(0);
            s.gif.bind(SECOND);
            s.layout();
            assertTrue(old.cancelled);
            Request current = s.requests.get(1);
            assertEquals(SECOND, current.address);
            Playback stale = new Playback();
            old.done.accept(stale);
            assertFalse(stale.isRunning());
            assertTrue(s.visibleText(SECOND).isEmpty());
            current.done.accept(null);
            s.gif.bind(SECOND);
            s.scroll(0);
            s.showGif();
            assertEquals(2, s.requests.size());
            assertEquals(1, s.visibleText(SECOND).size());
            assertTrue(s.visibleText(FIRST).isEmpty());
            assertTrue(s.visibleText("GIF couldn’t load. Retry").get(0).performClick());
            assertTrue(s.visibleText(SECOND).isEmpty());
            assertEquals(SECOND, s.requests.get(2).address);
            Playback fresh = new Playback();
            s.requests.get(2).done.accept(fresh);
            assertTrue(fresh.isRunning());
            assertTrue(s.visibleText(SECOND).isEmpty());
            s.gif.bind(null);
            assertFalse(fresh.isRunning());
            assertEquals(View.GONE, s.gif.getVisibility());
        }
    }

    private static class Playback extends ColorDrawable implements Animatable {
        boolean running;
        @Override public void start() { running = true; }
        @Override public void stop() { running = false; }
        @Override public boolean isRunning() { return running; }
    }

    private static class Request {
        final String address;
        final Consumer<Drawable> done;
        boolean cancelled;
        Request(String address, Consumer<Drawable> done) { this.address = address; this.done = done; }
    }

    private static class Screen implements AutoCloseable {
        final ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        final Activity activity = controller.get();
        final android.app.Dialog dialog = new android.app.Dialog(activity);
        final FrameLayout root = new FrameLayout(activity);
        final ScrollView scroll = new ScrollView(activity);
        final ArrayList<Request> requests = new ArrayList<>();
        final SavedReplyGif gif = new SavedReplyGif(activity, (url, done) -> {
            Request request = new Request(url, done);
            requests.add(request);
            return () -> request.cancelled = true;
        });

        View visibleDescription(String description) {
            ArrayList<View> hits = new ArrayList<>();
            gif.findViewsWithText(hits, description, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            return hits.get(0);
        }

        ArrayList<View> visibleText(String text) {
            ArrayList<View> hits = new ArrayList<>();
            gif.findViewsWithText(hits, text, View.FIND_VIEWS_WITH_TEXT);
            hits.removeIf(v -> !v.isShown());
            return hits;
        }

        void attach() {
            LinearLayout column = new LinearLayout(activity);
            column.setOrientation(LinearLayout.VERTICAL);
            column.addView(new View(activity), 200, 400);
            gif.bind(FIRST);
            column.addView(gif, 200, -2);
            scroll.addView(column);
            root.addView(scroll, 200, 100);
            dialog.setContentView(root);
            dialog.show();
            layout();
            // Robolectric 4.17 attaches and lays out this dialog but has no WindowManager
            // visibility notification: AttachInfo.mWindowVisibility otherwise stays GONE.
            Object attachInfo = org.robolectric.util.ReflectionHelpers.getField(root, "mAttachInfo");
            org.robolectric.util.ReflectionHelpers.setField(attachInfo, "mWindowVisibility", View.VISIBLE);
            root.dispatchWindowVisibilityChanged(View.VISIBLE);
            layout();
        }

        void layout() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }
        void showGif() {
            scroll(gif.getTop());
            android.graphics.Rect rect = new android.graphics.Rect();
            assertTrue("GIF must be visible: attached=" + gif.isAttachedToWindow() + " shown=" + gif.isShown()
                    + " window=" + gif.getWindowVisibility() + " top=" + gif.getTop() + " height=" + gif.getHeight()
                    + " scroll=" + scroll.getScrollY() + " viewport=" + scroll.getHeight(),
                    gif.getGlobalVisibleRect(rect) && !rect.isEmpty() && gif.isAttachedToWindow() && gif.isShown()
                            && gif.getWindowVisibility() == View.VISIBLE && !gif.isTemporarilyDetached());
        }
        void scroll(int offset) {
            scroll.scrollTo(0, offset);
            scroll.invalidate();
            layout();
            // Robolectric's idle looper does not draw the frame that dispatches post-scroll
            // layout notifications. Use the real tree and its real clip geometry.
            scroll.getViewTreeObserver().dispatchOnGlobalLayout();
        }
        @Override public void close() {
            dialog.dismiss();
            controller.pause().stop().destroy();
        }
    }
}
