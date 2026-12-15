package io.github.onemorelint.jakiri.semantic;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Versioned, pointer-free, totally ordered semantic facts extracted by the frontend.
 * Only {@code semantic/} constructs these from javac trees; {@code cli/} consumes them purely.
 */
public final class Facts {
    static final int FORMAT_VERSION = 1;

    private Facts() {}

    public record ProgramFacts(
            int formatVersion,
            List<UnitFacts> units,
            Set<String> excludedProjects,
            Set<String> usedByExcluded,
            List<String> mainClasses,
            List<String> manifestClasses,
            ExternalRefs externalRefs,
            List<String> notes
    ) {
        public ProgramFacts {
            units = List.copyOf(units);
            excludedProjects = Set.copyOf(new TreeSet<>(excludedProjects));
            usedByExcluded = Set.copyOf(new TreeSet<>(usedByExcluded));
            mainClasses = List.copyOf(mainClasses);
            manifestClasses = List.copyOf(manifestClasses);
            notes = List.copyOf(notes);
        }
    }

    public record Pos(
            String file,
            int startOffset,
            int endOffset,
            int line,
            int column,
            int endLine,
            int endColumn
    ) implements Comparable<Pos> {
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
            return Integer.compare(endColumn, other.endColumn);
        }
    }

    public record UnitFacts(
            String unitId,
            String projectPath,
            String sourceSet,
            boolean isTest,
            boolean isLibrary,
            boolean hasReflectiveSerializer,
            boolean hasDaggerOrGuice,
            boolean hasSpring,
            boolean hasLombok,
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
            Set<String> configClassFqNames,
            List<ThrowFact> throwSites,
            List<MessageMatchFact> messageMatches
    ) {
        public UnitFacts {
            jpmsExportedPackages = Set.copyOf(new TreeSet<>(jpmsExportedPackages));
            jpmsServiceProviders = Set.copyOf(new TreeSet<>(jpmsServiceProviders));
            files = List.copyOf(files);
            declarations = List.copyOf(declarations);
            references = List.copyOf(references);
            calls = List.copyOf(calls);
            catches = List.copyOf(catches);
            blockingCalls = List.copyOf(blockingCalls);
            timeCalls = List.copyOf(timeCalls);
            packageDeps = List.copyOf(packageDeps);
            configClassFqNames = Set.copyOf(new TreeSet<>(configClassFqNames));
            throwSites = List.copyOf(throwSites);
            messageMatches = List.copyOf(messageMatches);
        }
    }

    public record FileFact(
            String path,
            String packageName,
            int codeLines,
            boolean isGenerated,
            boolean isTestFile,
            List<ImportFact> imports,
            List<DirectiveFact> directives,
            List<SuppressAnnotationFact> suppressAnnotations
    ) {
        public FileFact {
            imports = List.copyOf(imports);
            directives = List.copyOf(directives);
            suppressAnnotations = List.copyOf(suppressAnnotations);
        }
    }

    record ImportFact(
            String qualifiedName,
            boolean isStatic,
            boolean isWildcard,
            Pos pos
    ) {}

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
            String reason,
            boolean malformed,
            String malformedNote
    ) {
        public DirectiveFact {
            rules = List.copyOf(rules);
        }
    }

    public record SuppressAnnotationFact(
            Pos pos,
            Pos coversPos,
            List<String> values,
            String adjacentReason,
            boolean onFileOrTopType
    ) {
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

    public record AnnotationFact(
            String fqName,
            String simpleName,
            Pos pos,
            List<String> stringArgs
    ) {
        public AnnotationFact {
            stringArgs = List.copyOf(stringArgs);
        }
    }

    public record TypeFact(
            String fqName,
            String rawText,
            boolean isNullableAnnotated,
            Pos nullableAnnotationPos,
            boolean isOptional,
            boolean isPrimitive,
            boolean isVoid
    ) {}

    public record ParamFact(
            String name,
            int index,
            TypeFact type,
            Pos pos
    ) {}

    public enum ReturnNullability {
        ALWAYS_NON_NULL,
        MAYBE_NULL,
        ALWAYS_OPTIONAL_OF,
        MAYBE_EMPTY_OPTIONAL,
        UNKNOWN
    }

    public record CloneFact(
            String hash,
            int nodeCount,
            int statementCount
    ) {}

    public record BodyFact(
            boolean hasBody,
            boolean isPassThrough,
            String passThroughTargetKey,
            String passThroughTargetName,
            boolean passThroughSameFile,
            String passThroughReceiverFieldKey,
            String passThroughReceiverTypeFq,
            boolean isFakeImpl,
            String fakeReason,
            ReturnNullability returnNullability,
            boolean hasClockParam,
            boolean isTestMethod,
            boolean isMainMethod,
            CloneFact cloneFact
    ) {}

    public record DeclFact(
            String key,
            DeclKind kind,
            String name,
            String fqName,
            String ownerKey,
            String ownerFqName,
            String packageName,
            Pos pos,
            Pos declPos,
            Visibility visibility,
            boolean isStatic,
            boolean isAbstract,
            boolean isFinal,
            boolean isNative,
            boolean isSynchronized,
            boolean isSynthetic,
            boolean isGenerated,
            boolean isOverride,
            List<AnnotationFact> annotations,
            List<String> supertypes,
            List<String> overriddenKeys,
            TypeFact returnType,
            List<ParamFact> params,
            TypeFact fieldType,
            boolean initializerPure,
            boolean isConfigClass,
            BodyFact body
    ) {
        public DeclFact {
            annotations = List.copyOf(annotations);
            supertypes = List.copyOf(supertypes);
            overriddenKeys = List.copyOf(overriddenKeys);
            params = List.copyOf(params);
        }
    }

    public enum RefKind {
        CALL,
        READ,
        WRITE,
        ALIAS_WRITE,
        MUTATE_COLLECTION,
        TYPE,
        NEW,
        METHOD_REF,
        ANNOTATION,
        SUPER,
        ANONYMOUS_IMPL,
        CLASS_LITERAL
    }

    public record RefFact(
            String fromFile,
            String fromDeclKey,
            String targetKey,
            String targetOwnerFqName,
            String targetName,
            RefKind kind,
            Pos pos,
            Pos statementPos,
            boolean writePure
    ) {}

    public enum ArgNullability {
        NON_NULL,
        NULLABLE,
        OPTIONAL_OF,
        OPTIONAL_OTHER,
        UNKNOWN
    }

    public record CallFact(
            String fromFile,
            String fromDeclKey,
            String targetKey,
            Pos pos,
            List<ArgNullability> argNullabilities,
            String mockedTypeFqName,
            String reflectiveClassLiteral
    ) {
        public CallFact {
            argNullabilities = List.copyOf(argNullabilities);
        }
    }

    public record CatchFact(
            String file,
            String fromDeclKey,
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
            String fallbackText,
            boolean restoresInterrupt,
            boolean rethrows,
            boolean isInterruptedException,
            Pos erasedThrowPos,
            String erasedThrownType,
            boolean reWrapsUnchecked,
            boolean inParseProbeHelper,
            boolean hasErrorHandlerCall,
            boolean erasedUsesMessage,
            boolean inCleanupOrBoundary
    ) {
        public CatchFact {
            caughtTypes = List.copyOf(caughtTypes);
        }
    }

    public enum AsyncContext {
        REACTOR,
        RXJAVA,
        MUTINY,
        COMPLETABLE_FUTURE,
        NETTY,
        VERTX
    }

    public record BlockingCallFact(
            String file,
            String fromDeclKey,
            Pos pos,
            String calleeFqName,
            AsyncContext asyncContext,
            boolean onBlockingScheduler,
            boolean onVirtualThread
    ) {}

    public enum TimeCallKind {
        SLEEP,
        WALL_CLOCK
    }

    public record TimeCallFact(
            String file,
            String fromDeclKey,
            Pos pos,
            String calleeFqName,
            TimeCallKind kind,
            boolean inAssertion,
            boolean inPollingLoop,
            boolean inWorkerTask,
            boolean inTimeoutOrNoAssertTest
    ) {}

    public record PackageDepFact(
            String fromPackage,
            String toPackage,
            String file,
            int line
    ) {}

    public record ThrowFact(
            String file,
            String fromDeclKey,
            Pos pos,
            String thrownTypeFqName,
            List<String> literalParts
    ) {
        public ThrowFact {
            literalParts = List.copyOf(literalParts);
        }
    }

    public record MessageMatchFact(
            String file,
            String fromDeclKey,
            Pos catchPos,
            Pos matchPos,
            String matchMethod,
            String needle,
            boolean caseInsensitive,
            List<String> tryCalleeKeys,
            List<ThrowFact> tryDirectThrows
    ) {
        public MessageMatchFact {
            tryCalleeKeys = List.copyOf(tryCalleeKeys);
            tryDirectThrows = List.copyOf(tryDirectThrows);
        }
    }

    public record ExternalRefs(
            Set<String> resourceFqNames,
            Set<String> stringLiteralFqNames,
            Set<String> otherLangIdentifiers,
            Set<String> serviceProviders
    ) {
        public ExternalRefs {
            resourceFqNames = Set.copyOf(new TreeSet<>(resourceFqNames));
            stringLiteralFqNames = Set.copyOf(new TreeSet<>(stringLiteralFqNames));
            otherLangIdentifiers = Set.copyOf(new TreeSet<>(otherLangIdentifiers));
            serviceProviders = Set.copyOf(new TreeSet<>(serviceProviders));
        }
    }
}
