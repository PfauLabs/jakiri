package io.pfaulabs.jakiri.core;

import io.pfaulabs.deslop.jvm.flow.FlowProgram;
import io.pfaulabs.deslop.jvm.flow.Functions;
import io.pfaulabs.deslop.jvm.flow.Keys;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Remote;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// What the frameworks make of the classes of the program: which ones exist once, and which methods run for each
/// request.
public final class Components implements Remote.Types {
    private static final Set<String> DATABASE_TYPES = Set.of(
            "org.springframework.data.repository.Repository",
            "com.baomidou.mybatisplus.core.mapper.BaseMapper",
            "io.micronaut.data.repository.GenericRepository");

    private static final Set<String> CLIENTS = Set.of(
            "org.springframework.cloud.openfeign.FeignClient",
            "org.springframework.web.service.annotation.HttpExchange",
            "org.eclipse.microprofile.rest.client.inject.RegisterRestClient",
            "io.micronaut.http.client.annotation.Client");

    /// Annotations of methods that run for a request or a message.
    static final Set<String> HANDLERS = Set.of(
            "DELETE",
            "DeleteMapping",
            "EventListener",
            "GET",
            "GetMapping",
            "Incoming",
            "JmsListener",
            "KafkaListener",
            "MessageMapping",
            "PATCH",
            "POST",
            "PUT",
            "PatchMapping",
            "PostMapping",
            "PutMapping",
            "RabbitListener",
            "RequestMapping",
            "SqsListener",
            "StreamListener");

    /// Events that come once, when the application starts or stops.
    private static final Pattern STARTUP = Pattern.compile(
            "Application(?:Ready|Started|Starting|Failed)Event|Context(?:Refreshed|Started|Closed)Event|StartupEvent");

    private static final Set<String> SINGLETONS = Set.of(
            "org.springframework.stereotype.Component",
            "org.springframework.stereotype.Service",
            "org.springframework.stereotype.Repository",
            "org.springframework.stereotype.Controller",
            "org.springframework.web.bind.annotation.RestController",
            "org.springframework.context.annotation.Configuration",
            "jakarta.inject.Singleton",
            "javax.inject.Singleton",
            "jakarta.enterprise.context.ApplicationScoped",
            "javax.enterprise.context.ApplicationScoped",
            "com.google.inject.Singleton",
            "io.micronaut.http.annotation.Controller");

    private static final Set<String> SCOPES =
            Set.of("Scope", "RequestScope", "SessionScope", "RequestScoped", "Prototype");

    private final Program program;
    private final FlowProgram flow;
    private final boolean scansMappers;
    private final Set<String> perRequest = new HashSet<>();

    Components(Program program, FlowProgram flow, Functions functions) {
        this.program = program;
        this.flow = flow;
        this.scansMappers = program.prodDecls.stream()
                .anyMatch(d -> d.decl().annotations().stream()
                        .anyMatch(a -> a.simpleName().equals("MapperScan")));
        findPerRequest(functions);
    }

    /// Whether a type or method of the program has an annotation like that.
    public boolean has(String declaration, Predicate<AnnotationFact> wanted) {
        var entry = program.declsByKey.get(declaration);
        return entry != null && entry.decl().annotations().stream().anyMatch(wanted);
    }

    /// The annotation of a method, of its class or of the method in an interface that it implements, or null.
    ///
    /// That of the class says nothing about private methods, which only the class itself calls. None counts
    /// for function literals and initializers.
    public @Nullable AnnotationFact annotation(Method method, Set<String> names) {
        if (method.isFunction() || method.name().startsWith("<")) {
            return null;
        }
        var declared = declaration(method.key());
        var isPrivate = declared != null && declared.visibility() == Visibility.PRIVATE;
        var keys = new ArrayList<>(List.of(method.key()));
        if (!isPrivate) {
            keys.add(method.owner());
            keys.addAll(method.overrides());
            method.overrides().forEach(o -> keys.add(Keys.owner(o)));
        }
        for (var key : keys) {
            var entry = program.declsByKey.get(key);
            if (entry != null) {
                for (var annotation : entry.decl().annotations()) {
                    if (names.contains(annotation.fqName())) {
                        return annotation;
                    }
                }
            }
        }
        return null;
    }

    public @Nullable DeclFact declaration(String key) {
        var entry = program.declsByKey.get(key);
        return entry == null ? null : entry.decl();
    }

    @Override
    public Remote.@Nullable Kind kindOf(String type) {
        var info = flow.type(type);
        if (info == null || !info.isInterface()) {
            return null;
        }
        if (flow.supertypes(type).stream().anyMatch(DATABASE_TYPES::contains)) {
            return Remote.Kind.DATABASE;
        }
        if (!info.isInProgram()) {
            return null;
        }
        if (has(type, a -> a.fqName().equals("org.apache.ibatis.annotations.Mapper"))
                || (scansMappers
                        && type.endsWith("Mapper")
                        && !has(type, a -> a.fqName().equals("org.mapstruct.Mapper")))) {
            return Remote.Kind.DATABASE;
        }
        return has(type, a -> CLIENTS.contains(a.fqName())) ? Remote.Kind.SERVER : null;
    }

    @Override
    public boolean isCached(String method) {
        return has(
                method,
                a -> a.simpleName().equals("Cacheable") || a.simpleName().equals("CacheResult"));
    }

    /// Whether all requests share what the field holds.
    public boolean isShared(String field) {
        var info = flow.field(field);
        return info != null && (info.isStatic() || isSingleton(Keys.owner(field)));
    }

    /// Whether the framework makes one object of the class, which all threads share.
    public boolean isSingleton(String type) {
        return has(
                        type,
                        a -> SINGLETONS.contains(a.fqName())
                                || a.metaAnnotationFqNames().stream().anyMatch(SINGLETONS::contains))
                && !has(type, a -> SCOPES.contains(a.simpleName()));
    }

    public boolean isFinal(String type) {
        var entry = program.declsByKey.get(type);
        return entry != null && entry.decl().isFinal();
    }

    public static boolean isHandler(DeclFact method) {
        return method.annotations().stream()
                .anyMatch(a -> HANDLERS.contains(a.simpleName())
                        && a.settings().stream()
                                .noneMatch(s -> STARTUP.matcher(s).find())
                        && method.params().stream()
                                .noneMatch(
                                        p -> STARTUP.matcher(p.type().fqName()).find()));
    }

    /// Whether the method runs for each request or message, itself or through others.
    public boolean runsPerRequest(Method method) {
        return perRequest.contains(method.key());
    }

    private void findPerRequest(Functions functions) {
        var pending = new ArrayDeque<Method>();
        for (var method : flow.methods()) {
            var declaration = declaration(method.key());
            if (declaration != null && isHandler(declaration) && perRequest.add(method.key())) {
                pending.add(method);
            }
        }
        while (!pending.isEmpty()) {
            var method = pending.remove();
            for (var i : method.code()) {
                for (var next : functions.startedBy(method, i)) {
                    if (perRequest.add(next.key())) {
                        pending.add(next);
                    }
                }
            }
        }
    }
}
