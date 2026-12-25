// jakiri-ignore-file[long-file]: one table of matching writers and readers, kept together so that they stay in step
package io.pfaulabs.jakiri.semantic;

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
import org.jspecify.annotations.Nullable;

/// Binary serializer and deserializer for [CachedUnit] entries stored by [UnitCache].
@UtilityClass
final class UnitFactsCodec {
    private static final int HEADER_MAGIC = 0x4A4B5543; // "JKUC"
    private static final int FOOTER_MAGIC = 0x4A4B5545; // "JKUE"
    private static final int MAX_COLLECTION_SIZE = 4_000_000;
    private static final int MAX_STRING_BYTES = 64 * 1024 * 1024;
    private static final int MAX_CLASS_BYTES = 64 * 1024 * 1024;

    static void writeEntry(DataOutputStream fileOut, CachedUnit entry) throws IOException {
        var bodyBytes = new ByteArrayOutputStream(8192);
        var w = new BodyWriter(new DataOutputStream(bodyBytes));

        writeUnitFacts(w, entry.facts());
        var lits = entry.stringLiteralsByFile();
        var sortedLits = lits instanceof TreeMap<String, Set<String>> tm ? tm : new TreeMap<>(lits);
        w.i32(sortedLits.size());
        for (var e : sortedLits.entrySet()) {
            w.str(e.getKey());
            w.strSet(e.getValue());
        }
        w.list(entry.notes(), BodyWriter::str);
        w.str(entry.abiHash());

        var bc = entry.bytecode();
        if (bc.isEmpty()) {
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
        int litCount = readBoundedCount(in, MAX_COLLECTION_SIZE);
        var literals = new TreeMap<String, Set<String>>();
        for (int i = 0; i < litCount; i++) {
            literals.put(r.reqStr(), r.strSet());
        }
        var notes = r.list(BodyReader::reqStr);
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

    private static void writeUnitFacts(BodyWriter w, Facts.UnitFacts u) throws IOException {
        w.str(u.unitId());
        w.str(u.projectPath());
        w.str(u.sourceSet());
        w.bools(u.isTest(), u.isLibrary());
        w.list(u.dependencies(), BodyWriter::str);
        w.list(u.externalArtifacts(), BodyWriter::str);
        w.list(u.testSelections(), BodyWriter::str);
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
        FlowCodec.write(w, u.flow());
    }

    private static Facts.UnitFacts readUnitFacts(BodyReader r) throws IOException {
        return new Facts.UnitFacts(
                r.reqStr(),
                r.reqStr(),
                r.reqStr(),
                r.bool(),
                r.bool(),
                r.list(BodyReader::reqStr),
                r.list(BodyReader::reqStr),
                r.list(BodyReader::reqStr),
                r.list(BodyReader::reqStr),
                r.bool(),
                r.i32(),
                r.bool(),
                r.strSet(),
                r.strSet(),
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
                r.list(UnitFactsCodec::readClassStructureFact),
                FlowCodec.read(r));
    }

    private static void writePos(BodyWriter w, Facts.@Nullable Pos pos) throws IOException {
        w.bool(pos != null);
        if (pos == null) return;
        w.str(pos.file());
        w.i32s(pos.startOffset(), pos.endOffset(), pos.line(), pos.column(), pos.endLine(), pos.endColumn());
    }

    private static Facts.@Nullable Pos readPos(BodyReader r) throws IOException {
        if (!r.bool()) return null;
        return new Facts.Pos(r.reqStr(), r.i32(), r.i32(), r.i32(), r.i32(), r.i32(), r.i32());
    }

    private static Facts.Pos readReqPos(BodyReader r) throws IOException {
        var pos = readPos(r);
        if (pos == null) throw new IOException("Unexpected null Pos");
        return pos;
    }

    private static void writeFileFact(BodyWriter w, Facts.FileFact f) throws IOException {
        w.str(f.path());
        w.str(f.packageName());
        w.i32(f.codeLines());
        w.bools(f.isGenerated(), f.isTestFile());
        w.list(f.directives(), UnitFactsCodec::writeDirectiveFact);
        w.list(f.suppressAnnotations(), UnitFactsCodec::writeSuppressAnnotationFact);
        w.list(f.lineStarts(), BodyWriter::i32);
    }

    private static Facts.FileFact readFileFact(BodyReader r) throws IOException {
        return new Facts.FileFact(
                r.reqStr(),
                r.reqStr(),
                r.i32(),
                r.bool(),
                r.bool(),
                r.list(UnitFactsCodec::readDirectiveFact),
                r.list(UnitFactsCodec::readSuppressAnnotationFact),
                r.list(BodyReader::i32));
    }

    private static void writeDirectiveFact(BodyWriter w, Facts.DirectiveFact d) throws IOException {
        w.enm(d.kind());
        writePos(w, d.pos());
        w.i32s(d.coversStartLine(), d.coversEndLine());
        w.list(d.rules(), BodyWriter::str);
        w.bool(d.malformed());
        w.str(d.malformedNote());
    }

    private static Facts.DirectiveFact readDirectiveFact(BodyReader r) throws IOException {
        return new Facts.DirectiveFact(
                r.enm(Facts.DirectiveKind.class),
                readReqPos(r),
                r.i32(),
                r.i32(),
                r.list(BodyReader::reqStr),
                r.bool(),
                r.str());
    }

    private static void writeSuppressAnnotationFact(BodyWriter w, Facts.SuppressAnnotationFact s) throws IOException {
        writePos(w, s.pos());
        writePos(w, s.coversPos());
        w.list(s.values(), BodyWriter::str);
        w.str(s.adjacentReason());
    }

    private static Facts.SuppressAnnotationFact readSuppressAnnotationFact(BodyReader r) throws IOException {
        return new Facts.SuppressAnnotationFact(readReqPos(r), readReqPos(r), r.list(BodyReader::reqStr), r.str());
    }

    private static void writeTypeFact(BodyWriter w, Facts.@Nullable TypeFact t) throws IOException {
        w.bool(t != null);
        if (t == null) return;
        w.str(t.fqName());
        w.str(t.rawText());
        w.bool(t.isNullableAnnotated());
        writePos(w, t.nullableAnnotationPos());
        w.bools(t.isOptional(), t.isPrimitive());
    }

    private static Facts.@Nullable TypeFact readTypeFact(BodyReader r) throws IOException {
        if (!r.bool()) return null;
        return new Facts.TypeFact(r.reqStr(), r.reqStr(), r.bool(), readPos(r), r.bool(), r.bool());
    }

    private static Facts.TypeFact readReqTypeFact(BodyReader r) throws IOException {
        var t = readTypeFact(r);
        if (t == null) throw new IOException("Unexpected null TypeFact");
        return t;
    }

    private static void writeBodyFact(BodyWriter w, Facts.@Nullable BodyFact b) throws IOException {
        w.bool(b != null);
        if (b == null) return;
        w.bools(b.hasBody(), b.isPassThrough());
        w.str(b.passThroughTargetKey());
        w.str(b.passThroughTargetName());
        w.str(b.passThroughReceiverFieldKey());
        w.bool(b.isFakeImpl());
        w.str(b.fakeReason());
        w.enm(b.returnNullability());
        w.bools(b.hasClockParam(), b.isTestMethod(), b.isMainMethod());
        var code = b.code();
        w.bool(code != null);
        if (code != null) {
            writeCodeFact(w, code);
        }
    }

    private static Facts.@Nullable BodyFact readBodyFact(BodyReader r) throws IOException {
        if (!r.bool()) return null;
        return new Facts.BodyFact(
                r.bool(),
                r.bool(),
                r.str(),
                r.str(),
                r.str(),
                r.bool(),
                r.str(),
                r.enm(Facts.ReturnNullability.class),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool() ? readCodeFact(r) : null);
    }

    private static void writeCodeFact(BodyWriter w, CodeFact code) throws IOException {
        var header = code.header();
        w.str(header.typeBounds());
        w.str(header.lock());
        w.str(header.thrown());
        w.bool(header.isVarArgs());
        w.list(code.nodes(), (out, n) -> {
            out.str(n.kind());
            out.str(n.label());
            out.str(n.type());
            out.i32s(n.local(), n.size(), n.line(), n.endLine());
        });
        w.i32(code.externalTypeOrigins().size());
        for (var e : code.externalTypeOrigins().entrySet()) {
            w.str(e.getKey());
            w.str(e.getValue());
        }
    }

    private static CodeFact readCodeFact(BodyReader r) throws IOException {
        var header = new CodeFact.Header(r.reqStr(), r.reqStr(), r.reqStr(), r.bool());
        var nodes = r.list(
                in -> new CodeFact.Node(in.reqStr(), in.reqStr(), in.reqStr(), in.i32(), in.i32(), in.i32(), in.i32()));
        int count = readBoundedCount(r.in, MAX_COLLECTION_SIZE);
        var origins = new TreeMap<String, String>();
        for (int i = 0; i < count; i++) {
            origins.put(r.reqStr(), r.reqStr());
        }
        return new CodeFact(header, nodes, origins);
    }

    private static void writeDeclFact(BodyWriter w, Facts.DeclFact d) throws IOException {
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
                d.isStatic(),
                d.isAbstract(),
                d.isFinal(),
                d.isSealed(),
                d.isNative(),
                d.isSynthetic(),
                d.isGenerated(),
                d.isOverride(),
                d.hidesSuperMethod(),
                d.isDocumentedTestSeam());
        w.list(d.annotations(), UnitFactsCodec::writeAnnotationFact);
        w.list(d.supertypes(), BodyWriter::str);
        w.list(d.overriddenKeys(), BodyWriter::str);
        writeTypeFact(w, d.returnType());
        w.list(d.params(), UnitFactsCodec::writeParamFact);
        writeTypeFact(w, d.fieldType());
        w.bools(d.initializerPure(), d.initialized());
        writeBodyFact(w, d.body());
    }

    private static Facts.DeclFact readDeclFact(BodyReader r) throws IOException {
        return new Facts.DeclFact(
                r.reqStr(),
                r.enm(Facts.DeclKind.class),
                r.reqStr(),
                r.reqStr(),
                r.str(),
                r.str(),
                r.reqStr(),
                readReqPos(r),
                readReqPos(r),
                r.enm(Facts.Visibility.class),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.list(UnitFactsCodec::readAnnotationFact),
                r.list(BodyReader::reqStr),
                r.list(BodyReader::reqStr),
                readTypeFact(r),
                r.list(UnitFactsCodec::readParamFact),
                readTypeFact(r),
                r.bool(),
                r.bool(),
                readBodyFact(r));
    }

    private static void writeAnnotationFact(BodyWriter w, Facts.AnnotationFact a) throws IOException {
        w.str(a.fqName());
        w.str(a.simpleName());
        w.list(a.metaAnnotationFqNames(), BodyWriter::str);
        w.i32(a.attrStrings().size());
        for (var e : a.attrStrings().entrySet()) {
            w.str(e.getKey());
            w.list(e.getValue(), BodyWriter::str);
        }
        w.list(a.settings(), BodyWriter::str);
    }

    private static Facts.AnnotationFact readAnnotationFact(BodyReader r) throws IOException {
        var fq = r.reqStr();
        var simple = r.reqStr();
        var meta = r.list(BodyReader::reqStr);
        int attrCount = readBoundedCount(r.in, MAX_COLLECTION_SIZE);
        var attrs = attrCount == 0 ? Map.<String, List<String>>of() : new TreeMap<String, List<String>>();
        for (int i = 0; i < attrCount; i++) {
            attrs.put(r.reqStr(), r.list(BodyReader::reqStr));
        }
        return new Facts.AnnotationFact(fq, simple, meta, attrs, r.list(BodyReader::reqStr));
    }

    private static void writeParamFact(BodyWriter w, Facts.ParamFact p) throws IOException {
        w.str(p.name());
        w.i32(p.index());
        writeTypeFact(w, p.type());
        writePos(w, p.pos());
        w.list(p.annotationFqNames(), BodyWriter::str);
        w.list(p.metaAnnotationFqNames(), BodyWriter::str);
        w.list(p.annotationTexts(), BodyWriter::str);
        w.list(p.branches(), (bw, b) -> {
            bw.enm(b.kind());
            writePos(bw, b.pos());
        });
    }

    private static Facts.ParamFact readParamFact(BodyReader r) throws IOException {
        return new Facts.ParamFact(
                r.reqStr(),
                r.i32(),
                readReqTypeFact(r),
                readReqPos(r),
                r.list(BodyReader::reqStr),
                r.list(BodyReader::reqStr),
                r.list(BodyReader::reqStr),
                r.list(br -> new Facts.BranchFact(br.enm(Facts.BranchKind.class), readReqPos(br))));
    }

    private static void writeRefFact(BodyWriter w, Facts.RefFact ref) throws IOException {
        w.str(ref.fromDeclKey());
        w.str(ref.targetKey());
        w.str(ref.targetOwnerFqName());
        w.enm(ref.kind());
        writePos(w, ref.pos());
        writePos(w, ref.statementPos());
        w.bool(ref.writePure());
    }

    private static Facts.RefFact readRefFact(BodyReader r) throws IOException {
        return new Facts.RefFact(
                r.str(), r.reqStr(), r.reqStr(), r.enm(Facts.RefKind.class), readReqPos(r), readPos(r), r.bool());
    }

    private static void writeCallFact(BodyWriter w, Facts.CallFact c) throws IOException {
        w.str(c.fromDeclKey());
        w.str(c.targetKey());
        w.list(c.argNullabilities(), BodyWriter::enm);
        w.list(c.argValues(), (bw, a) -> {
            bw.str(a.constant());
            bw.i32(a.forwardedParam());
        });
        w.str(c.mockedTypeFqName());
        w.list(c.boundMethodArgs(), (bw, b) -> {
            bw.i32(b.paramIndex());
            bw.str(b.receiverKey());
            bw.str(b.receiverTypeFq());
            bw.str(b.methodName());
        });
        writePos(w, c.pos());
    }

    private static Facts.CallFact readCallFact(BodyReader r) throws IOException {
        return new Facts.CallFact(
                r.str(),
                r.reqStr(),
                r.list(br -> br.enm(Facts.ArgNullability.class)),
                r.list(br -> new Facts.ArgValue(br.str(), br.i32())),
                r.str(),
                r.list(br -> new Facts.BoundMethodArg(br.i32(), br.reqStr(), br.reqStr(), br.reqStr())),
                readReqPos(r));
    }

    private static void writeCatchFact(BodyWriter w, Facts.CatchFact c) throws IOException {
        w.str(c.fromDeclKey());
        writePos(w, c.pos());
        w.list(c.caughtTypes(), BodyWriter::str);
        w.str(c.varName());
        w.bools(
                c.isEmpty(),
                c.emptyHasIntentComment(),
                c.onlyLogs(),
                c.hasLoggingCall(),
                c.logsExceptionObject(),
                c.printsToConsole(),
                c.returnsFallback());
        w.str(c.fallbackText());
        w.bools(c.restoresInterrupt(), c.rethrows(), c.isInterruptedException());
        writePos(w, c.erasedThrowPos());
        w.str(c.erasedThrownType());
        w.bools(
                c.reWrapsUnchecked(),
                c.inParseProbeHelper(),
                c.hasErrorHandlerCall(),
                c.erasedUsesMessage(),
                c.inCleanupOrBoundary(),
                c.inPureCleanup());
    }

    private static Facts.CatchFact readCatchFact(BodyReader r) throws IOException {
        return new Facts.CatchFact(
                r.str(),
                readReqPos(r),
                r.list(BodyReader::reqStr),
                r.reqStr(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.str(),
                r.bool(),
                r.bool(),
                r.bool(),
                readPos(r),
                r.str(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool());
    }

    private static void writeBlockingCallFact(BodyWriter w, Facts.BlockingCallFact b) throws IOException {
        w.str(b.fromDeclKey());
        writePos(w, b.pos());
        w.str(b.calleeFqName());
        w.enm(b.asyncContext());
        w.bools(b.onBlockingScheduler(), b.onVirtualThread());
    }

    private static Facts.BlockingCallFact readBlockingCallFact(BodyReader r) throws IOException {
        return new Facts.BlockingCallFact(
                r.str(), readReqPos(r), r.reqStr(), r.enm(Facts.AsyncContext.class), r.bool(), r.bool());
    }

    private static void writeTimeCallFact(BodyWriter w, Facts.TimeCallFact t) throws IOException {
        w.str(t.fromDeclKey());
        writePos(w, t.pos());
        w.str(t.calleeFqName());
        w.enm(t.kind());
    }

    private static Facts.TimeCallFact readTimeCallFact(BodyReader r) throws IOException {
        return new Facts.TimeCallFact(r.str(), readReqPos(r), r.reqStr(), r.enm(Facts.TimeCallKind.class));
    }

    private static void writePackageDepFact(BodyWriter w, Facts.PackageDepFact p) throws IOException {
        w.str(p.fromPackage());
        w.str(p.toPackage());
        w.str(p.file());
        w.i32(p.line());
    }

    private static Facts.PackageDepFact readPackageDepFact(BodyReader r) throws IOException {
        return new Facts.PackageDepFact(r.reqStr(), r.reqStr(), r.reqStr(), r.i32());
    }

    private static void writeThrowFact(BodyWriter w, Facts.ThrowFact t) throws IOException {
        w.str(t.fromDeclKey());
        writePos(w, t.pos());
        w.list(t.literalParts(), BodyWriter::str);
    }

    private static Facts.ThrowFact readThrowFact(BodyReader r) throws IOException {
        return new Facts.ThrowFact(r.str(), readReqPos(r), r.list(BodyReader::reqStr));
    }

    private static void writeMessageMatchFact(BodyWriter w, Facts.MessageMatchFact m) throws IOException {
        w.str(m.fromDeclKey());
        writePos(w, m.matchPos());
        w.str(m.matchMethod());
        w.str(m.needle());
        w.bool(m.caseInsensitive());
        w.list(m.tryCalleeKeys(), BodyWriter::str);
        w.list(m.tryDirectThrows(), UnitFactsCodec::writeThrowFact);
    }

    private static Facts.MessageMatchFact readMessageMatchFact(BodyReader r) throws IOException {
        return new Facts.MessageMatchFact(
                r.str(),
                readReqPos(r),
                r.reqStr(),
                r.reqStr(),
                r.bool(),
                r.list(BodyReader::reqStr),
                r.list(UnitFactsCodec::readThrowFact));
    }

    private static void writeClassStructureFact(BodyWriter w, Facts.ClassStructureFact cs) throws IOException {
        w.str(cs.classKey());
        w.bools(
                cs.extendsObject(),
                cs.isInnerNonStatic(),
                cs.hasSynchronizedMembers(),
                cs.hasCustomSerialization(),
                cs.hasInstanceInitializerBlock(),
                cs.hasNativeMethods());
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

    private static Facts.ClassStructureFact readClassStructureFact(BodyReader r) throws IOException {
        return new Facts.ClassStructureFact(
                r.reqStr(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.strSet(),
                r.list(UnitFactsCodec::readFieldStructureFact),
                r.i32(),
                r.i32(),
                r.i32(),
                r.list(UnitFactsCodec::readLoggerFieldFact),
                r.list(UnitFactsCodec::readCtorStructureFact),
                r.list(UnitFactsCodec::readAccessorFact),
                r.bool(),
                readPos(r),
                r.bool(),
                r.bool(),
                readPos(r),
                r.list(UnitFactsCodec::readBuilderCandidateFact));
    }

    private static void writeFieldStructureFact(BodyWriter w, Facts.FieldStructureFact f) throws IOException {
        w.str(f.name());
        w.str(f.key());
        w.str(f.typeFq());
        w.enm(f.visibility());
        w.bools(f.isFinal(), f.isVolatile(), f.isTransient(), f.hasInitializer());
        w.strSet(f.lombokAnnotations());
    }

    private static Facts.FieldStructureFact readFieldStructureFact(BodyReader r) throws IOException {
        return new Facts.FieldStructureFact(
                r.reqStr(),
                r.reqStr(),
                r.reqStr(),
                r.enm(Facts.Visibility.class),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.strSet());
    }

    private static void writeLoggerFieldFact(BodyWriter w, Facts.LoggerFieldFact lf) throws IOException {
        w.str(lf.fieldName());
        w.str(lf.fieldKey());
        w.enm(lf.kind());
        writePos(w, lf.pos());
    }

    private static Facts.LoggerFieldFact readLoggerFieldFact(BodyReader r) throws IOException {
        return new Facts.LoggerFieldFact(r.reqStr(), r.reqStr(), r.enm(Facts.LoggerKind.class), readReqPos(r));
    }

    private static void writeCtorStructureFact(BodyWriter w, Facts.CtorStructureFact c) throws IOException {
        w.str(c.key());
        w.enm(c.visibility());
        writePos(w, c.pos());
        w.i32(c.paramCount());
        w.bools(
                c.hasAnnotations(),
                c.hasAnnotatedParams(),
                c.callsSuperWithArgs(),
                c.callsThis(),
                c.isEmptyBody(),
                c.isUnsupportedThrowOnly(),
                c.isPureFieldAssignment(),
                c.assignsAllRequiredFieldsInOrder(),
                c.assignsAllLombokFieldsInOrder(),
                c.recordCompatibleCanonical(),
                c.recordCompatibleDelegating());
    }

    private static Facts.CtorStructureFact readCtorStructureFact(BodyReader r) throws IOException {
        return new Facts.CtorStructureFact(
                r.reqStr(),
                r.enm(Facts.Visibility.class),
                readReqPos(r),
                r.i32(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool());
    }

    private static void writeAccessorFact(BodyWriter w, Facts.AccessorFact a) throws IOException {
        w.str(a.methodName());
        w.str(a.fieldName());
        w.enm(a.style());
        w.enm(a.visibility());
        w.bools(a.isOverride(), a.hasAnnotations(), a.isSynchronized(), a.typeMatchesField());
        writePos(w, a.pos());
    }

    private static Facts.AccessorFact readAccessorFact(BodyReader r) throws IOException {
        return new Facts.AccessorFact(
                r.reqStr(),
                r.reqStr(),
                r.enm(Facts.AccessorStyle.class),
                r.enm(Facts.Visibility.class),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                readReqPos(r));
    }

    private static void writeBuilderCandidateFact(BodyWriter w, Facts.BuilderCandidateFact b) throws IOException {
        w.str(b.builderClassKey());
        w.str(b.builderSimpleName());
        writePos(w, b.pos());
        w.i32s(b.matchingFieldCount(), b.setterMethodCount());
    }

    private static Facts.BuilderCandidateFact readBuilderCandidateFact(BodyReader r) throws IOException {
        return new Facts.BuilderCandidateFact(r.reqStr(), r.reqStr(), readReqPos(r), r.i32(), r.i32());
    }

    @FunctionalInterface
    interface ElementWriter<T> {
        void write(BodyWriter w, T item) throws IOException;
    }

    @FunctionalInterface
    interface ElementReader<T> {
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

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    static final class BodyWriter {
        final DataOutputStream out;
        final List<String> strings = new ArrayList<>();
        private final Map<String, Integer> pool = new HashMap<>();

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
            str(value.name());
        }

        void str(@Nullable String s) throws IOException {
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

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    static final class BodyReader {
        final DataInputStream in;
        private final String[] table;

        boolean bool() throws IOException {
            return in.readBoolean();
        }

        int i32() throws IOException {
            return in.readInt();
        }

        <E extends Enum<E>> E enm(Class<E> type) throws IOException {
            var name = reqStr();
            try {
                return Enum.valueOf(type, name);
            } catch (IllegalArgumentException e) {
                throw new IOException("Corrupt enum name " + name + " for " + type.getSimpleName(), e);
            }
        }

        @Nullable String str() throws IOException {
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
