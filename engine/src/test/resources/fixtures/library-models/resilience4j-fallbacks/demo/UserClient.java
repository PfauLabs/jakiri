package demo;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.micrometer.core.annotation.Timed;
import java.util.List;

public class UserClient {
    @CircuitBreaker(name = "users", fallbackMethod = "fetchFallback")
    public List<String> fetchUsers() {
        return List.of("a");
    }

    List<String> fetchFallback(Exception ex) {
        return List.of();
    }

    @Retry(name = "groups", fallbackMethod = "groupsFallback")
    public List<String> fetchGroups() {
        return List.of("g");
    }

    @Timed("groups.fallback")
    List<String> groupsFallback(Exception ex) {
        return List.of();
    }

    @Timed("dead.metric")
    void deadTimedHelper() {}

    public static void main(String[] args) {
        var c = new UserClient();
        System.out.println(c.fetchUsers() + "" + c.fetchGroups());
    }
}
