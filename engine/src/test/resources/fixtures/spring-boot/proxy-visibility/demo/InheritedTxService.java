package demo;

import org.springframework.stereotype.Service;

@Service
public class InheritedTxService extends BaseTxService {
    public String save() {
        return "saved";
    }
}
