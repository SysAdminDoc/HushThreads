/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.download;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.URI;

import org.junit.Test;

public class PublicProfileTransportTest {
    @Test public void restrictsPhotoAndResolvedRedirectToDedicatedHttpsCdnAuthorities() {
        URI initial = URI.create("https://SCONTENT.cdninstagram.com/pic?id=a%2Bb");
        assertTrue(PublicProfileTransport.permittedPhoto(initial));
        assertTrue(PublicProfileTransport.permittedPhoto(initial.resolve("/other")));
        assertTrue(PublicProfileTransport.permittedPhoto(initial.resolve("//region.xx.fbcdn.net:443/other")));
        for (String bad : new String[] { "http://scontent.cdninstagram.com/a", "//example.org/a",
                "//fbcdn.net.evil.org/a", "//notfbcdn.net/a", "//example.org@fbcdn.net/a", "//fbcdn.net@127.0.0.1/a",
                "//scontent.fbcdn.net:8443/a", "//cdninstagram.com./a", "//fbcdn.net:/a", "//www.threads.com/a",
                "//lookaside.fbsbx.com/a", "//[::1]/a", "file:///cache/avatar", "//cdninstagram.com/?url=pic" }) {
            assertFalse(bad, PublicProfileTransport.permittedPhoto(initial.resolve(bad)));
        }
    }

    @Test public void refusesLoginDocumentsAndActiveOrUnidentifiedImageFormats() {
        assertTrue(PublicProfileTransport.acceptsType("text/html; charset=UTF-8", false));
        assertTrue(PublicProfileTransport.acceptsType("Image/JPEG", true));
        assertTrue(PublicProfileTransport.acceptsType("image/webp", true));
        for (String type : new String[] { null, "", "text/html", "application/octet-stream", "image/svg+xml", "image/jpegx", "image/gif" }) {
            assertFalse(type, PublicProfileTransport.acceptsType(type, true));
        }
        assertFalse(PublicProfileTransport.acceptsType("application/json", false));
    }
}
