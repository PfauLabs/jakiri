package io.pfaulabs.jakiri.maven;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/** Looks into the profiles of a module and its parents in the source tree, which the effective model leaves out. */
@UtilityClass
final class PomProfiles {
    private static final Pattern PROFILES = Pattern.compile("<profiles>.*?</profiles>", Pattern.DOTALL);

    /** Whether any profile names one of the plugins. A pom that cannot be read counts as one that does. */
    static boolean mention(Path rootDir, Path moduleDir, Collection<String> artifactIds) {
        for (var dir = moduleDir; dir != null && dir.startsWith(rootDir); dir = dir.getParent()) {
            var pom = dir.resolve("pom.xml");
            if (!Files.isRegularFile(pom)) {
                continue;
            }
            try {
                var matcher = PROFILES.matcher(Files.readString(pom));
                while (matcher.find()) {
                    var profiles = matcher.group();
                    if (artifactIds.stream().anyMatch(id -> profiles.contains("<artifactId>" + id + "<"))) {
                        return true;
                    }
                }
            } catch (IOException e) {
                return true;
            }
        }
        return false;
    }
}
