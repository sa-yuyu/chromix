package io.github.chromix.core;

import android.content.res.Resources;
import io.github.chromix.R;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Formats messages from Java and from the built-in browser fixtures at display time. */
public final class DiagnosticMessages {
    private DiagnosticMessages() {}

    private static final Pattern SLOT = Pattern.compile("\\{(\\d+)(?::([mn]))?\\}");
    private static volatile Catalog catalog;

    public static String display(Resources resources, String value) {
        if (resources == null || value == null || value.isEmpty()) return value;
        boolean english = resources.getBoolean(R.bool.diagnostic_english);
        Catalog current = catalog;
        if (current == null) current = load(resources);
        return current.render(value, english);
    }

    private static synchronized Catalog load(Resources resources) {
        if (catalog == null) {
            try (var reader = new BufferedReader(new InputStreamReader(
                    resources.openRawResource(R.raw.diagnostic_messages), StandardCharsets.UTF_8))) {
                catalog = new Catalog(reader);
            } catch (IOException error) {
                throw new IllegalStateException("Cannot load diagnostic messages", error);
            }
        }
        return catalog;
    }

    static final class Catalog {
        private final Map<String, String> english = new HashMap<>(), chinese = new HashMap<>();
        private final List<Template> templates = new ArrayList<>();

        Catalog(BufferedReader reader) throws IOException {
            for (String line; (line = reader.readLine()) != null;) {
                String[] pair = line.split("\t", -1);
                if (pair.length != 2) throw new IOException("Invalid diagnostic message pair");
                if (SLOT.matcher(pair[0]).find()) templates.add(new Template(pair[0], pair[1]));
                else {
                    english.put(pair[0], pair[1]);
                    chinese.put(pair[1], pair[0]);
                }
            }
        }

        String render(String value, boolean toEnglish) {
            String[] lines = value.split("\n", -1);
            for (int i = 0; i < lines.length; i++) lines[i] = line(lines[i], toEnglish, 0);
            return String.join("\n", lines);
        }

        private String line(String value, boolean toEnglish, int depth) {
            if (depth > 12 || value.isEmpty()) return value;
            String exact = (toEnglish ? english : chinese).get(value);
            if (exact != null) return exact;
            // Module messages originate in Chinese. English fixture errors may be nested inside them.
            for (Template template : templates) {
                String translated = template.format(this, value, toEnglish, depth);
                if (translated != null) return translated;
            }
            return value;
        }
    }

    // Plain slots are opaque evidence. Only explicitly marked :m slots contain nested messages.
    private static final class Template {
        final Pattern pattern;
        final String prefix, original, translation;
        final List<Boolean> messages = new ArrayList<>();

        Template(String source, String target) {
            prefix = source.substring(0, source.indexOf('{'));
            original = SLOT.matcher(source).replaceAll("{$1}");
            translation = target;
            Matcher slot = SLOT.matcher(source);
            StringBuilder regex = new StringBuilder();
            int end = 0;
            while (slot.find()) {
                regex.append(Pattern.quote(source.substring(end, slot.start())));
                regex.append("n".equals(slot.group(2)) ? "(\\d+)" : "(.*?)");
                messages.add("m".equals(slot.group(2)));
                end = slot.end();
            }
            pattern = Pattern.compile(regex.append(Pattern.quote(source.substring(end))).toString());
        }

        String format(Catalog catalog, String value, boolean english, int depth) {
            if (!value.startsWith(prefix)) return null;
            Matcher match = pattern.matcher(value);
            if (!match.matches()) return null;
            String format = english ? translation : original;
            Matcher slot = SLOT.matcher(format);
            StringBuilder out = new StringBuilder();
            int end = 0;
            while (slot.find()) {
                int index = Integer.parseInt(slot.group(1));
                String argument = match.group(index + 1);
                out.append(format, end, slot.start()).append(messages.get(index)
                        ? catalog.line(argument, english, depth + 1) : argument);
                end = slot.end();
            }
            return out.append(format, end, format.length()).toString();
        }
    }
}
