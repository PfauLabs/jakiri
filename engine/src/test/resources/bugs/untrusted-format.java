package demo;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.PrintWriter;
import java.net.URLEncoder;
import java.util.Locale;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    private final PrintWriter out = new PrintWriter(System.out);

    @GetMapping("/greet")
    public String greet(@RequestParam String name) {
        return String.format("Hello " + name + ", it is %s", "late"); // bad
    }

    @GetMapping("/locale")
    public String locale(@RequestParam String name) {
        return String.format(Locale.ROOT, name); // bad
    }

    @GetMapping("/formatted")
    public String formatted(@RequestParam String template) {
        return template.formatted("a"); // bad
    }

    @GetMapping("/helper")
    public void helper(@RequestParam String name) {
        log("unknown user " + name);
    }

    private void log(String message, Object... values) {
        out.printf(message + "%n", values); // bad
    }

    @GetMapping("/value")
    public String value(@RequestParam String name, @RequestParam int count) {
        return String.format("Hello %s", name) + String.format("%" + count + "s", name);
    }

    @GetMapping("/escaped")
    public String escaped(@RequestParam String name) {
        return String.format("Hello " + name.replace("%", "%%") + ", it is %s", "late");
    }

    @GetMapping("/escaped-elsewhere")
    public String escapedElsewhere(@RequestParam String name) {
        logPlain(name.replace("%", "%%"));
        return String.format("Hello " + escape(name) + ", it is %s", "late");
    }

    private static String escape(String text) {
        return text.replace("%", "%%");
    }

    private void logPlain(String message, Object... values) {
        out.printf(message, values);
    }

    /** Another text is changed, and `%20` is not the sign on its own. */
    @GetMapping("/other")
    public String other(@RequestParam String name, @RequestParam String path) {
        return String.format("Hello " + name + ", it is %s", path.replace("%20", " ").replace("%", "")); // bad
    }

    /** The encoder writes `%C3%A9` for an e with an accent. */
    @GetMapping("/encoded")
    public String encoded(@RequestParam String name) {
        return String.format("https://example.com/" + URLEncoder.encode(name, UTF_8) + "?at=%s", 1); // bad
    }

    /** What the server does with a message in the chat. */
    static class Chat {
        private final Texts texts = new Texts();

        void onChat(AsyncPlayerChatEvent event) {
            event.setFormat("[game] %s: " + event.getMessage()); // bad
        }

        void onTemplate(AsyncPlayerChatEvent event) {
            String text = texts.get("chat", event.getMessage());
            event.setFormat(text); // bad
        }

        void onLog(AsyncPlayerChatEvent event) {
            System.out.printf("[chat] " + event.getMessage() + " from %s", "a"); // bad
        }

        /** The format has nothing to do with the message. */
        void onColor(AsyncPlayerChatEvent event) {
            event.setMessage(event.getMessage().replace('&', '#'));
            event.setFormat("[" + event.getPlayer().getName() + "] %2$s");
            event.getPlayer().sendMessage("you said " + event.getMessage());
        }

        /** The signs of the placeholders are not on their own. */
        void onPlaceholders(AsyncPlayerChatEvent event) {
            String text = "%player%: %message%".replace("%player%", event.getPlayer().getName());
            event.setFormat(text.replace("%message%", event.getMessage())); // bad
        }

        void onHalf(AsyncPlayerChatEvent event) {
            event.setFormat(event.getPlayer().getName().replace("%", "%%") + ": " + event.getMessage()); // bad
        }

        /** The message only says which channel it is. */
        void onChannel(AsyncPlayerChatEvent event) {
            Channel channel = Channel.byText(event.getMessage());
            event.setFormat(channel.format());
        }

        void onPlain(AsyncPlayerChatEvent event) {
            event.setFormat("[game] %s: %s");
        }

        void onEscaped(AsyncPlayerChatEvent event) {
            event.setFormat("[game] %s: " + event.getMessage().replace("%", "%%"));
        }
    }

    record Channel(String format) {
        static Channel byText(String text) {
            return new Channel(text.startsWith("!") ? "%s shouts: %s" : "%s: %s");
        }
    }

    static class Texts {
        String get(String key, Object... values) {
            return key + String.join(" ", (String) values[0]);
        }
    }

    public static void main(String[] args) {
        System.out.println(new Main());
        System.out.println(new Chat());
    }
}
