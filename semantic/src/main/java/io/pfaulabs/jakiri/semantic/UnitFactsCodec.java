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
        writeStringSet(w, entry.stringLiteralFqNames());
        writeList(w, entry.notes(), BodyWriter::writeStr);
        w.writeStr(entry.abiHash());

        Map<String, byte[]> bc = entry.bytecode();
        if (bc == null || bc.isEmpty()) {
            w.out.writeInt(0);
        } else {
            Map<String, byte[]> sorted = bc instanceof TreeMap<String, byte[]> tm ? tm : new TreeMap<>(bc);
            w.out.writeInt(sorted.size());
            for (var e : sorted.entrySet()) {
                w.writeStr(e.getKey());
                byte[] bytes = e.getValue();
                w.out.writeInt(bytes.length);
                w.out.write(bytes);
            }
        }
        w.out.writeInt(FOOTER_MAGIC);
        w.out.flush();

        // Write header + string table + body
        fileOut.writeInt(HEADER_MAGIC);
        fileOut.writeInt(UnitCache.CACHE_FORMAT_VERSION);
        List<String> pool = w.strings;
        fileOut.writeInt(pool.size());
        for (int i = 0, n = pool.size(); i < n; i++) {
            byte[] utf8 = pool.get(i).getBytes(StandardCharsets.UTF_8);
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
        String[] table = new String[poolSize];
        for (int i = 0; i < poolSize; i++) {
            table[i] = new String(readBoundedBytes(in, MAX_STRING_BYTES, "string table"), StandardCharsets.UTF_8);
        }

        var r = new BodyReader(in, table);
        UnitFacts facts = readUnitFacts(r);
        Set<String> literals = readStringSet(r);
        List<String> notes = readList(r, BodyReader::readStr);
        String abiHash = r.readStr();
        if (abiHash == null) {
            abiHash = "";
        }

        int bcCount = readBoundedCount(in, MAX_COLLECTION_SIZE);
        Map<String, byte[]> bytecode = bcCount == 0 ? Map.of() : new TreeMap<>();
        for (int i = 0; i < bcCount; i++) {
            String className = r.readRequiredStr();
            bytecode.put(className, readBoundedBytes(in, MAX_CLASS_BYTES, "bytecode"));
        }
        if (in.readInt() != FOOTER_MAGIC) {
            throw new IOException("Invalid cache footer magic");
        }
        return new CachedUnit(facts, literals, notes, abiHash, bytecode);
    }

    private static void writeUnitFacts(BodyWriter w, UnitFacts u) throws IOException {
        w.writeStr(u.unitId());
        w.writeStr(u.projectPath());
        w.writeStr(u.sourceSet());
        w.out.writeBoolean(u.isTest());
        w.out.writeBoolean(u.isLibrary());
        writeList(w, u.dependencies(), BodyWriter::writeStr);
        writeList(w, u.externalArtifacts(), BodyWriter::writeStr);
        writeList(w, u.classpathJarNames(), BodyWriter::writeStr);
        w.out.writeBoolean(u.hasLombok());
        w.out.writeInt(u.effectiveLanguageLevel());
        w.out.writeBoolean(u.hasModuleInfo());
        writeStringSet(w, u.jpmsExportedPackages());
        writeStringSet(w, u.jpmsServiceProviders());
        writeList(w, u.files(), UnitFactsCodec::writeFileFact);
        writeList(w, u.declarations(), UnitFactsCodec::writeDeclFact);
        writeList(w, u.references(), UnitFactsCodec::writeRefFact);
        writeList(w, u.calls(), UnitFactsCodec::writeCallFact);
        writeList(w, u.catches(), UnitFactsCodec::writeCatchFact);
        writeList(w, u.blockingCalls(), UnitFactsCodec::writeBlockingCallFact);
        writeList(w, u.timeCalls(), UnitFactsCodec::writeTimeCallFact);
        writeList(w, u.packageDeps(), UnitFactsCodec::writePackageDepFact);
        writeList(w, u.throwSites(), UnitFactsCodec::writeThrowFact);
        writeList(w, u.messageMatches(), UnitFactsCodec::writeMessageMatchFact);
        writeList(w, u.classStructures(), UnitFactsCodec::writeClassStructureFact);
    }

    private static UnitFacts readUnitFacts(BodyReader r) throws IOException {
        return new UnitFacts(
                r.readRequiredStr(),
                r.readRequiredStr(),
                r.readRequiredStr(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                readList(r, BodyReader::readStr),
                readList(r, BodyReader::readStr),
                readList(r, BodyReader::readStr),
                r.in.readBoolean(),
                r.in.readInt(),
                r.in.readBoolean(),
                readStringSet(r),
                readStringSet(r),
                readList(r, UnitFactsCodec::readFileFact),
                readList(r, UnitFactsCodec::readDeclFact),
                readList(r, UnitFactsCodec::readRefFact),
                readList(r, UnitFactsCodec::readCallFact),
                readList(r, UnitFactsCodec::readCatchFact),
                readList(r, UnitFactsCodec::readBlockingCallFact),
                readList(r, UnitFactsCodec::readTimeCallFact),
                readList(r, UnitFactsCodec::readPackageDepFact),
                readList(r, UnitFactsCodec::readThrowFact),
                readList(r, UnitFactsCodec::readMessageMatchFact),
                readList(r, UnitFactsCodec::readClassStructureFact)
        );
    }

    private static void writePos(BodyWriter w, Pos pos) throws IOException {
        if (pos == null) {
            w.out.writeBoolean(false);
            return;
        }
        w.out.writeBoolean(true);
        w.writeStr(pos.file());
        w.out.writeInt(pos.startOffset());
        w.out.writeInt(pos.endOffset());
        w.out.writeInt(pos.line());
        w.out.writeInt(pos.column());
        w.out.writeInt(pos.endLine());
        w.out.writeInt(pos.endColumn());
    }

    private static Pos readPos(BodyReader r) throws IOException {
        if (!r.in.readBoolean()) {
            return null;
        }
        return new Pos(
                r.readStr(),
                r.in.readInt(),
                r.in.readInt(),
                r.in.readInt(),
                r.in.readInt(),
                r.in.readInt(),
                r.in.readInt()
        );
    }

    private static void writeFileFact(BodyWriter w, FileFact f) throws IOException {
        w.writeStr(f.path());
        w.writeStr(f.packageName());
        w.out.writeInt(f.codeLines());
        w.out.writeBoolean(f.isGenerated());
        w.out.writeBoolean(f.isTestFile());
        writeList(w, f.directives(), (bw, d) -> {
            writeEnum(bw.out, d.kind());
            writePos(bw, d.pos());
            bw.out.writeInt(d.coversStartLine());
            bw.out.writeInt(d.coversEndLine());
            writeList(bw, d.rules(), BodyWriter::writeStr);
            bw.out.writeBoolean(d.malformed());
            bw.writeStr(d.malformedNote());
        });
        writeList(w, f.suppressAnnotations(), (bw, s) -> {
            writePos(bw, s.pos());
            writePos(bw, s.coversPos());
            writeList(bw, s.values(), BodyWriter::writeStr);
            bw.writeStr(s.adjacentReason());
        });
    }

    private static FileFact readFileFact(BodyReader r) throws IOException {
        return new FileFact(
                r.readStr(),
                r.readStr(),
                r.in.readInt(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                readList(r, br -> new DirectiveFact(
                        readEnum(br.in, DIRECTIVE_KINDS),
                        readPos(br),
                        br.in.readInt(),
                        br.in.readInt(),
                        readList(br, BodyReader::readStr),
                        br.in.readBoolean(),
                        br.readStr()
                )),
                readList(r, br -> new SuppressAnnotationFact(
                        readPos(br),
                        readPos(br),
                        readList(br, BodyReader::readStr),
                        br.readStr()
                ))
        );
    }

    private static void writeTypeFact(BodyWriter w, TypeFact t) throws IOException {
        if (t == null) {
            w.out.writeBoolean(false);
            return;
        }
        w.out.writeBoolean(true);
        w.writeStr(t.fqName());
        w.writeStr(t.rawText());
        w.out.writeBoolean(t.isNullableAnnotated());
        writePos(w, t.nullableAnnotationPos());
        w.out.writeBoolean(t.isOptional());
        w.out.writeBoolean(t.isPrimitive());
    }

    private static TypeFact readTypeFact(BodyReader r) throws IOException {
        if (!r.in.readBoolean()) {
            return null;
        }
        return new TypeFact(
                r.readStr(),
                r.readStr(),
                r.in.readBoolean(),
                readPos(r),
                r.in.readBoolean(),
                r.in.readBoolean()
        );
    }

    private static void writeBodyFact(BodyWriter w, BodyFact b) throws IOException {
        if (b == null) {
            w.out.writeBoolean(false);
            return;
        }
        w.out.writeBoolean(true);
        w.out.writeBoolean(b.hasBody());
        w.out.writeBoolean(b.isPassThrough());
        w.writeStr(b.passThroughTargetKey());
        w.writeStr(b.passThroughTargetName());
        w.writeStr(b.passThroughReceiverFieldKey());
        w.out.writeBoolean(b.isFakeImpl());
        w.writeStr(b.fakeReason());
        writeEnum(w.out, b.returnNullability());
        w.out.writeBoolean(b.hasClockParam());
        w.out.writeBoolean(b.isTestMethod());
        w.out.writeBoolean(b.isMainMethod());
        CloneFact cf = b.cloneFact();
        w.out.writeBoolean(cf != null);
        if (cf != null) {
            w.writeStr(cf.hash());
            w.out.writeInt(cf.nodeCount());
            w.out.writeInt(cf.statementCount());
            w.out.writeInt(cf.externalTypeOrigins().size());
            for (var e : cf.externalTypeOrigins().entrySet()) {
                w.writeStr(e.getKey());
                w.writeStr(e.getValue());
            }
        }
    }

    private static BodyFact readBodyFact(BodyReader r) throws IOException {
        if (!r.in.readBoolean()) return null;
        return new BodyFact(
                r.in.readBoolean(), r.in.readBoolean(), r.readStr(), r.readStr(), r.readStr(),
                r.in.readBoolean(), r.readStr(), readEnum(r.in, RETURN_NULLABILITIES),
                r.in.readBoolean(), r.in.readBoolean(), r.in.readBoolean(),
                r.in.readBoolean() ? readCloneFact(r) : null
        );
    }

    private static CloneFact readCloneFact(BodyReader r) throws IOException {
        var hash = r.readStr();
        int nodes = r.in.readInt(), stmts = r.in.readInt(), count = readBoundedCount(r.in, MAX_COLLECTION_SIZE);
        if (count == 0) return new CloneFact(hash, nodes, stmts, Map.of());
        var origins = new TreeMap<String, String>();
        for (var i = 0; i < count; i++) {
            var k = r.readStr();
            var v = r.readStr();
            if (k != null && v != null) origins.put(k, v);
        }
        return new CloneFact(hash, nodes, stmts, origins);
    }

    private static void writeDeclFact(BodyWriter w, DeclFact d) throws IOException {
        w.writeStr(d.key());
        writeEnum(w.out, d.kind());
        w.writeStr(d.name());
        w.writeStr(d.fqName());
        w.writeStr(d.ownerKey());
        w.writeStr(d.ownerFqName());
        w.writeStr(d.packageName());
        writePos(w, d.pos());
        writePos(w, d.declPos());
        writeEnum(w.out, d.visibility());
        w.out.writeBoolean(d.isStatic());
        w.out.writeBoolean(d.isAbstract());
        w.out.writeBoolean(d.isFinal());
        w.out.writeBoolean(d.isNative());
        w.out.writeBoolean(d.isSynthetic());
        w.out.writeBoolean(d.isGenerated());
        w.out.writeBoolean(d.isOverride());
        writeList(w, d.annotations(), (bw, a) -> {
            bw.writeStr(a.fqName());
            bw.writeStr(a.simpleName());
            writeList(bw, a.metaAnnotationFqNames(), BodyWriter::writeStr);
            bw.out.writeInt(a.attrStrings().size());
            for (var e : a.attrStrings().entrySet()) {
                bw.writeStr(e.getKey());
                writeList(bw, e.getValue(), BodyWriter::writeStr);
            }
        });
        writeList(w, d.supertypes(), BodyWriter::writeStr);
        writeList(w, d.overriddenKeys(), BodyWriter::writeStr);
        writeTypeFact(w, d.returnType());
        writeList(w, d.params(), (bw, p) -> {
            bw.writeStr(p.name());
            bw.out.writeInt(p.index());
            writeTypeFact(bw, p.type());
            writePos(bw, p.pos());
            writeList(bw, p.annotationFqNames(), BodyWriter::writeStr);
            writeList(bw, p.metaAnnotationFqNames(), BodyWriter::writeStr);
        });
        writeTypeFact(w, d.fieldType());
        w.out.writeBoolean(d.initializerPure());
        writeBodyFact(w, d.body());
    }

    private static DeclFact readDeclFact(BodyReader r) throws IOException {
        return new DeclFact(
                r.readStr(),
                readEnum(r.in, DECL_KINDS),
                r.readStr(),
                r.readStr(),
                r.readStr(),
                r.readStr(),
                r.readStr(),
                readPos(r),
                readPos(r),
                readEnum(r.in, VISIBILITIES),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                readList(r, br -> {
                    var fq = br.readStr();
                    var simple = br.readStr();
                    var meta = readList(br, BodyReader::readStr);
                    var attrCount = br.in.readInt();
                    var attrs = new TreeMap<String, List<String>>();
                    for (var i = 0; i < attrCount; i++) {
                        attrs.put(br.readStr(), readList(br, BodyReader::readStr));
                    }
                    return new AnnotationFact(fq, simple, meta, attrs);
                }),
                readList(r, BodyReader::readStr),
                readList(r, BodyReader::readStr),
                readTypeFact(r),
                readList(r, br -> new ParamFact(
                        br.readStr(), br.in.readInt(), readTypeFact(br), readPos(br),
                        readList(br, BodyReader::readStr),
                        readList(br, BodyReader::readStr))),
                readTypeFact(r),
                r.in.readBoolean(),
                readBodyFact(r)
        );
    }

    private static void writeRefFact(BodyWriter w, RefFact ref) throws IOException {
        w.writeStr(ref.fromDeclKey());
        w.writeStr(ref.targetKey());
        w.writeStr(ref.targetOwnerFqName());
        writeEnum(w.out, ref.kind());
        writePos(w, ref.pos());
        writePos(w, ref.statementPos());
        w.out.writeBoolean(ref.writePure());
    }

    private static RefFact readRefFact(BodyReader r) throws IOException {
        return new RefFact(
                r.readStr(), r.readStr(), r.readStr(),
                readEnum(r.in, REF_KINDS), readPos(r), readPos(r), r.in.readBoolean()
        );
    }

    private static void writeCallFact(BodyWriter w, CallFact c) throws IOException {
        w.writeStr(c.targetKey());
        writeList(w, c.argNullabilities(), (bw, an) -> writeEnum(bw.out, an));
        w.writeStr(c.mockedTypeFqName());
    }

    private static CallFact readCallFact(BodyReader r) throws IOException {
        return new CallFact(
                r.readStr(),
                readList(r, br -> readEnum(br.in, ARG_NULLABILITIES)),
                r.readStr()
        );
    }

    private static void writeCatchFact(BodyWriter w, CatchFact c) throws IOException {
        w.writeStr(c.fromDeclKey());
        writePos(w, c.pos());
        writeList(w, c.caughtTypes(), BodyWriter::writeStr);
        w.writeStr(c.varName());
        w.out.writeBoolean(c.isEmpty());
        w.out.writeBoolean(c.emptyHasIntentComment());
        w.out.writeBoolean(c.onlyLogs());
        w.out.writeBoolean(c.hasLoggingCall());
        w.out.writeBoolean(c.logsExceptionObject());
        w.out.writeBoolean(c.printsToConsole());
        w.out.writeBoolean(c.returnsFallback());
        w.writeStr(c.fallbackText());
        w.out.writeBoolean(c.restoresInterrupt());
        w.out.writeBoolean(c.rethrows());
        w.out.writeBoolean(c.isInterruptedException());
        writePos(w, c.erasedThrowPos());
        w.writeStr(c.erasedThrownType());
        w.out.writeBoolean(c.reWrapsUnchecked());
        w.out.writeBoolean(c.inParseProbeHelper());
        w.out.writeBoolean(c.hasErrorHandlerCall());
        w.out.writeBoolean(c.erasedUsesMessage());
        w.out.writeBoolean(c.inCleanupOrBoundary());
    }

    private static CatchFact readCatchFact(BodyReader r) throws IOException {
        return new CatchFact(
                r.readStr(),
                readPos(r),
                readList(r, BodyReader::readStr),
                r.readStr(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.readStr(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                readPos(r),
                r.readStr(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean()
        );
    }

    private static void writeBlockingCallFact(BodyWriter w, BlockingCallFact b) throws IOException {
        w.writeStr(b.fromDeclKey());
        writePos(w, b.pos());
        w.writeStr(b.calleeFqName());
        writeEnum(w.out, b.asyncContext());
        w.out.writeBoolean(b.onBlockingScheduler());
        w.out.writeBoolean(b.onVirtualThread());
    }

    private static BlockingCallFact readBlockingCallFact(BodyReader r) throws IOException {
        return new BlockingCallFact(
                r.readStr(), readPos(r), r.readStr(),
                readEnum(r.in, ASYNC_CONTEXTS), r.in.readBoolean(), r.in.readBoolean()
        );
    }

    private static void writeTimeCallFact(BodyWriter w, TimeCallFact t) throws IOException {
        w.writeStr(t.fromDeclKey());
        writePos(w, t.pos());
        w.writeStr(t.calleeFqName());
        writeEnum(w.out, t.kind());
    }

    private static TimeCallFact readTimeCallFact(BodyReader r) throws IOException {
        return new TimeCallFact(r.readStr(), readPos(r), r.readStr(), readEnum(r.in, TIME_CALL_KINDS));
    }

    private static void writePackageDepFact(BodyWriter w, PackageDepFact p) throws IOException {
        w.writeStr(p.fromPackage());
        w.writeStr(p.toPackage());
        w.writeStr(p.file());
        w.out.writeInt(p.line());
    }

    private static PackageDepFact readPackageDepFact(BodyReader r) throws IOException {
        return new PackageDepFact(r.readStr(), r.readStr(), r.readStr(), r.in.readInt());
    }

    private static void writeThrowFact(BodyWriter w, ThrowFact t) throws IOException {
        w.writeStr(t.fromDeclKey());
        writePos(w, t.pos());
        writeList(w, t.literalParts(), BodyWriter::writeStr);
    }

    private static ThrowFact readThrowFact(BodyReader r) throws IOException {
        return new ThrowFact(r.readStr(), readPos(r), readList(r, BodyReader::readStr));
    }

    private static void writeMessageMatchFact(BodyWriter w, MessageMatchFact m) throws IOException {
        w.writeStr(m.fromDeclKey());
        writePos(w, m.matchPos());
        w.writeStr(m.matchMethod());
        w.writeStr(m.needle());
        w.out.writeBoolean(m.caseInsensitive());
        writeList(w, m.tryCalleeKeys(), BodyWriter::writeStr);
        writeList(w, m.tryDirectThrows(), UnitFactsCodec::writeThrowFact);
    }

    private static MessageMatchFact readMessageMatchFact(BodyReader r) throws IOException {
        return new MessageMatchFact(
                r.readStr(),
                readPos(r),
                r.readStr(),
                r.readStr(),
                r.in.readBoolean(),
                readList(r, BodyReader::readStr),
                readList(r, UnitFactsCodec::readThrowFact)
        );
    }

    private static void writeClassStructureFact(BodyWriter w, ClassStructureFact cs) throws IOException {
        w.writeStr(cs.classKey());
        w.out.writeBoolean(cs.extendsObject());
        w.out.writeBoolean(cs.isInnerNonStatic());
        w.out.writeBoolean(cs.isSealed());
        w.out.writeBoolean(cs.hasSynchronizedMembers());
        w.out.writeBoolean(cs.hasCustomSerialization());
        w.out.writeBoolean(cs.hasInstanceInitializerBlock());
        w.out.writeBoolean(cs.hasNativeMethods());
        writeStringSet(w, cs.lombokAnnotations());
        writeList(w, cs.instanceFields(), (bw, f) -> {
            bw.writeStr(f.name());
            bw.writeStr(f.key());
            bw.writeStr(f.typeFq());
            writeEnum(bw.out, f.visibility());
            bw.out.writeBoolean(f.isFinal());
            bw.out.writeBoolean(f.isVolatile());
            bw.out.writeBoolean(f.isTransient());
            bw.out.writeBoolean(f.hasInitializer());
            writeStringSet(bw, f.lombokAnnotations());
        });
        w.out.writeInt(cs.staticFieldCount());
        w.out.writeInt(cs.staticMethodCount());
        w.out.writeInt(cs.instanceMethodCount());
        writeList(w, cs.loggerFields(), (bw, lf) -> {
            bw.writeStr(lf.fieldName());
            bw.writeStr(lf.fieldKey());
            writeEnum(bw.out, lf.kind());
            writePos(bw, lf.pos());
        });
        writeList(w, cs.constructors(), (bw, c) -> {
            bw.writeStr(c.key());
            writeEnum(bw.out, c.visibility());
            writePos(bw, c.pos());
            bw.out.writeInt(c.paramCount());
            bw.out.writeBoolean(c.hasAnnotations());
            bw.out.writeBoolean(c.hasAnnotatedParams());
            bw.out.writeBoolean(c.callsSuperWithArgs());
            bw.out.writeBoolean(c.callsThis());
            bw.out.writeBoolean(c.isEmptyBody());
            bw.out.writeBoolean(c.isUnsupportedThrowOnly());
            bw.out.writeBoolean(c.isPureFieldAssignment());
            bw.out.writeBoolean(c.assignsAllRequiredFieldsInOrder());
            bw.out.writeBoolean(c.assignsAllLombokFieldsInOrder());
            bw.out.writeBoolean(c.recordCompatibleCanonical());
            bw.out.writeBoolean(c.recordCompatibleDelegating());
        });
        writeList(w, cs.accessors(), (bw, a) -> {
            bw.writeStr(a.methodName());
            bw.writeStr(a.fieldName());
            writeEnum(bw.out, a.style());
            writeEnum(bw.out, a.visibility());
            bw.out.writeBoolean(a.isOverride());
            bw.out.writeBoolean(a.hasAnnotations());
            bw.out.writeBoolean(a.isSynchronized());
            bw.out.writeBoolean(a.typeMatchesField());
            writePos(bw, a.pos());
        });
        w.out.writeBoolean(cs.hasBoilerplateEquals());
        writePos(w, cs.equalsPos());
        w.out.writeBoolean(cs.hasBoilerplateHashCode());
        w.out.writeBoolean(cs.hasBoilerplateToString());
        writePos(w, cs.toStringPos());
        writeList(w, cs.builderCandidates(), (bw, b) -> {
            bw.writeStr(b.builderClassKey());
            bw.writeStr(b.builderSimpleName());
            writePos(bw, b.pos());
            bw.out.writeInt(b.matchingFieldCount());
            bw.out.writeInt(b.setterMethodCount());
        });
    }

    private static ClassStructureFact readClassStructureFact(BodyReader r) throws IOException {
        return new ClassStructureFact(
                r.readStr(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                r.in.readBoolean(),
                readStringSet(r),
                readList(r, br -> new FieldStructureFact(
                        br.readStr(),
                        br.readStr(),
                        br.readStr(),
                        readEnum(br.in, VISIBILITIES),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        readStringSet(br)
                )),
                r.in.readInt(),
                r.in.readInt(),
                r.in.readInt(),
                readList(r, br -> new LoggerFieldFact(
                        br.readStr(),
                        br.readStr(),
                        readEnum(br.in, LOGGER_KINDS),
                        readPos(br)
                )),
                readList(r, br -> new CtorStructureFact(
                        br.readStr(),
                        readEnum(br.in, VISIBILITIES),
                        readPos(br),
                        br.in.readInt(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean()
                )),
                readList(r, br -> new AccessorFact(
                        br.readStr(),
                        br.readStr(),
                        readEnum(br.in, ACCESSOR_STYLES),
                        readEnum(br.in, VISIBILITIES),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        br.in.readBoolean(),
                        readPos(br)
                )),
                r.in.readBoolean(),
                readPos(r),
                r.in.readBoolean(),
                r.in.readBoolean(),
                readPos(r),
                readList(r, br -> new BuilderCandidateFact(
                        br.readStr(),
                        br.readStr(),
                        readPos(br),
                        br.in.readInt(),
                        br.in.readInt()
                ))
        );
    }

    @FunctionalInterface
    private interface ElementWriter<T> {
        void write(BodyWriter w, T item) throws IOException;
    }

    @FunctionalInterface
    private interface ElementReader<T> {
        T read(BodyReader r) throws IOException;
    }

    private static <T> void writeList(BodyWriter w, List<T> items, ElementWriter<T> writer) throws IOException {
        w.out.writeInt(items.size());
        for (T item : items) {
            writer.write(w, item);
        }
    }

    private static <T> List<T> readList(BodyReader r, ElementReader<T> reader) throws IOException {
        int n = readBoundedCount(r.in, MAX_COLLECTION_SIZE);
        if (n == 0) {
            return List.of();
        }
        var out = new ArrayList<T>(n);
        for (int i = 0; i < n; i++) {
            out.add(reader.read(r));
        }
        return out;
    }

    private static void writeStringSet(BodyWriter w, Set<String> set) throws IOException {
        Set<String> sorted = set instanceof TreeSet<String> ts ? ts : new TreeSet<>(set);
        w.out.writeInt(sorted.size());
        for (String s : sorted) {
            w.writeStr(s);
        }
    }

    private static Set<String> readStringSet(BodyReader r) throws IOException {
        int n = readBoundedCount(r.in, MAX_COLLECTION_SIZE);
        var out = new TreeSet<String>();
        for (int i = 0; i < n; i++) {
            String s = r.readStr();
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }

    private static void writeEnum(DataOutputStream out, Enum<?> value) throws IOException {
        out.writeByte(value == null ? -1 : value.ordinal());
    }

    private static <E extends Enum<E>> E readEnum(DataInputStream in, E[] values) throws IOException {
        int ord = in.readByte();
        if (ord == -1) {
            return null;
        }
        if (ord < 0 || ord >= values.length) {
            throw new IOException("Corrupt enum ordinal: " + ord);
        }
        return values[ord];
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
        byte[] buf = in.readNBytes(len);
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

        void writeStr(String s) throws IOException {
            if (s == null) {
                out.writeInt(-1);
                return;
            }
            Integer id = pool.get(s);
            if (id == null) {
                id = strings.size();
                strings.add(s);
                pool.put(s, id);
            }
            out.writeInt(id);
        }
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class BodyReader {
        final DataInputStream in;
        private final String[] table;

        String readStr() throws IOException {
            int id = in.readInt();
            if (id == -1) {
                return null;
            }
            if (id < 0 || id >= table.length) {
                throw new IOException("Corrupt string pool id: " + id);
            }
            return table[id];
        }

        String readRequiredStr() throws IOException {
            String s = readStr();
            if (s == null) {
                throw new IOException("Unexpected null string");
            }
            return s;
        }
    }
}
