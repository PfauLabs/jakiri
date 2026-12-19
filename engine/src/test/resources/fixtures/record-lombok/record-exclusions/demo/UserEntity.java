package demo;

import jakarta.persistence.Entity;

@Entity
public class UserEntity {
    private final long id;

    public UserEntity(long id) {
        this.id = id;
    }

    public long getId() {
        return id;
    }
}
