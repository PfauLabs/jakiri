package demo;

import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    private static final String SECRET_KEY = "secret";

    @Value("${api.key}")
    private String apiKey;

    @GetMapping("/a")
    public String byKey(@RequestHeader("X-Api-Key") String key) {
        return apiKey.equals(key) ? "yes" : "no"; // bad
    }

    @PostMapping("/b")
    public String byDigest(@RequestHeader("X-Api-Key") String key) {
        return MessageDigest.isEqual(apiKey.getBytes(), key.getBytes()) ? "yes" : "no";
    }

    @PostMapping("/c")
    public String hook(@RequestHeader("X-Signature") String signature, @RequestBody String body) throws Exception {
        return sign(body).equals(signature) ? "yes" : "no"; // bad
    }

    @PostMapping("/f")
    public String hookByHand(@RequestHeader("X-Signature") String signature, @RequestBody String body)
            throws Exception {
        return signByHand(body).equals(signature) ? "yes" : "no"; // bad
    }

    private String signByHand(String body) throws Exception {
        var text = new StringBuilder();
        for (byte b : Mac.getInstance("HmacSHA256").doFinal(body.getBytes())) {
            text.append(String.format("%02x", b));
        }
        return text.toString();
    }

    private String sign(String body) throws Exception {
        return HexFormat.of().formatHex(Mac.getInstance("HmacSHA256").doFinal(body.getBytes()));
    }

    /// The request that asks for the status is signed, but the status is no signature.
    @GetMapping("/e")
    public String isPaid(@RequestParam String id, @RequestParam String expected) throws Exception {
        return fetchStatus(id).equals(expected) ? "yes" : "no";
    }

    private String fetchStatus(String id) throws Exception {
        System.out.println(sign(id));
        return System.getenv(id);
    }

    @GetMapping("/d")
    public String isConfigured(@RequestParam String name) {
        return apiKey.equals("") || SECRET_KEY.equals(name) ? "no" : "yes";
    }

    public static void main(String[] args) {
        System.out.println(new Main());
    }
}
