/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.settings;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.morphe.extension.hushthreads.download.PublicProfileTransport;

/** Looks up a public profile on a worker. Only a correctly identified, square raster becomes an avatar. */
final class SavedAvatarLookup {
    private static final Pattern TAG = Pattern.compile("<!--|<(/?)([a-z][\\w:-]*)(?=\\s|/?>)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile("\\s+([^\\s=/>]+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+)))?");
    private static final Pattern ENTITY = Pattern.compile("&(amp|quot|apos|lt|gt|#[0-9]{1,7}|#[xX][a-fA-F0-9]{1,6});");

    private SavedAvatarLookup() {}

    static Bitmap load(String handle) throws IOException {
        if (!SavedAuthorProfile.validHandle(handle)) return null;
        PublicProfileTransport transport = new PublicProfileTransport();
        String source = photoUrl(transport.profileHead(handle), handle);
        if (source == null) return null;
        ByteBuffer data = transport.photo(source);
        return decode(data.array(), data.remaining());
    }

    /**
     * The public profile's og:image is a square rendition of its header icon. Match og:url, not a
     * display name or a mention of the user; a login, post, or renamed account isn't their profile.
     * Read actual head tags, not tag-like strings inside a script, quoted attribute or comment.
     */
    static String photoUrl(String head, String handle) {
        String canonical = "https://www.threads.com/" + handle;
        Matcher tag = TAG.matcher(head);
        String image = null;
        boolean identified = false;
        int next = 0;
        while (tag.find(next)) {
            if (tag.start(1) < 0) {
                int end = head.indexOf("-->", tag.end());
                if (end < 0) break;
                next = end + 3;
                continue;
            }
            String name = tag.group(2).toLowerCase(Locale.ROOT);
            int end = tagEnd(head, tag.end());
            if (end < 0 || name.equals("body") || (name.equals("head") && !tag.group(1).isEmpty())) break;
            next = end + 1;
            if (!tag.group(1).isEmpty()) continue;
            if (name.equals("script") || name.equals("style") || name.equals("title") || name.equals("noscript")
                    || name.equals("textarea") || name.equals("template")) {
                String close = "</" + name;
                while ((next = head.indexOf('<', next)) >= 0) {
                    int after = next + close.length();
                    if (after < head.length() && head.regionMatches(true, next, close, 0, close.length())
                            && (head.charAt(after) == '>' || Character.isWhitespace(head.charAt(after)))) break;
                    next++;
                }
                if (next < 0) break;
                continue;
            }
            if (!name.equals("meta")) continue;
            Matcher attr = ATTRIBUTE.matcher(head);
            String property = null, content = null;
            int position = tag.end();
            while (position < end && attr.region(position, end).lookingAt()) {
                position = attr.end();
                String key = attr.group(1);
                if (!"property".equalsIgnoreCase(key) && !"content".equalsIgnoreCase(key)) continue;
                String value = attr.group(2) != null ? attr.group(2) : attr.group(3) != null ? attr.group(3) : attr.group(4);
                if ("property".equalsIgnoreCase(key)) property = value;
                else content = value;
            }
            if (content == null || content.isEmpty()) continue;
            if ("og:url".equalsIgnoreCase(property)) {
                String url = unescape(content);
                if (!(canonical.equalsIgnoreCase(url) || (canonical + "/").equalsIgnoreCase(url))) return null;
                identified = true;
            } else if ("og:image".equalsIgnoreCase(property) && image == null) {
                image = unescape(content);
            }
            if (identified && image != null) return image;
        }
        return null;
    }

    private static int tagEnd(String text, int start) {
        char quote = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '>') return i;
        }
        return -1;
    }

    /** Decode HTML attributes once; percent escapes and plus signs in signed query strings stay intact. */
    private static String unescape(String value) {
        Matcher m = ENTITY.matcher(value);
        if (!m.find()) return value;
        StringBuilder result = new StringBuilder(value.length());
        int end = 0;
        do {
            String entity = m.group(1);
            int c;
            switch (entity) {
                case "amp": c = '&'; break;
                case "quot": c = '"'; break;
                case "apos": c = '\''; break;
                case "lt": c = '<'; break;
                case "gt": c = '>'; break;
                default:
                    boolean hex = entity.charAt(1) == 'x' || entity.charAt(1) == 'X';
                    c = Integer.parseInt(entity.substring(hex ? 2 : 1), hex ? 16 : 10);
                    if (!Character.isValidCodePoint(c)) return "";
            }
            result.append(value, end, m.start()).appendCodePoint(c);
            end = m.end();
        } while (m.find());
        return result.append(value, end, value.length()).toString();
    }

    static Bitmap decode(byte[] data, int length) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, length, options);
        int sample = sampleSize(options.outWidth, options.outHeight);
        if (sample == 0 || !("image/jpeg".equals(options.outMimeType) || "image/png".equals(options.outMimeType)
                || "image/webp".equals(options.outMimeType))) return null;
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(data, 0, length, options);
    }

    /** Don't decode banners, sharing cards or giant compressed rasters, even with an image content type. */
    static int sampleSize(int width, int height) {
        if (width <= 0 || width != height || width > 2048) return 0;
        int sample = 1;
        while (width > 160 * sample) sample *= 2;
        return sample;
    }
}
