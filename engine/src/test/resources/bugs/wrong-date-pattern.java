package demo;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.text.SimpleDateFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;

public final class Main {
    static class Event {
        @JsonFormat(pattern = "yyyy-MM-dd hh:mm:ss")
        Date start = new Date(); // bad

        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        Date end = new Date();
    }

    private static final String DAY = "yyyy-mm-dd"; // bad

    static String write(LocalDateTime time, String pattern) {
        return time.format(DateTimeFormatter.ofPattern(pattern));
    }

    public static void main(String[] args) {
        var now = LocalDateTime.now();
        System.out.println(now.format(DateTimeFormatter.ofPattern("dd/MM/yyyy - hh:mm"))); // bad
        System.out.println(now.format(DateTimeFormatter.ofPattern("hh:mm a")));
        System.out.println(now.format(DateTimeFormatter.ofPattern("mm:ss")));
        System.out.println(now.format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS")));
        System.out.println(now.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")));
        System.out.println(now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")));
        System.out.println(write(now, "YYYY-MM-dd")); // bad
        System.out.println(write(now, "HH:MM")); // bad
        System.out.println(write(now, "HH:mm:SS")); // bad
        System.out.println(write(now, "YYYY-'W'ww"));
        System.out.println(new SimpleDateFormat(DAY).format(new Event().start) + new Event().end);
        System.out.println("yyyy-mm-dd is not used as a pattern here");
    }
}
