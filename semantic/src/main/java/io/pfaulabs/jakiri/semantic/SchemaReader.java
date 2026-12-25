package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.Facts.UniqueKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/// Reads from scripts which tables there are and which of their columns are unique.
///
/// A key that a later script drops still counts, so that nobody hears of a missing key that is only hard to find.
final class SchemaReader {
    private static final String NAME = "((?:[\\w$\"`\\[\\]]+\\s*\\.\\s*)?[\\w$\"`\\[\\]]+)";
    /// SQL Server says how it stores an index.
    private static final String STORED = "(?:(?:non)?clustered\\s+)?";
    private static final Pattern TABLE = pattern("create\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?" + NAME + "\\s*\\(");
    private static final Pattern INDEX = pattern("create\\s+unique\\s+" + STORED
            + "index\\s+(?:concurrently\\s+)?(?:if\\s+not\\s+exists\\s+)?(?:(?!on\\s)" + NAME
            + "\\s+)?on\\s+(?:only\\s+)?" + NAME + "[^(;]*\\(");
    private static final Pattern ALTER =
            pattern("alter\\s+table\\s+(?:if\\s+exists\\s+)?(?:only\\s+)?" + NAME + "\\s([^;]*)");
    private static final String QUOTED = "(?:`[^`]*`|\"[^\"]*\"|\\[[^\\]]*]|[\\w$.]+)";
    private static final Pattern KEY =
            pattern("\\b(?:unique|primary\\s+key)\\b(?:\\s+(?:key|index|clustered|nonclustered"
                    + "|nulls\\s+(?:not\\s+)?distinct))*(?:\\s+(?!check\\b|references\\b|using\\b)" + QUOTED
                    + ")?(?:\\s+using\\s+\\w+)?\\s*\\(");
    private static final Pattern UNIQUE_COLUMN = pattern("\\b(?:unique|primary\\s+key)\\b");
    private static final Pattern NEW_COLUMN =
            pattern("^\\s*(?:add|modify|alter)\\s+(?:column\\s+)?(?:if\\s+not\\s+exists\\s+)?");
    private static final Pattern RENAMED = pattern("^\\s*rename\\s+(?:column\\s+)?" + NAME + "\\s+to\\s+" + NAME
            + "|^\\s*change\\s+(?:column\\s+)?" + NAME + "\\s+" + NAME);
    private static final Pattern RENAMED_TABLE = pattern("^\\s*rename\\s+(?:to|as)\\s+" + NAME);
    private static final Pattern FIRST_NAME = Pattern.compile("^\\s*" + NAME);
    private static final Pattern COLUMN = Pattern.compile("[\\w$]+(?!\\w*\\s*\\()");
    private static final Pattern PLAIN = Pattern.compile("[\"`][\\w$. -]+[\"`]");
    /// Between two statements of SQL Server.
    private static final Pattern GO = Pattern.compile("(?im)^[ \\t]*go[ \\t\\r]*$");

    private static final int MAX_KEYS = 10_000;

    private final Set<String> tables = new TreeSet<>();
    private final List<UniqueKey> uniqueKeys = new ArrayList<>();
    private final List<Renaming> renamings = new ArrayList<>();

    /// @param to the new name of the column, or of the table if `from` is empty
    private record Renaming(String table, String from, String to) {}

    Set<String> tables() {
        var result = new TreeSet<>(tables);
        for (var isChanged = true; isChanged; ) {
            isChanged = renamings.stream()
                    .filter(r -> r.from().isEmpty() && result.contains(r.table()))
                    .map(r -> result.add(r.to()))
                    .reduce(false, Boolean::logicalOr);
        }
        return result;
    }

    /// The keys under the old and the new names, since the scripts are not read in the order in which they run.
    List<UniqueKey> uniqueKeys() {
        var result = new ArrayList<>(uniqueKeys);
        for (var at = 0; at < result.size() && result.size() < MAX_KEYS; at++) {
            var key = result.get(at);
            for (var renaming : renamings) {
                var isTable = renaming.from().isEmpty();
                if (key.table().equals(renaming.table())
                        && (isTable || key.columns().contains(renaming.from()))) {
                    var columns = new TreeSet<>(key.columns());
                    if (!isTable && columns.remove(renaming.from())) {
                        columns.add(renaming.to());
                    }
                    var renamed = new UniqueKey(isTable ? renaming.to() : key.table(), columns);
                    if (!result.contains(renamed)) {
                        result.add(renamed);
                    }
                }
            }
        }
        return result;
    }

    void read(String script) {
        var sql = GO.matcher(withoutTexts(script)).replaceAll(";");
        var created = TABLE.matcher(sql);
        while (created.find()) {
            var table = plain(created.group(1));
            tables.add(table);
            for (var part : parts(inBrackets(sql, created.end()))) {
                addKey(table, part);
            }
        }
        var indexes = INDEX.matcher(sql);
        while (indexes.find()) {
            add(plain(indexes.group(2)), inBrackets(sql, indexes.end()));
        }
        var altered = ALTER.matcher(sql);
        while (altered.find()) {
            var table = plain(altered.group(1));
            for (var part : parts(altered.group(2))) {
                addRenaming(table, part);
                addKey(table, NEW_COLUMN.matcher(part).replaceFirst(""));
            }
        }
    }

