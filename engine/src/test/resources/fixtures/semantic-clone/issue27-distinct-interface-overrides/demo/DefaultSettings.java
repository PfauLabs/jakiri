package demo;

public class DefaultSettings implements Settings {
    @Override
    public String normalizeTheme(String user, String value) {
        var u = user.trim().toLowerCase();
        var v = value.trim().toLowerCase();
        var sep = u.isEmpty() ? "" : ":";
        return u + sep + v;
    }

    @Override
    public String normalizeLanguage(String user, String value) {
        var u = user.trim().toLowerCase();
        var v = value.trim().toLowerCase();
        var sep = u.isEmpty() ? "" : ":";
        return u + sep + v;
    }
}
