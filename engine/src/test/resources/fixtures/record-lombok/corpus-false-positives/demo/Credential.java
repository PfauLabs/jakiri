package demo;

/// `@ToString` would print the token.
public final class Credential {
    private final Long expiresIn;
    private final String refreshToken;
    private final Long refreshExpiresIn;

    public Credential(Long expiresIn, String refreshToken) {
        this.expiresIn = expiresIn;
        this.refreshToken = refreshToken;
        this.refreshExpiresIn = expiresIn * 2;
    }

    public String token() {
        return refreshToken + refreshExpiresIn;
    }

    @Override
    public String toString() {
        return "Credential[expiresIn=%s, refreshToken=<redacted>, refreshExpiresIn=%s]"
                .formatted(expiresIn, refreshExpiresIn);
    }
}
