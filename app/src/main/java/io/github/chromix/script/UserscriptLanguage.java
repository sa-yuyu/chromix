// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.os.Bundle;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.rosemoe.sora.lang.EmptyLanguage;
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager;
import io.github.rosemoe.sora.lang.analysis.AsyncIncrementalAnalyzeManager;
import io.github.rosemoe.sora.lang.analysis.IncrementalAnalyzeManager;
import io.github.rosemoe.sora.lang.completion.CompletionItemKind;
import io.github.rosemoe.sora.lang.completion.CompletionPublisher;
import io.github.rosemoe.sora.lang.completion.SimpleCompletionItem;
import io.github.rosemoe.sora.lang.styling.CodeBlock;
import io.github.rosemoe.sora.lang.styling.Span;
import io.github.rosemoe.sora.lang.styling.SpanFactory;
import io.github.rosemoe.sora.lang.styling.TextStyle;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.Content;
import io.github.rosemoe.sora.text.ContentReference;
import io.github.rosemoe.sora.widget.SymbolPairMatch;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;

/**
 * Lightweight incremental JavaScript + Userscript metadata language for Sora Editor.
 * Avoids heavy TextMate/Oniguruma native runtimes while highlighting // ==UserScript==
 * headers, JS syntax, GM_* / GM.* APIs, folding blocks, smart indent, and autocomplete.
 */
public final class UserscriptLanguage extends EmptyLanguage {
    private static final int STATE_NORMAL = 0;
    private static final int STATE_BLOCK_COMMENT = 1;
    private static final int STATE_TEMPLATE = 2;
    private static final int STATE_META = 4;

