package io.pfaulabs.jakiri.api;

import java.io.Serializable;

public record Outcome(
        int exitCode,
        String stdout,
        String stderr
) implements Serializable {
    public Outcome {
        stdout = stdout == null ? "" : stdout;
        stderr = stderr == null ? "" : stderr;
    }
}
