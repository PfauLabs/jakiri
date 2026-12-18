package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.Facts.*;
import io.pfaulabs.jakiri.semantic.UnitCache.CachedUnit;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;

/**
 * Binary serializer and deserializer for {@link CachedUnit} entries stored by {@link UnitCache}.
 */
@UtilityClass
final class UnitFactsCodec {
    private static final int HEADER_MAGIC = 0x4A4B5543; // "JKUC"
    private static final int FOOTER_MAGIC = 0x4A4B5545; // "JKUE"
    private static final int MAX_COLLECTION_SIZE = 4_000_000;
    private static final int MAX_STRING_BYTES = 64 * 1024 * 1024;
    private static final int MAX_CLASS_BYTES = 64 * 1024 * 1024;

    private static final DirectiveKind[] DIRECTIVE_KINDS = DirectiveKind.values();
    private static final DeclKind[] DECL_KINDS = DeclKind.values();
    private static final Visibility[] VISIBILITIES = Visibility.values();
    private static final ReturnNullability[] RETURN_NULLABILITIES = ReturnNullability.values();
    private static final RefKind[] REF_KINDS = RefKind.values();
    private static final ArgNullability[] ARG_NULLABILITIES = ArgNullability.values();
    private static final AsyncContext[] ASYNC_CONTEXTS = AsyncContext.values();
    private static final TimeCallKind[] TIME_CALL_KINDS = TimeCallKind.values();
    private static final AccessorStyle[] ACCESSOR_STYLES = AccessorStyle.values();
    private static final LoggerKind[] LOGGER_KINDS = LoggerKind.values();

    static void writeEntry(DataOutputStream fileOut, CachedUnit entry) throws IOException {
        var bodyBytes = new ByteArrayOutputStream(8192);
        var w = new BodyWriter(new DataOutputStream(bodyBytes));

        writeUnitFacts(w, entry.facts());
        w.strSet(entry.stringLiteralFqNames());
        w.list(entry.notes(), BodyWriter::str);
        w.str(entry.abiHash());

        var bc = entry.bytecode();
        if (bc == null || bc.isEmpty()) {
            w.i32(0);
        } else {
            var sorted = bc instanceof TreeMap<String, byte[]> tm ? tm : new TreeMap<>(bc);
            w.i32(sorted.size());
            for (var e : sorted.entrySet()) {
                w.str(e.getKey());
                var bytes = e.getValue();
                w.i32(bytes.length);
                w.out.write(bytes);
            }
        }
        w.i32(FOOTER_MAGIC);
        w.out.flush();

        fileOut.writeInt(HEADER_MAGIC);
        fileOut.writeInt(UnitCache.CACHE_FORMAT_VERSION);
        fileOut.writeInt(w.strings.size());
        for (var s : w.strings) {
            var utf8 = s.getBytes(StandardCharsets.UTF_8);
            fileOut.writeInt(utf8.length);
            fileOut.write(utf8);
        }
        bodyBytes.writeTo(fileOut);
    }

    static CachedUnit readEntry(DataInputStream in) throws IOException {
        if (in.readInt() != HEADER_MAGIC) {
            throw new IOException("Invalid cache header magic");
        }
        int version = in.readInt();
        if (version != UnitCache.CACHE_FORMAT_VERSION) {
            throw new IOException("Unsupported cache version: " + version);
        }
        int poolSize = readBoundedCount(in, MAX_COLLECTION_SIZE);
        var table = new String[poolSize];
        for (int i = 0; i < poolSize; i++) {
            table[i] = new String(readBoundedBytes(in, MAX_STRING_BYTES, "string table"), StandardCharsets.UTF_8);
        }

        var r = new BodyReader(in, table);
        var facts = readUnitFacts(r);
        var literals = r.strSet();
        var notes = r.list(BodyReader::str);
        var abiHash = r.str();
        if (abiHash == null) {
            abiHash = "";
        }

        int bcCount = readBoundedCount(in, MAX_COLLECTION_SIZE);
        Map<String, byte[]> bytecode = bcCount == 0 ? Map.of() : new TreeMap<>();
        for (int i = 0; i < bcCount; i++) {
            bytecode.put(r.reqStr(), readBoundedBytes(in, MAX_CLASS_BYTES, "bytecode"));
        }
        if (in.readInt() != FOOTER_MAGIC) {
            throw new IOException("Invalid cache footer magic");
        }
        return new CachedUnit(facts, literals, notes, abiHash, bytecode);
    }

