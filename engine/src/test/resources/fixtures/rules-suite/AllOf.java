package demo;

import java.util.List;
import java.util.concurrent.CompletableFuture;

public class AllOf {
    static CompletableFuture<List<String>> combine(List<CompletableFuture<String>> futs) {
        var all = CompletableFuture.allOf(futs.toArray(new CompletableFuture[0]));
        return all.thenApply(v -> futs.stream().map(CompletableFuture::join).toList());
    }

    public static void main(String[] args) {
        combine(List.of());
    }
}
