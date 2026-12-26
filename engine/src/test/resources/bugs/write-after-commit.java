package demo;

import jakarta.persistence.Entity;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.CrudRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.event.*;

@Service
public class Main {
    @Entity
    static class Mail {
        long id;
    }

    interface Mails extends CrudRepository<Mail, Long> {}

    @Service
    static class Journal {
        private final Mails mails;

        Journal(Mails mails) {
            this.mails = mails;
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void write(Mail mail) {
            mails.save(mail);
        }
    }

    record Paid(Mail mail) {}

    private final Mails mails;
    private final Journal journal;

    Main(Mails mails, Journal journal) {
        this.mails = mails;
        this.journal = journal;
    }

    @TransactionalEventListener
    public void onPaid(Paid event) {
        mails.save(event.mail()); // bad
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void before(Paid event) {
        mails.save(event.mail());
    }

    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void withItsOwn(Paid event) {
        mails.save(event.mail());
    }

    @TransactionalEventListener
    public void throughAnother(Paid event) {
        journal.write(event.mail());
    }

    @TransactionalEventListener
    public void onlyReads(Paid event) {
        System.out.println(mails.count());
    }

    /** The names say what has happened, not what they do. */
    @TransactionalEventListener
    public void created(Paid event) {
        System.out.println(mails.count());
    }

    interface Names extends CrudRepository<Mail, Long> {
        @Modifying
        @Query("update Mail m set m.id = 1")
        int rename(long id);

        @Query("select m from Mail m where m.id = :id")
        Mail createdWith(long id);
    }

    private Names names;

    @TransactionalEventListener
    public void renames(Paid event) {
        System.out.println(names.rename(1)); // bad
    }

    @TransactionalEventListener
    public void updated(Paid event) {
        System.out.println(names.createdWith(1));
    }

    /** Finds first and saves then. */
    static class Editor {
        private final Mails mails;

        Editor(Mails mails) {
            this.mails = mails;
        }

        void change(long id) {
            var mail = mails.findById(id).orElseThrow();
            mail.id = 2;
            mails.save(mail);
        }

        Mail updated(long id) {
            return mails.findById(id).orElseThrow();
        }
    }

    private Editor editor;

    @TransactionalEventListener
    public void changes(Paid event) {
        editor.change(1); // bad
    }

    @TransactionalEventListener
    public void looks(Paid event) {
        System.out.println(editor.updated(1));
    }
}
