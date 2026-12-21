package demo.web;

import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class OrderController {
    @GetMapping("/availability")
    public ResponseEntity<Map<String, EndpointAvailability>> availability() {
        var avail = new EndpointAvailability();
        avail.setStatus("up");
        return ResponseEntity.ok(Map.of("main", avail));
    }

    @PostMapping("/orders")
    public String create(@RequestBody CreatePayload payload) {
        return payload.getName() + ":" + payload.getDetail().getCode();
    }
}
