package demo;

import java.io.PrintWriter;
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

        void onPlain(AsyncPlayerChatEvent event) {
            event.setFormat("[game] %s: %s");
        }

        void onEscaped(AsyncPlayerChatEvent event) {
            event.setFormat("[game] %s: " + event.getMessage().replace("%", "%%"));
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
