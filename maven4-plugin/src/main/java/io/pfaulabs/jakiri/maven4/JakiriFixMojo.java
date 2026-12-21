package io.pfaulabs.jakiri.maven4;

import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import org.apache.maven.api.plugin.annotations.Mojo;
import org.apache.maven.api.plugin.annotations.Parameter;

/**
 * Applies verified mechanical jakiri fixes across the Maven 4 reactor.
 */
@Mojo(name = "fix", aggregator = true)
public class JakiriFixMojo extends BaseJakiriMojo {
    @Parameter(property = "jakiri.preview", defaultValue = "false")
    private boolean preview;

    @Parameter(property = "jakiri.allowDirty", defaultValue = "false")
    private boolean allowDirty;

    @Override
    public void execute() {
        var config = baseConfigBuilder()
                .preview(preview)
                .allowDirty(allowDirty)
                .failOnFindings(false)
                .build();
        runJakiri(JakiriMavenRunner.Mode.FIX, config);
    }
}
