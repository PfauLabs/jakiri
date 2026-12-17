package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.api.Configuration;
import io.pfaulabs.jakiri.core.LibraryModels;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.core.ToolError;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import lombok.experimental.UtilityClass;

/**
 * Resolves, validates, and evaluates {@link Configuration} from {@code jakiri.toml} or the Gradle
 * {@code jakiri { }} DSL.
 */
@UtilityClass
final class Config {
    private static final String FILE_NAME = "jakiri.toml";


    static Configuration resolve(Path projectRoot, Configuration dslConfig) {
        var tomlPath = projectRoot.resolve(FILE_NAME);
        var hasToml = Files.isRegularFile(tomlPath);
        var hasDsl = dslConfig != null && !dslConfig.isEmpty();
        if (hasDsl) {
            validate(dslConfig, "settings.gradle(.kts) `jakiri { }`");
        }
        if (hasToml && hasDsl) {
            throw new ToolError("jakiri settings are in both `" + FILE_NAME
                    + "` and `jakiri { }` in settings.gradle(.kts): keep one");
        }
        if (hasDsl) return dslConfig;
        if (!hasToml) return Configuration.EMPTY;
        try {
            var text = Files.readString(tomlPath, StandardCharsets.UTF_8);
            var parsed = TomlParser.parse(text, tomlPath.toString());
            validate(parsed, tomlPath.toString());
            return parsed;
        } catch (IOException e) {
            throw new ToolError("cannot read " + tomlPath + ": " + e.getMessage(), e);
        }
    }

    static Predicate<String> pathExcluder(Configuration config) {
        if (config.excludePaths().isEmpty()) {
            return relPath -> false;
        }
        var fs = FileSystems.getDefault();
        List<PathMatcher> matchers = config.excludePaths().stream()
                .map(glob -> fs.getPathMatcher("glob:" + glob.replace('\\', '/')))
                .toList();
        return relPath -> {
            var p = Path.of(relPath.replace('\\', '/'));
            for (var matcher : matchers) {
                if (matcher.matches(p)) return true;
                for (var cur = p.getParent(); cur != null; cur = cur.getParent()) {
                    if (matcher.matches(cur)) return true;
                }
            }
            return false;
        };
    }

    static Set<String> selectRules(
            Configuration config,
            String cliProfile,
            List<String> cliIgnoreProfiles,
            List<String> cliOnly,
            List<String> cliIgnore
    ) {
        if (cliProfile != null) validateProfile(cliProfile, "--profile");
        for (var p : cliIgnoreProfiles) validateIgnoreProfile(p, "--ignore-profile");
        for (var r : cliOnly) Rules.require(r);
        for (var r : cliIgnore) Rules.require(r);

        var selected = new TreeSet<String>();
        if (!cliOnly.isEmpty()) {
            selected.addAll(cliOnly);
            removeProfiles(cliIgnoreProfiles, selected);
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

        if (cliProfile == null && cliIgnoreProfiles.isEmpty()) {
            removeProfiles(config.ignoreProfiles(), selected);
        }

        if (cliProfile == null && config.only().isEmpty()) {
            for (var e : config.ruleEnabled().entrySet()) {
                if (Boolean.TRUE.equals(e.getValue())) selected.add(e.getKey());
                else selected.remove(e.getKey());
            }
        }

        if (!cliIgnoreProfiles.isEmpty()) {
            removeProfiles(cliIgnoreProfiles, selected);
        }

        if (!cliIgnore.isEmpty()) selected.removeAll(cliIgnore);
        else selected.removeAll(config.ignore());
        return selected;
    }

    static Set<String> effectiveExcludes(Configuration config, List<String> cliExclude) {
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
        for (var r : Rules.ALL) {
            if (r.profile() == p) out.add(r.name());
        }
    }

    private static void removeProfiles(List<String> profiles, Set<String> out) {
        for (var profile : profiles) {
            var p = Rules.Profile.parse(profile);
            for (var r : Rules.ALL) {
                if (r.profile() == p) out.remove(r.name());
            }
        }
    }

    private static void validate(Configuration cfg, String source) {
        if (cfg.profile() != null) validateProfile(cfg.profile(), source);
        if (cfg.profile() != null && !cfg.only().isEmpty()) {
            throw new ToolError(source + ": cannot set both `profile` and `only`");
        }
        for (var p : cfg.ignoreProfiles()) validateIgnoreProfile(p, source);
        for (var r : cfg.only()) Rules.require(r);
        for (var r : cfg.ignore()) Rules.require(r);
        for (var r : cfg.ruleEnabled().keySet()) Rules.require(r);
        for (var glob : cfg.excludePaths()) {
            try {
                FileSystems.getDefault().getPathMatcher("glob:" + glob.replace('\\', '/'));
            } catch (IllegalArgumentException e) {
                throw new ToolError(source + ": invalid glob `" + glob + "` in exclude_paths: " + e.getMessage(), e);
            }
        }
        LibraryModels.MetaAnnotationMode.parse(cfg.metaAnnotations(), source);
        LibraryModels.resolveDisabledPacks(cfg.disableModels(), source);
        validateInlineModels(cfg, source);
    }

    private static void validateInlineModels(Configuration cfg, String source) {
        for (var sec : cfg.inlineModels().entrySet()) {
            var section = sec.getKey();
            if (!LibraryModels.isKnownModelSection(section)) {
                throw new ToolError(source + ": unknown model section `[models." + section + "]`");
            }
            for (var key : sec.getValue().keySet()) {
                if (!LibraryModels.isKnownListKey(section, key)) {
                    throw new ToolError(source + ": unknown key `" + key + "` in `[models." + section + "]`");
                }
            }
        }
        for (var flagKey : cfg.inlineModelFlags().keySet()) {
            var dot = flagKey.indexOf('.');
            if (dot <= 0 || dot == flagKey.length() - 1) {
                throw new ToolError(source + ": invalid model flag `" + flagKey + "`");
            }
            var section = flagKey.substring(0, dot);
            var key = flagKey.substring(dot + 1);
            if (!LibraryModels.isKnownModelSection(section)) {
                throw new ToolError(source + ": unknown model section `[models." + section + "]`");
            }
            if (!LibraryModels.isKnownBoolKey(section, key)) {
                throw new ToolError(source + ": unknown key `" + key + "` in `[models." + section + "]`");
            }
        }
    }

    private static void validateProfile(String profile, String source) {
        if (!"all".equals(profile) && Rules.Profile.parse(profile) == null) {
            throw new ToolError(source + ": unknown profile `" + profile
                    + "`; expected slop, architecture, lombok, experimental, or all");
        }
    }

    private static void validateIgnoreProfile(String profile, String source) {
        if (Rules.Profile.parse(profile) == null) {
            throw new ToolError(source + ": unknown ignored profile `" + profile
                    + "`; expected slop, architecture, lombok, or experimental");
        }
    }
}
