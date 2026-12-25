package io.github.chromix.script;

import com.google.re2j.Pattern;
import java.util.BitSet;

/**
 * Compiles Violentmonkey /expression/i rules and glob includes/excludes.
 * Uses linear-time RE2/J for portable ASCII patterns (shared with url-pattern.js),
 * and falls back to a validated, step-bounded java.util.regex.Pattern for valid JS
 * regex features RE2/J cannot represent (lookahead/lookbehind, backreferences, non-ASCII).
 */
final class ScriptUrlPattern {
    private static final int UNICODE_END = 0x110000;
    private static final int MAX_REGEX_LENGTH = 4096;
    private static final int MAX_GROUP_DEPTH = 32;
    private static final int MAX_REPEAT = 1000;
    private static final int MAX_STEPS = 200_000;

    private final Pattern re2Pattern;
    private final int[][] program;
    private final java.util.regex.Pattern jsPattern;

    static boolean isRegex(String rule) {
        return rule.length() > 1 && rule.startsWith("/") && rule.endsWith("/");
    }

    ScriptUrlPattern(String rule) {
        if (isRegex(rule)) {
            if (rule.length() > MAX_REGEX_LENGTH) throw new IllegalArgumentException("正则规则不能超过 4096 个字符");
            String body = rule.substring(1, rule.length() - 1);
            Pattern compiledRe2 = null;
            int[][] compiledProgram = null;
            java.util.regex.Pattern compiledJs = null;
            boolean needsJsFallback = false;
            try {
                String regex = new Re2Parser(body).translate();
                compiledRe2 = Pattern.compile(regex);
                compiledProgram = com.google.re2j.UserscriptPatternProgram.encode(compiledRe2);
            } catch (Re2FallbackException ignored) {
                needsJsFallback = true;
            } catch (com.google.re2j.PatternSyntaxException | StackOverflowError failure) {
                throw new IllegalArgumentException("无效或不支持的匹配规则；重复次数最多 1000");
            }
            if (needsJsFallback) {
                try {
                    String translated = new JsParser(body).translate();
                    compiledJs = java.util.regex.Pattern.compile(translated, java.util.regex.Pattern.CASE_INSENSITIVE);
                } catch (java.util.regex.PatternSyntaxException | StackOverflowError failure) {
                    throw unsupported();
                }
            }
            re2Pattern = compiledRe2;
            program = compiledProgram;
            jsPattern = compiledJs;
        } else {
            StringBuilder out = new StringBuilder("\\A");
            String[] parts = rule.split("\\*", -1);
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) out.append(".*");
                for (char c : parts[i].toCharArray()) out.append(letter(c) ? insensitive(c) : Pattern.quote(String.valueOf(c)));
            }
            try {
                re2Pattern = Pattern.compile(out.append("\\z").toString());
                program = null;
                jsPattern = null;
            } catch (com.google.re2j.PatternSyntaxException | StackOverflowError failure) {
                throw new IllegalArgumentException("无效或不支持的匹配规则；重复次数最多 1000");
            }
        }
    }

    boolean matches(String url) { return matches(url, false); }

    boolean matches(String url, boolean onLimit) {
        if (re2Pattern != null) return re2Pattern.matcher(url).find();
        try {
            return jsPattern.matcher(new BoundedCharSequence(url, MAX_STEPS)).find();
        } catch (StepLimitExceeded | StackOverflowError limited) {
            return onLimit;
        }
    }

    int[][] program() { return program; }
    boolean usesJsRegex() { return jsPattern != null; }

    private static boolean letter(char c) { return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'; }
    private static String insensitive(char c) { return "[" + Character.toLowerCase(c) + Character.toUpperCase(c) + "]"; }
    private static String hex(int value) { return "\\x{" + Integer.toHexString(value) + "}"; }
    private static String javaUnicode(int value) { return String.format(java.util.Locale.ROOT, "\\u%04x", value); }

    private static final class Re2FallbackException extends RuntimeException {
        private static final Re2FallbackException INSTANCE = new Re2FallbackException();
        Re2FallbackException() { super(null, null, false, false); }
    }

    private static final class StepLimitExceeded extends RuntimeException {
        private static final StepLimitExceeded INSTANCE = new StepLimitExceeded();
        StepLimitExceeded() { super(null, null, false, false); }
    }

    private static final class StepCounter {
        int remaining;
        StepCounter(int limit) { remaining = limit; }
        void tick() {
            if (--remaining < 0) throw StepLimitExceeded.INSTANCE;
        }
    }

    private static final class BoundedCharSequence implements CharSequence {
        private final CharSequence delegate;
        private final int start, end;
        private final StepCounter counter;

        BoundedCharSequence(CharSequence delegate, int limit) {
            this(delegate, 0, delegate.length(), new StepCounter(limit));
        }

        private BoundedCharSequence(CharSequence delegate, int start, int end, StepCounter counter) {
            this.delegate = delegate;
            this.start = start;
            this.end = end;
            this.counter = counter;
        }

        @Override public int length() { return end - start; }

        @Override public char charAt(int index) {
            counter.tick();
            return delegate.charAt(start + index);
        }

        @Override public CharSequence subSequence(int s, int e) {
            if (s < 0 || e < s || e > end - start) throw new IndexOutOfBoundsException();
            return new BoundedCharSequence(delegate, start + s, start + e, counter);
        }

        @Override public String toString() {
            return delegate.subSequence(start, end).toString();
        }
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("无效或不支持的正则规则");
    }

    // RE2's /i folds Unicode differently from JS's non-u /i. Expand ASCII letters
    // ourselves. Features RE2 cannot express fall back to JsParser.
    private static final class Re2Parser {
        final String source;
        int index, depth;
        Re2Parser(String source) { this.source = source; }

        String translate() {
            StringBuilder out = new StringBuilder();
            while (index < source.length()) {
                char c = take();
                if (c == '\\') {
                    if (index < source.length() && "bB".indexOf(source.charAt(index)) >= 0) out.append('\\').append(take());
                    else out.append(escaped().expression());
                } else if (c == '[') out.append(characterClass());
                else if (c == '(') {
                    if (++depth > MAX_GROUP_DEPTH) throw unsupported();
                    out.append(c);
                    if (index < source.length() && source.charAt(index) == '?') {
                        if (source.startsWith("?:", index)) {
                            out.append("?:"); index += 2;
                        } else if (source.startsWith("?=", index) || source.startsWith("?!", index)
                                || source.startsWith("?<=", index) || source.startsWith("?<!", index)) {
                            throw Re2FallbackException.INSTANCE;
                        } else throw unsupported();
                    }
                } else if (c == ')') {
                    if (--depth < 0) throw unsupported();
                    out.append(c);
                } else if (c == '^') out.append("\\A");
                else if (c == '$') out.append("\\z");
                else if (c == '.') out.append("[^\\n\\r\\x{2028}\\x{2029}]");
                else if (c == '{') {
                    int end = source.indexOf('}', index);
                    if (end < 0 || !source.substring(index, end).matches("[0-9]+(?:,[0-9]*)?")) throw unsupported();
                    out.append('{').append(source, index, end + 1); index = end + 1;
                } else out.append(letter(c) ? insensitive(c) : String.valueOf(c));
            }
            if (depth != 0) throw unsupported();
            return out.toString();
        }

        private char take() {
            if (index >= source.length()) throw unsupported();
            char c = source.charAt(index++);
            if (c < 32) throw unsupported();
            if (c > 127) throw Re2FallbackException.INSTANCE;
            return c;
        }

        private String characterClass() {
            boolean negative = index < source.length() && source.charAt(index) == '^';
            if (negative) index++;
            BitSet set = new BitSet();
            while (index < source.length() && source.charAt(index) != ']') {
                Atom first = classAtom();
                if (index + 1 < source.length() && source.charAt(index) == '-' && source.charAt(index + 1) != ']') {
                    index++;
                    Atom last = classAtom();
                    if (first.literal < 0 || last.literal < first.literal) throw unsupported();
                    set.set(first.literal, last.literal + 1);
                } else set.or(first.set);
            }
            if (index >= source.length()) throw unsupported();
            index++;
            fold(set);
            if (negative) set.flip(0, UNICODE_END);
            return expression(set);
        }

        private Atom classAtom() {
            char c = take();
            return c == '\\' ? escaped() : new Atom(c);
        }

        private Atom escaped() {
            char c = take();
            if (c == 'x' || c == 'u') {
                int digits = c == 'x' ? 2 : 4;
                if (index + digits > source.length()) throw unsupported();
                String code = source.substring(index, index + digits); index += digits;
                if (!code.matches("[0-9a-fA-F]+")) throw unsupported();
                int value = Integer.parseInt(code, 16);
                if (value > 127) throw Re2FallbackException.INSTANCE;
                return new Atom(value);
            }
            if (c == 'c') {
                char control = take();
                if (!letter(control)) throw unsupported();
                return new Atom(control % 32);
            }
            if (c == '0') {
                if (index < source.length() && Character.isDigit(source.charAt(index))) throw unsupported();
                return new Atom(0);
            }
            if (c >= '1' && c <= '9') throw Re2FallbackException.INSTANCE;
            String controls = "bfnrtv";
            int control = controls.indexOf(c);
            if (control >= 0) return new Atom(new int[]{8, 12, 10, 13, 9, 11}[control]);
            if ("dDwWsS".indexOf(c) >= 0) {
                BitSet set = new BitSet();
                fillShorthand(set, Character.toLowerCase(c));
                if (Character.isUpperCase(c)) set.flip(0, UNICODE_END);
                return new Atom(set);
            }
            if (Character.isLetter(c)) throw unsupported();
            return new Atom(c);
        }
    }

    // Translates valid JS non-u regexes (including lookahead, lookbehind, backreferences,
    // and non-ASCII BMP characters) into java.util.regex syntax without adopting Java-only escapes.
    private static final class JsParser {
        final String source;
        final int totalCaptures;
        int index, depth;

        JsParser(String source) {
            this.source = source;
            this.totalCaptures = countCaptures(source);
        }

        private static int countCaptures(String src) {
            int captures = 0;
            boolean inClass = false;
            for (int i = 0; i < src.length(); i++) {
                char c = src.charAt(i);
                if (c == '\\') { i++; continue; }
                if (c == '[') { inClass = true; continue; }
                if (c == ']') { inClass = false; continue; }
                if (!inClass && c == '(') {
                    if (i + 1 >= src.length() || src.charAt(i + 1) != '?') captures++;
                }
            }
            return captures;
        }

        String translate() {
            StringBuilder out = new StringBuilder(source.length() + 32);
            boolean atom = false;
            while (index < source.length()) {
                char c = take();
                if (c == '\\') {
                    appendEscape(out, false);
                    atom = true;
                } else if (c == '[') {
                    out.append(characterClass());
                    atom = true;
                } else if (c == '(') {
                    if (++depth > MAX_GROUP_DEPTH) throw unsupported();
                    out.append('(');
                    if (index < source.length() && source.charAt(index) == '?') {
                        if (source.startsWith("?:", index) || source.startsWith("?=", index)
                                || source.startsWith("?!", index)) {
                            out.append(source, index, index + 2);
                            index += 2;
                        } else if (source.startsWith("?<=", index) || source.startsWith("?<!", index)) {
                            out.append(source, index, index + 3);
                            index += 3;
                        } else throw unsupported();
                    }
                    atom = false;
                } else if (c == ')') {
                    if (--depth < 0) throw unsupported();
                    out.append(')');
                    atom = true;
                } else if (c == '^') {
                    out.append("\\A");
                    atom = false;
                } else if (c == '$') {
                    out.append("\\z");
                    atom = false;
                } else if (c == '.') {
                    out.append("[^\\n\\r\\u2028\\u2029]");
                    atom = true;
                } else if (c == '*' || c == '+' || c == '?') {
                    if (!atom) throw unsupported();
                    out.append(c);
                    consumeQuantifierModifier(out);
                    atom = false;
                } else if (c == '{') {
                    int end = source.indexOf('}', index);
                    if (end < 0) throw unsupported();
                    String spec = source.substring(index, end);
                    if (!spec.matches("[0-9]+(?:,[0-9]*)?")) throw unsupported();
                    if (!atom) throw unsupported();
                    validateRepeat(spec);
                    out.append('{').append(spec).append('}');
                    index = end + 1;
                    consumeQuantifierModifier(out);
                    atom = false;
                } else if (c == '|') {
                    out.append('|');
                    atom = false;
                } else {
                    out.append(c);
                    atom = true;
                }
            }
            if (depth != 0) throw unsupported();
            return out.toString();
        }

        private void consumeQuantifierModifier(StringBuilder out) {
            if (index < source.length()) {
                char next = source.charAt(index);
                if (next == '?') { out.append('?'); index++; }
                else if (next == '+') throw unsupported(); // Possessive quantifiers are invalid in JS.
            }
        }

        private void validateRepeat(String spec) {
            String[] parts = spec.split(",", -1);
            try {
                int min = Integer.parseInt(parts[0]);
                if (min > MAX_REPEAT) throw unsupported();
                if (parts.length == 2 && !parts[1].isEmpty()) {
                    int max = Integer.parseInt(parts[1]);
                    if (max > MAX_REPEAT || max < min) throw unsupported();
                }
            } catch (NumberFormatException overflow) {
                throw unsupported();
            }
        }

        private char take() {
            if (index >= source.length()) throw unsupported();
            char c = source.charAt(index++);
            if (c < 32) throw unsupported();
            return c;
        }

        private String characterClass() {
            boolean negative = index < source.length() && source.charAt(index) == '^';
            if (negative) index++;
            BitSet set = new BitSet();
            while (index < source.length() && source.charAt(index) != ']') {
                Atom first = classAtom();
                if (index + 1 < source.length() && source.charAt(index) == '-' && source.charAt(index + 1) != ']') {
                    index++;
                    Atom last = classAtom();
                    if (first.literal < 0 || last.literal < first.literal) throw unsupported();
                    set.set(first.literal, last.literal + 1);
                } else set.or(first.set);
            }
            if (index >= source.length()) throw unsupported();
            index++;
            fold(set);
            if (negative) set.flip(0, 0x10000);
            return javaExpression(set);
        }

        private Atom classAtom() {
            char c = take();
            return c == '\\' ? escapedAtom() : new Atom(c);
        }

        private void appendEscape(StringBuilder out, boolean inClass) {
            char c = take();
            if (!inClass && (c == 'b' || c == 'B')) { out.append('\\').append(c); return; }
            if (!inClass && c >= '1' && c <= '9') {
                int group = c - '0';
                if (group > totalCaptures) throw unsupported();
                out.append('\\').append(c);
                return;
            }
            out.append(escapedJavaExpression(c));
        }

        private String escapedJavaExpression(char c) {
            if (c == 'x' || c == 'u') return javaUnicode(parseHex(c == 'x' ? 2 : 4));
            if (c == 'c') {
                char control = take();
                if (!letter(control)) throw unsupported();
                return javaUnicode(control % 32);
            }
            if (c == '0') {
                if (index < source.length() && Character.isDigit(source.charAt(index))) throw unsupported();
                return "\\u0000";
            }
            if (c >= '1' && c <= '9') throw unsupported();
            String controls = "bfnrtv";
            int control = controls.indexOf(c);
            if (control >= 0) return javaUnicode(new int[]{8, 12, 10, 13, 9, 11}[control]);
            if ("dDwWsS".indexOf(c) >= 0) {
                BitSet set = new BitSet();
                fillShorthand(set, Character.toLowerCase(c));
                if (Character.isUpperCase(c)) set.flip(0, 0x10000);
                return javaExpression(set);
            }
            if (Character.isLetter(c)) throw unsupported();
            return java.util.regex.Pattern.quote(String.valueOf(c));
        }

        private Atom escapedAtom() {
            char c = take();
            if (c == 'x' || c == 'u') return new Atom(parseHex(c == 'x' ? 2 : 4));
            if (c == 'c') {
                char control = take();
                if (!letter(control)) throw unsupported();
                return new Atom(control % 32);
            }
            if (c == '0') {
                if (index < source.length() && Character.isDigit(source.charAt(index))) throw unsupported();
                return new Atom(0);
            }
            if (c >= '1' && c <= '9') throw unsupported();
            String controls = "bfnrtv";
            int control = controls.indexOf(c);
            if (control >= 0) return new Atom(new int[]{8, 12, 10, 13, 9, 11}[control]);
            if ("dDwWsS".indexOf(c) >= 0) {
                BitSet set = new BitSet();
                fillShorthand(set, Character.toLowerCase(c));
                if (Character.isUpperCase(c)) set.flip(0, 0x10000);
                return new Atom(set);
            }
            if (Character.isLetter(c)) throw unsupported();
            return new Atom(c);
        }

        private int parseHex(int digits) {
            if (index + digits > source.length()) throw unsupported();
            String code = source.substring(index, index + digits);
            index += digits;
            if (!code.matches("[0-9a-fA-F]+")) throw unsupported();
            return Integer.parseInt(code, 16);
        }
    }

    private static void fillShorthand(BitSet set, char lower) {
        switch (lower) {
            case 'd': set.set('0', '9' + 1); break;
            case 'w': set.set('0', '9' + 1); set.set('A', 'Z' + 1); set.set('a', 'z' + 1); set.set('_'); break;
            case 's':
                set.set(9, 14); set.set(0x2000, 0x200b);
                for (int value : new int[]{32, 0xa0, 0x1680, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000, 0xfeff}) set.set(value);
                break;
        }
    }

    private static final class Atom {
        final int literal;
        final BitSet set;
        Atom(int value) { literal = value; set = new BitSet(); set.set(value); }
        Atom(BitSet set) { literal = -1; this.set = set; }
        String expression() { fold(set); return ScriptUrlPattern.expression(set); }
    }

    private static void fold(BitSet set) {
        for (char c = 'a'; c <= 'z'; c++) if (set.get(c) || set.get(Character.toUpperCase(c))) {
            set.set(c); set.set(Character.toUpperCase(c));
        }
    }

    private static String expression(BitSet set) {
        if (set.isEmpty()) return "[^\\x{0}-\\x{10ffff}]";
        StringBuilder out = new StringBuilder("[");
        for (int start = set.nextSetBit(0); start >= 0;) {
            int end = set.nextClearBit(start);
            out.append(hex(start));
            if (end > start + 1) out.append('-').append(hex(end - 1));
            start = set.nextSetBit(end);
        }
        return out.append(']').toString();
    }

    private static String javaExpression(BitSet set) {
        if (set.isEmpty()) return "[^\\u0000-\\uffff]";
        StringBuilder out = new StringBuilder("[");
        for (int start = set.nextSetBit(0); start >= 0;) {
            int end = set.nextClearBit(start);
            out.append(javaUnicode(start));
            if (end > start + 1) out.append('-').append(javaUnicode(end - 1));
            start = set.nextSetBit(end);
        }
        return out.append(']').toString();
    }
}
