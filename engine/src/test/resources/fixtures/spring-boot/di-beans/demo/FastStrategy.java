package demo;

import org.springframework.stereotype.Service;

@Service
public class FastStrategy implements Strategy {
    public FastStrategy() {}

    @Override
    public String execute(String input) {
        return input.trim();
    }

    public void deadHelper() {}
}
