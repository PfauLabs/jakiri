package demo;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import java.time.Instant;
import java.util.Map;

public final class Main {
    static String forever(String user) {
        return JWT.create().withSubject(user).sign("HS256"); // bad
    }

    static String withPayload(Map<String, ?> payload) {
        return JWT.create().withPayload(payload).sign("HS256");
    }

    public static void main(String[] args) {
        System.out.println(forever(args[0]));
        System.out.println(withPayload(Map.of()) + Short.make(args[0]) + Helped.make(args[0]) + Checked.make(args[0]));
    }
}

final class Short {
    static String make(String user) {
        return JWT.create().withSubject(user).withExpiresAt(Instant.now().plusSeconds(60)).sign("HS256");
    }
}

final class Ends {
    static JWTCreator.Builder end(JWTCreator.Builder token) {
        return token.withExpiresAt(Instant.now().plusSeconds(60));
    }
}

final class Helped {
    static String make(String user) {
        return Ends.end(JWT.create().withSubject(user)).sign("HS256");
    }
}

final class Checked {
    static String make(String user) {
        return JWT.create().withSubject(Users.load(user)).sign("HS256"); // bad
    }
}

final class Users {
    static String load(String user) {
        if (isPasswordExpired(user)) {
            throw new IllegalStateException();
        }
        return user;
    }

    private static boolean isPasswordExpired(String user) {
        return user.isEmpty();
    }
}
