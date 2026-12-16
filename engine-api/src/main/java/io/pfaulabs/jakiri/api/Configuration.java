package io.pfaulabs.jakiri.api;

import java.io.Serializable;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public record Configuration(
        String profile,
        List<String> ignoreProfiles,
        List<String> only,
        List<String> ignore,
        List<String> exclude,
        List<String> excludePaths,
        Map<String, Boolean> ruleEnabled
) implements Serializable {
    public static final Configuration EMPTY =
            new Configuration(null, List.of(), List.of(), List.of(), List.of(), List.of(), Map.of());

    public Configuration {
        ignoreProfiles = ignoreProfiles == null ? List.of() : List.copyOf(ignoreProfiles);
        only = only == null ? List.of() : List.copyOf(only);
        ignore = ignore == null ? List.of() : List.copyOf(ignore);
        exclude = exclude == null ? List.of() : List.copyOf(exclude);
        excludePaths = excludePaths == null ? List.of() : List.copyOf(excludePaths);
        ruleEnabled = ruleEnabled == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(ruleEnabled));
    }

    public boolean isEmpty() {
        return profile == null && ignoreProfiles.isEmpty() && only.isEmpty() && ignore.isEmpty()
                && exclude.isEmpty() && excludePaths.isEmpty() && ruleEnabled.isEmpty();
    }
}
