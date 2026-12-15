/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;

import org.junit.Test;

public class ReplyGifTransportTest {
    @Test public void structuredCdnRenditionsNeedNotHaveExtensionsButTextLinksMust() {
        String opaque = "https://scontent.xx.cdninstagram.com/v/opaque?sig=a%2Bb";
        assertTrue(ReplyGifTransport.accepts(opaque));
        assertFalse(ReplyGifTransport.isAnimationLink(opaque));
        assertTrue(ReplyGifTransport.isAnimationLink("https://media4.giphy.com:443/media/x/giphy.GIF?sig=y"));
        assertTrue(ReplyGifTransport.isAnimationLink("HTTPS://MEDIA1.TENOR.COM/path/rendition.webp"));
        assertFalse(ReplyGifTransport.isAnimationLink("https://media.giphy.com/find?name=x.gif"));
        for (String bad : new String[] { "http://media.giphy.com/a.gif", "https://giphy.com/search/cat.gif",
                "https://tenor.com/view/cat.gif", "https://media.tenor.com.evil.net/a.gif", "https://127.0.0.1/a.gif",
                "https://[::1]/a.gif", "https://media.giphy.com:445/a.gif", "https://user@media.giphy.com/a.gif",
                "https://media.tenor.com@localhost/a.gif", "https://localhost\\@media.giphy.com/a.gif",
                "https://notfbcdn.net/a.gif", "https://media.giphy.com/?id=cat.gif" }) {
            assertFalse(bad, ReplyGifTransport.accepts(bad));
        }
    }

    @Test public void evenOnePrivateAnswerRejectsTheWholeDirectRoute() throws Exception {
        InetAddress global = InetAddress.getByAddress(new byte[] {8, 8, 4, 4});
        for (String local : new String[] { "127.0.0.1", "169.254.169.254", "192.168.1.1", "10.0.0.1", "100.64.0.1",
                "198.18.1.1", "::1", "fdfe:dcba:9876::1", "fe80::1", "2002:7f00:0001::" }) {
            InetAddress[] addresses = { global, InetAddress.getByName(local) };
            assertThrows(local, UnknownHostException.class, () -> ReplyGifTransport.publicAddresses(addresses));
        }
        assertEquals(global, ReplyGifTransport.publicAddresses(new InetAddress[] { global })[0]);
    }

    @Test public void rejectsTruncationAndOversizeEvenWhenLengthWasNotAnnounced() throws Exception {
        byte[] gif = new byte[8193]; // One byte over the initial unknown-length buffer.
        gif[8192] = 42;
        ByteBuffer loaded = ReplyGifTransport.readBody(new ByteArrayInputStream(gif), -1, gif.length);
        assertEquals(8193, loaded.remaining());
        assertEquals(42, loaded.get(8192));
        assertThrows(IOException.class, () -> ReplyGifTransport.readBody(new ByteArrayInputStream(gif), 8200, ReplyGifTransport.MAX_BYTES));
        assertThrows(IOException.class, () -> ReplyGifTransport.readBody(new ByteArrayInputStream(gif), ReplyGifTransport.MAX_BYTES + 1L, ReplyGifTransport.MAX_BYTES));
        assertThrows(IOException.class, () -> ReplyGifTransport.readBody(new ByteArrayInputStream(gif), -1, gif.length - 1));
    }
}
