package demo;

import java.util.*;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

@Service
public class Main {
    static class User {
        private String password = "";

        void setPassword(String password) { this.password = password; }

        String getPassword() { return password; }
    }

    @Service
    static class Users {
        @Cacheable("roles")
        public List<String> roles() { return new ArrayList<>(List.of("user")); }

        @Cacheable("user")
        public User find(long id) { return new User(); }

        public List<String> fresh() { return new ArrayList<>(); }
    }

    private final Users users;

    Main(Users users) {
        this.users = users;
    }

    public List<String> rolesOf(boolean isAdmin) {
        var roles = users.roles();
        if (isAdmin) {
            roles.add("admin"); // bad
        }
        return roles;
    }

    public User hidden(long id) {
        var user = users.find(id);
        user.setPassword(""); // bad
        return user;
    }

    public List<String> copied() {
        var roles = new ArrayList<>(users.roles());
        roles.add("admin");
        return roles;
    }

    public List<String> notCached() {
        var roles = users.fresh();
        roles.add("admin");
        return roles;
    }

    public static void main(String[] args) {
        System.out.println(new Main(new Users()).hidden(1).getPassword());
    }
}
