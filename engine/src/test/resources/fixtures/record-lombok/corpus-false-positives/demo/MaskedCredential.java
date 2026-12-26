package demo;

/// Says whether there is a token, but not which one.
public final class MaskedCredential {
    private final Long expiresIn;
    private final String token;
    private final transient String key;

    public MaskedCredential(Long expiresIn, String token) {
        this.expiresIn = expiresIn;
        this.token = token;
        this.key = token + expiresIn;
    }

    public String key() {
        return key;
    }

    @Override
    public String toString() {
        return "MaskedCredential[expiresIn=" + expiresIn + ", token=" + (token == null ? "null" : "***") + ", key=" + key + "]";
    }
}
