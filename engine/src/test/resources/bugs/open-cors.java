package demo;

import jakarta.servlet.http.*;
import java.util.List;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistration;

@RestController
public final class Main {
    static CorsConfiguration everyone() {
        var cors = new CorsConfiguration();
        cors.setAllowedOriginPatterns(List.of("*")); // bad
        cors.setAllowCredentials(true);
        return cors;
    }

    static void register(CorsRegistration cors) {
        cors.allowedOriginPatterns("*").allowCredentials(true); // bad
    }

    static CorsConfiguration whileDeveloping() {
        var cors = new CorsConfiguration();
        cors.setAllowCredentials(true);
        if (isDevMode()) {
            cors.addAllowedOriginPattern("*");
        }
        return cors;
    }

    private static boolean isDevMode() {
        return System.getenv("DEV") != null;
    }

    static CorsConfiguration known() {
        var cors = new CorsConfiguration();
        cors.setAllowedOriginPatterns(List.of("https://*.example.com"));
        cors.setAllowCredentials(true);
        return cors;
    }

    static CorsConfiguration withoutLogin() {
        var cors = new CorsConfiguration();
        cors.addAllowedOriginPattern("*");
        cors.setAllowCredentials(false);
        return cors;
    }

    static void echo(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Access-Control-Allow-Origin", request.getHeader("Origin")); // bad
        response.setHeader("Access-Control-Allow-Credentials", "true");
    }

    static void checked(HttpServletRequest request, HttpServletResponse response, List<String> known) {
        var origin = request.getHeader("Origin");
        if (known.contains(origin)) {
            response.setHeader("Access-Control-Allow-Origin", origin);
            response.setHeader("Access-Control-Allow-Credentials", "true");
        }
    }

    @CrossOrigin(originPatterns = "*", allowCredentials = "true")
    @GetMapping("/me")
    public String me() { // bad
        return "";
    }

    public static void main(String[] args) {
        System.out.println(everyone() + "" + known() + withoutLogin() + whileDeveloping() + new Main().me());
        register(new CorsRegistration());
        echo(null, null);
        checked(null, null, List.of());
    }
}
