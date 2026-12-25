package demo;

import java.util.Locale;
import org.springframework.context.MessageSource;

public final class Main {
    private final MessageSource messages;

    Main(MessageSource messages) {
        this.messages = messages;
    }

    private String translate(String key) {
        return messages.getMessage(key, null, Locale.ENGLISH);
    }

    private String translateOr(String key, String otherwise) {
        try {
            return messages.getMessage(key, null, Locale.ENGLISH);
        } catch (IllegalStateException e) {
            return otherwise;
        }
    }

    String greet(String name) {
        return translate("hello") + translate("hallo") // bad
                + translate("name." + name)
                + translateOr("unknown", "?")
                + messages.getMessage("gone", null, "gone", Locale.ENGLISH)
                + messages.getMessage("by.author", null, Locale.ENGLISH); // bad
    }

    static String run(MessageSource messages, String name) {
        return new Main(messages).greet(name);
    }

    public static void main(String[] args) {
        System.out.println(run(null, args[0]));
    }
}
// file: messages.properties
hello=Hello
// file: application.properties
by.author=a setting is no message
