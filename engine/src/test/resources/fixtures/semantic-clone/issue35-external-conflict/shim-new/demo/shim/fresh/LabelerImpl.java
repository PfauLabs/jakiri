package demo.shim.fresh;

import demo.core.Envelope;
import demo.core.Payload;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;

public final class LabelerImpl {
    public static String labelWithCommons(Envelope envelope, int max) {
        var current = envelope.payload();
        var clean = StringUtils.trimToEmpty(current.text());
        var bounded = Math.max(4, max);
        return StringUtils.abbreviate(clean, bounded);
    }

    private static Payload writable(Envelope envelope, Payload original) {
        Payload current = envelope.payload();
        if (current == original) {
            Payload copy = original.copy();
            envelope.replace(copy);
            current = copy;
        }
        String text = current.text();
        if (text.isBlank()) {
            envelope.replace(new Payload("-"));
        }
        return envelope.payload();
    }

    public static String shortenJdk(String text, int max) {
        var trimmed = text.trim();
        var limit = Math.max(0, max);
        var cut = trimmed.length() > limit ? trimmed.substring(0, limit) : trimmed;
        return cut + "...";
    }

    public static String logSharedDep(Logger log, String raw) {
        var trimmed = raw.trim();
        var lower = trimmed.toLowerCase();
        log.info(lower);
        return "[" + lower + "]";
    }

    public static void main(String[] args) {
        var p = new Payload("hello");
        var env = new Envelope(p);
        System.out.println(writable(env, p));
        System.out.println(labelWithCommons(env, 8));
        System.out.println(shortenJdk("hello world", 5));
        System.out.println(logSharedDep(msg -> {}, "hi"));
    }
}
