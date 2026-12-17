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
        Map<String, Boolean> ruleEnabled,
        List<String> disableModels,
        List<String> modelFiles,
        String metaAnnotations,
        Map<String, Map<String, List<String>>> inlineModels,
        Map<String, Boolean> inlineModelFlags
) implements Serializable {
    public static final Configuration EMPTY = new Configuration(
            null, List.of(), List.of(), List.of(), List.of(), List.of(), Map.of(),
            List.of(), List.of(), null, Map.of(), Map.of()
    );

    public Configuration(
            String profile,
            List<String> ignoreProfiles,
            List<String> only,
            List<String> ignore,
            List<String> exclude,
            List<String> excludePaths,
            Map<String, Boolean> ruleEnabled
    ) {
        this(
                profile, ignoreProfiles, only, ignore, exclude, excludePaths, ruleEnabled,
                List.of(), List.of(), null, Map.of(), Map.of()
        );
    }

    public Configuration {
        ignoreProfiles = ignoreProfiles == null ? List.of() : List.copyOf(ignoreProfiles);
        only = only == null ? List.of() : List.copyOf(only);
        ignore = ignore == null ? List.of() : List.copyOf(ignore);
        exclude = exclude == null ? List.of() : List.copyOf(exclude);
        excludePaths = excludePaths == null ? List.of() : List.copyOf(excludePaths);
        ruleEnabled = ruleEnabled == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(ruleEnabled));
        disableModels = disableModels == null ? List.of() : List.copyOf(disableModels);
        modelFiles = modelFiles == null ? List.of() : List.copyOf(modelFiles);
        if (inlineModels == null || inlineModels.isEmpty()) {
            inlineModels = Map.of();
        } else {
            var copy = new TreeMap<String, Map<String, List<String>>>();
            for (var section : inlineModels.entrySet()) {
                var entries = new TreeMap<String, List<String>>();
                for (var e : section.getValue().entrySet()) {
                    entries.put(e.getKey(), List.copyOf(e.getValue()));
                }
                copy.put(section.getKey(), Collections.unmodifiableMap(entries));
            }
            inlineModels = Collections.unmodifiableMap(copy);
        }
        inlineModelFlags = inlineModelFlags == null
                ? Map.of()
                : Collections.unmodifiableMap(new TreeMap<>(inlineModelFlags));
    }

    public boolean isEmpty() {
        return profile == null && ignoreProfiles.isEmpty() && only.isEmpty() && ignore.isEmpty()
                && exclude.isEmpty() && excludePaths.isEmpty() && ruleEnabled.isEmpty()
                && disableModels.isEmpty() && modelFiles.isEmpty() && metaAnnotations == null
                && inlineModels.isEmpty() && inlineModelFlags.isEmpty();
    }
}
