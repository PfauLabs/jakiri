package demo;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DiService {
    private final Repo repo;
    private final UnusedRepo unusedRepo;

    public String run() {
        return repo.fetch();
    }
}
