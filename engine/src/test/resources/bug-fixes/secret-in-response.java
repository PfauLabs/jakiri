package demo;

import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    static class Account {
        private String name;

        private String password;

        public String getName() {
            return name;
        }

        public String getPassword() {
            return password;
        }
    }

    @GetMapping("/accounts")
    public List<Account> accounts() {
        return List.of(new Account());
    }

    public static void main(String[] args) {
        System.out.println(new Main());
    }
}
// fixed:
package demo;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    static class Account {
        private String name;

        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        private String password;

        public String getName() {
            return name;
        }

        public String getPassword() {
            return password;
        }
    }

    @GetMapping("/accounts")
    public List<Account> accounts() {
        return List.of(new Account());
    }

    public static void main(String[] args) {
        System.out.println(new Main());
    }
}
