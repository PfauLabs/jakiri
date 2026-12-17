package io.pfaulabs.jakiri.core;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import io.pfaulabs.jakiri.semantic.SemanticModels;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.experimental.Accessors;

/**
 * Declarative library and framework models loaded from built-in {@code models/*.toml} presets,
 * user-supplied model files ({@code [models] files = [...]}), and inline {@code [models.*]}
 * sections in {@code jakiri.toml}.
 *
 * <p>Uses hybrid activation:
 * <ul>
 *   <li>Exact FQCN rules (annotations, supertypes, blocking calls, etc.) from every enabled preset
 *       are always active so fat-JARs, shaded starters, and custom BOMs still work.</li>
 *   <li>Unit-wide flags ({@code reflective_serializer}, {@code di_container}) activate only on
 *       units whose resolved Gradle artifacts or classpath JARs match the pack's {@code [library]}
 *       matcher (or always when declared in an unscoped project-local model).</li>
 * </ul>
 */
public final class LibraryModels {
    private static final String MODELS_RESOURCE_PREFIX = "/io/pfaulabs/jakiri/models/";
    private static final String INDEX_RESOURCE = MODELS_RESOURCE_PREFIX + "index.txt";

    private static final Set<String> KNOWN_SECTIONS = Set.of(
            "roots", "reflection", "config", "boilerplate", "async", "time_in_test", "test"
    );

    private static final Map<String, Set<String>> KNOWN_LIST_KEYS = Map.of(
            "roots", Set.of(
                    "inert_annotations", "entry_annotations", "non_root_annotations",
                    "di_non_root_annotations", "entry_supertypes"
            ),
            "reflection", Set.of("payload_param_annotations", "instantiated_supertypes"),
            "config", Set.of(
                    "annotations", "field_annotations", "named_component_annotations",
                    "property_ref_annotations"
            ),
            "boilerplate", Set.of(
                    "entity_annotations", "bean_annotations", "field_di_annotations", "resource_types"
            ),
            "async", Set.of(
                    "blocking_calls", "non_blocking_calls", "reactive_types",
                    "async_callback_owners", "async_handler_supertypes",
                    "offload_methods", "scheduler_methods", "blocking_schedulers"
            ),
            "time_in_test", Set.of("clocks", "sleep"),
            "test", Set.of("mock_annotations", "member_ref_annotations")
    );

    private static final Map<String, Set<String>> KNOWN_BOOL_KEYS = Map.of(
            "roots", Set.of("di_container"),
            "reflection", Set.of("reflective_serializer")
    );

    private static volatile Map<String, ParsedPack> cachedBuiltinPacks;
    private static volatile LibraryModels cachedDefaults;

    public enum MetaAnnotationMode {
        ALL,
        PROJECT,
        OFF;

        public static MetaAnnotationMode parse(String raw, String source) {
            if (raw == null || raw.isBlank()) {
                return ALL;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "all" -> ALL;
                case "project" -> PROJECT;
                case "off" -> OFF;
                default -> throw new ToolError(
                        source + ": unknown meta_annotations mode `" + raw + "`; expected all, project, or off");
            };
        }
    }

    /** Matches exact FQCNs and {@code prefix.*} / {@code prefix*} wildcards deterministically. */
    public record FqMatcher(Set<String> exact, List<String> prefixes) {
        private static FqMatcher compile(Set<String> specs) {
            var exact = new TreeSet<String>();
            var prefixes = new TreeSet<String>();
            for (var s : specs) {
                if (s.endsWith("*")) {
                    prefixes.add(s.substring(0, s.length() - 1));
                } else {
                    exact.add(s);
                }
            }
            return new FqMatcher(Set.copyOf(exact), List.copyOf(prefixes));
        }

