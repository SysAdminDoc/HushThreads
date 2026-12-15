/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.settings;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import app.morphe.extension.shared.L10n;

/** A saved author's initial remains the fallback and the profile link remains the same view. */
final class SavedAvatar extends TextView implements ViewTreeObserver.OnPreDrawListener {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Paint FILTER = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static final int ONLINE = 1, KEEP = 2;
    private static final long PHOTO_TTL = TimeUnit.MINUTES.toMillis(30);
    private static final long RETRY = TimeUnit.MINUTES.toMillis(2);
    private static final Store SHARED = new Store(SavedAvatarLookup::load, workers(),
            () -> Settings.SAVED_PROFILE_PHOTOS.get(), () -> Settings.SAVED_KEEP_AVATARS.get());

    interface Lookup { Bitmap load(String handle) throws IOException; }

    private static final class Result {
        final int mode;
        final Bitmap photo;
        final long expires;

        Result(int mode, Bitmap photo, long ttl) {
            this.mode = mode;
            this.photo = photo;
            expires = SystemClock.elapsedRealtime() + ttl;
        }

        boolean fresh() { return SystemClock.elapsedRealtime() < expires; }
    }

    /** Disk and network run on workers; only the main thread touches views, cache and subscriptions. */
    static final class Store {
        private final Lookup lookup;
        private final ThreadPoolExecutor workers;
        private final BooleanSupplier online, keep;
        private final HashMap<String, Request> pending = new HashMap<>();
        private final LruCache<String, Result> cache = new LruCache<String, Result>(4 * 1024 * 1024) {
            @Override protected int sizeOf(String key, Result result) {
                // Bound the number of absent and tiny photos as well as the retained pixel memory.
                return Math.max(16 * 1024, result.photo == null ? 0 : result.photo.getAllocationByteCount());
            }
        };

        Store(Lookup lookup, ThreadPoolExecutor workers, BooleanSupplier online, BooleanSupplier keep) {
            this.lookup = lookup;
            this.workers = workers;
            this.online = online;
            this.keep = keep;
        }

        private int currentMode() {
            return (online.getAsBoolean() ? ONLINE : 0) | (keep.getAsBoolean() ? KEEP : 0);
        }

        private final class Request implements Runnable {
            final String handle;
            final Context context;
            final int mode;
            final Result previous;
            final ArrayList<SavedAvatar> waiting = new ArrayList<>(1);

            Request(SavedAvatar avatar, int mode, Result previous) {
                this.handle = avatar.handle;
                this.context = avatar.getContext().getApplicationContext();
                this.mode = mode;
                this.previous = previous;
            }

            @Override public void run() {
                Result ready = load();
                MAIN.post(() -> finish(ready));
            }

            private Result load() {
                if (mode != currentMode()) return null; // Permissions changed while queued.
                Bitmap saved = null;
                if ((mode & KEEP) != 0) {
                    if (previous != null && previous.photo != null) {
                        saved = previous.photo;
                        if (previous.mode == ONLINE) {
                            // Retention was enabled after a memory-only preview. Keep that image,
                            // even if online lookups are now off; no second GET is necessary.
                            SavedAvatarSnapshots.write(context, handle, saved, keep);
                            if (previous.fresh()) return new Result(mode, saved, PHOTO_TTL);
                        }
                    } else {
                        saved = SavedAvatarSnapshots.read(context, handle);
                        if (saved != null && (mode & ONLINE) != 0) {
                            // Later rows may show the same thumbnail immediately, but must still
                            // subscribe to the in-flight refresh rather than treating it as final.
                            Result preview = new Result(mode, saved, 0);
                            MAIN.post(() -> {
                                if (mode != currentMode()) return;
                                cache.put(handle, preview);
                                for (SavedAvatar avatar : waiting) avatar.show(preview);
                            });
                        }
                    }
                }
                if ((mode & ONLINE) == 0) return new Result(mode, saved, saved == null ? RETRY : PHOTO_TTL);
                if (!online.getAsBoolean()) return null;
                try {
                    Bitmap photo = lookup.load(handle);
                    if (photo != null) {
                        if ((mode & KEEP) != 0) SavedAvatarSnapshots.write(context, handle, photo, keep);
                        return new Result(mode, photo, PHOTO_TTL);
                    }
                } catch (IOException | SecurityException unavailable) {
                    // Don't erase the last seen picture or log the author's identity.
                }
                return new Result(mode, saved, RETRY);
            }

