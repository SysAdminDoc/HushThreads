/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.settings;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Worker-only. The avatar store serializes operations for each validated, normalized handle. */
final class SavedAvatarSnapshots {
    private SavedAvatarSnapshots() {}

    private static AtomicFile file(Context context, String handle) {
        File directory = new File(context.getNoBackupFilesDir(), "hushthreads-saved-avatars");
        return new AtomicFile(new File(directory, handle + ".png"));
    }

    static Bitmap read(Context context, String handle) {
        try (FileInputStream input = file(context, handle).openRead()) {
            // Allow even a 16-bit PNG of the largest accepted thumbnail, but never decode a
            // larger raster on the strength of its compressed size or its private location.
            if (input.getChannel().size() > 256 * 1024) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(input, null, bounds);
            if (!"image/png".equals(bounds.outMimeType)
                    || SavedAvatarLookup.sampleSize(bounds.outWidth, bounds.outHeight) != 1) return null;
            input.getChannel().position(0);
            return BitmapFactory.decodeStream(input);
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }

    static void write(Context context, String handle, Bitmap thumbnail, BooleanSupplier keep) {
        if (!keep.getAsBoolean()) return;
        AtomicFile file = file(context, handle);
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            if (thumbnail.compress(Bitmap.CompressFormat.PNG, 100, output) && keep.getAsBoolean()) {
                file.finishWrite(output);
                output = null;
            }
        } catch (IOException | SecurityException unavailable) {
            // A full disk or interrupted write must not replace a previous good picture.
        } finally {
            if (output != null) file.failWrite(output);
        }
    }
}
