package demo;

import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.CrudRepository;

public final class Main {
    record User(long id) {}

    interface Users extends CrudRepository<User, Long> {
        @Query("update User u set u.active = false where u.id = :id")
        int block(long id); // bad

        @Query(value = " DELETE from users where id = :id", nativeQuery = true)
        void drop(long id); // bad

        @Modifying
        @Query("delete from User u where u.id = :id")
        void remove(long id);

        @Query("select u from User u where u.id = :id")
        User load(long id);

        @Query(value = "update users set seen = now() returning id", nativeQuery = true)
        long touch();
    }

    static void run(Users users) {
        users.block(1);
        users.drop(1);
        users.remove(1);
        System.out.println(users.load(1) + " " + users.touch());
    }

    public static void main(String[] args) {
        run(null);
    }
}
