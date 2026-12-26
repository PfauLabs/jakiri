package demo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    record Answer<T>(T data) {}

    static class Account {
        private String name;
        private String password; // bad

        public String getName() {
            return name;
        }

        public String getPassword() {
            return password;
        }
    }

    static class Hidden {
        @JsonIgnore
        private String password;

        public String getPassword() {
            return password;
        }
    }

    static class Cleared {
        private String password;

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    /** Comes in, and does not go out. */
    record Login(String name, String password) {}

    @GetMapping("/accounts")
    public Answer<List<Account>> accounts() {
        return new Answer<>(List.of(new Account()));
    }

    @GetMapping("/hidden")
    public Hidden hidden() {
        return new Hidden();
    }

    @GetMapping("/cleared")
    public Cleared cleared() {
        var result = new Cleared();
        result.setPassword(null);
        return result;
    }

    record UserCredentials(String name, String password) {} // bad

    @GetMapping("/credentials")
    public UserCredentials credentials() {
        return new UserCredentials("a", "b");
    }

    /// Shows the new password once.
    record PasswordReset(String name, String password) {}

    @PostMapping("/reset")
    public PasswordReset reset() {
        return new PasswordReset("a", "b");
    }

    /** Each of them shows a new secret once. */
    record ApiTokenCreated(long id, String secret) {}

    record ApiTokenWithSecret(long id, String secret) {}

    record NewClientSecretResponse(long id, String secret) {}

    record RotatedClientSecret(long id, String secret) {}

    record ConfigWithDatabaseSecret(long id, String secret) {} // bad

    @PostMapping("/clients/rotate")
    public RotatedClientSecret rotateClient() {
        return new RotatedClientSecret(1, "a");
    }

    @GetMapping("/config")
    public ConfigWithDatabaseSecret config() {
        return new ConfigWithDatabaseSecret(1, "a");
    }

    /** The secret has been there before. */
    record WebhookCreated(long id, String secret) {} // bad

    @PostMapping("/tokens")
    public ApiTokenCreated createToken() {
        return new ApiTokenCreated(1, "a");
    }

    @PostMapping("/tokens/rotate")
    public ApiTokenWithSecret rotate() {
        return new ApiTokenWithSecret(1, "a");
    }

    @PostMapping("/clients")
    public NewClientSecretResponse client() {
        return new NewClientSecretResponse(1, "a");
    }

    @PostMapping("/hooks")
    public WebhookCreated hook() {
        return new WebhookCreated(1, "a");
    }

    @PostMapping("/login")
    public String login(@RequestBody Login login) {
        return login.name() + login.password().length();
    }

    public static void main(String[] args) {
        System.out.println(new Main());
    }
}
