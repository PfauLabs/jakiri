package demo;

/// Leaves out the transient key, which `@ToString` would print.
public final class KeyHolder {
    private final Long expiresIn;
    private final transient String key;

    public KeyHolder(Long expiresIn) {
        this.expiresIn = expiresIn;
        this.key = "k" + expiresIn;
    }

    public String key() {
        return key;
    }

    @Override
    public String toString() {
        return "KeyHolder[expiresIn=" + expiresIn + "]";
    }
}
