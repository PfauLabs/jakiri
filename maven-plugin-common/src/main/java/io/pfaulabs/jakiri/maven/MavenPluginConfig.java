package io.pfaulabs.jakiri.maven;

import java.util.List;
import lombok.Builder;
import org.jspecify.annotations.Nullable;

/**
 * Normalized configuration options shared across the Maven 3 and Maven 4 jakiri plugins.
 */
@Builder
public record MavenPluginConfig(
        String format,
        @Nullable String output,
        @Nullable String profile,
        List<String> ignoreProfiles,
        List<String> only,
        List<String> ignore,
        List<String> exclude,
        @Nullable String baseline,
        @Nullable String writeBaseline,
        boolean preview,
        boolean allowDirty,
        boolean timings,
        boolean failOnFindings,
        boolean skip) {
    // Lombok @Builder passes null for unset record components
    @SuppressWarnings({"ConstantValue", "RedundantNullCheck"})
    public MavenPluginConfig {
        format = (format == null || format.isBlank()) ? "text" : format.trim();
        output = blankToNull(output);
        profile = blankToNull(profile);
        ignoreProfiles = ignoreProfiles == null ? List.of() : List.copyOf(ignoreProfiles);
        only = only == null ? List.of() : List.copyOf(only);
        ignore = ignore == null ? List.of() : List.copyOf(ignore);
        exclude = exclude == null ? List.of() : List.copyOf(exclude);
        baseline = blankToNull(baseline);
        writeBaseline = blankToNull(writeBaseline);
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
