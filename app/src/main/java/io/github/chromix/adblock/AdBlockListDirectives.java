package io.github.chromix.adblock;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeMap;
import okhttp3.HttpUrl;
import org.json.JSONArray;
import org.json.JSONObject;

final class AdBlockListDirectives implements AdBlockLists.IncludePlanner {
    private static final Set<String> ENV = Set.of("env_chromium", "env_mobile");

    private static boolean condition(String expression) throws IOException {
        expression = expression.trim();
        if (expression.startsWith("(") && expression.endsWith(")"))
            expression = expression.substring(1, expression.length() - 1).trim();
        String[] terms = expression.split("\\s+");
        if (terms.length % 2 == 0) throw new IOException("Invalid filter condition");
        boolean value = false;
        for (int i = 0; i < terms.length; i += 2) {
            String token = terms[i];
            boolean negate = token.startsWith("!");
            if (negate) token = token.substring(1);
            if (!token.matches("[a-zA-Z0-9_]+")) throw new IOException("Invalid filter condition");
            boolean term = ENV.contains(token) != negate;
            if (i == 0) value = term;
            else if (terms[i - 1].equals("&&")) value &= term;
            else if (terms[i - 1].equals("||")) value |= term;
            else throw new IOException("Invalid filter condition");
        }
        return value;
    }

    // Run the compiler's parser without creating expanded text or a source map.
    static void validateCustomRules(String rules) {
        if (!AdBlockLists.mayContainDirectives(rules)) return;
        try {
            new AdBlockListDirectives().visit(rules, null, (line, child, number) -> {});
        } catch (Exception failure) {
            throw new IllegalArgumentException("自定义规则指令无效，请检查条件块并移除外部引用", failure);
        }
    }

    private interface Visitor {
        void line(String text, String child, int lineNumber) throws Exception;
    }

    private void visit(String body, String base, Visitor visitor) throws Exception {
        var parents = new ArrayDeque<Boolean>();
        boolean active = true;
        var reader = new BufferedReader(new StringReader(body));
        for (int lineNumber = 1; ; lineNumber++) {
            String line = reader.readLine();
            if (line == null) break;
            if (line.startsWith("!#if ")) {
                parents.push(active);
                active = active && condition(line.substring(5));
            } else if (line.trim().equals("!#else")) {
                if (parents.isEmpty()) throw new IOException("Unexpected !#else");
                active = parents.peek() && !active;
            } else if (line.trim().equals("!#endif")) {
                if (parents.isEmpty()) throw new IOException("Unexpected !#endif");
                active = parents.pop();
            } else if (active) {
                String child = null;
                if (line.startsWith("!#include")) {
                    if (base == null || base.isEmpty()) throw new IOException("Custom rules cannot include external lists");
                    String[] parts = line.split("\\s+", 3);
                    if (!parts[0].equals("!#include") || parts.length < 2) throw new IOException("Invalid include");
                    String path = parts[1];
                    String decoded = new URI(path).getPath();
                    if (decoded == null || decoded.isEmpty() || decoded.startsWith("/") || decoded.contains("..")
                            || decoded.matches(".*[\\\\:?#%\\s].*") || path.contains("?") || path.contains("#")
                            || path.startsWith("//")) throw new IOException("Invalid relative include");
                    HttpUrl resolved = HttpUrl.get(base).resolve(path);
                    if (resolved == null) throw new IOException("Invalid include URL");
                    child = resolved.toString();
                    redirect(base, child);
                }
                visitor.line(line, child, lineNumber);
            }
        }
        if (!parents.isEmpty()) throw new IOException("Unclosed filter condition");
    }

    @Override public void redirect(String from, String next) throws IOException {
        HttpUrl parent = HttpUrl.get(from), child = HttpUrl.get(next);
        String path = parent.encodedPath();
        String directory = path.substring(0, path.lastIndexOf('/') + 1);
        if (!child.scheme().equals(parent.scheme()) || !child.host().equals(parent.host())
                || child.port() != parent.port() || !child.username().isEmpty() || !child.password().isEmpty()
                || !child.encodedPath().startsWith(directory))
            throw new IOException("Include left its origin or directory");
    }

    @Override public JSONArray urls(String text, String url) throws Exception {
        var children = new LinkedHashSet<String>();
        visit(text, url, (line, child, lineNumber) -> {
            if (child != null && children.add(child) && children.size() >= 64)
                throw new IOException("Too many include files");
        });
        return new JSONArray(children);
    }

    record Location(String resource, int line) {}

    static final class SourceMap {
        private final TreeMap<Integer, Location> runs = new TreeMap<>();
        private int emitted, previousLine;
        private String previousResource;

        void append(String resource, int line) {
            emitted++;
            if (!resource.equals(previousResource) || line != previousLine + 1)
                runs.put(emitted, new Location(resource, line));
            previousResource = resource;
            previousLine = line;
        }

        Location locate(int line) {
            var run = runs.floorEntry(line);
            if (run == null) return new Location("", line);
            Location start = run.getValue();
            return new Location(start.resource(), start.line() + (line - run.getKey()));
        }

        JSONArray snapshot() {
            JSONArray entries = new JSONArray();
            runs.forEach((offset, start) -> entries.put(new JSONArray().put(offset)
                    .put(start.resource()).put(start.line())));
            return entries;
        }

        static SourceMap restore(JSONArray entries) throws org.json.JSONException {
            SourceMap map = new SourceMap();
            for (int i = 0; i < entries.length(); i++) {
                JSONArray run = entries.getJSONArray(i);
                map.runs.put(run.getInt(0), new Location(run.getString(1), run.getInt(2)));
            }
            return map;
        }
    }

    String expanded(JSONObject root, SourceMap positions) throws Exception {
        String text = root.getString("text");
        JSONArray docs = root.optJSONArray("documents");
        if (!text.contains("!#") && (docs == null || docs.length() == 0)) return text;
        var children = new HashMap<String, JSONObject>();
        for (int i = 0; docs != null && i < docs.length(); i++) {
            JSONObject doc = docs.getJSONObject(i);
            String url = doc.getString("url");
            redirect(url, doc.getString("finalURL"));
            children.put(url, doc);
        }
        var visited = new HashSet<String>();
        var result = new StringBuilder();
        class Expander {
            void append(JSONObject doc, int depth) throws Exception {
                if (depth > 8) throw new IOException("Too many include levels");
                String finalUrl = doc.optString("finalURL");
                String resource = depth == 0 ? "" : finalUrl;
                visit(doc.getString("text"), finalUrl, (line, child, lineNumber) -> {
                    if (child == null) {
                        result.append(line).append('\n');
                        if (positions != null) positions.append(resource, lineNumber);
                    }
                    else if (visited.add(child)) {
                        JSONObject included = children.get(child);
                        if (included == null) throw new IOException("Missing included document");
                        append(included, depth + 1);
                    }
                });
            }
        }
        new Expander().append(root, 0);
        if (visited.size() != children.size()) throw new IOException("Unreferenced included document");
        return result.toString();
    }
}