    private static void writeUnitFacts(BodyWriter w, UnitFacts u) throws IOException {
        w.str(u.unitId());
        w.str(u.projectPath());
        w.str(u.sourceSet());
        w.bools(u.isTest(), u.isLibrary());
        w.list(u.dependencies(), BodyWriter::str);
        w.list(u.externalArtifacts(), BodyWriter::str);
        w.list(u.classpathJarNames(), BodyWriter::str);
        w.bool(u.hasLombok());
        w.i32(u.effectiveLanguageLevel());
        w.bool(u.hasModuleInfo());
        w.strSet(u.jpmsExportedPackages());
        w.strSet(u.jpmsServiceProviders());
        w.list(u.files(), UnitFactsCodec::writeFileFact);
        w.list(u.declarations(), UnitFactsCodec::writeDeclFact);
        w.list(u.references(), UnitFactsCodec::writeRefFact);
        w.list(u.calls(), UnitFactsCodec::writeCallFact);
        w.list(u.catches(), UnitFactsCodec::writeCatchFact);
        w.list(u.blockingCalls(), UnitFactsCodec::writeBlockingCallFact);
        w.list(u.timeCalls(), UnitFactsCodec::writeTimeCallFact);
        w.list(u.packageDeps(), UnitFactsCodec::writePackageDepFact);
        w.list(u.throwSites(), UnitFactsCodec::writeThrowFact);
        w.list(u.messageMatches(), UnitFactsCodec::writeMessageMatchFact);
        w.list(u.classStructures(), UnitFactsCodec::writeClassStructureFact);
    }

    private static UnitFacts readUnitFacts(BodyReader r) throws IOException {
        return new UnitFacts(
                r.reqStr(), r.reqStr(), r.reqStr(), r.bool(), r.bool(),
                r.list(BodyReader::str), r.list(BodyReader::str), r.list(BodyReader::str),
                r.bool(), r.i32(), r.bool(),
                r.strSet(), r.strSet(),
                r.list(UnitFactsCodec::readFileFact),
                r.list(UnitFactsCodec::readDeclFact),
                r.list(UnitFactsCodec::readRefFact),
                r.list(UnitFactsCodec::readCallFact),
                r.list(UnitFactsCodec::readCatchFact),
                r.list(UnitFactsCodec::readBlockingCallFact),
                r.list(UnitFactsCodec::readTimeCallFact),
                r.list(UnitFactsCodec::readPackageDepFact),
                r.list(UnitFactsCodec::readThrowFact),
                r.list(UnitFactsCodec::readMessageMatchFact),
                r.list(UnitFactsCodec::readClassStructureFact)
        );
    }

    private static void writePos(BodyWriter w, Pos pos) throws IOException {
        if (!w.present(pos)) return;
        w.str(pos.file());
        w.i32s(pos.startOffset(), pos.endOffset(), pos.line(), pos.column(), pos.endLine(), pos.endColumn());
    }

    private static Pos readPos(BodyReader r) throws IOException {
        if (!r.bool()) return null;
        return new Pos(r.str(), r.i32(), r.i32(), r.i32(), r.i32(), r.i32(), r.i32());
    }

    private static void writeFileFact(BodyWriter w, FileFact f) throws IOException {
        w.str(f.path());
        w.str(f.packageName());
        w.i32(f.codeLines());
        w.bools(f.isGenerated(), f.isTestFile());
        w.list(f.directives(), UnitFactsCodec::writeDirectiveFact);
        w.list(f.suppressAnnotations(), UnitFactsCodec::writeSuppressAnnotationFact);
    }

    private static FileFact readFileFact(BodyReader r) throws IOException {
        return new FileFact(
                r.str(), r.str(), r.i32(), r.bool(), r.bool(),
                r.list(UnitFactsCodec::readDirectiveFact),
                r.list(UnitFactsCodec::readSuppressAnnotationFact)
        );
    }

