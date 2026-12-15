package io.github.onemorelint.jakiri;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

final class Version {
    static final String CURRENT = load();

    private Version() {}

    private static String load() {
        try (InputStream in = Version.class.getResourceAsStream("/io/github/onemorelint/jakiri/jakiri.properties")) {
            if (in != null) {
                Properties props = new Properties();
                props.load(in);
                String v = props.getProperty("version");
                if (v != null && !v.isBlank() && !v.startsWith("$")) {
                    return v.trim();
                }
            }
        } catch (IOException ignored) {
        }
        return "0.1.0";
    }
}
