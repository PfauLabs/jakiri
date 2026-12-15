package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.api.Configuration;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Validated configuration resolved from {@code jakiri.toml} or the Gradle {@code jakiri { }} DSL.
 */
record Config(
        String profile,
        List<String> only,
        List<String> ignore,
        List<String> exclude,
        List<String> excludePaths,
        Map<String, Boolean> ruleEnabled
) {
    private static final String FILE_NAME = "jakiri.toml";
    static final Config EMPTY = new Config(null, List.of(), List.of(), List.of(), List.of(), Map.of());

    public Config {
        only = List.copyOf(only);
        ignore = List.copyOf(ignore);
        exclude = List.copyOf(exclude);
        excludePaths = List.copyOf(excludePaths);
        ruleEnabled = Map.copyOf(new TreeMap<>(ruleEnabled));
    }

    private boolean isEmpty() {
        return profile == null && only.isEmpty() && ignore.isEmpty()
                && exclude.isEmpty() && excludePaths.isEmpty() && ruleEnabled.isEmpty();
    }

    private static Config fromDsl(Configuration dsl) {
        if (dsl == null) return EMPTY;
        var cfg = new Config(
                dsl.profile(),
                dsl.only() == null ? List.of() : dsl.only(),
                dsl.ignore() == null ? List.of() : dsl.ignore(),
                dsl.exclude() == null ? List.of() : dsl.exclude(),
                dsl.excludePaths() == null ? List.of() : dsl.excludePaths(),
                dsl.ruleEnabled() == null ? Map.of() : dsl.ruleEnabled()
        );
        validate(cfg, "settings.gradle(.kts) `jakiri { }`");
        return cfg;
    }

    static Config resolve(Path projectRoot, Configuration dslConfig) {
        var tomlPath = projectRoot.resolve(FILE_NAME);
        var hasToml = Files.isRegularFile(tomlPath);
        var dsl = fromDsl(dslConfig);
        if (hasToml && !dsl.isEmpty()) {
            throw new ToolError("jakiri settings are in both `" + FILE_NAME
                    + "` and `jakiri { }` in settings.gradle(.kts): keep one");
        }
        if (!dsl.isEmpty()) return dsl;
        if (!hasToml) return EMPTY;
        try {
            var text = Files.readString(tomlPath, StandardCharsets.UTF_8);
            var parsed = TomlParser.parse(text, tomlPath.toString());
            validate(parsed, tomlPath.toString());
            return parsed;
        } catch (IOException e) {
            throw new ToolError("cannot read " + tomlPath + ": " + e.getMessage(), e);
        }
    }

    boolean isPathExcluded(String relPath) {
        if (excludePaths.isEmpty()) return false;
        var p = Path.of(relPath.replace('\\', '/'));
        for (var glob : excludePaths) {
            var matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob);
            if (matcher.matches(p)) return true;
            for (var cur = p.getParent(); cur != null; cur = cur.getParent()) {
                if (matcher.matches(cur)) return true;
            }
        }
        return false;
    }

    static Set<String> selectRules(
            Config config,
            String cliProfile,
            List<String> cliOnly,
            List<String> cliIgnore
    ) {
        if (cliProfile != null) validateProfile(cliProfile, "--profile");
        for (var r : cliOnly) Rules.require(r);
        for (var r : cliIgnore) Rules.require(r);

        var selected = new TreeSet<String>();
        if (!cliOnly.isEmpty()) {
            selected.addAll(cliOnly);
            selected.removeAll(cliIgnore);
            return selected;
        }
        if (cliProfile != null) {
            addProfileRules(cliProfile, selected);
        } else if (!config.only().isEmpty()) {
            selected.addAll(config.only());
        } else if (config.profile() != null) {
            addProfileRules(config.profile(), selected);
        } else {
            addProfileRules("all", selected);
        }

        if (cliProfile == null && config.only().isEmpty()) {
            for (var e : config.ruleEnabled().entrySet()) {
                if (Boolean.TRUE.equals(e.getValue())) selected.add(e.getKey());
                else selected.remove(e.getKey());
            }
        }

        if (!cliIgnore.isEmpty()) selected.removeAll(cliIgnore);
        else selected.removeAll(config.ignore());
        return selected;
    }

    static Set<String> effectiveExcludes(Config config, List<String> cliExclude) {
        var out = new TreeSet<String>();
        out.addAll(!cliExclude.isEmpty() ? cliExclude : config.exclude());
        return out;
    }

    private static void addProfileRules(String profile, Set<String> out) {
        if ("all".equals(profile)) {
            for (var r : Rules.ALL) out.add(r.name());
            return;
        }
        var p = Rules.Profile.parse(profile);
        if (p == null) {
            throw new ToolError("unknown profile `" + profile + "`; expected slop, architecture, experimental, or all");
        }
        for (var r : Rules.ALL) {
            if (r.profile() == p) out.add(r.name());
        }
    }

    private static void validate(Config cfg, String source) {
        if (cfg.profile() != null) validateProfile(cfg.profile(), source);
        if (cfg.profile() != null && !cfg.only().isEmpty()) {
            throw new ToolError(source + ": cannot set both `profile` and `only`");
        }
        for (var r : cfg.only()) Rules.require(r);
        for (var r : cfg.ignore()) Rules.require(r);
        for (var r : cfg.ruleEnabled().keySet()) Rules.require(r);
        for (var glob : cfg.excludePaths()) {
            try {
                FileSystems.getDefault().getPathMatcher("glob:" + glob);
            } catch (IllegalArgumentException e) {
                throw new ToolError(source + ": invalid glob `" + glob + "` in exclude_paths: " + e.getMessage(), e);
            }
        }
    }

    private static void validateProfile(String profile, String source) {
        if (!"all".equals(profile) && Rules.Profile.parse(profile) == null) {
            throw new ToolError(source + ": unknown profile `" + profile
                    + "`; expected slop, architecture, experimental, or all");
        }
    }
}
