package io.pfaulabs.jakiri;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import lombok.experimental.UtilityClass;

@UtilityClass
final class Version {
    static final String CURRENT = load();


    private static String load() {
        try (InputStream in = Version.class.getResourceAsStream("/io/pfaulabs/jakiri/jakiri.properties")) {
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
