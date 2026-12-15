package io.github.chromix.ui;

import io.github.chromix.R;
import io.github.chromix.adblock.AdBlockCosmetics;
import io.github.chromix.adblock.AdBlockPageLog;
import java.util.concurrent.CompletionException;
import org.junit.Test;
import static org.junit.Assert.*;

public class AdBlockUiMappingTest {
    @Test public void pickerMessageRecognizesRendererErrorStack() {
        assertEquals(R.string.picker_style_unavailable,
                AdBlockPanels.pickerMessageRes("Error: STYLE_UNAVAILABLE\n    at preview"));
        assertEquals(R.string.element_action_failed_see_the_module_log_for,
                AdBlockPanels.pickerMessageRes("Error: unrelated\n    at STYLE_UNAVAILABLE"));
    }
    @Test public void pickerMessageUsesStructuredExceptionsAndEnglishJsCodesInsteadOfChineseText() {
        assertEquals(R.string.picker_style_unavailable, AdBlockPanels.pickerMessageRes(
                new AdBlockCosmetics.PickerException(
                        AdBlockCosmetics.PickerException.Reason.STYLE_UNAVAILABLE, "style unavailable")));
        assertEquals(R.string.picker_entry_not_ready, AdBlockPanels.pickerMessageRes(
                new CompletionException(new AdBlockCosmetics.PickerException(
                        AdBlockCosmetics.PickerException.Reason.ENTRY_NOT_READY, "entry not ready"))));
        assertEquals(R.string.picker_ended, AdBlockPanels.pickerMessageRes(
                new AdBlockCosmetics.PickerException(
                        AdBlockCosmetics.PickerException.Reason.PICKER_ENDED, "picker ended")));

        assertEquals(R.string.picker_style_unavailable, AdBlockPanels.pickerMessageRes("STYLE_UNAVAILABLE"));
        assertEquals(R.string.empty_selector_select_an_element_again, AdBlockPanels.pickerMessageRes("Empty selector"));
        assertEquals(R.string.element_action_failed_try_again, AdBlockPanels.pickerMessageRes((String) null));
        assertEquals(R.string.element_action_failed_see_the_module_log_for,
                AdBlockPanels.pickerMessageRes("当前页面已变化且不应按中文前缀透传"));
    }

    @Test public void copyableRuleReadsStructuredRuleWithoutParsingLocalizedDetails() {
        AdBlockPageLog.Entry withRule = new AdBlockPageLog.Entry(
                1L, 100L, "https://ads.example/a.js", "script",
                "  ||ads.example/a.js^  ", "EasyList", "命中规则　||wrong.example^");
        assertEquals("||ads.example/a.js^", AdBlockPageLogPage.copyableRule(withRule));

        AdBlockPageLog.Entry withoutRule = new AdBlockPageLog.Entry(
                2L, 101L, "https://ads.example/b.js", "script",
                "订阅来源　EasyList\n命中规则　||example.test^");
        assertEquals("", AdBlockPageLogPage.copyableRule(withoutRule));
        assertEquals("", AdBlockPageLogPage.copyableRule(null));
    }
}
