/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.download;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** The public profile and its photo share one deadline and no cookies, credentials or connection pool. */
public final class PublicProfileTransport {
    private static final int HEAD_BYTES = 16 * 1024;
    private static final int PHOTO_BYTES = 1024 * 1024;
    private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);

    /** The caller supplies a validated @handle. The request cannot leave the Threads origin. */
    public String profileHead(String handle) throws IOException {
        URI profile;
        try {
            profile = new URI("https", "www.threads.com", "/" + handle, null);
        } catch (URISyntaxException e) {
            throw new IOException("Invalid profile address", e);
        }
        ByteBuffer bytes = fetch(profile, false);
        return new String(bytes.array(), 0, bytes.remaining(), StandardCharsets.UTF_8);
    }

    public ByteBuffer photo(String address) throws IOException {
        try {
            return fetch(new URI(address), true);
        } catch (URISyntaxException e) {
            throw new IOException("Invalid photo address");
        }
    }

    static boolean permittedPhoto(URI uri) {
        String host = uri.getHost();
        if (host == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null || uri.getRawPath() == null || uri.getRawPath().length() <= 1
                || uri.toString().length() > 4096) return false;
        if (!(host.equalsIgnoreCase(uri.getRawAuthority()) || (host + ":443").equalsIgnoreCase(uri.getRawAuthority()))) return false;
        host = host.toLowerCase(Locale.ROOT);
        return host.endsWith(".cdninstagram.com") || host.equals("cdninstagram.com")
                || host.endsWith(".fbcdn.net") || host.equals("fbcdn.net");
    }

    private ByteBuffer fetch(URI uri, boolean picture) throws IOException {
        MediaConnection.Lookup dns = host -> MediaUrlPolicy.META.addressesWithin(host, () -> false, deadline);
        for (int hop = 0; ; hop++) {
            if (picture && !permittedPhoto(uri)) throw new IOException("Not a public photo CDN");
            MediaConnection connection = new MediaConnection(uri.toURL(), null, dns,
                    host -> ReplyGifTransport.publicAddresses(dns.addresses(host)), 4000, 4000, deadline);
            try {
                connection.connect(true);
                int code = connection.code();
                // A profile redirect (login, rename, another account) isn't a result for this handle.
                if (picture && hop < 2 && (code == 301 || code == 302 || code == 303 || code == 307 || code == 308)) {
                    String location = connection.location();
                    if (location == null || location.length() > 4096) throw new IOException("Invalid photo redirect");
                    try {
                        uri = uri.resolve(new URI(location));
                    } catch (URISyntaxException e) {
                        throw new IOException("Invalid photo redirect");
                    }
                    continue; // Revalidate the resolved address before opening the next connection.
                }
                if (code != 200 || !acceptsType(connection.header("content-type"), picture)) {
                    throw new IOException("No public profile photo response");
                }
                return picture ? ReplyGifTransport.readBody(connection.body(), connection.length(), PHOTO_BYTES)
                        : prefix(connection.body(), connection.length());
            } finally {
                connection.close();
            }
        }
    }

    static boolean acceptsType(String type, boolean picture) {
        if (type == null) return false;
        int params = type.indexOf(';');
        type = (params < 0 ? type : type.substring(0, params)).trim();
        return picture ? "image/jpeg".equalsIgnoreCase(type) || "image/png".equalsIgnoreCase(type)
                || "image/webp".equalsIgnoreCase(type) : "text/html".equalsIgnoreCase(type);
    }

    /** The head's metadata precedes the profile body. Never read or retain the rest of the page. */
    private static ByteBuffer prefix(InputStream input, long length) throws IOException {
        byte[] head = new byte[length < 0 ? HEAD_BYTES : (int) Math.min(length, HEAD_BYTES)];
        int used = 0;
        while (used < head.length) {
            int count = input.read(head, used, head.length - used);
            if (count == -1) break;
            used += count;
        }
        return ByteBuffer.wrap(head, 0, used);
    }
}
