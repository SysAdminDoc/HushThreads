/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.download;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** A single, cancellable, memory-only GET. Never passes a redirect, cookie or auth challenge to the app. */
public final class ReplyGifTransport {
    static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern PROVIDER = Pattern.compile("(?:media[0-9]?|i)\\.giphy\\.com|(?:media[0-9]?|c)\\.tenor\\.com");
    private final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    private volatile boolean cancelled;
    private volatile MediaConnection connection;

    /** Structured GIF renditions can be signed, extensionless media paths. This check does no I/O. */
    public static boolean accepts(String address) {
        return source(address) != null;
    }

    /** Plain comment text has no rendition metadata: only recognize direct media links. */
    public static boolean isAnimationLink(String address) {
        URI uri = source(address);
        if (uri == null) return false;
        String path = uri.getRawPath().toLowerCase(Locale.ROOT);
        return path.endsWith(".gif") || path.endsWith(".webp");
    }

    private static URI source(String address) {
        if (address == null || address.length() > 4096) return null;
        try {
            URI uri = new URI(address);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                    || uri.getRawPath() == null || uri.getRawPath().length() <= 1) return null;
            if (!(host.equalsIgnoreCase(uri.getRawAuthority()) || (host + ":443").equalsIgnoreCase(uri.getRawAuthority()))) return null;
            host = host.toLowerCase(Locale.ROOT);
            if (host.endsWith(".") || !(PROVIDER.matcher(host).matches() || MediaUrlPolicy.isMetaMediaHost(host))) return null;
            return uri;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    public boolean stopped() {
        return cancelled || Downloader.expired(end);
    }

    public void cancel() {
        cancelled = true;
        MediaConnection active = connection;
        if (active != null) active.cancel();
    }

    /** Runs on the GIF worker; the returned bytes also back the animated decoder. */
    public ByteBuffer fetch(String address) throws IOException {
        URI uri = source(address);
        if (uri == null) throw new IOException("Not a GIF media address");
        if (stopped()) throw new IOException("GIF request expired");
        MediaConnection.Lookup lookup = host -> MediaUrlPolicy.META.addressesWithin(host, () -> cancelled, end);
        // Pin validated answers on direct routes. A user-configured proxy resolves the CDN name itself;
        // through it the same host certificate is required and the app supplies no credentials.
        MediaConnection active = new MediaConnection(uri.toURL(), null, lookup,
                host -> publicAddresses(lookup.addresses(host)), 5000, 5000, end);
        connection = active;
        try {
            if (cancelled) throw new IOException("Cancelled");
            active.connect();
            if (active.code() != 200) throw new IOException("No GIF response");
            return readBody(active.body(), active.length(), MAX_BYTES);
        } finally {
            active.close();
            connection = null;
        }
    }

    static InetAddress[] publicAddresses(InetAddress[] addresses) throws UnknownHostException {
        for (InetAddress address : addresses) {
            if (address == null || MediaUrlPolicy.nonPublic(address) != null) throw new UnknownHostException();
            byte[] b = address.getAddress();
            if (address instanceof Inet4Address) {
                // Unlike explicitly saved videos, previews must not contact fake-IP/private ranges.
                if ((b[0] & 255) == 198 && (b[1] & 254) == 18) throw new UnknownHostException();
            } else if ((b[0] & 224) != 32 || (b[0] == 32 && (b[1] == 2 || (b[1] == 1 && b[2] == 0 && b[3] == 0)))) {
                // Only global unicast, not a tunnel which embeds a different endpoint.
                throw new UnknownHostException();
            }
        }
        return addresses;
    }

    /** One complete preview, bounded even when chunked or sent without a length. */
    static ByteBuffer readBody(InputStream in, long length, int maxBytes) throws IOException {
        if (length == 0 || length > maxBytes) throw new IOException("Invalid preview length");
        byte[] data = new byte[length < 0 ? Math.min(8192, maxBytes) : (int) length];
        int used = 0;
        for (;;) {
            if (used == data.length) {
                if (length >= 0) break; // MediaConnection frames the stream by Content-Length.
                int next = in.read();
                if (next < 0) break;
                if (used == maxBytes) throw new IOException("Preview is too large");
                data = Arrays.copyOf(data, Math.min(used * 2, maxBytes));
                data[used++] = (byte) next;
            } else {
                int n = in.read(data, used, data.length - used);
                if (n < 0) break;
                used += n;
            }
        }
        if (used == 0 || (length >= 0 && used != length)) throw new IOException("Incomplete preview");
        return ByteBuffer.wrap(data, 0, used);
    }
}
