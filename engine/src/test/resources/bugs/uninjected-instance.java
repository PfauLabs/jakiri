package demo;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;

public final class Main {
    @Service
    static class Mailer {
        void send(String text) {
            System.out.println(text);
        }
    }

    static class Report {
        @Autowired
        private Mailer mailer;

        void run() {
            mailer.send("done");
        }
    }

    static class Settings {
        /** Spring fills the fields of what a bean method returns. */
        @Bean
        Report report() {
            return new Report();
        }
    }

    static void now() {
        new Report().run(); // bad
    }

    public static void main(String[] args) {
        now();
        new Settings().report().run();
    }
}
