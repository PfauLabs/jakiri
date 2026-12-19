package demo;

import org.springframework.stereotype.Service;

@Service("guard")
public class GuardService {
    public boolean canEdit(long id) {
        return id > 0;
    }

    public void deadGuardMethod() {}
}
