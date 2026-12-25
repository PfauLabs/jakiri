package io.pfaulabs.jakiri.core;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Taint.Danger;
import io.pfaulabs.deslop.jvm.flow.Taint.Source;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.ParamFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/// Finds the places where text from outside comes in: the parameters of request handlers, file names of uploads.
@UtilityClass
final class UntrustedText {
    private static final Set<Danger> ALL = Set.of(Danger.values());
    /// A segment of the URL has no slash in it, so it stays in its folder.
    private static final Set<Danger> SEGMENT = Set.of(Danger.SQL, Danger.COMMAND, Danger.REQUEST);

    private static final Set<String> SEGMENTS = Set.of("PathVariable", "PathParam", "RestPath");

    private static final Set<String> PARAMETERS = Set.of(
            "BeanParam",
            "Body",
            "CookieParam",
            "CookieValue",
            "FormParam",
            "Header",
            "HeaderParam",
            "ModelAttribute",
            "Part",
            "QueryParam",
            "QueryValue",
            "RequestBody",
            "RequestHeader",
            "RequestParam",
            "RequestPart",
            "RestForm",
            "RestQuery");

    private static final List<String> WEB_PACKAGES = List.of(
            "io.micronaut.http.annotation.",
            "jakarta.ws.rs.",
            "javax.ws.rs.",
            "org.jboss.resteasy.reactive.",
            "org.springframework.web.bind.annotation.");

    /// Calls that return what the client sent.
    private static final List<String> REQUEST_READS = List.of(
            "io.vertx.core.http.HttpServerRequest#getHeader(",
            "io.vertx.core.http.HttpServerRequest#getParam(",
            "io.vertx.ext.web.RoutingContext#queryParam(",
            "jakarta.servlet.ServletRequest#getParameter",
            "jakarta.servlet.http.Cookie#getValue(",
            "jakarta.servlet.http.HttpServletRequest#getHeader(",
            "jakarta.servlet.http.HttpServletRequest#getQueryString(",
            "jakarta.servlet.http.Part#getSubmittedFileName(",
            "javax.servlet.ServletRequest#getParameter",
            "javax.servlet.http.Cookie#getValue(",
            "javax.servlet.http.HttpServletRequest#getHeader(",
            "javax.servlet.http.HttpServletRequest#getQueryString(",
            "javax.servlet.http.Part#getSubmittedFileName(",
            "org.springframework.http.codec.multipart.FilePart#filename(",
            "org.springframework.web.multipart.MultipartFile#getOriginalFilename(",
            "org.springframework.web.reactive.function.server.ServerRequest#queryParam(");

    /// Calls that return the body of the request.
    private static final List<String> CONTENT_READS = List.of(
            "jakarta.servlet.ServletRequest#getInputStream(",
            "jakarta.servlet.ServletRequest#getReader(",
            "jakarta.servlet.http.Part#getInputStream(",
            "javax.servlet.ServletRequest#getInputStream(",
            "javax.servlet.ServletRequest#getReader(",
            "javax.servlet.http.Part#getInputStream(");

    /// Calls that return the name of a file as an archive has it, which may lead out of the target folder.
    private static final List<String> ARCHIVE_READS = List.of(
            "java.util.zip.ZipEntry#getName(",
            "org.apache.commons.compress.archivers.ArchiveEntry#getName(",
            "org.apache.commons.compress.archivers.tar.TarArchiveEntry#getName(",
            "org.apache.commons.compress.archivers.zip.ZipArchiveEntry#getName(");

    static List<Source> sources(CodeFlow flow) {
        var result = new ArrayList<Source>();
        for (var method : flow.reportableMethods()) {
            var declaration = flow.components().declaration(method.key());
            if (declaration != null) {
                addParameters(method, declaration, result);
            }
            for (var at = 0; at < method.code().size(); at++) {
                var i = method.code().get(at);
                if (i.isCall() && REQUEST_READS.stream().anyMatch(i.symbol()::startsWith)) {
                    result.add(new Source(method, i.to(), at, ALL, false));
                } else if (i.isCall() && CONTENT_READS.stream().anyMatch(i.symbol()::startsWith)) {
                    result.add(new Source(method, i.to(), at, Set.of(Danger.XML, Danger.OBJECT), false));
                } else if (i.isCall() && ARCHIVE_READS.stream().anyMatch(i.symbol()::startsWith)) {
                    result.add(new Source(method, i.to(), at, Set.of(Danger.PATH), true));
                }
            }
        }
        return result;
    }

    private static void addParameters(Method method, DeclFact declaration, List<Source> result) {
        var isHandler = declaration.annotations().stream()
                .anyMatch(a -> isWeb(a.fqName()) && Components.HANDLERS.contains(a.simpleName()));
        if (!isHandler) {
            return;
        }
        var offset = method.hasReceiver() ? 1 : 0;
        for (var parameter : declaration.params()) {
            var dangers = dangers(parameter);
            var index = parameter.index() + offset;
            if (!dangers.isEmpty() && index < method.parameters().size()) {
                result.add(new Source(method, method.parameters().get(index), Instruction.NONE, dangers, false));
            }
        }
    }

    private static Set<Danger> dangers(ParamFact parameter) {
        for (var annotation : parameter.annotationFqNames()) {
            var name = Program.simpleName(annotation);
            if (isWeb(annotation) && SEGMENTS.contains(name)) {
                return SEGMENT;
            }
            if (isWeb(annotation) && PARAMETERS.contains(name)) {
                return ALL;
            }
        }
        // Without an annotation, simple values come from the query.
        return parameter.annotationFqNames().isEmpty()
                        && parameter.type().fqName().equals("java.lang.String")
                ? ALL
                : Set.of();
    }

    private static boolean isWeb(String annotation) {
        return WEB_PACKAGES.stream().anyMatch(annotation::startsWith);
    }
}
