package demo;

import java.util.Random;

public final class Main {
    static String resetToken() {
        var random = new Random();
        return Long.toHexString(random.nextLong());
    }

    public static void main(String[] args) throws Exception {
        System.out.println(resetToken().length());
    }
}
// fixed:
package demo;

import java.security.SecureRandom;

public final class Main {
    static String resetToken() {
        var random = new SecureRandom();
        return Long.toHexString(random.nextLong());
    }

    public static void main(String[] args) throws Exception {
        System.out.println(resetToken().length());
    }
}
