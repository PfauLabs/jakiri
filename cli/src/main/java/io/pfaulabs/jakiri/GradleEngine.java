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
        var isFix = request.fixing() != null && request.fixing().enabled();
        var normalized = new Request(
                request.projectRoot(),
                request.modelDir(),
                isFix ? "text" : nonBlankOr(request.format(), "text"),
                nonBlankOr(request.profile(), null),
                request.ignoreProfiles() == null ? List.of() : request.ignoreProfiles(),
                request.only() == null ? List.of() : request.only(),
                request.ignore() == null ? List.of() : request.ignore(),
                request.exclude() == null ? List.of() : request.exclude(),
                nonBlankOr(request.baseline(), null),
                isFix ? null : nonBlankOr(request.writeBaseline(), null),
                request.dslConfig(),
                new Fixing(isFix, isFix && request.fixing().dryRun(), isFix && request.fixing().allowDirty())
        );
        return Main.execute(normalized, false, true);
    }

    private static String nonBlankOr(String value, String fallback) {
        return value != null && !value.isBlank() ? value : fallback;
    }
}
