package io.pfaulabs.jakiri.api;

import java.io.Serializable;
import java.util.List;

public record Request(
        String projectRoot,
        String modelDir,
        String format,
        String profile,
        List<String> ignoreProfiles,
        List<String> only,
        List<String> ignore,
        List<String> exclude,
        String baseline,
        String writeBaseline,
        Configuration dslConfig,
        Fixing fixing,
        boolean timings
) implements Serializable {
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
        fixing = fixing == null ? Fixing.DISABLED : fixing;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value;
    }
}
