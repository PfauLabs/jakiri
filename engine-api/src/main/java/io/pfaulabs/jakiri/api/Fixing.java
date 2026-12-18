package io.pfaulabs.jakiri.api;

import java.io.Serializable;

public record Fixing(
        boolean enabled,
        boolean dryRun,
        boolean allowDirty
) implements Serializable {
    public static final Fixing DISABLED = new Fixing(false, false, false);
}
