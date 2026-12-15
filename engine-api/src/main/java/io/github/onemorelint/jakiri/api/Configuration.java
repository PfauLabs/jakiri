package io.github.onemorelint.jakiri.api;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

public record Configuration(
        String profile,
        List<String> only,
        List<String> ignore,
        List<String> exclude,
        List<String> excludePaths,
        Map<String, Boolean> ruleEnabled
) implements Serializable {}
