package io.pfaulabs.jakiri.maven3;

import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.jspecify.annotations.Nullable;

/**
 * Analyzes the Maven 3 reactor with jakiri and fails the build when findings are reported.
 */
@Mojo(name = "check", defaultPhase = LifecyclePhase.VERIFY, aggregator = true, threadSafe = true)
public final class JakiriCheckMojo extends BaseJakiriMojo {
    @Parameter(property = "jakiri.format", defaultValue = "text")
    private @Nullable String format;

    @Parameter(property = "jakiri.output")
    private @Nullable String output;

    @Parameter(property = "jakiri.writeBaseline")
    private @Nullable String writeBaseline;

    // Injected reflectively by Maven
    @SuppressWarnings("FieldCanBeFinal")
    @Parameter(property = "jakiri.failOnFindings", defaultValue = "true")
    private boolean failOnFindings = true;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        var config = baseConfigBuilder()
                .format(format != null ? format : "text")
                .output(output)
                .writeBaseline(writeBaseline)
                .failOnFindings(failOnFindings)
                .build();
        runJakiri(JakiriMavenRunner.Mode.CHECK, config);
    }
}
