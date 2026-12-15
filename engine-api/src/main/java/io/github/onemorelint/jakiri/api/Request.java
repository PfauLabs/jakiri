package io.github.onemorelint.jakiri.api;

import java.io.Serializable;
import java.util.List;

public record Request(
        String projectRoot,
        String modelDir,
        String format,
        String color,
        String profile,
        List<String> only,
        List<String> ignore,
        List<String> exclude,
        String baseline,
        String writeBaseline,
        Configuration dslConfig,
        Fixing fixing,
        boolean fromPlugin
) implements Serializable {}