    private static void writeDirectiveFact(BodyWriter w, DirectiveFact d) throws IOException {
        w.enm(d.kind());
        writePos(w, d.pos());
        w.i32s(d.coversStartLine(), d.coversEndLine());
        w.list(d.rules(), BodyWriter::str);
        w.bool(d.malformed());
        w.str(d.malformedNote());
    }

    private static DirectiveFact readDirectiveFact(BodyReader r) throws IOException {
        return new DirectiveFact(
                r.enm(DIRECTIVE_KINDS), readPos(r), r.i32(), r.i32(),
                r.list(BodyReader::str), r.bool(), r.str()
        );
    }

    private static void writeSuppressAnnotationFact(BodyWriter w, SuppressAnnotationFact s) throws IOException {
        writePos(w, s.pos());
        writePos(w, s.coversPos());
        w.list(s.values(), BodyWriter::str);
        w.str(s.adjacentReason());
    }

    private static SuppressAnnotationFact readSuppressAnnotationFact(BodyReader r) throws IOException {
        return new SuppressAnnotationFact(readPos(r), readPos(r), r.list(BodyReader::str), r.str());
    }

    private static void writeTypeFact(BodyWriter w, TypeFact t) throws IOException {
        if (!w.present(t)) return;
        w.str(t.fqName());
        w.str(t.rawText());
        w.bool(t.isNullableAnnotated());
        writePos(w, t.nullableAnnotationPos());
        w.bools(t.isOptional(), t.isPrimitive());
    }

    private static TypeFact readTypeFact(BodyReader r) throws IOException {
        if (!r.bool()) return null;
        return new TypeFact(r.str(), r.str(), r.bool(), readPos(r), r.bool(), r.bool());
    }

    private static void writeBodyFact(BodyWriter w, BodyFact b) throws IOException {
        if (!w.present(b)) return;
        w.bools(b.hasBody(), b.isPassThrough());
        w.str(b.passThroughTargetKey());
        w.str(b.passThroughTargetName());
        w.str(b.passThroughReceiverFieldKey());
        w.bool(b.isFakeImpl());
        w.str(b.fakeReason());
        w.enm(b.returnNullability());
        w.bools(b.hasClockParam(), b.isTestMethod(), b.isMainMethod());
        if (w.present(b.cloneFact())) {
            writeCloneFact(w, b.cloneFact());
        }
    }

    private static BodyFact readBodyFact(BodyReader r) throws IOException {
        if (!r.bool()) return null;
        boolean hasBody = r.bool();
        boolean isPassThrough = r.bool();
        var targetKey = r.str();
        var targetName = r.str();
        var receiverFieldKey = r.str();
        boolean isFakeImpl = r.bool();
        var fakeReason = r.str();
        var returnNullability = r.enm(RETURN_NULLABILITIES);
        boolean hasClockParam = r.bool();
        boolean isTestMethod = r.bool();
        boolean isMainMethod = r.bool();
        var cloneFact = r.bool() ? readCloneFact(r) : null;
        return new BodyFact(
                hasBody, isPassThrough, targetKey, targetName, receiverFieldKey,
                isFakeImpl, fakeReason, returnNullability,
                hasClockParam, isTestMethod, isMainMethod, cloneFact
        );
    }

    private static void writeCloneFact(BodyWriter w, CloneFact cf) throws IOException {
        w.str(cf.hash());
        w.i32s(cf.nodeCount(), cf.statementCount(), cf.externalTypeOrigins().size());
        for (var e : cf.externalTypeOrigins().entrySet()) {
            w.str(e.getKey());
            w.str(e.getValue());
        }
    }

    private static CloneFact readCloneFact(BodyReader r) throws IOException {
        var hash = r.str();
        int nodes = r.i32();
        int stmts = r.i32();
        int count = readBoundedCount(r.in, MAX_COLLECTION_SIZE);
        if (count == 0) return new CloneFact(hash, nodes, stmts, Map.of());
        var origins = new TreeMap<String, String>();
        for (int i = 0; i < count; i++) {
            var k = r.str();
            var v = r.str();
            if (k != null && v != null) origins.put(k, v);
        }
        return new CloneFact(hash, nodes, stmts, origins);
    }

