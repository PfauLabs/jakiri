package demo;

import java.util.List;
import org.springframework.data.repository.CrudRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

public class Main implements Prices {
    private final JdbcTemplate jdbc;
    private final RoleRepository roles;

    Main(JdbcTemplate jdbc, RoleRepository roles) {
        this.jdbc = jdbc;
        this.roles = roles;
    }

    public void replaceTags(long note, List<String> tags) {
        jdbc.update("DELETE FROM tags WHERE note = ?", note); // bad
        for (var tag : tags) {
            jdbc.update("INSERT INTO tags (note, name) VALUES (?, ?)", note, tag);
        }
    }

    @Transactional
    public void replaceTogether(long note, String tag) {
        jdbc.update("DELETE FROM links WHERE note = ?", note);
        insertAgain(note, tag);
    }

    private void insertAgain(long note, String tag) {
        jdbc.update("delete from names where note = ?", note);
        jdbc.update("insert into names (note, name) values (?, ?)", note, tag);
    }

    /// The interface has the annotation.
    @Override
    public void replacePrices(long note) {
        jdbc.update("DELETE FROM prices WHERE note = ?", note);
        jdbc.update("INSERT INTO prices (note) VALUES (?)", note);
    }

    public void replaceRole(Role role) {
        roles.deleteByName(role.name()); // bad
        roles.save(role);
    }

    public void either(boolean isGone, long note) {
        if (isGone) {
            jdbc.update("DELETE FROM notes WHERE id = ?", note);
        } else {
            jdbc.update("INSERT INTO notes (id) VALUES (?)", note);
        }
    }

    public void replaceAll(List<Role> old, Role fresh) {
        for (var role : old) {
            roles.deleteByName(role.name()); // bad
        }
        roles.save(fresh);
    }

    public void byHand(long note) {
        new TransactionTemplate().executeWithoutResult(s -> {
            jdbc.update("DELETE FROM hands WHERE id = ?", note);
            jdbc.update("INSERT INTO hands (id) VALUES (?)", note);
        });
    }

    @Transactional
    public void forEach(List<Long> notes) {
        notes.forEach(n -> {
            jdbc.update("DELETE FROM each WHERE id = ?", n);
            jdbc.update("INSERT INTO each (id) VALUES (?)", n);
        });
    }

    public void sync(List<Role> all) {
        for (var role : all) {
            if (role.name().isEmpty()) {
                roles.deleteByName(role.name());
            } else {
                roles.save(role);
            }
        }
    }

    public void move(long note) {
        jdbc.update("DELETE FROM drafts WHERE id = ?", note);
        jdbc.update("INSERT INTO notes (id) VALUES (?)", note);
    }

    public void refreshCache(long note) {
        jdbc.update("DELETE FROM note_cache WHERE id = ?", note);
        jdbc.update("INSERT INTO note_cache (id) VALUES (?)", note);
    }

    public static void main(String[] args) {
        var main = new Main(new JdbcTemplate(), null);
        main.replaceTags(1, List.of(args));
        main.replaceTogether(1, "a");
        main.replacePrices(1);
        main.replaceRole(new Role("a"));
        main.either(true, 1);
        main.move(1);
        main.byHand(1);
        main.replaceAll(List.of(), new Role("b"));
        main.forEach(List.of(1L));
        main.sync(List.of());
        main.refreshCache(1);
    }
}

interface Prices {
    @Transactional
    void replacePrices(long note);
}

record Role(String name) {}

interface RoleRepository extends CrudRepository<Role, Long> {
    void deleteByName(String name);
}
