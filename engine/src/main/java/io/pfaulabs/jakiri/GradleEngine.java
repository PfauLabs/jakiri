package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.api.Engine;
import io.pfaulabs.jakiri.api.Fixing;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;
import java.util.List;

/**
 * {@link Engine} implementation loaded inside an isolated classloader by the Gradle plugin worker.
 */
public final class GradleEngine implements Engine {
    public GradleEngine() {}

    @Override
    public Outcome run(Request request) {
        var fixing = request.fixing() != null ? request.fixing() : new Fixing(false, false, false);
        var normalized = new Request(
                request.projectRoot(),
                request.modelDir(),
                fixing.enabled() ? "text" : nonBlankOr(request.format(), "text"),
                nonBlankOr(request.profile(), null),
                request.ignoreProfiles() == null ? List.of() : request.ignoreProfiles(),
                request.only() == null ? List.of() : request.only(),
                request.ignore() == null ? List.of() : request.ignore(),
                request.exclude() == null ? List.of() : request.exclude(),
                nonBlankOr(request.baseline(), null),
                nonBlankOr(request.writeBaseline(), null),
                request.dslConfig(),
                fixing
        );
        return EngineRunner.execute(normalized, false, true);
    }

    private static String nonBlankOr(String value, String fallback) {
        return value != null && !value.isBlank() ? value : fallback;
    }
}
