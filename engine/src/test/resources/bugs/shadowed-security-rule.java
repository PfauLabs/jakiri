package demo;

import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.HttpSecurity;

public final class Main {
    private static final String[] OPEN = {"/login", "/assets/**"};

    static void rules(HttpSecurity http) {
        http.authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/**").permitAll()
                .requestMatchers("/api/admin/**").hasRole("ADMIN") // bad
                .requestMatchers(HttpMethod.POST, "/api/**").authenticated()
                .anyRequest().authenticated());
    }

    static void constants(HttpSecurity http) {
        http.authorizeHttpRequests(auth -> {
            auth.requestMatchers(OPEN).permitAll();
            auth.requestMatchers("/assets/private/*").hasRole("ADMIN"); // bad
        });
    }

    static void inOrder(HttpSecurity http) {
        http.authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                .requestMatchers("/api/**").permitAll()
                .requestMatchers("/api/open").permitAll()
                .anyRequest().authenticated());
    }

    static void otherVerb(HttpSecurity http) {
        http.authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/posts/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/posts/**").authenticated()
                .requestMatchers("/posts/drafts").hasRole("AUTHOR"));
    }

    static void otherLength(HttpSecurity http) {
        http.authorizeHttpRequests(auth -> auth
                .requestMatchers("/users/*").permitAll()
                .requestMatchers("/users/*/keys").authenticated());
    }

    public static void main(String[] args) {
        rules(new HttpSecurity());
        constants(new HttpSecurity());
        inOrder(new HttpSecurity());
        otherVerb(new HttpSecurity());
        otherLength(new HttpSecurity());
    }
}
