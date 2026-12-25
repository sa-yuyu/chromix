package io.github.chromix.script;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptUrlPatternTest {
    @Test public void portableSyntaxPreservesJavaScriptMeaning() {
        for (String[] sample : new String[][]{
                {"/ab|cd/", "xxCDxx", "yes"}, {"/^ab$/", "AB", "yes"}, {"/^ab$/", "AB\n", "no"},
                {"/^[a-z]+$/", "AZ", "yes"}, {"/^[^a-z]+$/", "AZ", "no"},
                {"/^[A-z]+$/", "[_]", "yes"}, {"/^[a-]+$/", "A-", "yes"},
                {"/^[a&&b]+$/", "A&B", "yes"}, {"/^[[a]+$/", "[A", "yes"},
                {"/^\\x61\\u0042$/", "Ab", "yes"}, {"/^\\d+$/", "42", "yes"}, {"/^\\d+$/", "٤٢", "no"},
                {"/^\\w+$/", "abc_42", "yes"}, {"/^\\w+$/", "é", "no"},
                {"/^\\s$/", "\ufeff", "yes"}, {"/^\\s$/", "\u0085", "no"},
                {"/^.$/", "\u0085", "yes"}, {"/^.$/", "\u2028", "no"},
                {"/\\bcat\\b/", "éCAT!", "yes"}, {"/\\bcat\\b/", "cats", "no"},
                {"/c\\Bat/", "cat", "yes"}, {"/^(ab|cd){2,3}?$/", "ABcd", "yes"},
                {"/^k$/", "K", "no"}, {"/^s$/", "ſ", "no"},
                {"/[]/", "a", "no"}, {"/^[^]$/", "\n", "yes"}, {"//", "anything", "yes"}}) {
            ScriptUrlPattern compiled = new ScriptUrlPattern(sample[0]);
            assertEquals(sample[0] + " : " + sample[1], sample[2].equals("yes"), compiled.matches(sample[1]));
            assertNotNull(compiled.program());
        }
    }

    @Test(timeout = 3000) public void nestedRepetitionDoesNotBacktrackExponentially() {
        assertFalse(new ScriptUrlPattern("/^(a+)+$/").matches("a".repeat(20000) + "!"));
        assertFalse(new ScriptUrlPattern("/^(a|aa)*b$/").matches("a".repeat(20000)));
    }

    @Test public void jsRegexFallbackSupportsLookaheadLookbehindBackrefsAndUnicode() {
        String googleExclude = "/^https?:\\/\\/(?!(www\\.google\\.com\\/(recaptcha\\/|url)|docs\\.google\\.com\\/|drive\\.google\\.com\\/)).*google\\..*/";
        ScriptUrlPattern google = new ScriptUrlPattern(googleExclude);
        assertNull(google.program());
        assertTrue(google.usesJsRegex());
        assertTrue(google.matches("https://www.google.com/search?q=chromix", true));
        assertTrue(google.matches("https://www.google.co.jp/", true));
        assertFalse(google.matches("https://www.google.com/recaptcha/api2", true));
        assertFalse(google.matches("https://www.google.com/url?q=https://example.com", true));
        assertFalse(google.matches("https://docs.google.com/document/d/1", true));
        assertFalse(google.matches("https://drive.google.com/file/d/1", true));

        String socialExclude = "/^https?:\\/\\/([a-z0-9]+\\.)*(facebook|instagram|tiktok)\\.com\\/(?!(flx\\/warn\\/|linkshim\\/|link\\/v2)).*/";
        ScriptUrlPattern social = new ScriptUrlPattern(socialExclude);
        assertTrue(social.usesJsRegex());
        assertTrue(social.matches("https://www.facebook.com/", true));
        assertTrue(social.matches("https://www.tiktok.com/@user", true));
        assertFalse(social.matches("https://www.facebook.com/flx/warn/?u=x", true));
        assertFalse(social.matches("https://www.instagram.com/linkshim/", true));
        assertFalse(social.matches("https://www.tiktok.com/link/v2", true));

        ScriptUrlPattern lookbehind = new ScriptUrlPattern("/(?<=a)b/");
        assertTrue(lookbehind.matches("ab"));
        assertFalse(lookbehind.matches("cb"));

        ScriptUrlPattern backref = new ScriptUrlPattern("/(ab)\\1/");
        assertTrue(backref.matches("xxABabxx"));
        assertFalse(backref.matches("ab"));

        ScriptUrlPattern unicode = new ScriptUrlPattern("/中文/");
        assertTrue(unicode.matches("https://example.com/中文"));
        assertFalse(unicode.matches("https://example.com/english"));

        ScriptUrlPattern escapedUnicode = new ScriptUrlPattern("/\\u00e9/");
        assertTrue(escapedUnicode.matches("caf\u00e9"));
    }

    @Test(timeout = 3000) public void jsRegexFallbackBoundsCatastrophicBacktracking() {
        ScriptUrlPattern nasty = new ScriptUrlPattern("/^(?=a)(a+)+$/");
        assertTrue(nasty.usesJsRegex());
        assertFalse(nasty.matches("a".repeat(20000) + "!", false));
        assertTrue(nasty.matches("a".repeat(20000) + "!", true));
    }

    @Test public void rejectsForeignSyntaxInsteadOfChangingItsMeaning() {
        for (String rule : new String[]{"/\\Qabc\\E/", "/\\A/", "/\\p{L}/", "/\\8/", "/\\u006/", "/\\xZZ/",
                "/(?i:a)/", "/a*+/", "/[z-a]/", "/[a-\\d]/", "/a{,3}/", "/(?i)a/", "/a++/", "/a{1001}/"}) {
            assertThrows(rule, IllegalArgumentException.class, () -> new ScriptUrlPattern(rule));
        }
        assertThrows(IllegalArgumentException.class, () -> new ScriptUrlPattern("/" + "a".repeat(4095) + "/"));
        assertThrows(IllegalArgumentException.class, () -> new ScriptUrlPattern("/" + "(".repeat(33) + "a" + ")".repeat(33) + "/"));
    }
}
