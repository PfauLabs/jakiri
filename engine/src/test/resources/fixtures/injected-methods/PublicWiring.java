package demo;

import java.util.function.Supplier;

public final class PublicWiring {
    private final Supplier<String> host;
    private final Supplier<String> user;

    public PublicWiring(Supplier<String> host, Supplier<String> user) {
        this.host = host;
        this.user = user;
    }

    public static void main(String[] args) {
        var config = new Config();
        System.out.println(new PublicWiring(config::host, config::user));
        System.out.println(new Internal(config::host, config::user));
    }

    @Override
    public String toString() {
        return user.get() + "@" + host.get();
    }

    static final class Internal {
        private final Supplier<String> host;
        private final Supplier<String> user;

        Internal(Supplier<String> host, Supplier<String> user) {
            this.host = host;
            this.user = user;
        }

        @Override
        public String toString() {
            return host.get() + user.get();
        }
    }

    static final class Config {
        String host() {
            return System.getenv("HOST");
        }

        String user() {
            return System.getenv("USER");
        }
    }
}