    private static void writeDeclFact(BodyWriter w, DeclFact d) throws IOException {
        w.str(d.key());
        w.enm(d.kind());
        w.str(d.name());
        w.str(d.fqName());
        w.str(d.ownerKey());
        w.str(d.ownerFqName());
        w.str(d.packageName());
        writePos(w, d.pos());
        writePos(w, d.declPos());
        w.enm(d.visibility());
        w.bools(
                d.isStatic(), d.isAbstract(), d.isFinal(), d.isNative(),
                d.isSynthetic(), d.isGenerated(), d.isOverride()
        );
        w.list(d.annotations(), UnitFactsCodec::writeAnnotationFact);
        w.list(d.supertypes(), BodyWriter::str);
        w.list(d.overriddenKeys(), BodyWriter::str);
        writeTypeFact(w, d.returnType());
        w.list(d.params(), UnitFactsCodec::writeParamFact);
        writeTypeFact(w, d.fieldType());
        w.bool(d.initializerPure());
        writeBodyFact(w, d.body());
    }

    private static DeclFact readDeclFact(BodyReader r) throws IOException {
        var key = r.str();
        var kind = r.enm(DECL_KINDS);
        var name = r.str();
        var fqName = r.str();
        var ownerKey = r.str();
        var ownerFqName = r.str();
        var packageName = r.str();
        var pos = readPos(r);
        var declPos = readPos(r);
        var visibility = r.enm(VISIBILITIES);
        boolean isStatic = r.bool();
        boolean isAbstract = r.bool();
        boolean isFinal = r.bool();
        boolean isNative = r.bool();
        boolean isSynthetic = r.bool();
        boolean isGenerated = r.bool();
        boolean isOverride = r.bool();
        return new DeclFact(
                key, kind, name, fqName, ownerKey, ownerFqName, packageName, pos, declPos, visibility,
                isStatic, isAbstract, isFinal, isNative, isSynthetic, isGenerated, isOverride,
                r.list(UnitFactsCodec::readAnnotationFact),
                r.list(BodyReader::str),
                r.list(BodyReader::str),
                readTypeFact(r),
                r.list(UnitFactsCodec::readParamFact),
                readTypeFact(r),
                r.bool(),
                readBodyFact(r)
        );
    }

    private static void writeAnnotationFact(BodyWriter w, AnnotationFact a) throws IOException {
        w.str(a.fqName());
        w.str(a.simpleName());
        w.list(a.metaAnnotationFqNames(), BodyWriter::str);
        w.i32(a.attrStrings().size());
        for (var e : a.attrStrings().entrySet()) {
            w.str(e.getKey());
            w.list(e.getValue(), BodyWriter::str);
        }
    }

    private static AnnotationFact readAnnotationFact(BodyReader r) throws IOException {
        var fq = r.str();
        var simple = r.str();
        var meta = r.list(BodyReader::str);
        int attrCount = readBoundedCount(r.in, MAX_COLLECTION_SIZE);
        var attrs = attrCount == 0 ? Map.<String, List<String>>of() : new TreeMap<String, List<String>>();
        for (int i = 0; i < attrCount; i++) {
            attrs.put(r.str(), r.list(BodyReader::str));
        }
        return new AnnotationFact(fq, simple, meta, attrs);
    }

    private static void writeParamFact(BodyWriter w, ParamFact p) throws IOException {
        w.str(p.name());
        w.i32(p.index());
        writeTypeFact(w, p.type());
        writePos(w, p.pos());
        w.list(p.annotationFqNames(), BodyWriter::str);
        w.list(p.metaAnnotationFqNames(), BodyWriter::str);
    }

    private static ParamFact readParamFact(BodyReader r) throws IOException {
        return new ParamFact(
                r.str(), r.i32(), readTypeFact(r), readPos(r),
                r.list(BodyReader::str), r.list(BodyReader::str)
        );
    }

