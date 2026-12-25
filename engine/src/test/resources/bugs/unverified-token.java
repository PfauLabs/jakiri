package demo;

import com.auth0.jwt.*;
import jakarta.servlet.http.HttpServletRequest;

public final class Main {
    private final JWTVerifier verifier;

    Main(JWTVerifier verifier) {
        this.verifier = verifier;
    }

    String user(HttpServletRequest request) {
        return JWT.decode(request.getHeader("Authorization")).getSubject(); // bad
    }

    String checked(HttpServletRequest request) {
        var token = request.getHeader("Authorization");
        System.out.println(JWT.decode(token).getSubject());
        return verifier.verify(token).getSubject();
    }

    static String own(String token) {
        return JWT.decode(token).getSubject();
    }

    public static void main(String[] args) {
        var main = new Main(null);
        System.out.println(main.user(null) + main.checked(null) + own(args[0]));
    }
}
