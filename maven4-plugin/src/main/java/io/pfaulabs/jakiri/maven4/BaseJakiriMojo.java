package io.pfaulabs.jakiri.maven4;

import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import io.pfaulabs.jakiri.maven.MavenPluginConfig;
import java.util.List;
import org.apache.maven.api.Session;
import org.apache.maven.api.di.Inject;
import org.apache.maven.api.plugin.Log;
import org.apache.maven.api.plugin.Mojo;
import org.apache.maven.api.plugin.MojoException;
import org.apache.maven.api.plugin.annotations.Parameter;
import org.jspecify.annotations.Nullable;

/**
 * Base Mojo shared by native Maven 4 {@code check}, {@code fix}, and {@code baseline} goals.
 */
public abstract class BaseJakiriMojo implements Mojo {
    @Inject
    protected @Nullable Session session;

    @Inject
    protected @Nullable Log log;

    @Parameter(property = "jakiri.profile")
    protected @Nullable String profile;

    @Parameter(property = "jakiri.ignoreProfiles")
    protected @Nullable List<String> ignoreProfiles;

    @Parameter(property = "jakiri.only")
    protected @Nullable List<String> only;

    @Parameter(property = "jakiri.ignore")
    protected @Nullable List<String> ignore;

    @Parameter(property = "jakiri.exclude")
    protected @Nullable List<String> exclude;

    @Parameter(property = "jakiri.baseline")
    protected @Nullable String baseline;

    @Parameter(property = "jakiri.timings", defaultValue = "false")
    protected boolean timings;

    @Parameter(property = "jakiri.skip", defaultValue = "false")
    protected boolean skip;

    protected final void runJakiri(JakiriMavenRunner.Mode mode, MavenPluginConfig config) {
        if (config.skip()) {
            if (log != null) {
                log.info("jakiri: skipped");
            }
            return;
        }
        var currentSession = session;
        if (currentSession == null) {
            throw new MojoException("Maven 4 failed to inject Session into jakiri plugin");
        }
        var collected = Maven4ModelCollector.collect(currentSession);
        var result = JakiriMavenRunner.execute(mode, collected.rootDir(), collected.modules(), config);
        if (result.failedBuild()) {
            throw new MojoException(result.message());
        }
    }

    protected final MavenPluginConfig.MavenPluginConfigBuilder baseConfigBuilder() {
        return MavenPluginConfig.builder()
                .profile(profile)
                .ignoreProfiles(ignoreProfiles != null ? ignoreProfiles : List.of())
                .only(only != null ? only : List.of())
                .ignore(ignore != null ? ignore : List.of())
                .exclude(exclude != null ? exclude : List.of())
                .baseline(baseline)
                .timings(timings)
                .skip(skip);
    }
}
