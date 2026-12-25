package demo;

import java.sql.*;
import java.util.*;
import java.util.stream.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    enum Order { NAME, AGE }

    record Search(String name, String order) {}

    private static final Set<String> COLUMNS = Set.of("name", "age");

    private final JdbcTemplate jdbc = new JdbcTemplate();

    @GetMapping("/direct")
    public int direct(@RequestParam String name) {
        return jdbc.update("delete from users where name = '" + name + "'"); // bad
    }

    @PostMapping("/search")
    public Integer search(@RequestBody Search search) {
        return count(search.name(), search.order());
    }

    private Integer count(String name, String order) {
        var sql = new StringBuilder("select count(*) from users where name = ? order by ");
        sql.append(order.trim());
        return jdbc.queryForObject(sql.toString(), Integer.class, name); // bad
    }

    @GetMapping("/parameter")
    public int parameter(@RequestParam String name) {
        return jdbc.update("delete from users where name = ?", name);
    }

    @GetMapping("/checked")
    public int checked(@RequestParam String column) {
        if (!COLUMNS.contains(column)) {
            throw new IllegalArgumentException(column);
        }
        return jdbc.update("update users set " + column + " = null");
    }

    @GetMapping("/checked-elsewhere")
    public int checkedElsewhere(@RequestParam String column) {
        check(column);
        return jdbc.update("update users set " + column + " = null");
    }

    private static void check(String column) {
        if (!column.matches("[a-z]+")) {
            throw new IllegalArgumentException(column);
        }
    }

    @GetMapping("/parsed")
    public int parsed(@RequestParam String order, @RequestParam int limit) {
        return jdbc.update("delete from users order by " + Order.valueOf(order) + " limit " + limit);
    }

    @PostMapping("/marks")
    public int marks(@RequestBody List<String> names) {
        var marks = names.stream().map(n -> "?").collect(Collectors.joining(","));
        return jdbc.update("delete from users where name in (" + marks + ")", names.toArray());
    }

    static int notFromOutside(Connection connection, String table) throws SQLException {
        try (var statement = connection.createStatement()) {
            return statement.executeUpdate("delete from " + table);
        }
    }

    public static void main(String[] args) throws SQLException {
        System.out.println(new Main());
        notFromOutside(DriverManager.getConnection("jdbc:x"), "users");
    }
}
