package demo;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public final class Main {
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("hh:mm:ss");

    public static void main(String[] args) {
        System.out.println(LocalTime.now().format(FORMAT));
    }
}
// fixed:
package demo;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public final class Main {
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");

    public static void main(String[] args) {
        System.out.println(LocalTime.now().format(FORMAT));
    }
}
