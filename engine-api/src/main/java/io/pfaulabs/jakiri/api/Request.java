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
        Fixing fixing
) implements Serializable {}
