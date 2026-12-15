/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.settings;

import android.content.Context;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Gravity;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.hushthreads.download.ReplyGifTransport;
import app.morphe.extension.shared.L10n;

/** One visible reply's animation. No bytes, sockets or animated drawables are shared between rows. */
final class SavedReplyGif extends FrameLayout {
    private static final Pattern LINK = Pattern.compile("(?:^|[\\s(<\\[\"'])((?i:https://)[^\\s<>\\[\\]()\"']+)");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor WORKERS = workers();

    /** Completion runs on the UI thread after start returns. Running the returned action cancels the request. */
    interface Loader { Runnable start(String address, Consumer<Drawable> done); }

    private final Loader loader;
    private final ImageView image;
    private final TextView loading;
    private final LinearLayout failure;
    private final TextView sourceUrl;
    private final Button retry;
    private final Rect clip = new Rect();
    private final ViewTreeObserver.OnGlobalLayoutListener layout = this::syncVisibility;
    private final ViewTreeObserver.OnScrollChangedListener scroll = this::syncVisibility;
    private String url;
    private Runnable cancel;
    private int generation;
    private boolean failed;
    private boolean automatic = true;

    SavedReplyGif(Context context) { this(context, SavedReplyGif::load); }

    SavedReplyGif(Context context, Loader loader) {
        super(context);
        this.loader = loader;
        // Keep scroll anchors stable when an image arrives or is released outside the viewport.
        int height = Math.round(128 * getResources().getDisplayMetrics().density);
        image = new ImageView(context);
        image.setAdjustViewBounds(true);
        image.setContentDescription(L10n.t(context, "Animated GIF"));
        // Anchor under the caption; the aspect ratio sets the width up to the reply column's edge.
        addView(image, new LayoutParams(LayoutParams.WRAP_CONTENT, height, Gravity.START));
        setMinimumHeight(height);
        loading = new TextView(context);
        loading.setText(L10n.t(context, "Loading GIF…"));
        addView(loading, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL));
        failure = new LinearLayout(context);
        failure.setOrientation(LinearLayout.VERTICAL);
        sourceUrl = new TextView(context);
        sourceUrl.setTextIsSelectable(true);
        failure.addView(sourceUrl, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        retry = new Button(context, null, android.R.attr.borderlessButtonStyle);
        retry.setAllCaps(false);
        retry.setText(L10n.t(context, "GIF couldn’t load. Retry"));
        retry.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        retry.setOnClickListener(v -> {
            failed = false;
            placeholder();
            syncVisibility();
        });
        failure.addView(retry, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        addView(failure, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL));
        placeholder();
        setVisibility(GONE);
    }

    /** Display text only; the archive still contains the original link. */
    static final class Preview {
        final String url, caption;
        Preview(String url, String caption) { this.url = url; this.caption = caption; }
    }

    static Preview preview(String text, String attachment) {
        if (!text.contains("://")) return attachment == null ? null : new Preview(attachment, text);
        String url = attachment;
        StringBuilder caption = null;
        int copied = 0;
        Matcher links = LINK.matcher(text);
        while (links.find()) {
            int start = links.start(1), end = links.end(1);
            // A full stop or comma after a posted link isn't part of the media filename.
            while (end > start && ".,;:!?".indexOf(text.charAt(end - 1)) >= 0) end--;
            if (end - start > 4096) continue;
            if (url == null) {
                String address = text.substring(start, end);
                if (!ReplyGifTransport.isAnimationLink(address)) continue;
                url = address;
            } else if (end - start != url.length() || !text.startsWith(url, start)) {
                continue; // Other links have no preview; leave them readable.
            }
            if (start > copied && end < text.length()) {
                int wrapper = "([<\"'".indexOf(text.charAt(start - 1));
                if (wrapper >= 0 && text.charAt(end) == ")]>\"'".charAt(wrapper)) { start--; end++; }
            }
            // Drop a URL-only line, or one redundant space in the middle of a sentence.
            if (start == copied || text.charAt(start - 1) == '\n') {
                while (end < text.length() && text.charAt(end) == ' ') end++;
                if (end < text.length() && text.charAt(end) == '\n') end++;
            } else if (text.charAt(start - 1) == ' ' && end < text.length()) {
                if (text.charAt(end) == ' ') end++;
                else if (".,;:!?".indexOf(text.charAt(end)) >= 0) start--;
            }
            if (caption == null) caption = new StringBuilder(text.length() - (end - start));
            caption.append(text, copied, start);
            copied = end;
        }
        if (url == null) return null;
        return new Preview(url, caption == null ? text : caption.append(text, copied, text.length()).toString().trim());
    }

