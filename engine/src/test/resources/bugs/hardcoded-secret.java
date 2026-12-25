package demo;

import java.util.*;

public final class Main {
    private static final String JWT_SECRET = "f7Kq93mZx81LpQw2"; // bad
    private static final String _PRIVATE_KEY = "b81Lq0Zt5XvN7mRd"; // bad
    private static final String PASSWORD_KEY = "user.password";
    private static final String DEFAULT_PASSWORD = "[PROTECTED]";
    private static final String SECRET_NAME = "f7Kq93mZx81LpQw2";
    private static final String VALID_PASSWORD = "^(?=.*[0-9])(?=.*[a-z]).{8,32}$";
    private static final String API_KEY = System.getenv("API_KEY");

    static final class Account {
        private String password = "";

        void setPassword(String password) {
            this.password = password;
        }

        String text() {
            return password;
        }
    }

    static Account admin() {
        var account = new Account();
        account.setPassword("123456"); // bad
        return account;
    }

    static Account of(String password) {
        var account = new Account();
        account.setPassword(password);
        return account;
    }

    static String cloudKey() {
        return "AKIAIOSFODNN7ABCDEFG"; // bad
    }

    public static void main(String[] args) {
        System.out.println(JWT_SECRET + _PRIVATE_KEY + PASSWORD_KEY + DEFAULT_PASSWORD + SECRET_NAME + VALID_PASSWORD + API_KEY + cloudKey());
        System.out.println(admin().text() + of(args[0]).text());
    }
}
