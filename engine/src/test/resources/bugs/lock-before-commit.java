package demo;

import java.util.concurrent.locks.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class Main {
    private final JdbcTemplate jdbc = new JdbcTemplate();
    private final ReentrantLock lock = new ReentrantLock();
    private final Lock reading = new ReentrantReadWriteLock().readLock();
    private final Numbers numbers;

    Main(Numbers numbers) {
        this.numbers = numbers;
    }

    @Transactional
    public synchronized void take(long id) { // bad
        var left = jdbc.queryForObject("select stock from item where id = ?", Integer.class, id);
        jdbc.update("update item set stock = ? where id = ?", left - 1, id);
    }

    @Transactional
    public void takeLocked(long id) {
        lock.lock();
        try {
            jdbc.update("update item set stock = stock - 1 where id = ?", id);
        } finally {
            lock.unlock(); // bad
        }
    }

    @Transactional
    public void order(long id) {
        System.out.println(numbers.next());
    }

    /** The lock is around the whole transaction. */
    public void takeSafely(long id) {
        lock.lock();
        try {
            numbers.save(id);
        } finally {
            lock.unlock();
        }
    }

    /** Others may read the same thing meanwhile. */
    @Transactional
    public void importAll(long id) {
        reading.lock();
        try {
            jdbc.update("insert into item values (?)", id);
        } finally {
            reading.unlock();
        }
    }

    /** Protects something in memory. */
    @Transactional
    public void takeCounted(long id) {
        lock.lock();
        try {
            System.out.println(id);
        } finally {
            lock.unlock();
        }
        jdbc.update("delete from item where id = ?", id);
    }

    @Service
    static class Numbers {
        private final JdbcTemplate jdbc = new JdbcTemplate();

        /** Runs in the transaction of `order`. */
        public long next() {
            synchronized (this) { // bad
                jdbc.update("update numbers set last = last + 1");
                return jdbc.queryForObject("select last from numbers", Long.class);
            }
        }

        @Transactional
        public void save(long id) {
            jdbc.update("update item set stock = stock - 1 where id = ?", id);
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void saveAlone(long id) {
            jdbc.update("update item set stock = stock - 1 where id = ?", id);
        }
    }

    /** Commits before the lock is given back. */
    @Transactional
    public void takeAlone(long id) {
        lock.lock();
        try {
            numbers.saveAlone(id);
        } finally {
            lock.unlock();
        }
    }
}
