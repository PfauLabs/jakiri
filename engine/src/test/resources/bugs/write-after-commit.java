package demo;

import jakarta.persistence.Entity;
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
}