    private static void writeRefFact(BodyWriter w, RefFact ref) throws IOException {
        w.str(ref.fromDeclKey());
        w.str(ref.targetKey());
        w.str(ref.targetOwnerFqName());
        w.enm(ref.kind());
        writePos(w, ref.pos());
        writePos(w, ref.statementPos());
        w.bool(ref.writePure());
    }

    private static RefFact readRefFact(BodyReader r) throws IOException {
        return new RefFact(r.str(), r.str(), r.str(), r.enm(REF_KINDS), readPos(r), readPos(r), r.bool());
    }

    private static void writeCallFact(BodyWriter w, CallFact c) throws IOException {
        w.str(c.targetKey());
        w.list(c.argNullabilities(), BodyWriter::enm);
        w.str(c.mockedTypeFqName());
    }

    private static CallFact readCallFact(BodyReader r) throws IOException {
        return new CallFact(r.str(), r.list(br -> br.enm(ARG_NULLABILITIES)), r.str());
    }

    private static void writeCatchFact(BodyWriter w, CatchFact c) throws IOException {
        w.str(c.fromDeclKey());
        writePos(w, c.pos());
        w.list(c.caughtTypes(), BodyWriter::str);
        w.str(c.varName());
        w.bools(
                c.isEmpty(), c.emptyHasIntentComment(), c.onlyLogs(),
                c.hasLoggingCall(), c.logsExceptionObject(), c.printsToConsole(), c.returnsFallback()
        );
        w.str(c.fallbackText());
        w.bools(c.restoresInterrupt(), c.rethrows(), c.isInterruptedException());
        writePos(w, c.erasedThrowPos());
        w.str(c.erasedThrownType());
        w.bools(
                c.reWrapsUnchecked(), c.inParseProbeHelper(),
                c.hasErrorHandlerCall(), c.erasedUsesMessage(), c.inCleanupOrBoundary()
        );
    }

    private static CatchFact readCatchFact(BodyReader r) throws IOException {
        var fromDeclKey = r.str();
        var pos = readPos(r);
        var caughtTypes = r.list(BodyReader::str);
        var varName = r.str();
        boolean isEmpty = r.bool();
        boolean emptyHasIntentComment = r.bool();
        boolean onlyLogs = r.bool();
        boolean hasLoggingCall = r.bool();
        boolean logsExceptionObject = r.bool();
        boolean printsToConsole = r.bool();
        boolean returnsFallback = r.bool();
        var fallbackText = r.str();
        boolean restoresInterrupt = r.bool();
        boolean rethrows = r.bool();
        boolean isInterruptedException = r.bool();
        var erasedThrowPos = readPos(r);
        var erasedThrownType = r.str();
        boolean reWrapsUnchecked = r.bool();
        boolean inParseProbeHelper = r.bool();
        boolean hasErrorHandlerCall = r.bool();
        boolean erasedUsesMessage = r.bool();
        boolean inCleanupOrBoundary = r.bool();
        return new CatchFact(
                fromDeclKey, pos, caughtTypes, varName,
                isEmpty, emptyHasIntentComment, onlyLogs, hasLoggingCall, logsExceptionObject,
                printsToConsole, returnsFallback, fallbackText, restoresInterrupt, rethrows,
                isInterruptedException, erasedThrowPos, erasedThrownType, reWrapsUnchecked,
                inParseProbeHelper, hasErrorHandlerCall, erasedUsesMessage, inCleanupOrBoundary
        );
    }

    private static void writeBlockingCallFact(BodyWriter w, BlockingCallFact b) throws IOException {
        w.str(b.fromDeclKey());
        writePos(w, b.pos());
        w.str(b.calleeFqName());
        w.enm(b.asyncContext());
        w.bools(b.onBlockingScheduler(), b.onVirtualThread());
    }

    private static BlockingCallFact readBlockingCallFact(BodyReader r) throws IOException {
        return new BlockingCallFact(
                r.str(), readPos(r), r.str(), r.enm(ASYNC_CONTEXTS), r.bool(), r.bool()
        );
    }

