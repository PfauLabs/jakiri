package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.Facts.ExternalRefs;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.experimental.UtilityClass;

/**
 * Scans non-Java inputs (resources, META-INF/services, Spring autoconfig, XML/YAML/properties,
 * and sibling Kotlin/Groovy/Scala sources) so reflective and cross-language references keep
 * Java declarations live.
 */
@UtilityClass
final class ExternalScanner {
    private static final long MAX_FILE_BYTES = 1024 * 1024;
    private static final Pattern FQCN_PATTERN = Pattern.compile(
            "\\b([a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)+(?:\\.[A-Z][A-Za-z0-9_$]*)+)\\b"
    );
    private static final Pattern RESOURCE_CLASS_KEY_PATTERN = Pattern.compile(
            "(?i)\\b(?:main|main-class|class|className|implementation|entrypoint|bootstrapper|loader)\\b\\s*[:=]\\s*[\"']?([a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*(?:\\.[A-Z][A-Za-z0-9_$]*)+)[\"']?"
    );
    private static final Set<String> TEXT_RESOURCE_EXTS = Set.of(
            ".xml", ".yml", ".yaml", ".properties", ".json", ".conf", ".toml", ".txt", ".imports", ".factories", ".cfg", ".jsp", ".ftl", ".html"
    );
    private static final Set<String> GRAPHQL_EXTS = Set.of(".graphql", ".graphqls", ".gql");
    private static final Set<String> OTHER_LANG_EXTS = Set.of(".kt", ".kts", ".groovy", ".scala");


    static ExternalRefs scan(BuildModel model, Set<String> stringLiteralFqNames) {
        Set<String> resourceFqNames = new TreeSet<>();
        Set<String> otherLangIdents = new TreeSet<>();
        Set<String> otherLangIdentBuf = new HashSet<>();
        Set<String> serviceProviders = new TreeSet<>();
        Map<String, Set<String>> graphqlTypeFields = new TreeMap<>();
        Set<Path> visitedResDirs = new HashSet<>();
        Set<Path> visitedOtherDirs = new HashSet<>();

        for (BuildModel.UnitModel unit : model.units()) {
            for (Path resDir : unit.resourceDirs()) {
                if (visitedResDirs.add(resDir.toAbsolutePath().normalize())) {
                    scanResourceDir(resDir, resourceFqNames, serviceProviders, graphqlTypeFields);
                }
            }
            for (Path otherDir : unit.otherSourceDirs()) {
                if (visitedOtherDirs.add(otherDir.toAbsolutePath().normalize())) {
                    scanOtherSourceDir(otherDir, otherLangIdentBuf, resourceFqNames);
                }
            }
        }
        otherLangIdents.addAll(otherLangIdentBuf);

        var normalizedLiterals = new TreeSet<String>();
        for (var lit : stringLiteralFqNames) {
            normalizedLiterals.add(normalizeFqName(lit));
        }
        for (var manifestClass : model.manifestClasses()) {
            if (manifestClass.indexOf('$') >= 0) {
                resourceFqNames.add(normalizeFqName(manifestClass));
            }
        }

        var bytecode = BytecodeRefScanner.scan(model);
        return new ExternalRefs(
                resourceFqNames,
                normalizedLiterals,
                otherLangIdents,
                serviceProviders,
                bytecode.types(),
                bytecode.crossPackageTypes(),
                bytecode.methods(),
                bytecode.fields(),
                bytecode.implementorsBySuperFq(),
                bytecode.scannedOtherBytecode(),
                graphqlTypeFields
        );
    }

    static void extractFqNamesFromLiteral(String literal, Set<String> out) {
        if (literal == null || literal.length() < 5) {
            return;
        }
        int dots = 0;
        boolean dotUpper = false;
        int len = literal.length();
        for (int i = 0; i < len; i++) {
            if (literal.charAt(i) == '.') {
                dots++;
                if (i + 1 < len) {
                    char next = literal.charAt(i + 1);
                    if (next >= 'A' && next <= 'Z') {
                        dotUpper = true;
                    }
                }
                if (dots >= 2 && dotUpper) {
                    break;
                }
            }
        }
        if (dots < 2 || !dotUpper) {
            return;
        }
        Matcher m = FQCN_PATTERN.matcher(literal);
        while (m.find()) {
            out.add(normalizeFqName(m.group(1)));
        }
    }