            private void finish(Result result) {
                pending.remove(handle);
                int current = currentMode();
                boolean usable = result != null && mode == current;
                // A lookup already in flight when retention was enabled is still eligible for
                // promotion by a visible row. An offline snapshot is never an online-only hit.
                if (usable || (result != null && mode == ONLINE && result.photo != null && (current & KEEP) != 0)) {
                    cache.put(handle, result);
                }
                for (SavedAvatar avatar : waiting) {
                    avatar.request = null;
                    avatar.show(usable ? result : null);
                    if (!usable) avatar.invalidate(); // Re-evaluate the new options next frame.
                }
                waiting.clear();
            }
        }

        private void subscribe(SavedAvatar avatar, int mode) {
            String handle = avatar.handle;
            Result hit = cache.get(handle);
            // A long-lived row can still display its memory-only preview after LRU eviction.
            if (hit == null && avatar.result != null && avatar.result.mode == ONLINE) hit = avatar.result;
            if (hit != null && mode == hit.mode && hit.fresh()) {
                avatar.show(hit);
                return;
            }
            // Only retention permits using a prior mode's photo while this request runs.
            avatar.show((mode & KEEP) != 0 && hit != null && hit.photo != null
                    ? (hit.mode == mode ? hit : new Result(mode, hit.photo, PHOTO_TTL)) : null);
            Request request = pending.get(handle);
            if (request == null) {
                request = new Request(avatar, mode, hit);
                try {
                    workers.execute(request);
                } catch (RejectedExecutionException busy) {
                    // The queue filled with other visible handles; give this one another chance.
                    avatar.show(new Result(mode, avatar.result == null ? null : avatar.result.photo, 1000));
                    avatar.postInvalidateDelayed(1000);
                    return;
                }
                pending.put(handle, request);
            }
            avatar.request = request;
            request.waiting.add(avatar);
        }

        private void unsubscribe(SavedAvatar avatar) {
            Request request = avatar.request;
            if (request == null) return;
            avatar.request = null;
            request.waiting.remove(avatar);
            // Once a GET has started, keep it shareable until completion, never retain a departed row.
            if (request.waiting.isEmpty() && workers.remove(request)) pending.remove(request.handle);
        }
    }

    private static ThreadPoolExecutor workers() {
        ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(16), task -> {
                    Thread thread = new Thread(task, "hushthreads-saved-avatar");
                    thread.setDaemon(true);
                    return thread;
                });
        workers.allowCoreThreadTimeOut(true);
        return workers;
    }

    private final Store store;
    private final Rect src = new Rect(), dst = new Rect();
    private String handle;
    private Store.Request request;
    private Result result;

    SavedAvatar(Context context) { this(context, SHARED); }

    SavedAvatar(Context context, Store store) {
        super(context);
        this.store = store;
    }

    void bind(TextView name, String author) {
        name.setText(author == null ? L10n.t(name.getContext(), "Unknown author") : author);
        int first = author != null && author.startsWith("@") ? 1 : 0;
        setText(author == null || first == author.length() ? "?" :
                author.substring(first, author.offsetByCodePoints(first, 1)).toUpperCase(Locale.ROOT));
        String normalizedHandle = SavedAuthorProfile.bind(this, name, author);
        if (Objects.equals(handle, normalizedHandle)) return;
        release();
        handle = normalizedHandle;
        invalidate();
    }

    private void show(Result next) {
        if (result == next) return;
        result = next;
        invalidate();
    }

    private void release() {
        store.unsubscribe(this);
        show(null);
    }

    @Override public boolean onPreDraw() {
        // ListView also binds for measurement and temporarily detaches children when recycling.
        // Only a frame showing this particular icon may start a profile request.
        int mode = handle == null ? 0 : store.currentMode();
        if (mode == 0) {
            release();
        } else if (request != null || result == null || result.mode != mode || !result.fresh()) {
            if (!isAttachedToWindow() || isTemporarilyDetached() || !isShown()
                    || getWindowVisibility() != VISIBLE || !getGlobalVisibleRect(src) || src.isEmpty()) {
                release();
            } else if (request == null) {
                store.subscribe(this, mode);
            } else if (result != null && result.mode != mode) {
                show(null);
            }
        }
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        Bitmap photo = result == null ? null : result.photo;
        if (photo == null) {
            super.onDraw(canvas);
            return;
        }
        // The oval background clips the view to a circle; center-crop without copying pixels.
        int w = photo.getWidth(), h = photo.getHeight(), edge = Math.min(w, h);
        int left = (w - edge) / 2, top = (h - edge) / 2;
        src.set(left, top, left + edge, top + edge);
        dst.set(0, 0, getWidth(), getHeight());
        canvas.drawBitmap(photo, src, dst, FILTER);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnPreDrawListener(this);
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (!visible && request != null) release();
    }

    @Override public void onStartTemporaryDetach() {
        release();
        super.onStartTemporaryDetach();
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnPreDrawListener(this);
        release();
        super.onDetachedFromWindow();
    }
}
