package io.github.onemorelint.jakiri.api;

import java.io.Serializable;

public record Outcome(
        int exitCode,
        String stdout,
        String stderr
) implements Serializable {}
