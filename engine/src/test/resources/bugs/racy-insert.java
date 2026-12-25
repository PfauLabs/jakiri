package demo;

import jakarta.persistence.*;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.repository.CrudRepository;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    private final Tags tags;
    private final Accounts accounts;
    private final Favorites favorites;
    private final Seats seats;

    Main(Tags tags, Accounts accounts, Favorites favorites, Seats seats) {
        this.tags = tags;
        this.accounts = accounts;
        this.favorites = favorites;
        this.seats = seats;
    }

    @PostMapping("/tags")
    public void add(@RequestParam String name) {
        if (tags.existsByName(name)) { // bad
            throw new IllegalStateException();
        }
        tags.save(new Tag(name));
    }

    @PostMapping("/tags/get")
    public Tag getOrAdd(@RequestParam String name) {
        return tags.findByName(name).orElseGet(() -> tags.save(new Tag(name))); // bad
    }

    @PostMapping("/tags/alone")
    public synchronized void addAlone(@RequestParam String name) {
        if (!tags.existsByName(name)) {
            tags.save(new Tag(name));
        }
    }

    @PostMapping("/tags/change")
    public void change(@RequestParam String name) {
        var tag = tags.findByName(name).orElseThrow();
        tag.name = name;
        tags.save(tag);
    }

    @PostMapping("/accounts")
    public void register(@RequestParam String mail) {
        if (accounts.existsByMailIgnoreCase(mail)) {
            throw new IllegalStateException();
        }
        accounts.save(new Account(mail));
    }

    @PostMapping("/seats")
    public void book(@RequestParam int row, @RequestParam int number) {
        if (!seats.existsByRowAndNumber(row, number)) {
            seats.save(new Seat(row, number));
        }
    }

    @PostMapping("/tags/use")
    public void use(@RequestParam String name) {
        var tag = tags.findByName(name);
        if (tag.isPresent()) {
            tag.get().name = name + "!";
            tags.save(tag.get());
        }
    }

    @PostMapping("/tags/rename")
    public void rename(@RequestParam Long id, @RequestParam String name) {
        if (tags.existsByName(name)) {
            throw new IllegalStateException();
        }
        var tag = tags.findById(id).orElseThrow();
        tag.name = name;
        tags.save(tag);
    }

    @PostMapping("/tags/few")
    public void addOneOfFew(@RequestParam String name) {
        if (tags.countByName(name) > 100) {
            throw new IllegalStateException();
        }
        tags.save(new Tag(name));
    }

    @PostMapping("/tags/count")
    public void addCounted(@RequestParam String name) {
        if (tags.countByName(name) > 0) { // bad
            throw new IllegalStateException();
        }
        tags.save(new Tag(name));
    }

    @PostMapping("/tags/reused")
    public Tag reused(@RequestParam String name) {
        Tag tag = tags.findByName(name).orElse(null); // bad
        if (tag == null) {
            tag = new Tag(name);
            tags.save(tag);
        }
        return tag;
    }

    @PostMapping("/tags/odd")
    public void addOddly(@RequestParam String name, @RequestParam int way) {
        switch (way) {
            case 0 -> {
                if (Objects.isNull(tags.findByName(name).orElse(null))) { // bad
                    tags.save(new Tag(name));
                }
            }
            case 1 -> {
                if (1 > tags.countByName(name)) { // bad
                    tags.save(new Tag(name));
                }
            }
            default -> {
                if (tags.existsByName(name) == false) { // bad
                    tags.save(new Tag(name));
                }
            }
        }
    }

    @PostMapping("/tags/first")
    public Tag first() {
        return tags.findFirstByOrderByName().orElseGet(() -> tags.save(new Tag("a")));
    }

    @PostMapping("/seats/row")
    public void open(@RequestParam int row) {
        if (!seats.existsByRow(row)) {
            seats.save(new Seat(row, 1));
        }
    }

    @PostMapping("/favorites")
    public void like(@RequestParam String name) {
        if (favorites.findByName(name) == null) { // bad
            favorites.save(new Favorite(name));
        }
    }

    public static void main(String[] args) {
        System.out.println(new Main(null, null, null, null));
    }
}

@Entity
@Table(name = "all_tags")
class Tag {
    @Id Long id;
    String name;
    Tag(String name) { this.name = name; }
}

interface Tags extends CrudRepository<Tag, Long> {
    boolean existsByName(String name);
    Optional<Tag> findByName(String name);
    Optional<Tag> findFirstByOrderByName();
    long countByName(String name);
}

@Entity
class Account {
    @Id Long id;
    @Column(name = "e_mail") String mail;
    Account(String mail) { this.mail = mail; }
}

interface Accounts extends CrudRepository<Account, Long> {
    boolean existsByMailIgnoreCase(String mail);
}

@Entity
class Seat {
    @Id Long id;
    int row;
    int number;
    Seat(int row, int number) { this.row = row; this.number = number; }
}

interface Seats extends CrudRepository<Seat, Long> {
    boolean existsByRow(int row);
    boolean existsByRowAndNumber(int row, int number);
}

@Document
class Favorite {
    @Indexed String name;
    Favorite(String name) { this.name = name; }
}

interface Favorites extends CrudRepository<Favorite, Long> {
    Favorite findByName(String name);
}
// file: db/migration/V1__tables.sql
-- unique (name) is only in this comment
CREATE TABLE IF NOT EXISTS "all_tags" (
    id bigint primary key,
    name varchar(20) not null
);
create table public.account (id bigint primary key, e_mail text not null);
create unique index account_mail on public.account (lower(e_mail));
create table seat (
    id bigint primary key,
    row int,
    number int,
    constraint one_seat unique (number, row)
);