    private static List<Path> listRegularFiles(Path dir) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException ignored) {
            return List.of();
        }
    }

    private static void scanResourceDir(
            Path dir,
            Set<String> fqNames,
            Set<String> serviceProviders,
            Map<String, Set<String>> graphqlTypeFields
    ) {
        for (Path file : listRegularFiles(dir)) {
            String fileName = file.getFileName().toString();
            String rel = dir.relativize(file).toString().replace('\\', '/');
            boolean isServiceFile = rel.startsWith("META-INF/services/");
            boolean isSpringImports = rel.equals("META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports")
                    || rel.equals("META-INF/spring.factories");
            boolean isGraphql = hasExtension(fileName, GRAPHQL_EXTS);
            if (!isServiceFile && !isSpringImports && !isGraphql && !hasExtension(fileName, TEXT_RESOURCE_EXTS)) {
                continue;
            }
            try {
                if (Files.size(file) > MAX_FILE_BYTES) {
                    continue;
                }
                String content = Files.readString(file, StandardCharsets.UTF_8);
                if (isGraphql) {
                    GraphqlSchemaScanner.scan(content, graphqlTypeFields);
                } else if (isServiceFile) {
                    serviceProviders.add(normalizeFqName(rel.substring("META-INF/services/".length())));
                    for (String line : content.split("\n")) {
                        int hash = line.indexOf('#');
                        String clean = (hash >= 0 ? line.substring(0, hash) : line).trim();
                        if (!clean.isEmpty()) {
                            var normalized = normalizeFqName(clean);
                            serviceProviders.add(normalized);
                            fqNames.add(normalized);
                        }
                    }
                } else {
                    Matcher m = FQCN_PATTERN.matcher(content);
                    while (m.find()) {
                        String name = normalizeFqName(m.group(1));
                        fqNames.add(name);
                        if (isSpringImports) {
                            serviceProviders.add(name);
                        }
                    }
                    Matcher km = RESOURCE_CLASS_KEY_PATTERN.matcher(content);
                    while (km.find()) {
                        fqNames.add(normalizeFqName(km.group(1)));
                    }
                }
            } catch (IOException ignored) {
                // Skip unreadable or non-UTF-8 binary resources.
            }
        }
    }

    private static void scanOtherSourceDir(Path dir, Set<String> idents, Set<String> fqNames) {
        for (Path file : listRegularFiles(dir)) {
            if (!hasExtension(file.getFileName().toString(), OTHER_LANG_EXTS)) {
                continue;
            }
            try {
                if (Files.size(file) > MAX_FILE_BYTES) {
                    continue;
                }
                String content = Files.readString(file, StandardCharsets.UTF_8);
                Matcher fq = FQCN_PATTERN.matcher(content);
                while (fq.find()) {
                    fqNames.add(normalizeFqName(fq.group(1)));
                }
                extractIdentifiers(content, idents);
            } catch (IOException ignored) {
            }
        }
    }

    private static void extractIdentifiers(String content, Set<String> out) {
        int len = content.length();
        int i = 0;
        while (i < len) {
            char c = content.charAt(i);
            if (Character.isJavaIdentifierStart(c)) {
                int start = i++;
                while (i < len && Character.isJavaIdentifierPart(content.charAt(i))) {
                    i++;
                }
                out.add(content.substring(start, i));
            } else if (Character.isJavaIdentifierPart(c)) {
                while (i < len && Character.isJavaIdentifierPart(content.charAt(i))) {
                    i++;
                }
            } else {
                i++;
            }
        }
    }

    private static String normalizeFqName(String raw) {
        return raw.indexOf('$') >= 0 ? raw.replace('$', '.') : raw;
    }

    private static boolean hasExtension(String filename, Set<String> exts) {
        String lower = filename.toLowerCase(Locale.ROOT);
        for (String ext : exts) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }
}
