package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.api.Engine;
import io.github.onemorelint.jakiri.api.Outcome;
import io.github.onemorelint.jakiri.api.Request;
import java.util.List;

/**
 * {@link Engine} implementation loaded inside an isolated classloader by the Gradle plugin worker.
 */
public final class GradleEngine implements Engine {
    public GradleEngine() {}

    @Override
    public Outcome run(Request request) {
        var isFix = request.fixing() != null && request.fixing().enabled();
        var cli = new Main.ParsedCli(
                false,
                false,
                isFix,
                request.projectRoot(),
                isFix ? "text" : nonBlankOr(request.format(), "text"),
                isFix ? "auto" : nonBlankOr(request.color(), "auto"),
                nonBlankOr(request.profile(), null),
                request.only() == null ? List.of() : request.only(),
                request.ignore() == null ? List.of() : request.ignore(),
                request.exclude() == null ? List.of() : request.exclude(),
                nonBlankOr(request.baseline(), null),
                isFix ? null : nonBlankOr(request.writeBaseline(), null),
                isFix && request.fixing().dryRun(),
                isFix && request.fixing().allowDirty()
        );
        return Main.execute(cli, request.modelDir(), request.dslConfig(), request.fromPlugin());
    }

    private static String nonBlankOr(String value, String fallback) {
        return value != null && !value.isBlank() ? value : fallback;
    }
}
