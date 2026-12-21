package io.pfaulabs.jakiri.maven3;

import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

/**
 * Applies verified mechanical jakiri fixes across the Maven 3 reactor.
 */
@Mojo(name = "fix", aggregator = true, threadSafe = true)
public final class JakiriFixMojo extends BaseJakiriMojo {
    @Parameter(property = "jakiri.preview", defaultValue = "false")
    private boolean preview;

    @Parameter(property = "jakiri.allowDirty", defaultValue = "false")
    private boolean allowDirty;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        var config = baseConfigBuilder()
                .preview(preview)
                .allowDirty(allowDirty)
                .failOnFindings(false)
                .build();
        runJakiri(JakiriMavenRunner.Mode.FIX, config);
    }
}
