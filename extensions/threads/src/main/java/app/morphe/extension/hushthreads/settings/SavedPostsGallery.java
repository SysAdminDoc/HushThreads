/*
 * Copyright 2026 HushThreads contributors
 * https://github.com/SysAdminDoc/HushThreads
 *
 * Contributed by kuro1337WStuff (https://github.com/kuro1337WStuff) in pull request #45.
 */
package app.morphe.extension.hushthreads.settings;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import app.morphe.extension.hushthreads.download.SavedVideos;
import app.morphe.extension.shared.L10n;

/** Browses saved files, without opening a Threads permalink or fetching a preview from the network. */
final class SavedPostsGallery extends BaseAdapter {
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>());
    private final LruCache<Uri, Bitmap> thumbnails = new LruCache<Uri, Bitmap>(4 * 1024 * 1024) {
        @Override protected int sizeOf(Uri key, Bitmap value) { return value.getByteCount(); }
    };
    private List<SavedVideos.Entry> entries = Collections.emptyList();
    private boolean closed;
    private WeakReference<Dialog> detail = new WeakReference<>(null);

    private SavedPostsGallery(Context context) { this.context = context; }

    static Dialog show(Context context, HushThreadsPreferenceFragment owner) {
        return new SavedPostsGallery(context).open(owner);
    }

    private Dialog open(HushThreadsPreferenceFragment owner) {
        FrameLayout body = new FrameLayout(context);
        ListView list = new ListView(context);
        list.setAdapter(this);
        list.setOnItemClickListener((parent, row, position, id) -> {
            // A second quick tap lands before the first one's window is up.
            Dialog open = detail.get();
            if (open != null && open.isShowing()) return;
            detail = new WeakReference<>(SavedPostView.show(context, getItem(position)));
        });
        body.addView(list);
        ProgressBar progress = new ProgressBar(context);
        body.addView(progress, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER));
        body.setMinimumHeight(dp(112));
        AlertDialog dialog = new AlertDialog.Builder(context).setTitle(L10n.t("Saved posts"))
                .setView(body).setNegativeButton(L10n.t("Close"), null).create();
        owner.trackDialog(dialog, () -> {
            closed = true;
            Dialog post = detail.get();
            if (post != null) post.dismiss();
            worker.shutdownNow();
            thumbnails.evictAll();
        });
        dialog.show();
        ScreenColors.dialog(dialog);
        worker.execute(() -> {
            List<SavedVideos.Entry> found;
            try {
                found = SavedVideos.list(context);
            } catch (IOException | SecurityException problem) {
                found = null;
            }
            final List<SavedVideos.Entry> result = found;
            main.post(() -> {
                if (closed) return;
                body.removeView(progress);
                if (result != null && !result.isEmpty()) {
                    entries = result;
                    notifyDataSetChanged();
                } else {
                    TextView message = new TextView(context);
                    message.setPadding(dp(20), dp(16), dp(20), dp(16));
                    message.setGravity(Gravity.CENTER);
                    message.setTextColor(ScreenColors.DEFAULT.summary);
                    message.setText(result == null ? L10n.t("Couldn't read saved videos.")
                            : L10n.t("No saved videos yet. Use Save video on a post to add one here."));
                    body.addView(message);
                }
            });
        });
        return dialog;
    }

    @Override public int getCount() { return entries.size(); }
    @Override public SavedVideos.Entry getItem(int position) { return entries.get(position); }
    @Override public long getItemId(int position) { return position; }

    private final class Row extends LinearLayout {
        final ImageView image;
        final TextView name;
        SavedVideos.Entry bound;
        Runnable pending;

        Row() {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setPaddingRelative(dp(16), dp(8), dp(16), dp(8));
            image = new ImageView(context);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackgroundColor(ScreenColors.DEFAULT.card);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(image, new LinearLayout.LayoutParams(dp(88), dp(60)));
            name = new TextView(context);
            name.setTextSize(16);
            name.setTextColor(ScreenColors.DEFAULT.title);
            name.setPaddingRelative(dp(12), 0, 0, 0);
            addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
    }

    @Override public View getView(int position, View recycled, ViewGroup parent) {
        Row row = recycled == null ? new Row() : (Row) recycled;
        SavedVideos.Entry entry = getItem(position);
        if (row.bound == entry) return row;
        if (row.pending != null) worker.remove(row.pending);
        row.bound = entry;
        row.name.setText(entry.name);
        Bitmap cached = thumbnails.get(entry.video);
        row.image.setImageBitmap(cached);
        if (cached == null && !closed) {
            row.image.setImageResource(android.R.drawable.ic_media_play);
            row.pending = () -> {
                Bitmap frame = thumbnail(entry);
                main.post(() -> {
                    if (closed || frame == null) return;
                    thumbnails.put(entry.video, frame);
                    if (row.bound == entry) row.image.setImageBitmap(frame);
                });
            };
            worker.execute(row.pending);
        }
        return row;
    }

    private Bitmap thumbnail(SavedVideos.Entry entry) {
        try {
            if (Build.VERSION.SDK_INT >= 29 && "content".equals(entry.video.getScheme())) {
                return context.getContentResolver().loadThumbnail(entry.video, new Size(dp(88), dp(60)), null);
            }
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(context, entry.video);
                return retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, dp(88), dp(60));
            } finally {
                retriever.release();
            }
        } catch (IOException | RuntimeException unavailable) {
            // A deleted or undecodable file can still be listed; leave its play icon in place.
            return null;
        }
    }

    private int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
}
