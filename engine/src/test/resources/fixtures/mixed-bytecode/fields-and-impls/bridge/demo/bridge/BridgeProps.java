package demo.bridge;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("bridge")
public record BridgeProps(String usedByKotlin, int deadTimeout) {}
