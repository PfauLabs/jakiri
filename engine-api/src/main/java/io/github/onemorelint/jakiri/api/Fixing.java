package io.github.onemorelint.jakiri.api;

import java.io.Serializable;

public record Fixing(
        boolean enabled,
        boolean dryRun,
        boolean allowDirty
) implements Serializable {}
