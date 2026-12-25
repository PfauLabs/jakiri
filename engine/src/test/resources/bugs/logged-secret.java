package demo;

import org.slf4j.*;

public final class Main {
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    record Login(String name, String password) {}

    static void login(Login login, String apiKey, boolean hasPassword) {
        LOG.info("login {} {}", login.name(), login.password()); // bad
        LOG.info("key " + apiKey); // bad
        LOG.info("login {} {}", login.name(), hasPassword);
        LOG.info("password of {} characters", login.password().length());
    }

    public static void main(String[] args) {
        login(new Login("a", "b"), "c", true);
    }
}