    private void addRenaming(String table, String part) {
        var toTable = RENAMED_TABLE.matcher(part);
        var column = RENAMED.matcher(part);
        if (toTable.find()) {
            renamings.add(new Renaming(table, "", plain(toTable.group(1))));
        } else if (column.find()) {
            var first = column.group(1) == null ? 3 : 1;
            renamings.add(new Renaming(table, plain(column.group(first)), plain(column.group(first + 1))));
        }
    }

    /// The script with nothing in its texts, and without its comments. Both may have brackets and words of SQL in them.
    private static String withoutTexts(String script) {
        var result = new StringBuilder(script.length());
        for (var at = 0; at < script.length(); at++) {
            var c = script.charAt(at);
            if (c == '\'') {
                at = endOfText(script, at);
                result.append("''");
            } else if (c == '"' || c == '`') {
                var end = script.indexOf(c, at + 1);
                var name = end < 0 ? "" : script.substring(at, end + 1);
                // MySQL also has texts in these quotes, and there may be an odd one in a text.
                var isName = PLAIN.matcher(name).matches();
                result.append(isName ? name : "''");
                at = isName || (end >= 0 && name.indexOf('\n') < 0) ? end : at;
            } else if (isComment(script, at)) {
                var end = script.indexOf('\n', at);
                at = end < 0 ? script.length() : end;
                result.append('\n');
            } else if (script.startsWith("--", at)) {
                var end = script.indexOf('\n', at);
                at = end < 0 ? script.length() : end;
                result.append('\n');
            } else if (script.startsWith("/*", at)) {
                var end = script.indexOf("*/", at + 2);
                at = end < 0 ? script.length() : end + 1;
                result.append(' ');
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }

    /// Whether a comment of MySQL starts here: `# text`.
    private static boolean isComment(String script, int at) {
        return script.charAt(at) == '#'
                && (at == 0 || Character.isWhitespace(script.charAt(at - 1)))
                && (at + 1 == script.length() || Character.isWhitespace(script.charAt(at + 1)));
    }

    /// The place of the quote that ends the text. Two of them, or one behind a backslash, belong to the text.
    private static int endOfText(String script, int start) {
        for (var at = start + 1; at < script.length(); at++) {
            var c = script.charAt(at);
            if (c == '\\' && !isLastInText(script, start, at)) {
                at++;
            } else if (c == '\'' && at + 1 < script.length() && script.charAt(at + 1) == '\'') {
                at++;
            } else if (c == '\'') {
                return at;
            }
        }
        // There is no end, so this was no text.
        return start;
    }

    /// Whether a backslash is a plain letter in front of the quote that ends the text, as in `'C:\data\'` or `'\'`.
    /// In MySQL it would be a part of the text, so this looks at what follows.
    private static boolean isLastInText(String script, int start, int at) {
        if (at + 1 >= script.length() || script.charAt(at + 1) != '\'') {
            return false;
        }
        return at == start + 1 || at + 2 >= script.length() || ",;)\r\n".indexOf(script.charAt(at + 2)) >= 0;
    }

    /// Adds the key in a line like `name text unique` or `constraint one_name unique (name)`.
    private void addKey(String table, String part) {
        var key = KEY.matcher(part);
        if (key.find()) {
            add(table, inBrackets(part, key.end()));
            return;
        }
        var column = FIRST_NAME.matcher(part);
        if (UNIQUE_COLUMN.matcher(part).find() && column.find()) {
            add(table, plain(column.group(1)));
        }
    }

    private void add(String table, String columns) {
        var names = new TreeSet<String>();
        for (var part : parts(columns)) {
            var column = COLUMN.matcher(plain(part));
            if (column.find()) {
                names.add(column.group());
            }
        }
        if (!names.isEmpty()) {
            uniqueKeys.add(new UniqueKey(table, names));
        }
    }

    /// The text up to the bracket that closes the one in front of `from`.
    private static String inBrackets(String text, int from) {
        var depth = 1;
        for (var at = from; at < text.length(); at++) {
            var c = text.charAt(at);
            depth += c == '(' ? 1 : c == ')' ? -1 : 0;
            if (depth == 0) {
                return text.substring(from, at);
            }
        }
        return text.substring(from);
    }

    /// Splits at the commas outside of brackets.
    private static Collection<String> parts(String text) {
        List<String> result = new ArrayList<>();
        var depth = 0;
        var start = 0;
        for (var at = 0; at < text.length(); at++) {
            var c = text.charAt(at);
            depth += c == '(' ? 1 : c == ')' ? -1 : 0;
            if (c == ',' && depth == 0) {
                result.add(text.substring(start, at));
                start = at + 1;
            }
        }
        result.add(text.substring(start));
        return result;
    }

    /// A name without its schema and quotes.
    private static String plain(String name) {
        return name.replaceAll("[\"`\\[\\]]", "")
                .replaceFirst("^\\s*\\w+\\s*\\.\\s*", "")
                .strip()
                .toLowerCase(Locale.ROOT);
    }

    private static Pattern pattern(String text) {
        return Pattern.compile(text, Pattern.CASE_INSENSITIVE);
    }
}
