package demo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    public static void main(String[] args) {
        var users = new Users();
        users.rename(users.count(), "a");
        users.remove(1);
    }
}
