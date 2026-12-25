package demo;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;

public final class Main {
    interface Users extends CrudRepository<String, Long> {
        @Query("update User u set u.active = false where u.id = :id")
        int block(long id);
    }

    public static void main(String[] args) {
        Users users = null;
        System.out.println(users == null ? 0 : users.block(1));
    }
}
// fixed:
package demo;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;

public final class Main {
    interface Users extends CrudRepository<String, Long> {
        @Modifying
        @Query("update User u set u.active = false where u.id = :id")
        int block(long id);
    }

    public static void main(String[] args) {
        Users users = null;
        System.out.println(users == null ? 0 : users.block(1));
    }
}