    private static void writeTimeCallFact(BodyWriter w, TimeCallFact t) throws IOException {
        w.str(t.fromDeclKey());
        writePos(w, t.pos());
        w.str(t.calleeFqName());
        w.enm(t.kind());
    }

    private static TimeCallFact readTimeCallFact(BodyReader r) throws IOException {
        return new TimeCallFact(r.str(), readPos(r), r.str(), r.enm(TIME_CALL_KINDS));
    }

    private static void writePackageDepFact(BodyWriter w, PackageDepFact p) throws IOException {
        w.str(p.fromPackage());
        w.str(p.toPackage());
        w.str(p.file());
        w.i32(p.line());
    }

    private static PackageDepFact readPackageDepFact(BodyReader r) throws IOException {
        return new PackageDepFact(r.str(), r.str(), r.str(), r.i32());
    }

    private static void writeThrowFact(BodyWriter w, ThrowFact t) throws IOException {
        w.str(t.fromDeclKey());
        writePos(w, t.pos());
        w.list(t.literalParts(), BodyWriter::str);
    }

    private static ThrowFact readThrowFact(BodyReader r) throws IOException {
        return new ThrowFact(r.str(), readPos(r), r.list(BodyReader::str));
    }

    private static void writeMessageMatchFact(BodyWriter w, MessageMatchFact m) throws IOException {
        w.str(m.fromDeclKey());
        writePos(w, m.matchPos());
        w.str(m.matchMethod());
        w.str(m.needle());
        w.bool(m.caseInsensitive());
        w.list(m.tryCalleeKeys(), BodyWriter::str);
        w.list(m.tryDirectThrows(), UnitFactsCodec::writeThrowFact);
    }

    private static MessageMatchFact readMessageMatchFact(BodyReader r) throws IOException {
        return new MessageMatchFact(
                r.str(), readPos(r), r.str(), r.str(), r.bool(),
                r.list(BodyReader::str), r.list(UnitFactsCodec::readThrowFact)
        );
    }

    private static void writeClassStructureFact(BodyWriter w, ClassStructureFact cs) throws IOException {
        w.str(cs.classKey());
        w.bools(
                cs.extendsObject(), cs.isInnerNonStatic(), cs.isSealed(),
                cs.hasSynchronizedMembers(), cs.hasCustomSerialization(),
                cs.hasInstanceInitializerBlock(), cs.hasNativeMethods()
        );
        w.strSet(cs.lombokAnnotations());
        w.list(cs.instanceFields(), UnitFactsCodec::writeFieldStructureFact);
        w.i32s(cs.staticFieldCount(), cs.staticMethodCount(), cs.instanceMethodCount());
        w.list(cs.loggerFields(), UnitFactsCodec::writeLoggerFieldFact);
        w.list(cs.constructors(), UnitFactsCodec::writeCtorStructureFact);
        w.list(cs.accessors(), UnitFactsCodec::writeAccessorFact);
        w.bool(cs.hasBoilerplateEquals());
        writePos(w, cs.equalsPos());
        w.bools(cs.hasBoilerplateHashCode(), cs.hasBoilerplateToString());
        writePos(w, cs.toStringPos());
        w.list(cs.builderCandidates(), UnitFactsCodec::writeBuilderCandidateFact);
    }

    private static ClassStructureFact readClassStructureFact(BodyReader r) throws IOException {
        var classKey = r.str();
        boolean extendsObject = r.bool();
        boolean isInnerNonStatic = r.bool();
        boolean isSealed = r.bool();
        boolean hasSynchronizedMembers = r.bool();
        boolean hasCustomSerialization = r.bool();
        boolean hasInstanceInitializerBlock = r.bool();
        boolean hasNativeMethods = r.bool();
        return new ClassStructureFact(
                classKey, extendsObject, isInnerNonStatic, isSealed,
                hasSynchronizedMembers, hasCustomSerialization, hasInstanceInitializerBlock, hasNativeMethods,
                r.strSet(), r.list(UnitFactsCodec::readFieldStructureFact),
                r.i32(), r.i32(), r.i32(),
                r.list(UnitFactsCodec::readLoggerFieldFact),
                r.list(UnitFactsCodec::readCtorStructureFact),
                r.list(UnitFactsCodec::readAccessorFact),
                r.bool(), readPos(r), r.bool(), r.bool(), readPos(r),
                r.list(UnitFactsCodec::readBuilderCandidateFact)
        );
    }

