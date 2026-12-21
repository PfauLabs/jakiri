package io.pfaulabs.jakiri.maven4;

import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import org.apache.maven.api.plugin.annotations.Mojo;
import org.apache.maven.api.plugin.annotations.Parameter;
import org.jspecify.annotations.Nullable;

/**
 * Records current jakiri findings into a baseline file for gradual adoption.
 */
@Mojo(name = "baseline", aggregator = true)
public class JakiriBaselineMojo extends BaseJakiriMojo {
    @Parameter(property = "jakiri.writeBaseline", defaultValue = "jakiri-baseline.json")
    private @Nullable String writeBaseline;

    @Override
    public void execute() {
        var config = baseConfigBuilder()
                .writeBaseline(writeBaseline != null ? writeBaseline : "jakiri-baseline.json")
                .failOnFindings(false)
                .build();
        runJakiri(JakiriMavenRunner.Mode.BASELINE, config);
    }
}
