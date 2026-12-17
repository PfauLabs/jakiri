package io.pfaulabs.jakiri;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import lombok.experimental.UtilityClass;

@UtilityClass
public final class Version {
    public static final String CURRENT = load();

    private static String load() {
        try (InputStream in = Version.class.getResourceAsStream("/io/pfaulabs/jakiri/jakiri.properties")) {
            if (in != null) {
                var props = new Properties();
                props.load(in);
                var v = props.getProperty("version");
                if (v != null && !v.isBlank() && !v.startsWith("$")) {
                    return v.trim();
                }
            }
        } catch (IOException ignored) {
        }
        return "unknown";
    }
}
