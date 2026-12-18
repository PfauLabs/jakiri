package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.experimental.UtilityClass;

/**
 * Renders SARIF 2.1.0 output with {@code utf16CodeUnits} columns and {@code jakiri/v1} fingerprints.
 */
@UtilityClass
final class SarifRenderer {
    private static final String REPO_URL = "https://github.com/PfauLabs/jakiri";

    static String render(Finding.Report report) {
        var ruleIndex = new TreeMap<String, Integer>();
        var rulesArr = buildRulesArray(ruleIndex);
        var resultsArr = Json.arr();
        for (var f : report.findings()) {
            resultsArr.add(buildResultObject(f, ruleIndex));
        }

        var driver = Json.obj()
                .put("name", "jakiri")
                .put("version", Version.CURRENT)
                .put("semanticVersion", Version.CURRENT)
                .put("informationUri", REPO_URL)
                .put("rules", rulesArr)
                .build();

        var run = Json.obj()
                .put("columnKind", "utf16CodeUnits")
                .put("tool", Json.obj().put("driver", driver).build())
                .put("results", resultsArr.build())
                .build();

        var root = Json.obj()
                .put("$schema", "https://json.schemastore.org/sarif-2.1.0.json")
                .put("version", "2.1.0")
                .put("runs", Json.arr().add(run).build())
                .build();

        return Json.stringifyPretty(root);
    }

    private static Json.Arr buildRulesArray(Map<String, Integer> ruleIndex) {
        var rulesArr = Json.arr();
        for (var i = 0; i < Rules.ALL.size(); i++) {
            var r = Rules.ALL.get(i);
            ruleIndex.put(r.name(), i);
            rulesArr.add(Json.obj()
                    .put("id", r.name())
                    .put("name", r.sarifName())
                    .put("shortDescription", Json.obj().put("text", r.summary()).build())
                    .put("fullDescription", Json.obj().put("text", r.summary()).build())
                    .put("helpUri", r.docsUrl())
                    .put(
                            "help",
                            Json.obj()
                                    .put(
                                            "text",
                                            r.summary() + ". Suppress with `" + r.suppression() + "`. Docs: "
                                                    + r.docsUrl())
                                    .build())
                    .put(
                            "defaultConfiguration",
                            Json.obj().put("level", r.severity().sarifLevel()).build())
                    .put(
                            "properties",
                            Json.obj()
                                    .putStrings(
                                            "tags",
                                            List.of(r.category(), r.profile().id()))
                                    .build())
                    .build());
        }
        return rulesArr.build();
    }

    private static Json.Obj buildResultObject(Finding.Item f, Map<String, Integer> ruleIndex) {
        var msgText = new StringBuilder(f.message());
        for (var ev : f.evidence()) {
            msgText.append("\nevidence: ").append(ev);
        }
        msgText.append("\nfix: ").append(f.fix());
        msgText.append("\nlegit if: ").append(f.legitIf());

        var pos = f.pos() != null ? f.pos() : new Pos("build.gradle.kts", 0, 0, 1, 1, 1, 1);
        var startLine = Math.max(1, pos.line());
        var startColumn = Math.max(1, pos.column());
        var endLine = Math.max(startLine, pos.endLine());
        var endColumn =
                pos.endLine() <= pos.line() ? Math.max(startColumn + 1, pos.endColumn()) : Math.max(1, pos.endColumn());
        var region = Json.obj()
                .put("startLine", startLine)
                .put("startColumn", startColumn)
                .put("endLine", endLine)
                .put("endColumn", endColumn)
                .build();

        var phys = Json.obj()
                .put(
                        "artifactLocation",
                        Json.obj()
                                .put("uri", pos.file())
                                .put("uriBaseId", "%SRCROOT%")
                                .build())
                .put("region", region)
                .build();

        return Json.obj()
                .put("ruleId", f.rule().name())
                .put("ruleIndex", ruleIndex.getOrDefault(f.rule().name(), 0))
                .put("level", f.rule().severity().sarifLevel())
                .put("message", Json.obj().put("text", msgText.toString()).build())
                .put(
                        "locations",
                        Json.arr()
                                .add(Json.obj().put("physicalLocation", phys).build())
                                .build())
                .put(
                        "partialFingerprints",
                        Json.obj().put("jakiri/v1", f.fingerprint()).build())
                .build();
    }
}