        public boolean matches(String fq) {
            if (fq == null || fq.isEmpty()) {
                return false;
            }
            if (exact.contains(fq)) {
                return true;
            }
            for (var p : prefixes) {
                if (fq.startsWith(p)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Matches a unit's external Gradle artifacts or classpath JAR filenames. */
    private record ArtifactRule(Set<String> artifacts, Set<String> jarPrefixes, boolean alwaysActive) {
        private boolean matches(UnitFacts unit) {
            if (alwaysActive) {
                return true;
            }
            for (var art : unit.externalArtifacts()) {
                if (matchesArtifact(art)) {
                    return true;
                }
            }
            for (var jar : unit.classpathJarNames()) {
                var lower = jar.toLowerCase(Locale.ROOT);
                for (var prefix : jarPrefixes) {
                    if (lower.startsWith(prefix)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean matchesArtifact(String gav) {
            // Format from Gradle: "group:artifact:version"
            var firstColon = gav.indexOf(':');
            if (firstColon <= 0) {
                return false;
            }
            var secondColon = gav.indexOf(':', firstColon + 1);
            var groupArtifact = secondColon > firstColon ? gav.substring(0, secondColon) : gav;
            var group = gav.substring(0, firstColon);
            for (var spec : artifacts) {
                if (spec.endsWith(":*")) {
                    if (group.equals(spec.substring(0, spec.length() - 2))) {
                        return true;
                    }
                } else if (groupArtifact.equals(spec)) {
                    return true;
                }
            }
            return false;
        }
    }

    public record Roots(
            FqMatcher inertAnnotations,
            Set<String> entryAnnotations,
            Set<String> nonRootAnnotations,
            Set<String> diNonRootAnnotations,
            FqMatcher entrySupertypes,
            List<ArtifactRule> diContainerRules
    ) {}

    public record Reflection(
            Set<String> payloadParamAnnotations,
            Set<String> instantiatedSupertypes,
            List<ArtifactRule> reflectiveSerializerRules
    ) {}

    public record ConfigSection(
            Set<String> annotations,
            Set<String> fieldAnnotations,
            Set<String> namedComponentAnnotations,
            Set<String> propertyRefAnnotations
    ) {}

    public record Boilerplate(
            Set<String> entityAnnotations,
            Set<String> beanAnnotations,
            Set<String> fieldDiAnnotations,
            FqMatcher resourceTypes
    ) {}

    public record TestSection(
            Set<String> mockAnnotations,
            Set<String> memberRefAnnotations
    ) {}

    private record ParsedPack(
            String name,
            Set<String> artifacts,
            Set<String> jarPrefixes,
            boolean hasLibraryHeader,
            Map<String, Map<String, Set<String>>> lists,
            Map<String, Boolean> flags
    ) {
        boolean hasAnyRules() {
            for (var section : lists.values()) {
                for (var vals : section.values()) {
                    if (!vals.isEmpty()) return true;
                }
            }
            return flags.values().stream().anyMatch(Boolean::booleanValue);
        }
    }

    @Getter
    @Accessors(fluent = true)
    private final Roots roots;
    @Getter
    @Accessors(fluent = true)
    private final Reflection reflection;
    @Getter
    @Accessors(fluent = true)
    private final ConfigSection config;
    @Getter
    @Accessors(fluent = true)
    private final Boilerplate boilerplate;
    @Getter(AccessLevel.PACKAGE)
    @Accessors(fluent = true)
    private final TestSection test;
    @Getter
    @Accessors(fluent = true)
    private final SemanticModels semanticModels;
    @Getter(AccessLevel.PACKAGE)
    @Accessors(fluent = true)
    private final MetaAnnotationMode metaAnnotationMode;
    @Getter
    @Accessors(fluent = true)
    private final Set<String> activePackNames;

    private LibraryModels(
            Roots roots,
            Reflection reflection,
            ConfigSection config,
            Boilerplate boilerplate,
            TestSection test,
            SemanticModels semanticModels,
            MetaAnnotationMode metaAnnotationMode,
            Set<String> activePackNames
    ) {
        this.roots = roots;
        this.reflection = reflection;
        this.config = config;
        this.boilerplate = boilerplate;
        this.test = test;
        this.semanticModels = semanticModels;
        this.metaAnnotationMode = metaAnnotationMode;
        this.activePackNames = Collections.unmodifiableSet(new TreeSet<>(activePackNames));
    }

    public boolean hasReflectiveSerializer(UnitFacts unit) {
        for (var rule : reflection.reflectiveSerializerRules()) {
            if (rule.matches(unit)) {
                return true;
            }
        }
        return false;
    }

    public boolean hasDaggerOrGuice(UnitFacts unit) {
        for (var rule : roots.diContainerRules()) {
            if (rule.matches(unit)) {
                return true;
            }
        }
        return false;
    }

    public static String normalizePackName(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    public static Set<String> builtinPackNames() {
        return Collections.unmodifiableSet(new TreeSet<>(loadBuiltinPacks().keySet()));
    }

    public static LibraryModels builtinDefaults() {
        var cached = cachedDefaults;
        if (cached != null) {
            return cached;
        }
        var built = resolve(null, Configuration.EMPTY);
        cachedDefaults = built;
        return built;
    }

    public static LibraryModels resolve(Path projectRoot, Configuration config) {
        var cfg = config != null ? config : Configuration.EMPTY;
        var mode = MetaAnnotationMode.parse(cfg.metaAnnotations(), "configuration");
        var disabled = new TreeSet<String>();
        var builtins = loadBuiltinPacks();
        for (var raw : cfg.disableModels()) {
            var norm = normalizePackName(raw);
            if (!builtins.containsKey(norm)) {
                throw new ToolError("unknown model pack `" + raw + "` in disable_models; known packs: "
                        + String.join(", ", builtins.keySet()));
            }
            disabled.add(norm);
        }

        var acc = new Accumulator();
        var activePacks = new TreeSet<String>();
        for (var e : builtins.entrySet()) {
            if (disabled.contains(e.getKey())) {
                continue;
            }
            acc.mergePack(e.getValue());
            activePacks.add(e.getKey());
        }

        var loadedFiles = new LinkedHashSet<Path>();
        for (var spec : cfg.modelFiles()) {
            for (var file : resolveModelFiles(projectRoot, spec)) {
                if (loadedFiles.add(file)) {
                    var pack = parseModelFile(readUtf8(file), file.toString());
                    acc.mergePack(pack);
                }
            }
        }

        if (!cfg.inlineModels().isEmpty() || !cfg.inlineModelFlags().isEmpty()) {
            validateInline(cfg.inlineModels(), cfg.inlineModelFlags(), "jakiri.toml");
            acc.mergeInline(cfg.inlineModels(), cfg.inlineModelFlags());
        }

        return acc.build(mode, activePacks);
    }

    public static void validateInline(
            Map<String, Map<String, List<String>>> inlineModels,
            Map<String, Boolean> inlineFlags,
            String source
    ) {
        for (var secEntry : inlineModels.entrySet()) {
            var section = secEntry.getKey();
            var allowed = KNOWN_LIST_KEYS.get(section);
            if (allowed == null) {
                throw new ToolError(source + ": unknown model section `[models." + section + "]`");
            }
            for (var key : secEntry.getValue().keySet()) {
                if (!allowed.contains(key)) {
                    throw new ToolError(source + ": unknown key `" + key + "` in `[models." + section + "]`");
                }
            }
        }
        for (var flagKey : inlineFlags.keySet()) {
            var dot = flagKey.indexOf('.');
            if (dot <= 0 || dot >= flagKey.length() - 1) {
                throw new ToolError(source + ": invalid model flag `" + flagKey + "`");
            }
            var section = flagKey.substring(0, dot);
            var key = flagKey.substring(dot + 1);
            var allowed = KNOWN_BOOL_KEYS.get(section);
            if (allowed == null || !allowed.contains(key)) {
                throw new ToolError(source + ": unknown boolean key `" + key + "` in `[models." + section + "]`");
            }
        }
    }

    public static boolean isKnownModelSection(String section) {
        return KNOWN_SECTIONS.contains(section);
    }

    public static boolean isKnownBoolKey(String section, String key) {
        var allowed = KNOWN_BOOL_KEYS.get(section);
        return allowed != null && allowed.contains(key);
    }

    public static boolean isKnownListKey(String section, String key) {
        var allowed = KNOWN_LIST_KEYS.get(section);
        return allowed != null && allowed.contains(key);
    }

    private static Map<String, ParsedPack> loadBuiltinPacks() {
        var cached = cachedBuiltinPacks;
        if (cached != null) {
            return cached;
        }
        var indexText = readResource(INDEX_RESOURCE);
        var packs = new TreeMap<String, ParsedPack>();
        for (var rawLine : indexText.split("\n")) {
            var fileName = rawLine.trim();
            if (fileName.isEmpty()) {
                continue;
            }
            var resourcePath = MODELS_RESOURCE_PREFIX + fileName;
            var toml = readResource(resourcePath);
            var pack = parseModelFile(toml, "built-in model `" + fileName + "`");
            if (!pack.hasLibraryHeader() || pack.name() == null || pack.name().isEmpty()) {
                throw new ToolError("built-in model `" + fileName + "` must declare `[library]` with `name`");
            }
            if (!pack.hasAnyRules()) {
                throw new ToolError("built-in model `" + fileName + "` has no rules");
            }
            var norm = normalizePackName(pack.name());
            packs.put(norm, pack);
        }
        if (packs.isEmpty()) {
            throw new ToolError("no built-in library models found in " + INDEX_RESOURCE);
        }
        var unmodifiable = Collections.unmodifiableMap(packs);
        cachedBuiltinPacks = unmodifiable;
        return unmodifiable;
    }

    private static String readResource(String path) {
        try (var in = LibraryModels.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new ToolError("missing bundled resource: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ToolError("cannot read bundled resource " + path + ": " + e.getMessage(), e);
        }
    }

    private static String readUtf8(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ToolError("cannot read model file `" + file + "`: " + e.getMessage(), e);
        }
    }

    private static List<Path> resolveModelFiles(Path projectRoot, String spec) {
        if (spec == null || spec.isBlank()) {
            throw new ToolError("empty path in models.files");
        }
        var hasGlob = spec.indexOf('*') >= 0 || spec.indexOf('?') >= 0 || spec.indexOf('[') >= 0;
        if (!hasGlob) {
            var rawPath = Path.of(spec);
            var resolved = rawPath.isAbsolute() || projectRoot == null
                    ? rawPath.toAbsolutePath().normalize()
                    : projectRoot.resolve(rawPath).toAbsolutePath().normalize();
            if (!Files.isRegularFile(resolved)) {
                throw new ToolError("cannot read model file `" + resolved + "`: file does not exist");
            }
            return List.of(resolved);
        }
        var root = (projectRoot != null ? projectRoot : Path.of(".")).toAbsolutePath().normalize();
        var matcher = FileSystems.getDefault().getPathMatcher("glob:" + spec.replace('\\', '/'));
        var matches = new ArrayList<Path>();
        try (var walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).forEach(p -> {
                var rel = Path.of(root.relativize(p).toString().replace('\\', '/'));
                if (matcher.matches(rel)) {
                    matches.add(p.toAbsolutePath().normalize());
                }
            });
        } catch (IOException e) {
            throw new ToolError("cannot scan model files `" + spec + "`: " + e.getMessage(), e);
        }
        matches.sort(Path::compareTo);
        if (matches.isEmpty()) {
            throw new ToolError("model file pattern `" + spec + "` matched no files under " + root);
        }
        return matches;
    }

    private static ParsedPack parseModelFile(String text, String source) {
        String name = null;
        var hasLibraryHeader = false;
        var artifacts = new TreeSet<String>();
        var jarPrefixes = new TreeSet<String>();
        var lists = new TreeMap<String, Map<String, Set<String>>>();
        var flags = new TreeMap<String, Boolean>();

        for (var entry : TomlReader.readEntries(text, source)) {
            var table = entry.table();
            var key = entry.key();
            if (table.isEmpty()) {
                throw new ToolError(source + ":" + entry.line()
                        + ": unexpected top-level key `" + key + "` in model file (expected a `[section]` header)");
            }
            if ("library".equals(table)) {
                hasLibraryHeader = true;
                switch (key) {
                    case "name" -> name = TomlReader.parseString(entry.rawValue(), source, entry.line());
                    case "artifacts" -> artifacts.addAll(TomlReader.parseStringList(entry.rawValue(), source, entry.line()));
                    case "jar_prefixes" -> {
                        for (var jp : TomlReader.parseStringList(entry.rawValue(), source, entry.line())) {
                            jarPrefixes.add(jp.toLowerCase(Locale.ROOT));
                        }
                    }
                    default -> throw new ToolError(source + ":" + entry.line()
                            + ": unknown key `" + key + "` in `[library]`");
                }
                continue;
            }
            if (!KNOWN_SECTIONS.contains(table)) {
                throw new ToolError(source + ":" + entry.line() + ": unknown model section `[" + table + "]`");
            }
            if (isKnownBoolKey(table, key)) {
                flags.put(table + "." + key, TomlReader.parseBool(entry.rawValue(), source, entry.line()));
            } else if (isKnownListKey(table, key)) {
                var vals = TomlReader.parseStringList(entry.rawValue(), source, entry.line());
                lists.computeIfAbsent(table, k -> new TreeMap<>())
                        .computeIfAbsent(key, k -> new TreeSet<>())
                        .addAll(vals);
            } else {
                throw new ToolError(source + ":" + entry.line()
                        + ": unknown key `" + key + "` in `[" + table + "]`");
            }
        }
        return new ParsedPack(name, artifacts, jarPrefixes, hasLibraryHeader, lists, flags);
    }

    private static final class Accumulator {
        private final Map<String, Map<String, Set<String>>> lists = new TreeMap<>();
        private final List<ArtifactRule> reflectiveSerializerRules = new ArrayList<>();
        private final List<ArtifactRule> diContainerRules = new ArrayList<>();

        void mergePack(ParsedPack pack) {
            for (var sec : pack.lists().entrySet()) {
                var dstSec = lists.computeIfAbsent(sec.getKey(), k -> new TreeMap<>());
                for (var e : sec.getValue().entrySet()) {
                    dstSec.computeIfAbsent(e.getKey(), k -> new TreeSet<>()).addAll(e.getValue());
                }
            }
            var scoped = !pack.artifacts().isEmpty() || !pack.jarPrefixes().isEmpty();
            var rule = new ArtifactRule(
                    Collections.unmodifiableSet(new TreeSet<>(pack.artifacts())),
                    Collections.unmodifiableSet(new TreeSet<>(pack.jarPrefixes())),
                    !scoped
            );
            if (Boolean.TRUE.equals(pack.flags().get("reflection.reflective_serializer"))) {
                reflectiveSerializerRules.add(rule);
            }
            if (Boolean.TRUE.equals(pack.flags().get("roots.di_container"))) {
                diContainerRules.add(rule);
            }
        }

        void mergeInline(
                Map<String, Map<String, List<String>>> inlineModels,
                Map<String, Boolean> inlineFlags
        ) {
            for (var sec : inlineModels.entrySet()) {
                var dstSec = lists.computeIfAbsent(sec.getKey(), k -> new TreeMap<>());
                for (var e : sec.getValue().entrySet()) {
                    dstSec.computeIfAbsent(e.getKey(), k -> new TreeSet<>()).addAll(e.getValue());
                }
            }
            var always = new ArtifactRule(Set.of(), Set.of(), true);
            if (Boolean.TRUE.equals(inlineFlags.get("reflection.reflective_serializer"))) {
                reflectiveSerializerRules.add(always);
            }
            if (Boolean.TRUE.equals(inlineFlags.get("roots.di_container"))) {
                diContainerRules.add(always);
            }
        }

        private Set<String> get(String section, String key) {
            var sec = lists.get(section);
            if (sec == null) {
                return Set.of();
            }
            var vals = sec.get(key);
            return vals == null ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(vals));
        }

        LibraryModels build(MetaAnnotationMode mode, Set<String> activePacks) {
            var roots = new Roots(
                    FqMatcher.compile(get("roots", "inert_annotations")),
                    Set.copyOf(get("roots", "entry_annotations")),
                    Set.copyOf(get("roots", "non_root_annotations")),
                    Set.copyOf(get("roots", "di_non_root_annotations")),
                    FqMatcher.compile(get("roots", "entry_supertypes")),
                    List.copyOf(diContainerRules)
            );
            var reflection = new Reflection(
                    Set.copyOf(get("reflection", "payload_param_annotations")),
                    Set.copyOf(get("reflection", "instantiated_supertypes")),
                    List.copyOf(reflectiveSerializerRules)
            );
            var config = new ConfigSection(
                    Set.copyOf(get("config", "annotations")),
                    Set.copyOf(get("config", "field_annotations")),
                    Set.copyOf(get("config", "named_component_annotations")),
                    Set.copyOf(get("config", "property_ref_annotations"))
            );
            var boilerplate = new Boilerplate(
                    Set.copyOf(get("boilerplate", "entity_annotations")),
                    Set.copyOf(get("boilerplate", "bean_annotations")),
                    Set.copyOf(get("boilerplate", "field_di_annotations")),
                    FqMatcher.compile(get("boilerplate", "resource_types"))
            );
            var test = new TestSection(
                    Set.copyOf(get("test", "mock_annotations")),
                    Set.copyOf(get("test", "member_ref_annotations"))
            );
            var semantic = new SemanticModels(
                    get("async", "blocking_calls"),
                    get("async", "non_blocking_calls"),
                    get("async", "reactive_types"),
                    get("async", "async_callback_owners"),
                    get("async", "async_handler_supertypes"),
                    get("async", "offload_methods"),
                    get("async", "scheduler_methods"),
                    get("async", "blocking_schedulers"),
                    get("time_in_test", "clocks"),
                    get("time_in_test", "sleep")
            );
            return new LibraryModels(roots, reflection, config, boilerplate, test, semantic, mode, activePacks);
        }
    }
}
