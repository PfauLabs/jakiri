package demo;

import java.util.List;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UserController {
    private final List<Strategy> strategies;
    private final ComposedBean composed;

    public UserController(List<Strategy> strategies, ComposedBean composed) {
        this.strategies = strategies;
        this.composed = composed;
    }

    public String handle(String in) {
        composed.usedViaMcp();
        return strategies.get(0).execute(in);
    }
}
