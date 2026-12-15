package io.github.onemorelint.jakiri.gradle;

import org.gradle.api.Named;
import org.gradle.api.provider.Property;

public abstract class JakiriRuleConfig implements Named {
    public abstract Property<Boolean> getEnabled();
}
