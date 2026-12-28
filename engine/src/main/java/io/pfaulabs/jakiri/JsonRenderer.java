package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Impact;
import io.pfaulabs.jakiri.semantic.Facts.Pos;
import lombok.experimental.UtilityClass;

/// Renders the shared OneMoreLint JSON schema (`schema_version = 1`).
@UtilityClass
final class JsonRenderer {
    private static final int SCHEMA_VERSION = 1;

    static String render(Finding.Report report) {
        var findingsArr = Json.arr();
        for (var f : report.findings()) {
            findingsArr.add(Json.obj()
                    .put("rule", f.rule().name())
                    .put("severity", f.rule().severity().id())
                    .put("impact", Impact.of(f.rule()).id())
                    .put("profile", f.rule().profile().id())
                    .put("category", f.rule().category())
                    .put("fingerprint", f.fingerprint())
                    .put("message", f.message())
                    .put("location", posJson(f.pos()))
                    .putStrings("evidence", f.evidence())
                    .put("fixable", f.fixable())
                    .put("fix", f.fix())
                    .put("legit_if", f.legitIf())
                    .put("suppress", f.rule().suppression())
                    .put("docs_url", f.rule().docsUrl())
                    .build());
        }

        var notesArr = Json.arr();
        for (var n : report.notes()) {
            var obj = Json.obj().put("message", n.message());
            if (n.pos() != null) obj.put("location", posJson(n.pos()));
            notesArr.add(obj.build());
        }

        var root = Json.obj()
                .put("schema_version", SCHEMA_VERSION)
                .put(
                        "tool",
                        Json.obj()
                                .put("name", "jakiri")
                                .put("version", Version.CURRENT)
                                .build())
                .put("count", report.findings().size())
                .put("suppressed", report.suppressed())
                .put("baselined", report.baselined())
                .put("preexisting", report.preexisting())
                .put("findings", findingsArr.build())
                .put("notes", notesArr.build())
                .build();
        return Json.stringifyPretty(root);
    }

    private static Json.Value posJson(Pos pos) {
        return Json.obj()
                .put("file", pos.file())
                .put("line", pos.line())
                .put("column", pos.column())
                .put("end_line", pos.endLine())
                .put("end_column", pos.endColumn())
                .build();
    }
}
