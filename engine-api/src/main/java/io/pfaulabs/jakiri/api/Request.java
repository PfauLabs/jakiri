package io.pfaulabs.jakiri.api;

import java.io.Serializable;
import java.util.List;
import lombok.Builder;
import org.jspecify.annotations.Nullable;

@Builder
public record Request(
        @Nullable String projectRoot,
        @Nullable String modelDir,
        String format,
        @Nullable String profile,
        List<String> ignoreProfiles,
        List<String> only,
        List<String> ignore,
        List<String> exclude,
        @Nullable String baseline,
        @Nullable String writeBaseline,
        @Nullable String since,
        @Nullable Configuration dslConfig,
        Fixing fixing,
        boolean timings)
        implements Serializable {
    // Lombok @Builder passes null for unset record components
    @SuppressWarnings({"ConstantValue", "RedundantNullCheck"})
    public Request {
        modelDir = blankToNull(modelDir);
        format = (format == null || format.isBlank()) ? "text" : format.trim();
        profile = blankToNull(profile);
        ignoreProfiles = ignoreProfiles == null ? List.of() : List.copyOf(ignoreProfiles);
        only = only == null ? List.of() : List.copyOf(only);
        ignore = ignore == null ? List.of() : List.copyOf(ignore);
        exclude = exclude == null ? List.of() : List.copyOf(exclude);
        baseline = blankToNull(baseline);
        writeBaseline = blankToNull(writeBaseline);
        if (fixing == null) {
            fixing = Fixing.DISABLED;
        }
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return (value == null || value.isBlank()) ? null : value;
    }
}