    private static void writeFieldStructureFact(BodyWriter w, FieldStructureFact f) throws IOException {
        w.str(f.name());
        w.str(f.key());
        w.str(f.typeFq());
        w.enm(f.visibility());
        w.bools(f.isFinal(), f.isVolatile(), f.isTransient(), f.hasInitializer());
        w.strSet(f.lombokAnnotations());
    }

    private static FieldStructureFact readFieldStructureFact(BodyReader r) throws IOException {
        return new FieldStructureFact(
                r.str(), r.str(), r.str(), r.enm(VISIBILITIES),
                r.bool(), r.bool(), r.bool(), r.bool(), r.strSet()
        );
    }

    private static void writeLoggerFieldFact(BodyWriter w, LoggerFieldFact lf) throws IOException {
        w.str(lf.fieldName());
        w.str(lf.fieldKey());
        w.enm(lf.kind());
        writePos(w, lf.pos());
    }

    private static LoggerFieldFact readLoggerFieldFact(BodyReader r) throws IOException {
        return new LoggerFieldFact(r.str(), r.str(), r.enm(LOGGER_KINDS), readPos(r));
    }

    private static void writeCtorStructureFact(BodyWriter w, CtorStructureFact c) throws IOException {
        w.str(c.key());
        w.enm(c.visibility());
        writePos(w, c.pos());
        w.i32(c.paramCount());
        w.bools(
                c.hasAnnotations(), c.hasAnnotatedParams(), c.callsSuperWithArgs(), c.callsThis(),
                c.isEmptyBody(), c.isUnsupportedThrowOnly(), c.isPureFieldAssignment(),
                c.assignsAllRequiredFieldsInOrder(), c.assignsAllLombokFieldsInOrder(),
                c.recordCompatibleCanonical(), c.recordCompatibleDelegating()
        );
    }

    private static CtorStructureFact readCtorStructureFact(BodyReader r) throws IOException {
        var key = r.str();
        var visibility = r.enm(VISIBILITIES);
        var pos = readPos(r);
        int paramCount = r.i32();
        boolean hasAnnotations = r.bool();
        boolean hasAnnotatedParams = r.bool();
        boolean callsSuperWithArgs = r.bool();
        boolean callsThis = r.bool();
        boolean isEmptyBody = r.bool();
        boolean isUnsupportedThrowOnly = r.bool();
        boolean isPureFieldAssignment = r.bool();
        boolean assignsAllRequiredFieldsInOrder = r.bool();
        boolean assignsAllLombokFieldsInOrder = r.bool();
        boolean recordCompatibleCanonical = r.bool();
        boolean recordCompatibleDelegating = r.bool();
        return new CtorStructureFact(
                key, visibility, pos, paramCount,
                hasAnnotations, hasAnnotatedParams, callsSuperWithArgs, callsThis,
                isEmptyBody, isUnsupportedThrowOnly, isPureFieldAssignment,
                assignsAllRequiredFieldsInOrder, assignsAllLombokFieldsInOrder,
                recordCompatibleCanonical, recordCompatibleDelegating
        );
    }

    private static void writeAccessorFact(BodyWriter w, AccessorFact a) throws IOException {
        w.str(a.methodName());
        w.str(a.fieldName());
        w.enm(a.style());
        w.enm(a.visibility());
        w.bools(a.isOverride(), a.hasAnnotations(), a.isSynchronized(), a.typeMatchesField());
        writePos(w, a.pos());
    }

    private static AccessorFact readAccessorFact(BodyReader r) throws IOException {
        return new AccessorFact(
                r.str(), r.str(), r.enm(ACCESSOR_STYLES), r.enm(VISIBILITIES),
                r.bool(), r.bool(), r.bool(), r.bool(), readPos(r)
        );
    }

