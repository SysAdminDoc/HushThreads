/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowSystemClock;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, qualifiers = "en")
public class SavedAvatarTest {
    @Test public void onlyVisibleAvatarsFetchAndVariantsOfOneHandleShareAndRefreshOnePhoto() {
        try (Screen s = new Screen()) {
            SavedAvatar first = s.add("@One", 0);
            SavedAvatar second = s.add("@ONE", 32);
            SavedAvatar clipped = s.add("@outside", 2000);
            assertTrue(s.workers.getQueue().isEmpty());
            s.attach();
            assertEquals(1, s.workers.getQueue().size());
            s.finishNext();
            assertEquals(Collections.singletonList("@one"), s.lookups);
            assertSame(s.answer, drawn(first));
            assertSame(s.answer, drawn(second));
            assertNull(drawn(clipped));

            SavedAvatar later = s.add("@one", 64);
            s.frame();
            assertSame(s.answer, drawn(later));
            assertTrue(s.workers.getQueue().isEmpty());
            ShadowSystemClock.advanceBy(Duration.ofMinutes(31));
            s.answer = bitmap();
            s.frame();
            assertNull(drawn(first)); // Do not keep drawing the expired photo during refresh.
            assertEquals(1, s.workers.getQueue().size());
            s.finishNext();
            assertSame(s.answer, drawn(first));
            assertSame(s.answer, drawn(later));
        }
    }

    @Test public void recycledAndDetachedAvatarsIgnoreLateCompletionsAndDropUnusedQueuedWork() {
        try (Screen s = new Screen()) {
            SavedAvatar row = s.add("@old", 0);
            SavedAvatar twin = s.add("@old", 32);
            s.attach();
            Runnable old = s.workers.getQueue().remove(); // Already taken by a worker.
            s.bind(row, "@new");
            s.root.removeView(twin);
            SavedAvatar discarded = s.add("@discarded", 32);
            s.frame();
            s.root.removeView(discarded);
            s.complete(old);
            assertNull(drawn(row));
            assertNull(drawn(twin));
            assertEquals(1, s.workers.getQueue().size());
            s.answer = bitmap();
            s.finishNext();
            assertEquals(Arrays.asList("@old", "@new"), s.lookups);
            assertSame(s.answer, drawn(row));
            s.bind(row, "Anonymous");
            assertNull(drawn(row));
            s.frame();
            assertTrue(s.workers.getQueue().isEmpty());
        }
    }

    @Test public void optingOutPreventsLookupAndHidesEvenACachedPhoto() {
        try (Screen s = new Screen()) {
            s.enabled = false;
            SavedAvatar row = s.add("@known", 0);
            s.attach();
            assertTrue(s.workers.getQueue().isEmpty());
            s.enabled = true;
            s.frame();
            s.enabled = false; // Opt out after scheduling, before the network worker begins.
            s.finishNext();
            assertTrue(s.lookups.isEmpty());
            assertNull(drawn(row));
            s.enabled = true;
            s.frame();
            s.finishNext();
            assertSame(s.answer, drawn(row));
            s.enabled = false;
            s.frame();
            assertNull(drawn(row));
            assertTrue(s.workers.getQueue().isEmpty());
        }
    }

