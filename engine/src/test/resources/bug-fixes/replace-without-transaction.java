package demo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

public final class Main {
    @Service
    static class Tags {
        private final JdbcTemplate jdbc;

        Tags(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        public void replace(long note, String tag) {
            jdbc.update("DELETE FROM tags WHERE note = ?", note);
            jdbc.update("INSERT INTO tags (note, name) VALUES (?, ?)", note, tag);
        }
    }

    public static void main(String[] args) {
        new Tags(new JdbcTemplate()).replace(1, args[0]);
    }
}
// fixed:
package demo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

public final class Main {
    @Service
    static class Tags {
        private final JdbcTemplate jdbc;

        Tags(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Transactional
        public void replace(long note, String tag) {
            jdbc.update("DELETE FROM tags WHERE note = ?", note);
            jdbc.update("INSERT INTO tags (note, name) VALUES (?, ?)", note, tag);
        }
    }

    public static void main(String[] args) {
        new Tags(new JdbcTemplate()).replace(1, args[0]);
    }
}