    private static void writeBuilderCandidateFact(BodyWriter w, BuilderCandidateFact b) throws IOException {
        w.str(b.builderClassKey());
        w.str(b.builderSimpleName());
        writePos(w, b.pos());
        w.i32s(b.matchingFieldCount(), b.setterMethodCount());
    }

    private static BuilderCandidateFact readBuilderCandidateFact(BodyReader r) throws IOException {
        return new BuilderCandidateFact(r.str(), r.str(), readPos(r), r.i32(), r.i32());
    }

    @FunctionalInterface
    private interface ElementWriter<T> {
        void write(BodyWriter w, T item) throws IOException;
    }

    @FunctionalInterface
    private interface ElementReader<T> {
        T read(BodyReader r) throws IOException;
    }

    private static int readBoundedCount(DataInputStream in, int max) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > max) {
            throw new IOException("Corrupt collection size: " + n);
        }
        return n;
    }

    private static byte[] readBoundedBytes(DataInputStream in, int max, String label) throws IOException {
        int len = in.readInt();
        if (len < 0 || len > max) {
            throw new IOException("Corrupt " + label + " length: " + len);
        }
        var buf = in.readNBytes(len);
        if (buf.length != len) {
            throw new EOFException("Truncated " + label);
        }
        return buf;
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class BodyWriter {
        final DataOutputStream out;
        final List<String> strings = new ArrayList<>();
        private final Map<String, Integer> pool = new HashMap<>();

        boolean present(Object value) throws IOException {
            out.writeBoolean(value != null);
            return value != null;
        }

        void bool(boolean value) throws IOException {
            out.writeBoolean(value);
        }

        void bools(boolean... values) throws IOException {
            for (boolean v : values) {
                out.writeBoolean(v);
            }
        }

        void i32(int value) throws IOException {
            out.writeInt(value);
        }

        void i32s(int... values) throws IOException {
            for (int v : values) {
                out.writeInt(v);
            }
        }

        void enm(Enum<?> value) throws IOException {
            out.writeByte(value == null ? -1 : value.ordinal());
        }

        void str(String s) throws IOException {
            if (s == null) {
                out.writeInt(-1);
                return;
            }
            var id = pool.get(s);
            if (id == null) {
                id = strings.size();
                strings.add(s);
                pool.put(s, id);
            }
            out.writeInt(id);
        }

        <T> void list(List<T> items, ElementWriter<T> writer) throws IOException {
            out.writeInt(items.size());
            for (var item : items) {
                writer.write(this, item);
            }
        }

        void strSet(Set<String> set) throws IOException {
            var sorted = set instanceof TreeSet<String> ts ? ts : new TreeSet<>(set);
            out.writeInt(sorted.size());
            for (var s : sorted) {
                str(s);
            }
        }
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class BodyReader {
        final DataInputStream in;
        private final String[] table;

        boolean bool() throws IOException {
            return in.readBoolean();
        }

        int i32() throws IOException {
            return in.readInt();
        }

        <E extends Enum<E>> E enm(E[] values) throws IOException {
            int ord = in.readByte();
            if (ord == -1) return null;
            if (ord < 0 || ord >= values.length) {
                throw new IOException("Corrupt enum ordinal: " + ord);
            }
            return values[ord];
        }

        String str() throws IOException {
            int id = in.readInt();
            if (id == -1) return null;
            if (id < 0 || id >= table.length) {
                throw new IOException("Corrupt string pool id: " + id);
            }
            return table[id];
        }

        String reqStr() throws IOException {
            var s = str();
            if (s == null) {
                throw new IOException("Unexpected null string");
            }
            return s;
        }

        <T> List<T> list(ElementReader<T> reader) throws IOException {
            int n = readBoundedCount(in, MAX_COLLECTION_SIZE);
            if (n == 0) return List.of();
            var out = new ArrayList<T>(n);
            for (int i = 0; i < n; i++) {
                out.add(reader.read(this));
            }
            return List.copyOf(out);
        }

        Set<String> strSet() throws IOException {
            int n = readBoundedCount(in, MAX_COLLECTION_SIZE);
            var out = new TreeSet<String>();
            for (int i = 0; i < n; i++) {
                var s = str();
                if (s != null) out.add(s);
            }
            return out;
        }
    }
}
