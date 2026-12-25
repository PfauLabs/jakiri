package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.deslop.jvm.flow.CodeUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.Builder;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/// Versioned, pointer-free, totally ordered semantic facts extracted by the frontend.
/// Only `:semantic` constructs these from javac trees; `:engine` consumes them purely.
@UtilityClass
public final class Facts {

    private static <T> List<T> immutableList(@Nullable List<T> items) {
        return items == null || items.isEmpty() ? List.of() : List.copyOf(items);
    }

    private static Set<String> sortedSet(@Nullable Set<String> items) {
        if (items == null || items.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(new TreeSet<>(items));
    }

    private static Map<String, Set<String>> sortedSetMap(@Nullable Map<String, Set<String>> map) {
        if (map == null || map.isEmpty()) {
            return Map.of();
        }
        var copy = new TreeMap<String, Set<String>>();
        for (var e : map.entrySet()) {
            copy.put(e.getKey(), sortedSet(e.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }

    public record ProgramFacts(
            List<UnitFacts> units,
            Set<String> usedByExcluded,
            List<String> mainClasses,
            List<String> manifestClasses,
            ExternalRefs externalRefs,
            List<ConfigEntry> config,
            ResourceFacts resources,
            List<String> notes) {
        public ProgramFacts {
            config = List.copyOf(config);
            units = List.copyOf(units);
            usedByExcluded = sortedSet(usedByExcluded);
            mainClasses = List.copyOf(mainClasses);
            manifestClasses = List.copyOf(manifestClasses);
            notes = List.copyOf(notes);
        }
    }

    /// What the code can name in the resources of the program.
    ///
    /// @param templates the paths below `templates/`, without the extension
    /// @param messages the keys of all `.properties` files that are not the configuration
    /// @param tables the tables that `.sql` files create, in lower case
    public record ResourceFacts(
            Set<String> templates, Set<String> messages, Set<String> tables, List<UniqueKey> uniqueKeys) {
        public static final ResourceFacts EMPTY = new ResourceFacts(Set.of(), Set.of(), Set.of(), List.of());

        public ResourceFacts {
            templates = sortedSet(templates);
            messages = sortedSet(messages);
            tables = sortedSet(tables);
            uniqueKeys = List.copyOf(uniqueKeys);
        }
    }

    /// Columns of a table whose values no two rows can have in common.
    public record UniqueKey(String table, Set<String> columns) {
        public UniqueKey {
            columns = sortedSet(columns);
        }
    }

    /// A line of `application.yml` or `application.properties`.
    ///
    /// @param key the whole path to the value, with `[]` behind a key whose value is a list
    public record ConfigEntry(String projectPath, String key, String value, Pos pos) {}

    public record Pos(String file, int startOffset, int endOffset, int line, int column, int endLine, int endColumn)
            implements Comparable<Pos> {
        public String location() {
            return file + ":" + line + ":" + column;
        }

        @Override
        public int compareTo(Pos other) {
            int c = file.compareTo(other.file);
            if (c != 0) return c;
            c = Integer.compare(line, other.line);
            if (c != 0) return c;
            c = Integer.compare(column, other.column);
            if (c != 0) return c;
            c = Integer.compare(endLine, other.endLine);
            if (c != 0) return c;
            c = Integer.compare(endColumn, other.endColumn);
            if (c != 0) return c;
            c = Integer.compare(startOffset, other.startOffset);
            if (c != 0) return c;
            return Integer.compare(endOffset, other.endOffset);
        }
    }

    @Builder(toBuilder = true)
    public record UnitFacts(
            String unitId,
            String projectPath,
            String sourceSet,
            boolean isTest,
            boolean isLibrary,
            List<String> dependencies,
            List<String> externalArtifacts,
            List<String> testSelections,
            List<String> classpathJarNames,
            boolean hasLombok,
            int effectiveLanguageLevel,
            boolean hasModuleInfo,
            Set<String> jpmsExportedPackages,
            Set<String> jpmsServiceProviders,
            List<FileFact> files,
            List<DeclFact> declarations,
            List<RefFact> references,
            List<CallFact> calls,
            List<CatchFact> catches,
            List<BlockingCallFact> blockingCalls,
            List<TimeCallFact> timeCalls,
            List<PackageDepFact> packageDeps,
            List<ThrowFact> throwSites,
            List<MessageMatchFact> messageMatches,
            List<ClassStructureFact> classStructures,
            CodeUnit flow) {
        // Lombok @Builder passes null for unset record components
        @SuppressWarnings({"ConstantValue", "RedundantNullCheck"})
        public UnitFacts {
            if (flow == null) {
                flow = CodeUnit.EMPTY;
            }
            dependencies = immutableList(dependencies);
            externalArtifacts = immutableList(externalArtifacts);
            testSelections = immutableList(testSelections);
            classpathJarNames = immutableList(classpathJarNames);
            jpmsExportedPackages = sortedSet(jpmsExportedPackages);
            jpmsServiceProviders = sortedSet(jpmsServiceProviders);
            files = immutableList(files);
            declarations = immutableList(declarations);
            references = immutableList(references);
            calls = immutableList(calls);
            catches = immutableList(catches);
            blockingCalls = immutableList(blockingCalls);
            timeCalls = immutableList(timeCalls);
            packageDeps = immutableList(packageDeps);
            throwSites = immutableList(throwSites);
            messageMatches = immutableList(messageMatches);
            classStructures = immutableList(classStructures);
        }
    }

    /// The place of a part of a source file whose lines start at the given offsets.
    static Pos posOf(String file, List<Integer> lineStarts, int start, int end) {
        var startLine = lineOf(lineStarts, start);
        var endLine = lineOf(lineStarts, end);
        return new Pos(
                file,
                start,
                end,
                startLine,
                start - lineStarts.get(startLine - 1) + 1,
                endLine,
                end - lineStarts.get(endLine - 1) + 1);
    }

    /// The number of the line around an offset, starting from 1.
    static int lineOf(List<Integer> lineStarts, int offset) {
        var found = Collections.binarySearch(lineStarts, offset);
        return found >= 0 ? found + 1 : -found - 1;
    }

    public record FileFact(
            String path,
            String packageName,
            int codeLines,
            boolean isGenerated,
            boolean isTestFile,
            List<DirectiveFact> directives,
            List<SuppressAnnotationFact> suppressAnnotations,
            List<Integer> lineStarts) {
        public FileFact {
            lineStarts = List.copyOf(lineStarts);
            directives = List.copyOf(directives);
            suppressAnnotations = List.copyOf(suppressAnnotations);
        }

        /// The place of a part of the source that is given by its offsets.
        public Pos posOf(int start, int end) {
            return Facts.posOf(path, lineStarts, start, end);
        }
    }

    public enum DirectiveKind {
        LINE,
        FILE
    }

    public record DirectiveFact(
            DirectiveKind kind,
            Pos pos,
            int coversStartLine,
            int coversEndLine,
            List<String> rules,
            boolean malformed,
            @Nullable String malformedNote) {
        public DirectiveFact {
            rules = List.copyOf(rules);
        }
    }

    public record SuppressAnnotationFact(
            Pos pos,
            Pos coversPos,
            List<String> values,
            @Nullable String adjacentReason) {
        public SuppressAnnotationFact {
            values = List.copyOf(values);
        }
    }

    public enum DeclKind {
        CLASS,
        INTERFACE,
        ENUM,
        RECORD,
        ANNOTATION,
        METHOD,
        CONSTRUCTOR,
        FIELD,
        ENUM_CONSTANT,
        RECORD_COMPONENT
    }

    public enum Visibility {
        PUBLIC,
        PROTECTED,
        PACKAGE,
        PRIVATE
    }

    /// An annotation of a declaration.
    ///
    /// @param settings the arguments that are not strings, in source form: `rollbackFor = IOException.class`
    public record AnnotationFact(
            String fqName,
            String simpleName,
            List<String> metaAnnotationFqNames,
            Map<String, List<String>> attrStrings,
            List<String> settings) {
        public AnnotationFact {
            settings = immutableList(settings);
            metaAnnotationFqNames = List.copyOf(metaAnnotationFqNames);
            if (attrStrings.isEmpty()) {
                attrStrings = Map.of();
            } else {
                var sorted = new TreeMap<String, List<String>>();
                for (var e : attrStrings.entrySet()) {
                    sorted.put(e.getKey(), List.copyOf(e.getValue()));
                }
                attrStrings = Collections.unmodifiableMap(sorted);
            }
        }

        public List<String> stringArgs() {
            if (attrStrings.isEmpty()) {
                return List.of();
            }
            var flat = new ArrayList<String>();
            for (var vals : attrStrings.values()) {
                flat.addAll(vals);
            }
            return List.copyOf(flat);
        }
    }

    public record TypeFact(
            String fqName,
            String rawText,
            boolean isNullableAnnotated,
            @Nullable Pos nullableAnnotationPos,
            boolean isOptional,
            boolean isPrimitive) {}

    /// What a branch on a parameter tests, which decides the constants that settle it.
    public enum BranchKind {
        BOOLEAN,
        NULL,
        ENUM,
        EMPTY
    }

    public record BranchFact(BranchKind kind, Pos pos) {}

    public record ParamFact(
            String name,
            int index,
            TypeFact type,
            Pos pos,
            List<AnnotationFact> annotations,
            List<BranchFact> branches) {
        public ParamFact {
            annotations = immutableList(annotations);
            branches = immutableList(branches);
        }

        public List<String> annotationFqNames() {
            return annotations.stream().map(AnnotationFact::fqName).toList();
        }

        public List<String> metaAnnotationFqNames() {
            return annotations.stream()
                    .flatMap(a -> a.metaAnnotationFqNames().stream())
                    .distinct()
                    .sorted()
                    .toList();
        }
    }

    public enum ReturnNullability {
        ALWAYS_NON_NULL,
        MAYBE_NULL,
        ALWAYS_OPTIONAL_OF,
        MAYBE_EMPTY_OPTIONAL,
        UNKNOWN
    }

    @Builder
    public record BodyFact(
            boolean hasBody,
            boolean isPassThrough,
            @Nullable String passThroughTargetKey,
            @Nullable String passThroughTargetName,
            @Nullable String passThroughReceiverFieldKey,
            boolean isFakeImpl,
            @Nullable String fakeReason,
            ReturnNullability returnNullability,
            boolean hasClockParam,
            boolean isTestMethod,
            boolean isMainMethod,
            @Nullable CodeFact code) {
        // Lombok @Builder passes null for unset record components
        @SuppressWarnings({"ConstantValue", "RedundantNullCheck"})
        public BodyFact {
            if (returnNullability == null) {
                returnNullability = ReturnNullability.UNKNOWN;
            }
        }
    }

    @Builder
    public record DeclFact(
            String key,
            DeclKind kind,
            String name,
            String fqName,
            @Nullable String ownerKey,
            @Nullable String ownerFqName,
            String packageName,
            Pos pos,
            Pos declPos,
            Visibility visibility,
            boolean isStatic,
            boolean isAbstract,
            boolean isFinal,
            boolean isSealed,
            boolean isNative,
            boolean isSynthetic,
            boolean isGenerated,
            boolean isOverride,
            boolean hidesSuperMethod,
            boolean isDocumentedTestSeam,
            List<AnnotationFact> annotations,
            List<String> supertypes,
            List<String> indirectSupertypes,
            List<String> overriddenKeys,
            @Nullable TypeFact returnType,
            List<ParamFact> params,
            @Nullable TypeFact fieldType,
            boolean initializerPure,
            boolean initialized,
            @Nullable BodyFact body) {
        public DeclFact {
            annotations = immutableList(annotations);
            supertypes = immutableList(supertypes);
            indirectSupertypes = immutableList(indirectSupertypes);
            overriddenKeys = immutableList(overriddenKeys);
            params = immutableList(params);
        }

        /// Whether each object of the class has a value for this.
        public boolean isInstanceField() {
            return (kind == DeclKind.FIELD || kind == DeclKind.RECORD_COMPONENT) && !isStatic;
        }

        public boolean isSerialVersionUid() {
            return kind == DeclKind.FIELD && isStatic && isFinal && name.equals("serialVersionUID");
        }
    }

    public enum RefKind {
        CALL,
        /// Goes with the `CALL` of a method with a proxy annotation, if the caller calls it on `this`.
        SELF_CALL,
        READ,
        WRITE,
        ALIAS_WRITE,
        /// An assignment of the literal `null`.
        WRITE_NULL,
        MUTATE_COLLECTION,
        TYPE,
        NEW,
        METHOD_REF,
        ANNOTATION,
        SUPER,
        ANONYMOUS_IMPL,
        CLASS_LITERAL,
        /// An enum constant or type that a value is only compared with: `==`, `case`, `instanceof`.
        MATCH,
        /// A type argument of a library type that may create or read its values: `TypeReference<Page>`.
        TYPE_ARGUMENT,
        /// Values of the type are printed, compared, hashed or handed to code that takes an `Object`.
        WHOLE_VALUE,
        OVERRIDE,
        INHERITED_OVERRIDE,
        REFLECTIVE_ANNOTATION_QUERY,
        REFLECTIVE_TYPE_ANNOTATION_QUERY
    }

    public record RefFact(
            @Nullable String fromDeclKey,
            String targetKey,
            String targetOwnerFqName,
            RefKind kind,
            Pos pos,
            @Nullable Pos statementPos,
            boolean writePure) {}

    public enum ArgNullability {
        NON_NULL,
        OPTIONAL_OF,
        UNKNOWN
    }

    public record BoundMethodArg(int paramIndex, String receiverKey, String receiverTypeFq, String methodName) {}

    /// What a call passes for one parameter: a constant (`true`, `null`, `Mode.FAST`), the caller's own
    /// parameter `forwardedParam`, or anything else ([#OTHER]).
    public record ArgValue(@Nullable String constant, int forwardedParam) {
        public static final ArgValue OTHER = new ArgValue(null, -1);

        static ArgValue constant(String text) {
            return new ArgValue(text, -1);
        }

        static ArgValue forwarded(int paramIndex) {
            return new ArgValue(null, paramIndex);
        }
    }

    public record CallFact(
            @Nullable String fromDeclKey,
            String targetKey,
            List<ArgNullability> argNullabilities,
            List<ArgValue> argValues,
            @Nullable String mockedTypeFqName,
            List<BoundMethodArg> boundMethodArgs,
            Pos pos) {
        public CallFact {
            argValues = immutableList(argValues);
            argNullabilities = immutableList(argNullabilities);
            boundMethodArgs = immutableList(boundMethodArgs);
        }

        public String file() {
            return pos.file();
        }
    }

    @Builder
    public record CatchFact(
            @Nullable String fromDeclKey,
            Pos pos,
            List<String> caughtTypes,
            String varName,
            boolean isEmpty,
            boolean emptyHasIntentComment,
            boolean onlyLogs,
            boolean hasLoggingCall,
            boolean logsExceptionObject,
            boolean printsToConsole,
            boolean returnsFallback,
            @Nullable String fallbackText,
            boolean restoresInterrupt,
            boolean rethrows,
            boolean isInterruptedException,
            @Nullable Pos erasedThrowPos,
            @Nullable String erasedThrownType,
            boolean reWrapsUnchecked,
            boolean inParseProbeHelper,
            boolean hasErrorHandlerCall,
            boolean erasedUsesMessage,
            boolean inCleanupOrBoundary,
            boolean inPureCleanup) {
        // Lombok @Builder passes null for unset record components
        @SuppressWarnings({"ConstantValue", "RedundantNullCheck"})
        public CatchFact {
            caughtTypes = caughtTypes == null ? List.of() : immutableList(caughtTypes);
            varName = (varName == null || varName.isEmpty()) ? "_" : varName;
        }

        public String caughtLabel() {
            return caughtTypes.isEmpty() ? "Exception" : String.join(" | ", caughtTypes);
        }

        public boolean isIgnoredVarName() {
            return varName.equals("ignored") || varName.equals("ignore") || varName.equals("_");
        }
    }

    public enum AsyncContext {
        REACTOR,
        RXJAVA,
        MUTINY,
        COMPLETABLE_FUTURE,
        NETTY,
        VERTX,
        ASYNC
    }

    public record BlockingCallFact(
            @Nullable String fromDeclKey,
            Pos pos,
            String calleeFqName,
            AsyncContext asyncContext,
            boolean onBlockingScheduler,
            boolean onVirtualThread) {}

    public enum TimeCallKind {
        SLEEP,
        WALL_CLOCK
    }

    public record TimeCallFact(@Nullable String fromDeclKey, Pos pos, String calleeFqName, TimeCallKind kind) {}

    public record PackageDepFact(String fromPackage, String toPackage, String file, int line) {}

    public record ThrowFact(@Nullable String fromDeclKey, Pos pos, List<String> literalParts) {
        public ThrowFact {
            literalParts = List.copyOf(literalParts);
        }
    }

    public record MessageMatchFact(
            @Nullable String fromDeclKey,
            Pos matchPos,
            String matchMethod,
            String needle,
            boolean caseInsensitive,
            List<String> tryCalleeKeys,
            List<ThrowFact> tryDirectThrows) {
        public MessageMatchFact {
            tryCalleeKeys = List.copyOf(tryCalleeKeys);
            tryDirectThrows = List.copyOf(tryDirectThrows);
        }
    }

    public enum AccessorStyle {
        STANDARD_GET,
        STANDARD_IS,
        FLUENT_GET,
        STANDARD_SET,
        CHAINED_SET,
        FLUENT_SET;

        private boolean isGetter() {
            return this == STANDARD_GET || this == STANDARD_IS || this == FLUENT_GET;
        }

        public boolean isFluent() {
            return this == FLUENT_GET || this == FLUENT_SET;
        }

        public boolean isStandardBeanGetter() {
            return this == STANDARD_GET || this == STANDARD_IS;
        }

        public String lombokAccessorsModifier() {
            return switch (this) {
                case FLUENT_GET, FLUENT_SET -> " @Accessors(fluent = true)";
                case CHAINED_SET -> " @Accessors(chain = true)";
                case STANDARD_GET, STANDARD_IS, STANDARD_SET -> "";
            };
        }
    }

    public enum LoggerKind {
        SLF4J("@Slf4j"),
        LOG4J2("@Log4j2"),
        JUL("@Log"),
        COMMONS_LOG("@CommonsLog"),
        JBOSS_LOG("@JBossLog");

        private final String annotation;

        LoggerKind(String annotation) {
            this.annotation = annotation;
        }

        public String annotation() {
            return annotation;
        }
    }

    @Builder
    public record FieldStructureFact(
            String name,
            String key,
            String typeFq,
            Visibility visibility,
            boolean isFinal,
            boolean isVolatile,
            boolean isTransient,
            boolean hasInitializer,
            Set<String> lombokAnnotations) {
        public FieldStructureFact {
            lombokAnnotations = sortedSet(lombokAnnotations);
        }

        public boolean hasLombok(String annotation) {
            return lombokAnnotations.contains(annotation);
        }
    }

    public record LoggerFieldFact(String fieldName, String fieldKey, LoggerKind kind, Pos pos) {}

    @Builder
    public record CtorStructureFact(
            String key,
            Visibility visibility,
            Pos pos,
            int paramCount,
            boolean hasAnnotations,
            boolean hasAnnotatedParams,
            boolean callsSuperWithArgs,
            boolean callsThis,
            boolean isEmptyBody,
            boolean isUnsupportedThrowOnly,
            boolean isPureFieldAssignment,
            boolean assignsAllRequiredFieldsInOrder,
            boolean assignsAllLombokFieldsInOrder,
            boolean recordCompatibleCanonical,
            boolean recordCompatibleDelegating) {
        public boolean isUnannotated() {
            return !hasAnnotations && !hasAnnotatedParams;
        }
    }

    @Builder
    public record AccessorFact(
            String methodName,
            String fieldName,
            AccessorStyle style,
            Visibility visibility,
            boolean isOverride,
            boolean hasAnnotations,
            boolean isSynchronized,
            boolean typeMatchesField,
            Pos pos) {
        public boolean isGetter() {
            return style.isGetter();
        }

        public boolean isEligibleForLombok() {
            return !isOverride
                    && !hasAnnotations
                    && !isSynchronized
                    && typeMatchesField
                    && visibility != Visibility.PRIVATE;
        }
    }

    public record BuilderCandidateFact(
            String builderClassKey, String builderSimpleName, Pos pos, int matchingFieldCount, int setterMethodCount) {}

    @Builder
    public record ClassStructureFact(
            String classKey,
            boolean extendsObject,
            boolean isInnerNonStatic,
            boolean hasSynchronizedMembers,
            boolean hasCustomSerialization,
            boolean hasInstanceInitializerBlock,
            boolean hasNativeMethods,
            Set<String> lombokAnnotations,
            List<FieldStructureFact> instanceFields,
            int staticFieldCount,
            int staticMethodCount,
            int instanceMethodCount,
            List<LoggerFieldFact> loggerFields,
            List<CtorStructureFact> constructors,
            List<AccessorFact> accessors,
            boolean hasBoilerplateEquals,
            @Nullable Pos equalsPos,
            boolean hasBoilerplateHashCode,
            boolean hasBoilerplateToString,
            @Nullable Pos toStringPos,
            List<BuilderCandidateFact> builderCandidates) {
        public ClassStructureFact {
            lombokAnnotations = sortedSet(lombokAnnotations);
            instanceFields = immutableList(instanceFields);
            loggerFields = immutableList(loggerFields);
            constructors = immutableList(constructors);
            accessors = immutableList(accessors);
            builderCandidates = immutableList(builderCandidates);
        }

        public boolean hasLombok(String annotation) {
            return lombokAnnotations.contains(annotation);
        }

        public boolean hasAnyLombok(Set<String> annotations) {
            for (var ann : annotations) {
                if (lombokAnnotations.contains(ann)) return true;
            }
            return false;
        }

        public boolean hasSpecialJvmSemantics() {
            return hasSynchronizedMembers || hasCustomSerialization || hasInstanceInitializerBlock || hasNativeMethods;
        }

        public boolean hasAnyBoilerplateObjectMethod() {
            return hasBoilerplateEquals || hasBoilerplateHashCode || hasBoilerplateToString;
        }
    }

    @Builder
    public record ExternalRefs(
            Set<String> resourceFqNames,
            Set<String> stringLiteralFqNames,
            Set<String> otherLangIdentifiers,
            Set<String> serviceProviders,
            Set<String> bytecodeTypes,
            Set<String> bytecodeCrossPackageTypes,
            Set<String> bytecodeMethods,
            Set<String> bytecodeFields,
            Map<String, Set<String>> bytecodeImplementorsBySuperFq,
            boolean scannedOtherBytecode,
            Map<String, Set<String>> graphqlTypeFields,
            Map<String, Set<String>> nativeImageMembers,
            Set<String> nativeImageAllFieldsTypes) {
        public ExternalRefs {
            resourceFqNames = sortedSet(resourceFqNames);
            stringLiteralFqNames = sortedSet(stringLiteralFqNames);
            otherLangIdentifiers = sortedSet(otherLangIdentifiers);
            serviceProviders = sortedSet(serviceProviders);
            bytecodeTypes = sortedSet(bytecodeTypes);
            bytecodeCrossPackageTypes = sortedSet(bytecodeCrossPackageTypes);
            bytecodeMethods = sortedSet(bytecodeMethods);
            bytecodeFields = sortedSet(bytecodeFields);
            bytecodeImplementorsBySuperFq = sortedSetMap(bytecodeImplementorsBySuperFq);
            graphqlTypeFields = sortedSetMap(graphqlTypeFields);
            nativeImageMembers = sortedSetMap(nativeImageMembers);
            nativeImageAllFieldsTypes = sortedSet(nativeImageAllFieldsTypes);
        }
    }
}
