package demo;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.security.crypto.password.PasswordEncoder;

public final class Main {
    static String hashPassword(String password, String salt) throws NoSuchAlgorithmException {
        var digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest((salt + password).getBytes(StandardCharsets.UTF_8))); // bad
    }

    static String md5Hex(String text) throws NoSuchAlgorithmException {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    static boolean isRight(String password, String stored) throws NoSuchAlgorithmException {
        return md5Hex(password).equals(stored); // bad
    }

    static String change(String newPassword) throws NoSuchAlgorithmException {
        return md5Hex(newPassword);
    }

    /** The other server wants it like this. */
    static Map<String, String> login(String password) throws NoSuchAlgorithmException {
        return Map.of("password", md5Hex(password));
    }

    /** Users with an old hash get a new one. */
    static String upgraded(String password, String stored, PasswordEncoder encoder) throws NoSuchAlgorithmException {
        return md5Hex(password).equals(stored) ? encoder.encode(password) : stored;
    }

    /** Only the name is a good one. */
    static final class ShaPasswordEncoder {
        String hash(String password) throws NoSuchAlgorithmException {
            var digest = MessageDigest.getInstance("SHA-512");
            digest.update(password.getBytes(StandardCharsets.UTF_8)); // bad
            return toHex(digest.digest());
        }

        private static String toHex(byte[] bytes) {
            return HexFormat.of().formatHex(bytes);
        }
    }

    static String fingerprint(String file) throws NoSuchAlgorithmException {
        return md5Hex(file);
    }

    /** The cookie changes with the password, but does not store it. */
    static String cookie(String user, long until, String password, String key) throws NoSuchAlgorithmException {
        var text = user + ":" + until + ":" + password + ":" + key;
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    public static void main(String[] args) throws NoSuchAlgorithmException {
        System.out.println(new ShaPasswordEncoder().hash(args[0]));
        System.out.println(upgraded(args[0], args[1], null));
        System.out.println(hashPassword(args[0], args[1]) + isRight(args[0], args[1]) + change(args[0]));
        System.out.println(login(args[0]));
        System.out.println(fingerprint(args[0]) + cookie("me", 1, args[0], args[1]));
    }
}
