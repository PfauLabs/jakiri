package demo;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AppConfig {
    @Bean("policy")
    public PolicyChecker policyChecker() {
        return new PolicyChecker();
    }
}
