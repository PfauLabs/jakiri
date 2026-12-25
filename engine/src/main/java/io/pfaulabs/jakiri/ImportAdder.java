package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.FixEdits.Span;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Adds the imports that the text of a fix needs, in the order of the ones that are there.
@UtilityClass
final class ImportAdder {
    private static final Pattern IMPORT = Pattern.compile("^import ([\\w.*]+);[^\\n]*\\n", Pattern.MULTILINE);
    private static final Pattern PACKAGE = Pattern.compile("^package ([\\w.]+);[^\\n]*\\n", Pattern.MULTILINE);

    /// Whether the source can already use the simple name of the class.
    static boolean isKnown(String source, String name) {
        var owner = name.substring(0, name.lastIndexOf('.'));
        var declared = PACKAGE.matcher(source);
        if (owner.equals("java.lang") || (declared.find() && declared.group(1).equals(owner))) {
            return true;
        }
        return IMPORT.matcher(source)
                .results()
                .anyMatch(m -> m.group(1).equals(name) || m.group(1).equals(owner + ".*"));
    }

    /// The new line, or null if the simple name already stands for another class.
    static @Nullable Span add(String relPath, String source, String name) {
        var simpleName = name.substring(name.lastIndexOf('.'));
        var line = "import " + name + ";\n";
        var at = -1;
        var imports = IMPORT.matcher(source);
        while (imports.find()) {
            if (imports.group(1).endsWith(simpleName)) {
                return null;
            }
            if (at < 0 || imports.group(1).compareTo(name) < 0) {
                at = imports.group(1).compareTo(name) < 0 ? imports.end() : imports.start();
            }
        }
        if (at >= 0) {
            return new Span(relPath, at, at, line);
        }
        var declared = PACKAGE.matcher(source);
        return declared.find() ? new Span(relPath, declared.end(), declared.end(), "\n" + line) : null;
    }
}
