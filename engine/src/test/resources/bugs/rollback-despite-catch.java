package demo;

import jakarta.persistence.Entity;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class Main {
    @Entity
    static class Tag {
        String name = "";
    }

    interface Tags extends JpaRepository<Tag, Long> {
        Tag findByName(String name);
    }

    static class Unknown extends RuntimeException {}

    @Service
    static class Lookup {
        private final Tags tags;

        Lookup(Tags tags) {
            this.tags = tags;
        }

        @Transactional(readOnly = true)
        public Tag find(String name) {
            var tag = tags.findByName(name);
            if (tag == null) {
                throw new Unknown();
            }
            return tag;
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public Tag findAlone(String name) {
            throw new Unknown();
        }

        public Tag findPlainly(String name) {
            throw new Unknown();
        }
    }

    private final Tags tags;
    private final Lookup lookup;

    Main(Tags tags, Lookup lookup) {
        this.tags = tags;
        this.lookup = lookup;
    }

    @Transactional
    public Tag findOrMake(String name) {
        try {
            return lookup.find(name); // bad
        } catch (Unknown e) {
            return tags.save(new Tag());
        }
    }

    @Transactional
    public void saveOnce(Tag tag) {
        try {
            tags.save(tag); // bad
        } catch (DataIntegrityViolationException e) {
            System.out.println("there already");
        }
    }

    @Transactional
    public Tag alone(String name) {
        try {
            return lookup.findAlone(name);
        } catch (Unknown e) {
            return tags.save(new Tag());
        }
    }

    @Transactional
    public Tag plainly(String name) {
        try {
            return lookup.findPlainly(name);
        } catch (Unknown e) {
            return tags.save(new Tag());
        }
    }

    @Transactional
    public Tag translated(String name) {
        try {
            return lookup.find(name);
        } catch (Unknown e) {
            throw new IllegalArgumentException(name, e);
        }
    }

    /** There is no transaction that could fail. */
    public Tag outside(String name) {
        try {
            return lookup.find(name);
        } catch (Unknown e) {
            return new Tag();
        }
    }
}
