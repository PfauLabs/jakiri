package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.api.Configuration;
import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.semantic.BuildModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class TestModels {
    private TestModels() {}

    static BuildModel singleUnitModel(Path dir) {
        var unit = new BuildModel.UnitModel(
                ":/main", ":", "main",
                false, false, List.of(dir.resolve("src/main/java")), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), 21, "21", "21", "UTF-8", List.of()
        );
        return new BuildModel(dir, List.of(unit), Set.of(), Set.of(), List.of(), List.of(), List.of());
    }

    static Finding.Report analyzeSingleProject(
            Path dir,
            Map<String, String> mainFiles,
            Map<String, String> testFiles,
            boolean isLibrary,
            String rule
    ) throws IOException {
        var mainSrc = dir.resolve("src/main/java");
        var testSrc = dir.resolve("src/test/java");
        Files.createDirectories(mainSrc);
        for (var e : mainFiles.entrySet()) {
            var p = mainSrc.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
        }
        var units = new ArrayList<BuildModel.UnitModel>();
        units.add(new BuildModel.UnitModel(
                ":/main", ":", "main",
                false, isLibrary, List.of(mainSrc), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), 21, "21", "21", "UTF-8", List.of()
        ));
        if (!testFiles.isEmpty()) {
            Files.createDirectories(testSrc);
            for (var e : testFiles.entrySet()) {
                var p = testSrc.resolve(e.getKey());
                Files.createDirectories(p.getParent());
                Files.writeString(p, e.getValue());
            }
            units.add(new BuildModel.UnitModel(
                    ":/test", ":", "test",
                    true, false, List.of(testSrc), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(":/main"), 21, "21", "21", "UTF-8", List.of()
            ));
        }
        var model = new BuildModel(dir, units, Set.of(), Set.of(), List.of(), List.of(), List.of());
        return Analyzer.analyze(model, Configuration.EMPTY, Set.of(rule), null, Map.of(), Set.of()).report();
    }
}
