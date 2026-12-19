package demo;

import jakarta.persistence.EntityManager;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.reactive.ReactiveCrudRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

interface UserJpaRepo extends JpaRepository<String, Long> {
    String findByEmail(String email);
}

interface UserReactiveRepo extends ReactiveCrudRepository<String, Long> {
    Mono<String> findByEmail(String email);
}

public class ReactiveService {
    private final UserJpaRepo jpaRepo;
    private final UserReactiveRepo reactiveRepo;
    private final JdbcClient jdbcClient;
    private final EntityManager em;
    private final RestClient restClient;

    public ReactiveService(
            UserJpaRepo jpaRepo,
            UserReactiveRepo reactiveRepo,
            JdbcClient jdbcClient,
            EntityManager em,
            RestClient restClient) {
        this.jpaRepo = jpaRepo;
        this.reactiveRepo = reactiveRepo;
        this.jdbcClient = jdbcClient;
        this.em = em;
        this.restClient = restClient;
    }

    public Mono<String> badJpa() {
        return Mono.fromSupplier(() -> jpaRepo.findByEmail("a@b.com"));
    }

    public Mono<List<String>> badJdbcClient() {
        return Mono.fromSupplier(() -> jdbcClient.sql("select 1").query(String.class).list());
    }

    public Mono<String> badEntityManager() {
        return Mono.fromSupplier(() -> em.find(String.class, 1L));
    }

    public Mono<String> badRestClientExchange() {
        return Mono.fromSupplier(() -> restClient.get().uri("/x").exchange(r -> "ok"));
    }

    public Mono<String> goodReactive() {
        return reactiveRepo.findByEmail("a@b.com");
    }

    public Mono<String> goodOffloadedJpa() {
        return Mono.fromSupplier(() -> jpaRepo.findById(1L))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<Object> goodQueryBuilderOnly() {
        return Mono.fromSupplier(() -> em.createQuery("select 1"));
    }
}
