package demo;

public class TagFilter extends Filter {
    @Override
    public boolean matches(String input) {
        var trimmed = input.trim();
        var lower = trimmed.toLowerCase();
        var hasColon = lower.indexOf(':') > 0;
        return hasColon && lower.length() > 3;
    }

    @Override
    public String rewrite(String input) {
        var trimmed = input.trim();
        var lower = trimmed.toLowerCase();
        var clean = lower.replace(' ', '_');
        return "[" + clean + "]";
    }
}
