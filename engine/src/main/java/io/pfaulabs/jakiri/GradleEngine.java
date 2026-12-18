package io.pfaulabs.jakiri;

import io.pfaulabs.jakiri.api.Engine;
import io.pfaulabs.jakiri.api.Outcome;
import io.pfaulabs.jakiri.api.Request;

/**
 * {@link Engine} implementation loaded inside an isolated classloader by the Gradle plugin worker.
 */
public final class GradleEngine implements Engine {
    public GradleEngine() {}

    @Override
    public Outcome run(Request request) {
        return EngineRunner.execute(request, false, true);
    }
}
