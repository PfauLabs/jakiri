package demo;

public abstract class Filter {
    public abstract boolean matches(String input);

    public String rewrite(String input) {
        throw new UnsupportedOperationException("not supported");
    }
}