    private static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList(
            "async", "await", "break", "case", "catch", "class", "const", "continue",
            "debugger", "default", "delete", "do", "else", "export", "extends", "false",
            "finally", "for", "from", "function", "get", "if", "import", "in", "instanceof",
            "let", "new", "null", "of", "return", "set", "static", "super", "switch",
            "this", "throw", "true", "try", "typeof", "undefined", "var", "void", "while",
            "with", "yield"
    ));

    private static final Set<String> BUILTINS = new HashSet<>(Arrays.asList(
            "GM", "GM_info", "GM_getValue", "GM_setValue", "GM_deleteValue", "GM_listValues",
            "GM_addValueChangeListener", "GM_removeValueChangeListener", "GM_addStyle",
            "GM_addElement", "GM_xmlhttpRequest", "GM_download", "GM_openInTab",
            "GM_registerMenuCommand", "GM_unregisterMenuCommand", "GM_notification",
            "GM_setClipboard", "GM_getResourceText", "GM_getResourceURL", "GM_getTab",
            "GM_saveTab", "GM_getTabs", "GM_cookie", "GM_log",
            "unsafeWindow", "window", "document", "console", "fetch", "Promise",
            "MutationObserver", "URL", "URLSearchParams", "Response", "Request",
            "Headers", "ReadableStream", "JSON", "Math", "Object", "Array", "Map", "Set",
            "RegExp", "Date", "Error", "Symbol", "Proxy", "Reflect", "setTimeout",
            "setInterval", "clearTimeout", "clearInterval", "requestAnimationFrame"
    ));

    private static final String[] META_KEYS = {
            "@name", "@namespace", "@version", "@description", "@author", "@match",
            "@include", "@exclude", "@grant", "@require", "@resource", "@run-at",
            "@connect", "@icon", "@homepageURL", "@supportURL", "@updateURL",
            "@downloadURL", "@noframes", "@unwrap"
    };

    private static final String[] GM_COMPLETIONS = {
            "GM_xmlhttpRequest", "GM_getValue", "GM_setValue", "GM_deleteValue", "GM_listValues",
            "GM_addValueChangeListener", "GM_removeValueChangeListener", "GM_addStyle",
            "GM_addElement", "GM_registerMenuCommand", "GM_unregisterMenuCommand", "GM_openInTab",
            "GM_notification", "GM_setClipboard", "GM_download", "GM_getResourceText",
            "GM_getResourceURL", "GM_getTab", "GM_saveTab", "GM_getTabs", "GM_cookie",
            "GM_info", "GM_log",
            "GM.xmlHttpRequest", "GM.getValue", "GM.setValue", "GM.deleteValue", "GM.listValues",
            "GM.addStyle", "GM.addElement", "GM.registerMenuCommand", "GM.unregisterMenuCommand",
            "GM.openInTab", "GM.notification", "GM.setClipboard", "GM.download",
            "GM.getResourceUrl", "GM.getResourceText", "GM.cookie", "GM.info",
            "unsafeWindow", "document.querySelector", "document.querySelectorAll",
            "MutationObserver", "addEventListener", "console.log"
    };

    private final Analyzer analyzer = new Analyzer();
    private final SymbolPairMatch pairs = new SymbolPairMatch.DefaultSymbolPairs();

    @Override public AnalyzeManager getAnalyzeManager() { return analyzer; }

    @Override public int getInterruptionLevel() { return INTERRUPTION_LEVEL_SLIGHT; }

    @Override public SymbolPairMatch getSymbolPairs() { return pairs; }

    @Override public boolean useTab() { return false; }

    @Override public int getIndentAdvance(ContentReference content, int line, int column) {
        if (line < 0 || line >= content.getLineCount()) return 0;
        CharSequence text = content.getLine(line);
        int end = Math.min(column, text.length());
        int advance = 0;
        boolean inSingle = false, inDouble = false, inBack = false;
        for (int i = 0; i < end; i++) {
            char c = text.charAt(i);
            if (c == '\\' && (inSingle || inDouble || inBack)) { i++; continue; }
            if (!inDouble && !inBack && c == '\'') { inSingle = !inSingle; continue; }
            if (!inSingle && !inBack && c == '"') { inDouble = !inDouble; continue; }
            if (!inSingle && !inDouble && c == '`') { inBack = !inBack; continue; }
            if (inSingle || inDouble || inBack) continue;
            if (c == '/' && i + 1 < end && text.charAt(i + 1) == '/') break;
            if (c == '{' || c == '[' || c == '(') advance += 2;
            else if (c == '}' || c == ']' || c == ')') advance -= 2;
        }
        return Math.max(0, advance);
    }

    @Override public void requireAutoComplete(ContentReference content, CharPosition position,
                                              CompletionPublisher publisher, Bundle extraArguments) {
        int line = position.line;
        int col = position.column;
        if (line < 0 || line >= content.getLineCount()) return;
        CharSequence lineText = content.getLine(line);
        int start = Math.min(col, lineText.length());
        while (start > 0) {
            char c = lineText.charAt(start - 1);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '@' || c == '.' || c == '-') start--;
            else break;
        }
        String prefix = lineText.subSequence(start, Math.min(col, lineText.length())).toString();
        if (prefix.isEmpty()) return;
        String lower = prefix.toLowerCase(java.util.Locale.ROOT);
        int prefixLen = prefix.length();
        if (prefix.startsWith("@")) {
            for (String key : META_KEYS) {
                if (key.toLowerCase(java.util.Locale.ROOT).startsWith(lower)) {
                    publisher.addItem(new SimpleCompletionItem(key, "Userscript 元数据", prefixLen, key + " ")
                            .kind(CompletionItemKind.Property));
                }
            }
            return;
        }
        for (String api : GM_COMPLETIONS) {
            if (api.toLowerCase(java.util.Locale.ROOT).startsWith(lower) && !api.equals(prefix)) {
                publisher.addItem(new SimpleCompletionItem(api, "Userscript API", prefixLen, api)
                        .kind(CompletionItemKind.Function));
            }
        }
        for (String kw : KEYWORDS) {
            if (kw.startsWith(lower) && !kw.equals(prefix)) {
                publisher.addItem(new SimpleCompletionItem(kw, "关键字", prefixLen, kw)
                        .kind(CompletionItemKind.Keyword));
            }
        }
    }

    @Override public void destroy() {
        analyzer.destroy();
    }

    private static final class Analyzer extends AsyncIncrementalAnalyzeManager<Integer, Span> {
        private static final long STYLE_NORMAL = TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL);
        private static final long STYLE_KEYWORD = TextStyle.makeStyle(EditorColorScheme.KEYWORD, 0, true, false, false);
        private static final long STYLE_BUILTIN = TextStyle.makeStyle(EditorColorScheme.FUNCTION_NAME);
        private static final long STYLE_LITERAL = TextStyle.makeStyle(EditorColorScheme.LITERAL);
        private static final long STYLE_COMMENT = TextStyle.makeStyle(EditorColorScheme.COMMENT, 0, false, true, false);
        private static final long STYLE_OPERATOR = TextStyle.makeStyle(EditorColorScheme.OPERATOR);
        private static final long STYLE_META_BOUNDARY = TextStyle.makeStyle(EditorColorScheme.ANNOTATION, 0, true, false, false);
        private static final long STYLE_META_KEY = TextStyle.makeStyle(EditorColorScheme.ANNOTATION);
        private static final long STYLE_META_VALUE = TextStyle.makeStyle(EditorColorScheme.ATTRIBUTE_VALUE);

        @Override public Integer getInitialState() { return STATE_NORMAL; }

        @Override public boolean stateEquals(Integer state, Integer another) {
            return state != null && state.equals(another);
        }

        @Override public IncrementalAnalyzeManager.LineTokenizeResult<Integer, Span> tokenizeLine(
                CharSequence line, Integer stateObj, int lineIndex) {
            int state = stateObj == null ? STATE_NORMAL : stateObj;
            int len = line.length();
            List<Span> spans = new ArrayList<>();
            if (len == 0) {
                spans.add(SpanFactory.obtain(0, STYLE_NORMAL));
                return new IncrementalAnalyzeManager.LineTokenizeResult<>(state, spans, spans);
            }

            // Detect // ==UserScript== / // ==/UserScript== metadata block
            String trimmed = trimLeft(line);
            if ((state & STATE_BLOCK_COMMENT) == 0 && (state & STATE_TEMPLATE) == 0) {
                if (trimmed.startsWith("// ==UserScript==")) {
                    spans.add(SpanFactory.obtain(0, STYLE_META_BOUNDARY));
                    return new IncrementalAnalyzeManager.LineTokenizeResult<>(STATE_META, spans, spans);
                }
                if ((state & STATE_META) != 0) {
                    if (trimmed.startsWith("// ==/UserScript==")) {
                        spans.add(SpanFactory.obtain(0, STYLE_META_BOUNDARY));
                        return new IncrementalAnalyzeManager.LineTokenizeResult<>(STATE_NORMAL, spans, spans);
                    }
                    if (trimmed.startsWith("//")) {
                        tokenizeMetaLine(line, spans);
                        return new IncrementalAnalyzeManager.LineTokenizeResult<>(STATE_META, spans, spans);
                    }
                    state = STATE_NORMAL;
                }
            }

            int i = 0;
            while (i < len) {
                if ((state & STATE_BLOCK_COMMENT) != 0) {
                    int start = i;
                    int end = indexOf(line, "*/", i);
                    if (end < 0) {
                        addSpan(spans, start, STYLE_COMMENT);
                        i = len;
                    } else {
                        addSpan(spans, start, STYLE_COMMENT);
                        i = end + 2;
                        state &= ~STATE_BLOCK_COMMENT;
                    }
                    continue;
                }
                if ((state & STATE_TEMPLATE) != 0) {
                    int start = i;
                    while (i < len) {
                        char ch = line.charAt(i);
                        if (ch == '\\' && i + 1 < len) { i += 2; continue; }
                        if (ch == '`') { i++; state &= ~STATE_TEMPLATE; break; }
                        i++;
                    }
                    addSpan(spans, start, STYLE_LITERAL);
                    continue;
                }

                char c = line.charAt(i);
                if (Character.isWhitespace(c)) {
                    int start = i;
                    while (i < len && Character.isWhitespace(line.charAt(i))) i++;
                    addSpan(spans, start, STYLE_NORMAL);
                    continue;
                }
                if (c == '/' && i + 1 < len) {
                    char next = line.charAt(i + 1);
                    if (next == '/') {
                        addSpan(spans, i, STYLE_COMMENT);
                        break;
                    }
                    if (next == '*') {
                        int start = i;
                        int end = indexOf(line, "*/", i + 2);
                        addSpan(spans, start, STYLE_COMMENT);
                        if (end < 0) {
                            state |= STATE_BLOCK_COMMENT;
                            break;
                        }
                        i = end + 2;
                        continue;
                    }
                }
                if (c == '\'' || c == '"') {
                    int start = i++;
                    while (i < len) {
                        char ch = line.charAt(i);
                        if (ch == '\\' && i + 1 < len) { i += 2; continue; }
                        i++;
                        if (ch == c) break;
                    }
                    addSpan(spans, start, STYLE_LITERAL);
                    continue;
                }
                if (c == '`') {
                    int start = i++;
                    boolean closed = false;
                    while (i < len) {
                        char ch = line.charAt(i);
                        if (ch == '\\' && i + 1 < len) { i += 2; continue; }
                        i++;
                        if (ch == '`') { closed = true; break; }
                    }
                    addSpan(spans, start, STYLE_LITERAL);
                    if (!closed) state |= STATE_TEMPLATE;
                    continue;
                }
                if (Character.isDigit(c) || (c == '.' && i + 1 < len && Character.isDigit(line.charAt(i + 1)))) {
                    int start = i++;
                    while (i < len) {
                        char ch = line.charAt(i);
                        if (Character.isLetterOrDigit(ch) || ch == '.' || ch == '_') i++;
                        else break;
                    }
                    addSpan(spans, start, STYLE_LITERAL);
                    continue;
                }
                if (isIdentStart(c)) {
                    int start = i++;
                    while (i < len && isIdentPart(line.charAt(i))) i++;
                    String word = line.subSequence(start, i).toString();
                    long style = KEYWORDS.contains(word) ? STYLE_KEYWORD
                            : BUILTINS.contains(word) ? STYLE_BUILTIN : STYLE_NORMAL;
                    addSpan(spans, start, style);
                    continue;
                }
                if (isOperator(c)) {
                    int start = i++;
                    while (i < len && isOperator(line.charAt(i))) i++;
                    addSpan(spans, start, STYLE_OPERATOR);
                    continue;
                }
                addSpan(spans, i, STYLE_NORMAL);
                i++;
            }

            if (spans.isEmpty()) spans.add(SpanFactory.obtain(0, STYLE_NORMAL));
            return new IncrementalAnalyzeManager.LineTokenizeResult<>(state, spans, spans);
        }

        private static void tokenizeMetaLine(CharSequence line, List<Span> spans) {
            int len = line.length();
            int at = -1;
            for (int i = 0; i < len; i++) {
                if (line.charAt(i) == '@') { at = i; break; }
            }
            if (at < 0) {
                spans.add(SpanFactory.obtain(0, STYLE_COMMENT));
                return;
            }
            if (at > 0) spans.add(SpanFactory.obtain(0, STYLE_COMMENT));
            int keyEnd = at + 1;
            while (keyEnd < len && !Character.isWhitespace(line.charAt(keyEnd))) keyEnd++;
            spans.add(SpanFactory.obtain(at, STYLE_META_KEY));
            if (keyEnd < len) spans.add(SpanFactory.obtain(keyEnd, STYLE_META_VALUE));
        }

        private static void addSpan(List<Span> spans, int col, long style) {
            if (!spans.isEmpty()) {
                Span last = spans.get(spans.size() - 1);
                if (last.getStyle() == style) return;
            }
            spans.add(SpanFactory.obtain(col, style));
        }

        @Override public List<Span> generateSpansForLine(IncrementalAnalyzeManager.LineTokenizeResult<Integer, Span> result) {
            return result.tokens;
        }

        @Override public List<CodeBlock> computeBlocks(Content text, CodeBlockAnalyzeDelegate delegate) {
            List<CodeBlock> blocks = new ArrayList<>();
            Deque<CodeBlock> stack = new ArrayDeque<>();
            int lines = text.getLineCount();
            int metaStart = -1;
            for (int lineIdx = 0; lineIdx < lines && delegate.isNotCancelled(); lineIdx++) {
                CharSequence line = text.getLine(lineIdx);
                String trimmed = trimLeft(line);
                if (trimmed.startsWith("// ==UserScript==")) {
                    metaStart = lineIdx;
                    continue;
                }
                if (metaStart >= 0 && trimmed.startsWith("// ==/UserScript==")) {
                    if (lineIdx > metaStart) {
                        CodeBlock block = new CodeBlock();
                        block.startLine = metaStart;
                        block.startColumn = 0;
                        block.endLine = lineIdx;
                        block.endColumn = line.length();
                        blocks.add(block);
                    }
                    metaStart = -1;
                    continue;
                }
                boolean inSingle = false, inDouble = false;
                for (int c = 0; c < line.length(); c++) {
                    char ch = line.charAt(c);
                    if (ch == '\\' && (inSingle || inDouble)) { c++; continue; }
                    if (!inDouble && ch == '\'') { inSingle = !inSingle; continue; }
                    if (!inSingle && ch == '"') { inDouble = !inDouble; continue; }
                    if (inSingle || inDouble) continue;
                    if (ch == '/' && c + 1 < line.length() && line.charAt(c + 1) == '/') break;
                    if (ch == '{') {
                        CodeBlock b = new CodeBlock();
                        b.startLine = lineIdx;
                        b.startColumn = c;
                        stack.push(b);
                    } else if (ch == '}' && !stack.isEmpty()) {
                        CodeBlock b = stack.pop();
                        if (lineIdx > b.startLine) {
                            b.endLine = lineIdx;
                            b.endColumn = c;
                            blocks.add(b);
                        }
                    }
                }
            }
            return blocks;
        }

        private static String trimLeft(CharSequence s) {
            int i = 0, len = s.length();
            while (i < len && Character.isWhitespace(s.charAt(i))) i++;
            return s.subSequence(i, len).toString();
        }

        private static int indexOf(CharSequence s, String needle, int from) {
            int nLen = needle.length(), max = s.length() - nLen;
            for (int i = from; i <= max; i++) {
                boolean match = true;
                for (int j = 0; j < nLen; j++) {
                    if (s.charAt(i + j) != needle.charAt(j)) { match = false; break; }
                }
                if (match) return i;
            }
            return -1;
        }

        private static boolean isIdentStart(char c) {
            return Character.isLetter(c) || c == '_' || c == '$';
        }

        private static boolean isIdentPart(char c) {
            return Character.isLetterOrDigit(c) || c == '_' || c == '$';
        }

        private static boolean isOperator(char c) {
            return "{}()[].,;:+-*/%=!<>&|^~?".indexOf(c) >= 0;
        }
    }
}
