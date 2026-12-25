package demo;

import java.security.SecureRandom;
import java.util.Random;

public final class Main {
    private static final Random SECURE = new SecureRandom();

    static String resetToken() {
        return Long.toHexString(new Random().nextLong()); // bad
    }

    static void send() {
        var random = new Random();
        var digits = new StringBuilder();
        for (var i = 0; i < 6; i++) {
            digits.append(random.nextInt(10)); // bad
        }
        var verifyCode = digits.toString();
        System.out.println(verifyCode.length());
    }

    static String accessToken() {
        return Long.toHexString(SECURE.nextLong());
    }

    static int color() {
        return new Random().nextInt(256);
    }

    public static void main(String[] args) {
        send();
        System.out.println(resetToken().length() + accessToken().length() + color());
    }
}
