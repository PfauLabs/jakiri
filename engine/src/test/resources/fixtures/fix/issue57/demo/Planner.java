package demo;

import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class Planner {
    private final Repo repo;
    private final UnusedRepo unusedRepo;

    public String run() {
        return repo.fetch();
    }
}
