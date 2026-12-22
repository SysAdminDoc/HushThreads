/*
 * Copyright 2026 HushThreads contributors
 * https://github.com/SysAdminDoc/HushThreads
 */
package app.morphe.extension.shared;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Looper;
import android.text.StaticLayout;
import android.text.TextPaint;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowToast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A toast says all of its message on Android 12 and later, which cut a text toast after two lines. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ToastTextTest {
    @Rule public final SettingsContextRule settingsContext = new SettingsContextRule();

    private static final String[] TABLES = { "ar", "de", "es", "fr", "in", "it", "ja", "ko", "pt-rBR", "ru", "tr",
            "vi", "zh", "zh-rTW" };

    /** Where an S22 cut its toasts at font scale 1, in text sizes. */
    private static final float S22_LINE = 15.1f;

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    /** The S22 showed "Saving... To cancel, open / Downloads in HushThreads setti…". */
    @Test
    public void aMessageTheS22CutGoesOutAsTwoToasts() {
        assertEquals(Arrays.asList("Saving...", "To cancel, open Downloads in HushThreads settings."),
                ToastText.parts(context, "Saving... To cancel, open Downloads in HushThreads settings."));
    }

    @Test
    public void sentencesThatFitTogetherShareAToast() {
        String fits = "Font file removed. Restart Threads to see the change.";
        assertEquals(Collections.singletonList(fits), ToastText.parts(context, fits));
        assertEquals(Arrays.asList("Android's settings for this app didn't open.",
                        "Open App info from Threads' icon, then Open by default."),
                ToastText.parts(context, "Android's settings for this app didn't open. Open App info from Threads' "
                        + "icon, then Open by default."));
    }

    /** Android 11 and older draw the whole toast, so nothing is split there. */
    @Test
    @Config(sdk = 30)
    public void anOlderPhoneGetsTheWholeMessageAtOnce() {
        String message = "Saving... To cancel, open Downloads in HushThreads settings.";
        assertEquals(Collections.singletonList(message), ToastText.parts(context, message));
    }

    /** With larger text fewer words fit the same toast. */
    @Test
    public void largerTextLeavesLessInEachToast() {
        String message = "Font file removed. Restart Threads to see the change.";
        RuntimeEnvironment.setFontScale(1.5f);
        assertEquals(Arrays.asList("Font file removed.", "Restart Threads to see the change."),
                ToastText.parts(context, message));
    }

    /** A sentence, or one word, too long for a toast goes on in the next one with nothing dropped. */
    @Test
    public void aSentenceTooLongForOneToastGoesOnInTheNext() {
        String path = String.join("/", Collections.nCopies(30, "Download"));
        for (String message : new String[] { path, "The file pause.txt couldn't be removed from " + path + " just now",
                "One line\nanother line\na third line that would be cut" }) {
            List<String> parts = ToastText.parts(context, message);
            assertTrue(message, parts.size() > 1);
            assertEquals(letters(message), letters(String.join("", parts)));
            for (String part : parts) assertTrue(part, lines(part) <= 2);
        }
    }

    /** Whatever the extension says, in every language, each toast shows whole and none of it is lost. */
    @Test
    public void everyTextInEveryLanguageShowsWhole() {
        List<String> wrong = new ArrayList<>();
        int split = 0;
        for (String table : TABLES) {
            RuntimeEnvironment.setQualifiers(table.equals("zh") ? "zh-rCN" : table);
            Map<String, String> texts = L10nTablesForTests.of(table.toLowerCase(Locale.ROOT));
            List<String> all = new ArrayList<>(texts.values());
            if (table.equals("ar")) all.addAll(texts.keySet());
            for (String text : all) {
                if (text.trim().isEmpty()) continue;
                List<String> parts = ToastText.parts(context, text);
                if (parts.size() > 1) split++;
                if (!letters(text).equals(letters(String.join("", parts)))) wrong.add(table + " lost some of: " + text);
                for (String part : parts) if (lines(part) > 2) wrong.add(table + " cut: " + part);
            }
        }
        assertTrue(wrong.size() + ": " + wrong.subList(0, Math.min(10, wrong.size())), wrong.isEmpty());
        assertTrue("nothing was long enough to split", split > 100);
    }

    /** What the settings say goes through the same split, in order. */
    @Test
    public void theSettingsShowEachPart() {
        ShadowToast.reset();
        Utils.showToastLong("The app holding the last settings file still hasn't answered. Try again later.");
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(2, ShadowToast.shownToastCount());
        assertTrue(ShadowToast.showedToast("The app holding the last settings file still hasn't answered."));
        assertEquals("Try again later.", ShadowToast.getTextOfLatestToast());
    }

    private static String letters(String text) {
        return text.replaceAll("\\s+", "");
    }

    /** The lines [text] takes in a toast as wide as the S22's. */
    private static int lines(String text) {
        TextPaint paint = new TextPaint();
        paint.setTextSize(200);
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, Math.round(200 * S22_LINE)).build()
                .getLineCount();
    }
}
