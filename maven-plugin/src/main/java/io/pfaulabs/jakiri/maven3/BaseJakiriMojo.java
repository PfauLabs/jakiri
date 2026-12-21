package io.pfaulabs.jakiri.maven3;

import io.pfaulabs.jakiri.maven.JakiriMavenRunner;
import io.pfaulabs.jakiri.maven.MavenPluginConfig;
import java.util.List;
import javax.inject.Inject;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.ProjectDependenciesResolver;
import org.eclipse.aether.RepositorySystem;
import org.jspecify.annotations.Nullable;

/**
 * Base Mojo shared by Maven 3 {@code check}, {@code fix}, and {@code baseline} goals.
 */
public abstract class BaseJakiriMojo extends AbstractMojo {
    @Parameter(defaultValue = "${session}", readonly = true, required = true)
    protected @Nullable MavenSession session;

    @Inject
    protected @Nullable ProjectDependenciesResolver dependenciesResolver;

    @Inject
    protected @Nullable RepositorySystem repositorySystem;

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

    protected final void runJakiri(JakiriMavenRunner.Mode mode, MavenPluginConfig config)
            throws MojoExecutionException, MojoFailureException {
        if (config.skip()) {
            getLog().info("jakiri: skipped");
            return;
        }
        var currentSession = session;
        var resolver = dependenciesResolver;
        var repoSystem = repositorySystem;
        if (currentSession == null || resolver == null || repoSystem == null) {
            throw new MojoExecutionException("Maven failed to inject required jakiri components");
        }
        var collected = Maven3ModelCollector.collect(currentSession, resolver, repoSystem);
        var result = JakiriMavenRunner.execute(mode, collected.rootDir(), collected.modules(), config);
        if (result.failedBuild()) {
            if (result.exitCode() == 1) {
                throw new MojoFailureException(result.message());
            }
            throw new MojoExecutionException(result.message());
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
