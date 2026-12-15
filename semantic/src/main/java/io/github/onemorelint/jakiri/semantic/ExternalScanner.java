package io.github.onemorelint.jakiri.semantic;

import io.github.onemorelint.jakiri.semantic.Facts.ExternalRefs;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Scans non-Java inputs (resources, META-INF/services, Spring autoconfig, XML/YAML/properties,
 * and sibling Kotlin/Groovy/Scala sources) so reflective and cross-language references keep
 * Java declarations live.
 */
final class ExternalScanner {
    private static final long MAX_FILE_BYTES = 1024 * 1024;
    private static final Pattern FQCN_PATTERN = Pattern.compile(
            "\\b([a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+\\.[A-Z][A-Za-z0-9_$]*)\\b"
    );
    private static final Pattern IDENT_PATTERN = Pattern.compile("\\b([A-Za-z_][A-Za-z0-9_]*)\\b");
    private static final Set<String> TEXT_RESOURCE_EXTS = Set.of(
            ".xml", ".yml", ".yaml", ".properties", ".json", ".conf", ".toml", ".txt", ".imports", ".factories", ".cfg", ".jsp", ".ftl", ".html"
    );
    private static final Set<String> OTHER_LANG_EXTS = Set.of(".kt", ".kts", ".groovy", ".scala");

    private ExternalScanner() {}

    static ExternalRefs scan(BuildModel model, Set<String> stringLiteralFqNames) {
        Set<String> resourceFqNames = new TreeSet<>();
        Set<String> otherLangIdents = new TreeSet<>();
        Set<String> serviceProviders = new TreeSet<>();

        for (BuildModel.UnitModel unit : model.units()) {
            for (Path resDir : unit.resourceDirs()) {
                scanResourceDir(resDir, resourceFqNames, serviceProviders);
            }
            for (Path otherDir : unit.otherSourceDirs()) {
                scanOtherSourceDir(otherDir, otherLangIdents, resourceFqNames);
            }
        }

        return new ExternalRefs(resourceFqNames, stringLiteralFqNames, otherLangIdents, serviceProviders);
    }

    static void extractFqNamesFromLiteral(String literal, Set<String> out) {
        if (literal == null || literal.length() < 5 || !literal.contains(".")) {
            return;
        }
        Matcher m = FQCN_PATTERN.matcher(literal);
        while (m.find()) {
            out.add(m.group(1));
        }
    }

    private static void scanResourceDir(Path dir, Set<String> fqNames, Set<String> serviceProviders) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(dir)) {
            files = walk.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException ignored) {
            return;
        }

        for (Path file : files) {
            try {
                if (Files.size(file) > MAX_FILE_BYTES) {
                    continue;
                }
                String rel = dir.relativize(file).toString().replace('\\', '/');
                boolean isServiceFile = rel.startsWith("META-INF/services/");
                boolean isSpringImports = rel.equals("META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports")
                        || rel.equals("META-INF/spring.factories");
                if (!isServiceFile && !isSpringImports && !hasTextExtension(file.getFileName().toString())) {
                    continue;
                }
                String content = Files.readString(file, StandardCharsets.UTF_8);
                if (isServiceFile) {
                    serviceProviders.add(rel.substring("META-INF/services/".length()));
                    for (String line : content.split("\n")) {
                        int hash = line.indexOf('#');
                        String clean = (hash >= 0 ? line.substring(0, hash) : line).trim();
                        if (!clean.isEmpty()) {
                            serviceProviders.add(clean);
                            fqNames.add(clean);
                        }
                    }
                } else {
                    Matcher m = FQCN_PATTERN.matcher(content);
                    while (m.find()) {
                        String name = m.group(1);
                        fqNames.add(name);
                        if (isSpringImports) {
                            serviceProviders.add(name);
                        }
                    }
                }
            } catch (IOException ignored) {
                // Skip unreadable or non-UTF-8 binary resources.
            }
        }
    }

    private static void scanOtherSourceDir(Path dir, Set<String> idents, Set<String> fqNames) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(dir)) {
            files = walk.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException ignored) {
            return;
        }
        for (Path file : files) {
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            boolean match = false;
            for (String ext : OTHER_LANG_EXTS) {
                if (name.endsWith(ext)) {
                    match = true;
                    break;
                }
            }
            if (!match) {
                continue;
            }
            try {
                if (Files.size(file) > MAX_FILE_BYTES) {
                    continue;
                }
                String content = Files.readString(file, StandardCharsets.UTF_8);
                Matcher fq = FQCN_PATTERN.matcher(content);
                while (fq.find()) {
                    fqNames.add(fq.group(1));
                }
                Matcher id = IDENT_PATTERN.matcher(content);
                while (id.find()) {
                    idents.add(id.group(1));
                }
            } catch (IOException ignored) {
            }
        }
    }

    private static boolean hasTextExtension(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        for (String ext : TEXT_RESOURCE_EXTS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }
}
