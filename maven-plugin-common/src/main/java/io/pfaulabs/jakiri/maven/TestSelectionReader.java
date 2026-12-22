package io.pfaulabs.jakiri.maven;

import io.pfaulabs.jakiri.maven.MavenPluginModels.PluginData;
import io.pfaulabs.jakiri.maven.MavenPluginModels.XmlElement;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reads which test classes Surefire and Failsafe run in a module, one {@code includes|excludes} line per execution. An
 * empty result means that the build decides it in a way this reader does not follow, not that no test runs.
 */
@UtilityClass
public final class TestSelectionReader {
    private static final String SUREFIRE = "maven-surefire-plugin";
    private static final String FAILSAFE = "maven-failsafe-plugin";
    private static final List<String> SUREFIRE_INCLUDES =
            List.of("**/Test*.java", "**/*Test.java", "**/*Tests.java", "**/*TestCase.java");
    private static final List<String> FAILSAFE_INCLUDES = List.of("**/IT*.java", "**/*IT.java", "**/*ITCase.java");
    private static final List<String> NESTED = List.of("**/*$*");
    private static final Pattern STARTED_BY_NAME = Pattern.compile("-D(?:it\\.)?test=['\"]?([\\w$*/.,\\-]+)");
    private static final Pattern GLOB = Pattern.compile("[\\w$*/.\\-]+");

    public static List<String> read(Path rootDir, Path moduleDir, Map<String, PluginData> plugins) {
        // a profile that touches a test plugin runs other tests than the build at hand does
        if (PomProfiles.mention(rootDir, moduleDir, List.of(SUREFIRE, FAILSAFE))
                || plugins.keySet().stream().anyMatch(p -> p.contains("tycho") || p.contains("pitest-junit"))) {
            return List.of();
        }
        var selections = new ArrayList<String>();
        var surefire = plugins.get("org.apache.maven.plugins:" + SUREFIRE);
        var failsafe = plugins.get("org.apache.maven.plugins:" + FAILSAFE);
        if (!addSelections(surefire, "test", SUREFIRE_INCLUDES, true, selections)
                || (failsafe != null
                        && !addSelections(failsafe, "integration-test", FAILSAFE_INCLUDES, false, selections))) {
            return List.of();
        }
        selections.addAll(selectedByWorkflows(rootDir));
        return List.copyOf(selections);
    }

    /** Tests that a GitHub workflow starts by name, such as {@code mvn test -Dtest=NightlyFuzz}. */
    private static List<String> selectedByWorkflows(Path rootDir) {
        var dir = rootDir.resolve(".github").resolve("workflows");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        var selections = new TreeSet<String>();
        try (var files = Files.newDirectoryStream(dir, "*.{yml,yaml}")) {
            for (var file : files) {
                var matcher = STARTED_BY_NAME.matcher(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
                while (matcher.find()) {
                    selections.add(matcher.group(1) + "|");
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return List.copyOf(selections);
    }

    /** Returns false if the configuration holds something that cannot be told from the pom. */
    private static boolean addSelections(
            @Nullable PluginData plugin, String goal, List<String> defaults, boolean isBound, List<String> out) {
        var shared = plugin == null ? null : plugin.configuration();
        var hasOwnExecution = false;
        if (plugin != null) {
            for (var execution : plugin.executions()) {
                // `default-test` configures the execution that the lifecycle binds by itself
                var isDefault = Objects.equals(execution.id(), "default-test");
                if (!execution.goals().contains(goal) && !isDefault) {
                    continue;
                }
                hasOwnExecution |= isDefault;
                if (!addSelection(shared, execution.configuration(), defaults, out)) {
                    return false;
                }
            }
        }
        return !isBound || hasOwnExecution || addSelection(shared, null, defaults, out);
    }

    private static boolean addSelection(
            @Nullable XmlElement shared, @Nullable XmlElement own, List<String> defaults, List<String> out) {
        for (var config : new @Nullable XmlElement[] {own, shared}) {
            if (config != null
                    && (config.child("includesFile") != null
                            || config.child("excludesFile") != null
                            || config.child("suiteXmlFiles") != null
                            || config.child("test") != null
                            || config.child("dependenciesToScan") != null
                            || config.child("skip") != null
                            || config.child("skipTests") != null)) {
                return false;
            }
        }
        var includes = patterns(shared, own, "include", defaults);
        var excludes = patterns(shared, own, "exclude", NESTED);
        for (var pattern : includes) {
            if (!GLOB.matcher(pattern).matches()) {
                return false;
            }
        }
        for (var pattern : excludes) {
            if (!GLOB.matcher(pattern).matches()) {
                return false;
            }
        }
        out.add(String.join(",", includes) + "|" + String.join(",", excludes));
        return true;
    }

    private static List<String> patterns(
            @Nullable XmlElement shared, @Nullable XmlElement own, String tag, List<String> defaults) {
        for (var config : new @Nullable XmlElement[] {own, shared}) {
            var list = config == null ? null : config.child(tag + "s");
            if (list == null) {
                continue;
            }
            var values = new ArrayList<String>();
            for (var item : list.children()) {
                if (item.value() != null && !item.value().isBlank()) {
                    for (var part : item.value().split(",", -1)) {
                        values.add(part.trim());
                    }
                }
            }
            if (!values.isEmpty()) {
                return values;
            }
        }
        return defaults;
    }
}
