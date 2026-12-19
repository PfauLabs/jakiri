package demo;

import lombok.NonNull;

public class NoSettings implements Settings {
    @Override
    public boolean setTheme(@NonNull String user, @NonNull String value) {
        return false;
    }

    @Override
    public boolean setLanguage(@NonNull String user, @NonNull String value) {
        return false;
    }

    public static String fmtA(@NonNull String user, @NonNull String value) {
        var a = user.trim().toLowerCase();
        var b = value.trim().toLowerCase();
        return a + "=" + b;
    }

    public static String fmtB(@NonNull String u, @NonNull String v) {
        var x = u.trim().toLowerCase();
        var y = v.trim().toLowerCase();
        return x + "=" + y;
    }
}
