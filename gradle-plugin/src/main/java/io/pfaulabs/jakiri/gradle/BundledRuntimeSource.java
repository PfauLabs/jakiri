package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.RuntimeFiles;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.gradle.api.GradleException;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;

/**
 * Unpacks the bundled {@code jakiri-model.init.gradle} and embedded engine JARs into
 * {@code ~/.gradle/jakiri/<version>/} when missing or changed.
 */
public abstract class BundledRuntimeSource implements ValueSource<String, BundledRuntimeSource.Parameters> {
    private static final String INIT_RESOURCE = "/io/pfaulabs/jakiri/jakiri-model.init.gradle";

    public interface Parameters extends ValueSourceParameters {
        Property<String> getDir();
    }

    @Override
    public String obtain() {
        var dir = Path.of(getParameters().getDir().get());
        try {
            var initBytes = RuntimeFiles.readBundledResource(BundledRuntimeSource.class, INIT_RESOURCE);
            RuntimeFiles.unpackBundledRuntime(
                    BundledRuntimeSource.class, dir, Map.of("jakiri-model.init.gradle", initBytes));
            return dir.toAbsolutePath().toString();
        } catch (IOException e) {
            throw new GradleException("cannot unpack bundled jakiri runtime to " + dir, e);
        }
    }
}
