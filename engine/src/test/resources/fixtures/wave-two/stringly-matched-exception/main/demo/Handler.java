package demo;

public class Handler {
    static String handle(SessionClient client, String user) {
        try {
            client.open(user);
            return "ok";
        } catch (IllegalStateException e) {
            var msg = e.getMessage();
            if (msg != null && msg.contains("rate limited")) {
                return "retry";
            }
            throw e;
        }
    }

    public static void main(String[] args) {
        handle(new SessionClient(), "alice");
    }
}
