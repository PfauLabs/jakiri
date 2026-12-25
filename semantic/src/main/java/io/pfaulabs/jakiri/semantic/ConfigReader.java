package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.DirectiveScanner.LineTable;
import io.pfaulabs.jakiri.semantic.Facts.ConfigEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/// Reads the keys and values of `application.yml` and `application.properties`, with their places.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class ConfigReader {
    private static final Pattern NAME =
            Pattern.compile("(?:application|bootstrap)(?:-[\\w.-]+)?\\.(?:ya?ml|properties)");

    /// `  - key: value`, where all but the key is optional.
    private static final Pattern YAML_KEY = Pattern.compile(
            "(\\s*(?:-\\s+)*)(\"[^\"]+\"|'[^']+'|[^\\s#\\-\"'{\\[][^:#]*?|-[^\\s:][^:#]*?)\\s*:(?:\\s+(.*))?");

    private static final Pattern PROPERTY = Pattern.compile("\\s*([^\\s#!=:][^=:\\s]*)\\s*[=:\\s]\\s*(.*)");
    private static final Pattern BLOCK = Pattern.compile("(?:[&!]\\S+\\s+)*[|>][-+\\d]*\\s*(?:#.*)?");

    /// `# jakiri-ignore[unknown-config-key]: read by the agent`, on the line of a key or on the one before it.
    private static final Pattern IGNORED = Pattern.compile(".*#\\s*jakiri-ignore\\[unknown-config-key]:\\s*\\S.*");

    /// A key that the lines below may belong to.
    private record Level(int indent, String path) {}

    private final String file;
    private final String project;
    private final LineTable table;
    private final List<ConfigEntry> entries = new ArrayList<>();
    private final List<String> ignored = new ArrayList<>();

    /// The entries of all configuration files right in a folder or in its `config` folder.
    static List<ConfigEntry> read(Path root, Path resources, String project) {
        var result = new ArrayList<ConfigEntry>();
        for (var folder : List.of(resources, resources.resolve("config"))) {
            if (!Files.isDirectory(folder)) {
                continue;
            }
            try (Stream<Path> files = Files.list(folder)) {
                // The file for all profiles comes before those for a single one.
                var inOrder = files.sorted(Comparator.comparing(
                                        (Path f) -> f.getFileName().toString().contains("-"))
                                .thenComparing(Comparator.naturalOrder()))
                        .toList();
                for (var file : inOrder) {
                    var name = file.getFileName().toString();
                    if (isConfig(file)) {
                        var text = Files.readString(file).replace("\r\n", "\n");
                        var lines = text.split("\n", -1);
                        var reader =
                                new ConfigReader(relative(root, file), project, LineTable.of(lines, text.length()));
                        if (name.endsWith(".properties")) {
                            reader.readProperties(lines);
                        } else {
                            reader.readYaml(lines);
                        }
                        result.addAll(reader.entries);
                    }
                }
            } catch (IOException ignored) {
                // Without a readable file there is nothing to say about it.
            }
        }
        return result;
    }

    static boolean isConfig(Path file) {
        return NAME.matcher(file.getFileName().toString()).matches();
    }

    private static String relative(Path root, Path file) {
        return root.toAbsolutePath()
                .normalize()
                .relativize(file.toAbsolutePath().normalize())
                .toString()
                .replace('\\', '/');
    }

    private void readYaml(String[] lines) {
        var levels = new ArrayDeque<Level>();
        var textIndent = -1;
        for (var number = 0; number < lines.length; number++) {
            var line = lines[number];
            var indent = line.length() - line.stripLeading().length();
            if (line.isBlank() || line.stripLeading().startsWith("#") || (textIndent >= 0 && indent > textIndent)) {
                continue;
            }
            textIndent = -1;
            if (line.startsWith("---")) {
                levels.clear();
                continue;
            }
            var matcher = YAML_KEY.matcher(line);
            if (!matcher.matches()) {
                continue;
            }
            var isElement = matcher.group(1).contains("-");
            var at = matcher.start(2);
            while (!levels.isEmpty() && levels.getLast().indent() >= (isElement ? indent + 1 : at)) {
                levels.removeLast();
            }
            var parent = levels.isEmpty() ? "" : levels.getLast().path();
            if (isElement) {
                parent += "[]";
                levels.addLast(new Level(indent + 1, parent));
            }
            var key = matcher.group(2).replaceAll("^[\"']|[\"']$", "");
            var path = parent.isEmpty() ? key : parent + "." + key;
            var value = matcher.group(3) == null ? "" : withoutComment(matcher.group(3));
            if (BLOCK.matcher(value).matches()) {
                textIndent = at;
            }
            levels.addLast(new Level(at, path));
            add(path, value, lines, number, at, matcher.end(2));
        }
    }

    private static String withoutComment(String value) {
        var text = value.strip();
        if (text.startsWith("\"") || text.startsWith("'")) {
            var end = text.indexOf(text.charAt(0), 1);
            return end > 0 ? text.substring(1, end) : text;
        }
        var comment = text.startsWith("#") ? 0 : text.indexOf(" #");
        return comment < 0 ? text : text.substring(0, comment).strip();
    }

    private void readProperties(String[] lines) {
        var isContinued = false;
        for (var number = 0; number < lines.length; number++) {
            var line = lines[number];
            var matcher = PROPERTY.matcher(line);
            if (!isContinued && matcher.matches()) {
                add(matcher.group(1), matcher.group(2).strip(), lines, number, matcher.start(1), matcher.end(1));
            }
            isContinued = line.endsWith("\\");
        }
    }

    private void add(String key, String value, String[] lines, int number, int from, int to) {
        if (IGNORED.matcher(lines[number]).matches()
                || (number > 0
                        && lines[number - 1].strip().startsWith("#")
                        && IGNORED.matcher(lines[number - 1]).matches())) {
            ignored.add(key);
        }
        if (ignored.stream().anyMatch(i -> key.equals(i) || key.startsWith(i + ".") || key.startsWith(i + "[]"))) {
            return;
        }
        int start = table.starts().get(number);
        entries.add(new ConfigEntry(project, key, value, table.posOf(file, start + from, start + to)));
    }
}