    void bind(String address) {
        boolean auto = Settings.SAVED_AUTO_GIFS.get();
        if (Objects.equals(url, address) && automatic == auto) return;
        release();
        automatic = auto;
        setMinimumHeight(auto ? image.getLayoutParams().height : 0);
        failed = false;
        url = ReplyGifTransport.accepts(address) ? address : null;
        placeholder();
        setVisibility(url == null ? GONE : VISIBLE);
        // An adapter may bind for measurement or in the middle of recycling: wait for placement.
        if (url != null && isAttachedToWindow()) post(this::syncVisibility);
    }

    private void placeholder() {
        boolean linkOnly = !automatic || failed;
        image.setVisibility(automatic ? INVISIBLE : GONE);
        sourceUrl.setText(linkOnly ? url : null);
        retry.setVisibility(failed ? VISIBLE : GONE);
        failure.setVisibility(linkOnly ? VISIBLE : GONE);
        loading.setVisibility(linkOnly ? GONE : VISIBLE);
    }

    private boolean visible() {
        return automatic && url != null && isAttachedToWindow() && !isTemporarilyDetached() && isShown()
                && getWindowVisibility() == VISIBLE && getGlobalVisibleRect(clip) && !clip.isEmpty();
    }

    private void syncVisibility() {
        if (!visible()) {
            release();
        } else if (!failed && cancel == null && image.getDrawable() == null) {
            int current = ++generation;
            try {
                cancel = loader.start(url, result -> {
                    if (generation != current) return;
                    cancel = null;
                    if (!visible()) return;
                    if (result == null) {
                        failed = true;
                        placeholder();
                    } else {
                        image.setImageDrawable(result);
                        image.setVisibility(VISIBLE);
                        loading.setVisibility(GONE);
                        ((Animatable) result).start();
                    }
                });
            } catch (RejectedExecutionException full) {
                failed = true;
                placeholder();
            }
        }
    }

    private void release() {
        if (cancel != null) {
            generation++;
            cancel.run();
            cancel = null;
        }
        Drawable drawable = image.getDrawable();
        if (drawable != null) {
            ((Animatable) drawable).stop();
            image.setImageDrawable(null);
            placeholder();
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnGlobalLayoutListener(layout);
        getViewTreeObserver().addOnScrollChangedListener(scroll);
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        if (!isVisible && image != null) release();
        else if (isVisible && url != null) post(this::syncVisibility);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnGlobalLayoutListener(layout);
        getViewTreeObserver().removeOnScrollChangedListener(scroll);
        release();
        super.onDetachedFromWindow();
    }

    private static ThreadPoolExecutor workers() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(12), task -> {
                    Thread thread = new Thread(task, "hushthreads-reply-gif");
                    thread.setDaemon(true);
                    return thread;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static Runnable load(String url, Consumer<Drawable> done) {
        ReplyGifTransport transport = new ReplyGifTransport();
        Runnable work = () -> {
            Drawable result = null;
            try {
                ByteBuffer bytes = transport.fetch(url);
                if (!transport.stopped()) result = decode(bytes);
            } catch (IOException | RuntimeException unreadable) {
                // Never log a signed URL or include it in an exception message.
            }
            Drawable ready = transport.stopped() ? null : result;
            MAIN.post(() -> done.accept(ready));
        };
        WORKERS.execute(work);
        return () -> {
            transport.cancel();
            WORKERS.remove(work);
        };
    }

    static AnimatedImageDrawable decode(ByteBuffer bytes) throws IOException {
        Drawable result = ImageDecoder.decodeDrawable(ImageDecoder.createSource(bytes), (decoder, info, source) -> {
            Size size = info.getSize();
            int w = size.getWidth(), h = size.getHeight(), edge = Math.max(w, h);
            if (!info.isAnimated() || !("image/gif".equals(info.getMimeType()) || "image/webp".equals(info.getMimeType()))
                    || w <= 0 || h <= 0 || edge > 2048 || (long) w * h > 4_000_000) {
                throw new IllegalArgumentException("Unsupported GIF dimensions or format");
            }
            if (edge > 480) decoder.setTargetSize(Math.max(1, w * 480 / edge), Math.max(1, h * 480 / edge));
        });
        if (!(result instanceof AnimatedImageDrawable)) throw new IOException("Not an animation");
        return (AnimatedImageDrawable) result;
    }
}
