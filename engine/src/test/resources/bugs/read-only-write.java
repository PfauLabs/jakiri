package demo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

public final class Main {
    @Service
    @Transactional(readOnly = true)
    static class Users {
        private final JdbcTemplate jdbc = new JdbcTemplate();

        public Integer count() {
            return jdbc.queryForObject("select count(*) from users", Integer.class);
        }

        public void rename(long id, String name) {
            jdbc.update("update users set name = ? where id = ?", name, id); // bad
        }

        @Transactional
        public void remove(long id) {
            jdbc.update("delete from users where id = ?", id);
        }
    }

    /** A call on `this` does not start a transaction of its own. */
    @Service
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    static class Reports {
        private final JdbcTemplate jdbc = new JdbcTemplate();

        public void refresh() {
            store(); // bad
        }

        private void store() {
            jdbc.update("update reports set fresh = true");
        }
    }

    /** Many methods lead to the change, which is one thing to correct. */
    @Service
    static class Settings {
        private final JdbcTemplate jdbc = new JdbcTemplate();

        String user(String name) {
            jdbc.update("insert into settings values (?)", name); // bad
            return name;
        }
    }

    @Service
    @Transactional(readOnly = true)
    static class Pages {
        private final Settings settings;

        Pages(Settings settings) {
            this.settings = settings;
        }

        public String first() {
            return settings.user("a");
        }

        public String second() {
            return settings.user("b");
        }

        public String third() {
            return settings.user("c");
        }

        public String fourth() {
            return settings.user("d");
        }
    }

    public static void main(String[] args) {
        var users = new Users();
        users.rename(users.count(), "a");
        users.remove(1);
        new Reports().refresh();
        var pages = new Pages(new Settings());
        System.out.println(pages.first() + pages.second() + pages.third() + pages.fourth());
    }
}
