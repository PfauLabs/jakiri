package demo;

import java.io.IOException;
import java.nio.file.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

public final class Main {
    @Service
    static class Invoices {
        private final JdbcTemplate jdbc = new JdbcTemplate();

        @Transactional
        public void create(String text) throws IOException {
            jdbc.update("insert into invoice values (?)", text);
            Files.writeString(Path.of("invoice.txt"), text);
        }

        @Transactional(rollbackFor = IOException.class)
        public void createOrRollBack(String text) throws IOException {
            jdbc.update("insert into invoice values (?)", text);
            Files.writeString(Path.of("invoice.txt"), text);
        }

        /** Nothing is written before the exception. */
        @Transactional
        public void fileFirst(String text) throws IOException {
            Files.writeString(Path.of("invoice.txt"), text);
            jdbc.update("insert into invoice values (?)", text);
        }
    }

    public static void main(String[] args) throws IOException {
        var invoices = new Invoices();
        invoices.create("a");
        invoices.createOrRollBack("a");
        invoices.fileFirst("a");
    }
}
// fixed:
package demo;

import java.io.IOException;
import java.nio.file.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

public final class Main {
    @Service
    static class Invoices {
        private final JdbcTemplate jdbc = new JdbcTemplate();

        @Transactional(rollbackFor = Exception.class)
        public void create(String text) throws IOException {
            jdbc.update("insert into invoice values (?)", text);
            Files.writeString(Path.of("invoice.txt"), text);
        }

        @Transactional(rollbackFor = IOException.class)
        public void createOrRollBack(String text) throws IOException {
            jdbc.update("insert into invoice values (?)", text);
            Files.writeString(Path.of("invoice.txt"), text);
        }

        /** Nothing is written before the exception. */
        @Transactional
        public void fileFirst(String text) throws IOException {
            Files.writeString(Path.of("invoice.txt"), text);
            jdbc.update("insert into invoice values (?)", text);
        }
    }

    public static void main(String[] args) throws IOException {
        var invoices = new Invoices();
        invoices.create("a");
        invoices.createOrRollBack("a");
        invoices.fileFirst("a");
    }
}