    @Test public void missingAndOfflineProfilesKeepInitialsWithoutRetryingOnEachBind() {
        try (Screen s = new Screen()) {
            s.answer = null;
            SavedAvatar missing = s.add("@missing", 0);
            SavedAvatar offline = s.add("@offline", 32);
            s.attach();
            s.finishNext();
            s.finishNext();
            s.root.removeView(missing);
            s.root.removeView(offline);
            missing = s.add("@MISSING", 0);
            offline = s.add("@OFFLINE", 32);
            s.frame();
            assertTrue(s.workers.getQueue().isEmpty());
            assertNull(drawn(missing));
            assertNull(drawn(offline));
            assertEquals("M", missing.getText().toString());
            assertEquals("O", offline.getText().toString());
            ShadowSystemClock.advanceBy(Duration.ofMinutes(3));
            s.answer = bitmap();
            s.frame();
            s.finishNext();
            s.finishNext();
            assertSame(s.answer, drawn(missing));
            assertEquals(4, s.lookups.size());
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void coldOfflineViewRestoresTheLastSuccessfulRefreshButNeverFetchesAMissingAuthor() {
        try (Screen s = new Screen()) {
            s.keep = true;
            s.answer = thumbnail(Color.RED);
            s.add("@A.one", 0);
            s.attach();
            s.finishNext();
            s.answer = thumbnail(Color.BLUE);
            ShadowSystemClock.advanceBy(Duration.ofMinutes(31));
            s.frame();
            s.finishNext();
        }
        // A new store has neither the previous result nor a way to look up the photo offline.
        try (Screen s = new Screen()) {
            s.keep = true;
            s.enabled = false;
            SavedAvatar known = s.add("@a.ONE", 0);
            SavedAvatar missing = s.add("@missing", 32);
            s.attach();
            assertNull(drawn(known));
            s.finishNext();
            s.finishNext();
            assertColor(Color.BLUE, known);
            assertNull(drawn(missing));
            assertTrue(s.lookups.isEmpty());

            s.enabled = true; // Neither the local hit nor the local miss suppresses an allowed GET.
            s.unavailable = true;
            s.frame();
            assertColor(Color.BLUE, known);
            s.finishNext();
            s.finishNext();
            assertEquals(Arrays.asList("@a.one", "@missing"), s.lookups);
            assertColor(Color.BLUE, known);
            assertNull(drawn(missing));

            s.keep = false; // Network-only must not use the prior disk hit on another failed GET.
            s.frame();
            assertNull(drawn(known));
            s.finishNext();
            s.finishNext();
            assertNull(drawn(known));
        }
        try (Screen s = new Screen()) {
            s.enabled = false;
            SavedAvatar known = s.add("@A.one", 0);
            s.attach();
            assertNull(drawn(known));
            assertTrue(s.workers.getQueue().isEmpty());
            s.keep = true; // Neither disabling retention nor the failed refreshes deleted the file.
            s.frame();
            s.finishNext();
            assertColor(Color.BLUE, known);
            assertTrue(s.lookups.isEmpty());
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void enablingRetentionPromotesOnlyVisibleMemoryPreviewsWithoutAnotherLookup() {
        try (Screen s = new Screen()) {
            s.answer = thumbnail(Color.GREEN);
            SavedAvatar visible = s.add("@visible", 0);
            SavedAvatar departed = s.add("@departed", 32);
            s.attach();
            s.finishNext();
            s.finishNext();
            s.root.removeView(departed);
            s.keep = true;
            s.enabled = false;
            s.frame();
            s.finishNext();
            assertSame(s.answer, drawn(visible));
            assertEquals(Arrays.asList("@visible", "@departed"), s.lookups);
            assertTrue(s.workers.getQueue().isEmpty());
        }
        try (Screen s = new Screen()) {
            s.keep = true;
            s.enabled = false;
            SavedAvatar visible = s.add("@VISIBLE", 0);
            SavedAvatar departed = s.add("@departed", 32);
            s.attach();
            s.finishNext();
            s.finishNext();
            assertColor(Color.GREEN, visible);
            assertNull(drawn(departed));
            assertTrue(s.lookups.isEmpty());
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void recycledRowsIgnoreLateDiskPreviewsAndDisablingKeepDuringRefreshPreservesOldFile() {
        try (Screen s = new Screen()) {
            s.keep = true;
            s.answer = thumbnail(Color.RED);
            s.add("@original", 0);
            s.attach();
            s.finishNext();
        }
        try (Screen s = new Screen()) {
            s.keep = true;
            s.answer = null;
            SavedAvatar row = s.add("@original", 0);
            s.attach();
            // Both the disk preview and the missing lookup's fallback are queued for this row.
            s.workers.getQueue().remove().run();
            s.bind(row, "@replacement");
            s.frame();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertNull(drawn(row));
            s.finishNext();
            assertNull(drawn(row));

            ShadowSystemClock.advanceBy(Duration.ofMinutes(3));
            s.bind(row, "@original");
            s.answer = thumbnail(Color.BLUE);
            s.duringLookup = () -> s.keep = false;
            s.frame();
            s.finishNext();
            assertEquals(Arrays.asList("@original", "@replacement", "@original"), s.lookups);
        }
        try (Screen s = new Screen()) {
            s.keep = true;
            s.enabled = false;
            SavedAvatar row = s.add("@original", 0);
            s.attach();
            s.finishNext();
            assertColor(Color.RED, row);
            assertTrue(s.lookups.isEmpty());
        }
    }

    private static Bitmap thumbnail(int color) {
        Bitmap bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        return bitmap;
    }

    private static void assertColor(int color, SavedAvatar row) {
        Bitmap photo = drawn(row);
        assertNotNull(photo);
        assertEquals(color, photo.getPixel(0, 0));
    }

    private static Bitmap bitmap() { return Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888); }

    private static Bitmap drawn(SavedAvatar avatar) {
        class Capture extends Canvas {
            Bitmap photo;
            @Override public void drawBitmap(Bitmap image, Rect source, Rect dest, Paint paint) {
                photo = image;
                assertEquals(image.getHeight() == 16 ? new Rect(0, 0, 16, 16) : new Rect(2, 0, 14, 12), source);
                assertEquals(new Rect(0, 0, 32, 32), dest);
            }
        }
        Capture capture = new Capture();
        avatar.onDraw(capture);
        return capture.photo;
    }

    private static final class Screen implements AutoCloseable {
        final ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        final Activity activity = controller.get();
        final FrameLayout root = new FrameLayout(activity);
        final ArrayList<String> lookups = new ArrayList<>();
        boolean enabled = true, keep, unavailable;
        Runnable duringLookup;
        Bitmap answer = bitmap();
        // Control when a job starts and when its posted completion reaches the UI, without sleeps.
        final ThreadPoolExecutor workers = new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(16)) {
            @Override public void execute(Runnable work) { getQueue().add(work); }
        };
        final SavedAvatar.Store store = new SavedAvatar.Store(handle -> {
            lookups.add(handle);
            if (duringLookup != null) duringLookup.run();
            if (unavailable || "@offline".equals(handle)) throw new IOException();
            return answer;
        }, workers, () -> enabled, () -> keep);

        void bind(SavedAvatar avatar, String author) {
            avatar.bind(new TextView(activity), author);
        }

        SavedAvatar add(String author, int top) {
            SavedAvatar avatar = new SavedAvatar(activity, store);
            bind(avatar, author);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(32, 32);
            params.topMargin = top;
            root.addView(avatar, params);
            return avatar;
        }

        void attach() {
            activity.setContentView(root);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            // Like the saved GIF fixture, deliver the window visibility signal normally sent by Android.
            Object attached = org.robolectric.util.ReflectionHelpers.getField(root, "mAttachInfo");
            org.robolectric.util.ReflectionHelpers.setField(attached, "mWindowVisibility", View.VISIBLE);
            root.dispatchWindowVisibilityChanged(View.VISIBLE);
            frame();
        }

        void frame() {
            int dimension = View.MeasureSpec.makeMeasureSpec(128, View.MeasureSpec.EXACTLY);
            root.measure(dimension, dimension);
            root.layout(0, 0, 128, 128);
            root.getViewTreeObserver().dispatchOnPreDraw();
        }

        void finishNext() { complete(workers.getQueue().remove()); }
        void complete(Runnable job) {
            job.run();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }

        @Override public void close() {
            controller.pause().stop().destroy();
            workers.shutdownNow();
        }
    }
}
