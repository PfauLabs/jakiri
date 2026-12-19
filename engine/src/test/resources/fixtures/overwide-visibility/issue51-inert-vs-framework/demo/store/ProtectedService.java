package demo.store;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import demo.custom.MyHook;
import demo.custom.MyTx;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import org.jetbrains.annotations.NotNull;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.scheduling.annotation.Async;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProtectedService {
    @JsonProperty
    public String jsonField = "x";

    @jakarta.validation.constraints.NotNull
    public String validatedField = "y";

    @Inject
    public ProtectedService() {}

    @JsonCreator
    public ProtectedService(String v) {
        this.jsonField = v;
    }

    @Transactional
    public String txMethod() {
        return jsonField;
    }

    @NotNull
    @Cacheable
    public String mixedCacheable() {
        return validatedField;
    }

    @Async
    public String asyncMethod() {
        return "a";
    }

    @PreAuthorize
    public String securedMethod() {
        return "s";
    }

    @PostConstruct
    public void init() {}

    @MyHook
    public String customHook() {
        return "h";
    }

    @MyTx
    public String metaTxMethod() {
        return "m";
    }

    @androidx.annotation.Keep
    public String keepMethod() {
        return "k";
    }
}
