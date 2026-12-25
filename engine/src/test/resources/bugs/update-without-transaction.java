package demo;

import jakarta.persistence.Entity;
import org.springframework.data.jpa.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
public class Main {
    @Entity
    static class Token {}

    interface Tokens extends JpaRepository<Token, Long> {
        void deleteByUser(long user);

        @Modifying
        @Query("update Token t set t.active = false")
        void blockAll();

        @Transactional
        void deleteByName(String name);

        long countByUser(long user);
    }

    @Service
    static class Sessions {
        private final Tokens tokens;

        Sessions(Tokens tokens) {
            this.tokens = tokens;
        }

        void end(long user) {
            tokens.deleteByUser(user); // bad
        }

        @Transactional
        public void endSafely(long user) {
            tokens.deleteByUser(user);
        }
    }

    private final Tokens tokens;
    private final Sessions sessions;

    Main(Tokens tokens, Sessions sessions) {
        this.tokens = tokens;
        this.sessions = sessions;
    }

    @PostMapping("/logout")
    public void logout(@RequestParam long user) {
        sessions.end(user);
    }

    @PostMapping("/block")
    public void block() {
        tokens.blockAll(); // bad
    }

    @PostMapping("/fine")
    public void fine(@RequestParam long user) {
        sessions.endSafely(user);
        tokens.deleteByName("a");
        System.out.println(tokens.countByUser(user));
    }
}
