package demo;

import org.springframework.stereotype.Component;

@Component
public class FeatureFlags {
    public boolean isBetaEnabled() {
        return true;
    }

    public boolean deadFlag() {
        return false;
    }
}
