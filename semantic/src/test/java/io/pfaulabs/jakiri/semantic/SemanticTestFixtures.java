package io.pfaulabs.jakiri.semantic;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.regex.Pattern;

final class SemanticTestFixtures {
    private static final Pattern PACKAGE_DECL = Pattern.compile("^package\\s+([\\w.]+)\\s*;");

    private SemanticTestFixtures() {}

    static Path copyFixture(String fixturePath, Path targetDir) throws IOException {
        copyFixtureSource(resolveFixture(fixturePath), targetDir);
        return targetDir;
    }

    static String readFixture(String fixturePath) throws IOException {
        return Files.readString(resolveFixture(fixturePath), StandardCharsets.UTF_8);
    }

    private static Path resolveFixture(String fixturePath) {
        var resource = "/fixtures/" + fixturePath;
        var url = Objects.requireNonNull(
                SemanticTestFixtures.class.getResource(resource), "Missing fixture: " + resource);
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Invalid fixture URI: " + url, e);
        }
    }

    private static void copyFixtureSource(Path source, Path targetDir) throws IOException {
        if (Files.isDirectory(source)) {
            copyTree(source, targetDir);
            return;
        }
        var destDir = targetDir;
        for (var line : Files.readAllLines(source, StandardCharsets.UTF_8)) {
            var matcher = PACKAGE_DECL.matcher(line.trim());
            if (matcher.matches()) {
                destDir = targetDir.resolve(matcher.group(1).replace('.', '/'));
                break;
            }
        }
        Files.createDirectories(destDir);
        var fileName = Objects.requireNonNull(source.getFileName(), "Fixture has no file name: " + source);
        Files.copy(source, destDir.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void copyTree(Path sourceDir, Path targetDir) throws IOException {
        Files.createDirectories(targetDir);
        try (var walk = Files.walk(sourceDir)) {
            for (var file : walk.filter(Files::isRegularFile).sorted().toList()) {
                var dest = targetDir.resolve(sourceDir.relativize(file));
                var parent = dest.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
