package io.github.chromix.adblock;

import org.junit.Test;
import java.util.BitSet;
import static org.junit.Assert.assertEquals;

public class AdBlockRuleTextTest {
    private static String merge(String base, String incoming) throws Exception {
        var local = AdBlockConfig.parse(AdBlockConfig.defaults().toJson().put("customRules", base));
        var backup = AdBlockConfig.parseForBackup(AdBlockConfig.defaults().toJson().put("customRules", incoming));
        return AdBlockConfig.merge(local, backup).toJson().getString("customRules");
    }

    @Test public void mergePreservesConditionalScopesAndRepeatedDirectives() throws Exception {
        String base = "!#if env_firefox\n||shared.test^\n!#else\n||local.test^\n!#endif";
        String incoming = "!#if env_mobile\n!#if env_chromium\n||shared.test^\n!#endif\n!#else\n||other.test^\n!#endif";
        String merged = merge(base, incoming);
        assertEquals("||local.test^\n||shared.test^\n", new AdBlockListDirectives()
                .expanded(new org.json.JSONObject().put("text", merged), null));
        assertEquals(base + "\n" + incoming, merged);
        assertEquals(merged, merge(merged, incoming));
    }

    @Test public void mergeKeepsContinuationIndentationAndDeduplicatesWholeRules() throws Exception {
        String multiline = "site.test##div \\\n    > span";
        assertEquals(multiline + "\n||new.test^", merge(multiline, multiline + "\n||new.test^"));
    }

    @Test public void changingSecondDuplicatePreservesOtherLines() {
        AdBlockRuleText rules = new AdBlockRuleText("! note\r\n\r\n||ads.test^\r\n||ads.test^\r\n");
        assertEquals(3, rules.size());
        assertEquals("! note\r\n\r\n||ads.test^\r\nnew\r\n", rules.change(2, "new"));
        assertEquals("! note\r\n\r\n||ads.test^\r\n", rules.change(1, null));
    }

    @Test public void continuationIsOneEditableRow() {
        String continuation = "site.test##div \\\r\n    > span \\\r\n    > img";
        AdBlockRuleText rules = new AdBlockRuleText(continuation + "\r\n! next");
        assertEquals(2, rules.size());
        assertEquals(continuation, rules.get(0));
        assertEquals("! next", rules.change(0, null));
        assertEquals("replacement\r\n! next", rules.change(0, "replacement"));
    }

    @Test public void appendHandlesEmptyAndUnterminatedLists() {
        assertEquals("a\nb", new AdBlockRuleText("").change(-1, "a\nb"));
        assertEquals("a\nb", new AdBlockRuleText("a").change(-1, "b"));
        assertEquals("a\nb", new AdBlockRuleText("a\n").change(-1, "b"));
    }

    @Test public void undoInEitherOrderPreservesDuplicateRulesAndWhitespace() {
        String source = "same\r\n\r\nsame\r\nlast";
        AdBlockRuleText rules = new AdBlockRuleText(source);
        BitSet deleted = new BitSet();
        deleted.set(0); deleted.set(2);
        assertEquals("\r\nsame\r\n", rules.excluding(deleted));
        deleted.clear(0);
        assertEquals("same\r\n\r\nsame\r\n", rules.excluding(deleted));
        deleted.clear(2);
        assertEquals(source, rules.excluding(deleted));
    }

    @Test public void multilineEditKeepsUndoOnTheSameOccurrence() {
        AdBlockRuleText rules = new AdBlockRuleText("a\nb\nb");
        BitSet deleted = new BitSet();
        deleted.set(2);
        AdBlockRuleText edited = new AdBlockRuleText(rules.change(0, "x\ny"));
        BitSet moved = rules.remapDeleted(deleted, 0, edited);
        assertEquals("x\ny\nb\n", edited.excluding(moved));
        moved.clear(3);
        assertEquals("x\ny\nb\nb", edited.excluding(moved));
    }
}
