package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.Facts.ResourceFacts;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/// Finds what the code relies on in the resources: the templates of pages, the keys of messages and the tables.
@UtilityClass
final class ResourceReader {
    private static final int MAX_DEPTH = 12;
    /// Bigger scripts are dumps of data.
    private static final long MAX_SCRIPT = 20_000_000;

    static ResourceFacts read(BuildModel model) {
        var folders = new TreeSet<Path>();
        model.units().stream().filter(u -> !u.isTest()).forEach(u -> folders.addAll(u.resourceDirs()));
        var templates = new TreeSet<String>();
        var messages = new TreeSet<String>();
        var schema = new SchemaReader();
        for (var folder : folders) {
            if (Files.isDirectory(folder)) {
                try (var files = Files.walk(folder, MAX_DEPTH)) {
                    for (var file : files.filter(Files::isRegularFile).sorted().toList()) {
                        add(folder, file, templates, messages, schema);
                    }
                } catch (IOException ignored) {
                    // Without a readable folder there is nothing to say about it.
                }
            }
        }
        return new ResourceFacts(templates, messages, schema.tables(), schema.uniqueKeys());
    }

    private static void add(Path folder, Path file, Set<String> templates, Set<String> messages, SchemaReader schema)
            throws IOException {
        var path = folder.relativize(file).toString().replace('\\', '/');
        if (path.startsWith("templates/")) {
            templates.add(path.substring("templates/".length()).replaceFirst("\\.[^./]+$", ""));
        } else if (path.endsWith(".sql") && Files.size(file) < MAX_SCRIPT) {
            // Some old scripts are not in UTF-8, and the names in them are plain letters anyway.
            schema.read(Files.readString(file, StandardCharsets.ISO_8859_1));
        } else if (path.endsWith(".properties") && !ConfigReader.isConfig(file)) {
            var keys = new Properties();
            try (var in = Files.newInputStream(file)) {
                keys.load(in);
                messages.addAll(keys.stringPropertyNames());
            } catch (IllegalArgumentException ignored) {
                // The file has a broken escape in it, and Java would not read it either.
            }
        }
    }
}
