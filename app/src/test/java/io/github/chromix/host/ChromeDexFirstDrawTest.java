// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.io.File;
import java.util.List;
import java.util.Set;

import org.jf.dexlib2.immutable.*;
import org.jf.dexlib2.immutable.instruction.*;
import org.jf.dexlib2.immutable.reference.*;
import org.junit.Test;

import static io.github.chromix.host.ChromeDexIndex.*;
import static org.jf.dexlib2.Opcode.*;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public final class ChromeDexFirstDrawTest {
    private static final String BASE = "LParent;", CONTROL = "LControl;";
    private static final String OBJECT = "Ljava/lang/Object;";

    private static ImmutableField field(String type, String name, String value) {
        return new ImmutableField(type, name, value, 1, null, Set.of(), Set.of());
    }

    private static ImmutableInstruction21c text(String anchor) {
        return new ImmutableInstruction21c(CONST_STRING, 0, new ImmutableStringReference(anchor));
    }

    private static ImmutableMethod signal(String name) {
        return new ImmutableMethod(BASE, name, List.of(), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(3, List.of(text("onFirstDrawComplete"),
                        new ImmutableInstruction22c(IGET_OBJECT, 1, 2, field(BASE, "c", CONTROL)),
                        new ImmutableInstruction22c(IPUT_BOOLEAN, 0, 1, field(CONTROL, "written", "Z")),
                        new ImmutableInstruction35c(INVOKE_VIRTUAL, 1, 1, 0, 0, 0, 0,
                                new ImmutableMethodReference(CONTROL, "check", List.of(), "V")),
                        new ImmutableInstruction35c(INVOKE_STATIC, 2, 0, 1, 0, 0, 0,
                                new ImmutableMethodReference("Lorg/chromium/base/task/PostTask;", "post",
                                        List.of("I", "Ljava/lang/Runnable;"), "V"))), List.of(), List.of()));
    }

    private static ChromeDexIndex fixture(boolean ambiguous, String read) {
        var index = new ChromeDexIndex();
        var create = new ImmutableMethod(BASE, "onCreate", List.of(new ImmutableMethodParameter(BUNDLE, Set.of(), null)),
                "V", 1, Set.of(), Set.of(), new ImmutableMethodImplementation(3,
                List.of(text("AsyncInitializationActivity.onCreate()")), List.of(), List.of()));
        var check = new ImmutableMethod(CONTROL, "check", List.of(), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(new ImmutableInstruction22c(IGET_BOOLEAN, 0, 1,
                        field(CONTROL, read, "Z"))), List.of(), List.of()));
        index.classes.put(TABBED, new ImmutableClassDef(TABBED, 1, BASE, List.of(), null, Set.of(), List.of(), List.of()));
        index.classes.put(BASE, new ImmutableClassDef(BASE, 1, OBJECT, List.of(), null, Set.of(),
                List.of(field(BASE, "c", CONTROL)), ambiguous ? List.of(create, signal("a"), signal("b"))
                        : List.of(create, signal("a"))));
        index.classes.put(CONTROL, new ImmutableClassDef(CONTROL, 1, OBJECT, List.of(), null, Set.of(),
                List.of(field(CONTROL, "written", "Z"), field(CONTROL, "other", "Z")), List.of(check)));
        return index;
    }

    @Test public void renamedControllerMustReadTheWrittenFlag() {
        assertEquals(new Member(BASE, "a", "V", List.of(), false), ChromeDexFirstDraw.locate(fixture(false, "written")));
        assertThrows(IllegalStateException.class, () -> ChromeDexFirstDraw.locate(fixture(false, "other")));
    }

    @Test public void ambiguousSignalMissingControllerAndUnrelatedParentAreRejected() {
        assertThrows(IllegalStateException.class, () -> ChromeDexFirstDraw.locate(fixture(true, "written")));
        for (String missing : List.of(CONTROL, BASE, TABBED)) {
            var index = fixture(false, "written");
            index.classes.remove(missing);
            assertThrows(IllegalStateException.class, () -> ChromeDexFirstDraw.locate(index));
        }
    }

    private static void archive(String apk) throws Exception {
        String path = "chrome-apks/com.android.chrome/" + apk;
        File file = new File(path);
        if (!file.isFile()) file = new File("..", path);
        assumeTrue("Local archive missing: " + apk, file.isFile());
        var member = ChromeDexFirstDraw.locate(file);
        assertFalse(member.isStatic());
        assertEquals("V", member.result());
        assertTrue(member.parameters().isEmpty());
    }

    @Test public void browserSplit() throws Exception {
        archive("159.0.8154.112/815411204-arm64-v8a/split_chrome.apk");
    }

    @Test public void singleApk() throws Exception {
        archive("159.0.8154.80/815408004-arm64-v8a/base.apk");
    }
}
