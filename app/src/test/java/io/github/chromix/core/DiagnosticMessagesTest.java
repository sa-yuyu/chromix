package io.github.chromix.core;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class DiagnosticMessagesTest {
    @Test public void hookFailuresAndInterruptedRequestsKeepEvidenceInBothLanguages() throws Exception {
        Path catalog = Path.of("src/main/res/raw/diagnostic_messages.tsv");
        try (var reader = Files.newBufferedReader(catalog)) {
            var messages = new DiagnosticMessages.Catalog(reader);
            String evidence = "java.lang.IllegalStateException";
            String chinese = "不可用（前置失败）\n最近异常记录：" + evidence + "\n已中断";
            String english = "Unavailable (prerequisite failed)\nLatest error: " + evidence + "\nInterrupted";
            assertEquals(english, messages.render(chinese, true));
            assertEquals(chinese, messages.render(chinese, false));
            assertEquals("No applicable rules", messages.render("没有适用的规则", true));
        }
    }
}
