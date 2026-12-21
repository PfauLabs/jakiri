package io.pfaulabs.jakiri.maven3;

import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.jspecify.annotations.Nullable;

/**
 * Records current jakiri findings into a baseline file for gradual adoption.
 */
@Mojo(name = "baseline", aggregator = true, threadSafe = true)
public final class JakiriBaselineMojo extends BaseJakiriMojo {
    @Parameter(property = "jakiri.writeBaseline", defaultValue = "jakiri-baseline.json")
    private @Nullable String writeBaseline;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        var config = baseConfigBuilder()
                .writeBaseline(writeBaseline != null ? writeBaseline : "jakiri-baseline.json")
                .failOnFindings(false)
                .build();
        runJakiri(JakiriMavenRunner.Mode.BASELINE, config);
    }
}
