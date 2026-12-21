package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.BundledEngineLoader;
import io.pfaulabs.jakiri.api.Request;
import java.io.IOException;
import java.nio.file.Path;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkAction;
import org.gradle.workers.WorkParameters;

/**
 * Isolated Gradle worker action that loads the bundled engine JARs listed in {@code manifest.txt}
 * behind an API-only parent classloader and invokes {@code io.pfaulabs.jakiri.GradleEngine}.
 */
public abstract class JakiriWork implements WorkAction<JakiriWork.Params> {
    public interface Params extends WorkParameters {
        Property<String> getRuntimeDir();

        Property<Request> getRequest();

        Property<String> getOutcomeFile();
    }

    @Override
    public void execute() {
        var runtimeDir = Path.of(getParameters().getRuntimeDir().get());
        var engine = BundledEngineLoader.resolve(runtimeDir);
        var outcome = engine.run(getParameters().getRequest().get());
        try {
            RuntimeManifest.writeOutcome(
                    Path.of(getParameters().getOutcomeFile().get()), outcome);
        } catch (IOException e) {
            throw new IllegalStateException("failed writing jakiri worker outcome", e);
        }
    }
}
