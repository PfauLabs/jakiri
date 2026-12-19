package demo;

import javax.inject.Inject;
import org.springframework.stereotype.Service;

@Service
class SpringScannedBean {
    void handle() {}
}

class UnreferencedDaggerBean {
    @Inject
    UnreferencedDaggerBean() {}
}
