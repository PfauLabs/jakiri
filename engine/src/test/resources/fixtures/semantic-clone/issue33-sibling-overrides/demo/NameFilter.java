package demo;

public class NameFilter extends Filter {
    @Override
    public boolean matches(String value) {
        var trimmed = value.trim();
        var lower = trimmed.toLowerCase();
        var hasColon = lower.indexOf(':') > 0;
        return hasColon && lower.length() > 3;
    }

    @Override
    public String rewrite(String value) {
        var trimmed = value.trim();
        var lower = trimmed.toLowerCase();
        var clean = lower.replace(' ', '_');
        return "[" + clean + "]";
    }
}
