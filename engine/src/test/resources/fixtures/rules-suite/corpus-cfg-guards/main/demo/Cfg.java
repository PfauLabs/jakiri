package demo;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Requires;

interface AiConfig {
    int limit();
}

@ConfigurationProperties("app.ai")
record ProviderConfig(boolean enabled, int limit, int deadSetting) implements AiConfig {}

@Requires(property = "app.ai.enabled", value = "true")
class Runner {
    static int read(AiConfig cfg) {
        return cfg.limit();
    }

    public static void main(String[] args) {
        System.out.println(read(new ProviderConfig(true, 10, 5)));
    }
}
