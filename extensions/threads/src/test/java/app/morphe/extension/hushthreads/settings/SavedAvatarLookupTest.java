/* Copyright 2026 HushThreads contributors. */
package app.morphe.extension.hushthreads.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class SavedAvatarLookupTest {
    private static final String CANONICAL = "<meta property='og:url' content='https://www.threads.com/@Jo.23_b/'>";
    private static final String IMAGE = "<META CONTENT='https://scontent.cdninstagram.com/p.jpg?k=a%2Bb&amp;t=ab+cd&#38;s&#x3D;1' PROPERTY=og:image>";
    private static final String SOURCE = "https://scontent.cdninstagram.com/p.jpg?k=a%2Bb&t=ab+cd&s=1";

    @Test public void findsSignedPhotoOnlyForTheRequestedCanonicalProfileInEitherTagOrder() {
        assertEquals(SOURCE, SavedAvatarLookup.photoUrl("<head>" + IMAGE + CANONICAL, "@jo.23_b"));
        assertEquals(SOURCE, SavedAvatarLookup.photoUrl(CANONICAL + IMAGE, "@jo.23_b"));
        assertNull(SavedAvatarLookup.photoUrl(IMAGE, "@jo.23_b"));
        assertNull(SavedAvatarLookup.photoUrl(CANONICAL + IMAGE, "@jo"));
        for (String address : new String[] { "https://www.threads.com.evil/@Jo.23_b", "https://www.threads.com/@Jo.23_b/post/x",
                "https://www.threads.com/login?then=/@Jo.23_b", "https://www.threads.com/@Jo.23_b.other" }) {
            assertNull(address, SavedAvatarLookup.photoUrl("<meta property='og:url' content='" + address + "'>" + IMAGE, "@jo.23_b"));
        }
    }

    @Test public void tagTextCannotSupplyAProfileIdentityOrImage() {
        for (String imitation : new String[] { "<!-- " + IMAGE + " -->", "<script>f(\"" + IMAGE + "\")</script>",
                "<script>\"</scripted>\"; \"" + IMAGE + "\"</script>", "<noscript>" + IMAGE + "</noscript>",
                "<title>" + IMAGE + "</title>", "<link title=\"" + IMAGE + "\">",
                "</head><body>" + IMAGE, IMAGE.substring(0, IMAGE.length() - 1) }) {
            assertNull(SavedAvatarLookup.photoUrl(CANONICAL + imitation, "@jo.23_b"));
        }
        assertNull(SavedAvatarLookup.photoUrl("<script>" + CANONICAL + "</script>" + IMAGE, "@jo.23_b"));
        assertNull(SavedAvatarLookup.photoUrl("<meta property='og:image' data-note=\" content='fake'\">" + CANONICAL, "@jo.23_b"));
    }

    @Test public void unmarkedOrInjectedHandlesAreNotLookupKeys() {
        for (String value : new String[] { null, "Alex", "@", "@me/../you", "@me%2Fpost", "@me?e=1", "@tw..o", "@a\u202eb" }) {
            assertFalse(value, SavedAuthorProfile.validHandle(value));
        }
        assertTrue(SavedAuthorProfile.validHandle("@Jo.23_b"));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void decodesSmallSquareButNotCardsGiantRastersOrHtml() {
        byte[] photo = png(640, 640);
        Bitmap avatar = SavedAvatarLookup.decode(photo, photo.length);
        assertNotNull(avatar);
        assertEquals(160, avatar.getWidth());
        assertEquals(160, avatar.getHeight());
        byte[] card = png(320, 168);
        assertNull(SavedAvatarLookup.decode(card, card.length));
        byte[] notImage = "<html>Login</html>".getBytes(StandardCharsets.UTF_8);
        assertNull(SavedAvatarLookup.decode(notImage, notImage.length));
        assertEquals(0, SavedAvatarLookup.sampleSize(12000, 12000));
        assertEquals(0, SavedAvatarLookup.sampleSize(-1, -1));
    }

    private static byte[] png(int width, int height) {
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output));
        image.recycle();
        return output.toByteArray();
    }
}
