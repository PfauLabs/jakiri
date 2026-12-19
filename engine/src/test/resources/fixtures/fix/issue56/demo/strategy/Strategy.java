package demo.strategy;

import demo.dto.Change;
import demo.dto.Diff;
import java.util.HashSet;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class Strategy {
    private final Resolver resolver;

    public String name() {
        return "strategy:" + resolver.getClass().getSimpleName();
    }

    public Diff compute(Change change) {
        return new Diff(new HashSet<>(resolver.resolve(change.roleId())));
    }
}
