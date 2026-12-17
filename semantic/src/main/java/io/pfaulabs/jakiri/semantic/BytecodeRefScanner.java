package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.jakiri.semantic.JvmClassFile.ConstantPool;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Scans compiled non-Java sibling bytecode directories (Kotlin, Groovy, Scala) using
 * {@link JvmClassFile} and {@link JvmDescriptors} to extract referenced types, cross-package types,
 * methods, fields, and supertypes/SAM-lambda implementors in exact {@link SymbolKeys} format.
 */
@UtilityClass
class BytecodeRefScanner {
    private static final Set<String> IGNORED_SUPER_INTERNALS = Set.of(
            "java/lang/Object",
            "java/lang/Enum",
            "java/lang/Record"
    );

    record ScanResult(
            Set<String> types,
            Set<String> crossPackageTypes,
            Set<String> methods,
            Set<String> fields,
            Map<String, Set<String>> implementorsBySuperFq,
            boolean scannedOtherBytecode
    ) {}

    ScanResult scan(BuildModel model) {
        var dirs = new TreeSet<Path>();
        for (var unit : model.units()) {
            for (var dir : unit.otherClassesDirs()) {
                dirs.add(dir.toAbsolutePath().normalize());
            }
        }
        return scanDirs(dirs);
    }

    ScanResult scanDirs(Collection<Path> classDirs) {
        var acc = new Accumulator();
        var visitor = new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.getFileName().toString().endsWith(".class")) {
                    try {
                        JvmClassFile.parse(file).ifPresent(cf -> extractRefs(cf, acc));
                    } catch (IOException e) {
                        throw new IllegalStateException("Cannot read sibling classfile " + file + ": " + e.getMessage(), e);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        };
        for (var dir : classDirs) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try {
                Files.walkFileTree(dir, visitor);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot walk sibling classes directory " + dir + ": " + e.getMessage(), e);
            }
        }
        return acc.toResult();
    }

    private void extractRefs(JvmClassFile cf, Accumulator acc) {
        var thisFq = JvmDescriptors.internalToFqName(cf.thisInternal());
        var thisPkg = JvmDescriptors.internalPackage(cf.thisInternal());
        acc.scannedCount++;

        if (cf.superInternal() != null && !IGNORED_SUPER_INTERNALS.contains(cf.superInternal())) {
            acc.recordImplementor(cf.superInternal(), thisFq, thisPkg);
        }
        for (var iface : cf.interfaces()) {
            acc.recordImplementor(iface, thisFq, thisPkg);
        }

        extractConstantPoolRefs(cf, thisFq, thisPkg, acc);

        for (var fieldDesc : cf.fieldDescriptors()) {
            acc.recordFieldDescriptor(fieldDesc, thisPkg);
        }
        for (var methodDesc : cf.methodDescriptors()) {
            var parsed = JvmDescriptors.parseMethodDescriptor(methodDesc);
            if (parsed != null) {
                acc.recordTypes(parsed.referencedInternals(), thisPkg);
            }
        }
    }

    private void extractConstantPoolRefs(JvmClassFile cf, String thisFq, String thisPkg, Accumulator acc) {
        var cp = cf.constantPool();
        var hasLambdaMetafactory = hasLambdaMetafactory(cp);
        for (var i = 1; i < cp.size(); i++) {
            switch (cp.tag(i)) {
                case ConstantPool.TAG_CLASS -> {
                    var internal = cp.className(i);
                    if (internal != null && !internal.equals(cf.thisInternal())) {
                        acc.recordType(internal, thisPkg);
                    }
                }
                case ConstantPool.TAG_FIELDREF -> {
                    var ref = cp.memberRef(i);
                    if (ref != null) {
                        acc.recordType(ref.ownerInternal(), thisPkg);
                        acc.fields.add(JvmDescriptors.internalToFqName(ref.ownerInternal()) + "#" + ref.name());
                        acc.recordFieldDescriptor(ref.descriptor(), thisPkg);
                    }
                }
                case ConstantPool.TAG_METHODREF, ConstantPool.TAG_INTERFACE_METHODREF -> {
                    var ref = cp.memberRef(i);
                    if (ref != null) {
                        acc.recordType(ref.ownerInternal(), thisPkg);
                        var parsed = JvmDescriptors.parseMethodDescriptor(ref.descriptor());
                        if (parsed != null) {
                            acc.recordTypes(parsed.referencedInternals(), thisPkg);
                            acc.methods.add(JvmDescriptors.internalToFqName(ref.ownerInternal())
                                    + "#" + ref.name() + "(" + parsed.paramsCsv() + ")");
                        }
                    }
                }
                case ConstantPool.TAG_INVOKE_DYNAMIC ->
                        recordInvokeDynamic(cp.dynamicNameAndType(i), hasLambdaMetafactory, thisFq, thisPkg, acc);
                case ConstantPool.TAG_DYNAMIC -> {
                    var nat = cp.dynamicNameAndType(i);
                    if (nat != null) {
                        acc.recordFieldDescriptor(nat.descriptor(), thisPkg);
                    }
                }
                default -> {
                }
            }
        }
    }

    private boolean hasLambdaMetafactory(ConstantPool cp) {
        for (var i = 1; i < cp.size(); i++) {
            if (cp.tag(i) == ConstantPool.TAG_CLASS
                    && "java/lang/invoke/LambdaMetafactory".equals(cp.className(i))) {
                return true;
            }
        }
        return false;
    }

    private boolean isNonLambdaDynamicName(String name) {
        // StringConcatFactory names and Groovy 4+ invokedynamic call-site prefixes (e.g. pogo:, mop:, indy:).
        return name.equals("makeConcatWithConstants")
                || name.equals("makeConcat")
                || name.indexOf(':') >= 0;
    }

    private void recordInvokeDynamic(
            JvmClassFile.NameAndType nat,
            boolean hasLambdaMetafactory,
            String thisFq,
            String thisPkg,
            Accumulator acc
    ) {
        if (nat == null) {
            return;
        }
        var parsed = JvmDescriptors.parseMethodDescriptor(nat.descriptor());
        if (parsed == null) {
            return;
        }
        acc.recordTypes(parsed.referencedInternals(), thisPkg);
        var ret = parsed.returnInternal();
        if (hasLambdaMetafactory
                && ret != null
                && !isNonLambdaDynamicName(nat.name())
                && !"java/lang/String".equals(ret)
                && !IGNORED_SUPER_INTERNALS.contains(ret)) {
            acc.implementorsBySuperFq
                    .computeIfAbsent(JvmDescriptors.internalToFqName(ret), k -> new TreeSet<>())
                    .add("<bytecode-lambda>@" + thisFq);
        }
    }

    private final class Accumulator {
        final Set<String> types = new TreeSet<>();
        final Set<String> crossPackageTypes = new TreeSet<>();
        final Set<String> methods = new TreeSet<>();
        final Set<String> fields = new TreeSet<>();
        final Map<String, Set<String>> implementorsBySuperFq = new TreeMap<>();
        int scannedCount;

        void recordType(String internal, String thisPkg) {
            var fq = JvmDescriptors.internalToFqName(internal);
            types.add(fq);
            if (!JvmDescriptors.internalPackage(internal).equals(thisPkg)) {
                crossPackageTypes.add(fq);
            }
        }

        void recordTypes(List<String> internals, String thisPkg) {
            for (var internal : internals) {
                recordType(internal, thisPkg);
            }
        }

        void recordFieldDescriptor(String desc, String thisPkg) {
            var internal = JvmDescriptors.parseFieldTypeInternal(desc);
            if (internal != null) {
                recordType(internal, thisPkg);
            }
        }

        void recordImplementor(String superInternal, String implFq, String thisPkg) {
            recordType(superInternal, thisPkg);
            implementorsBySuperFq
                    .computeIfAbsent(JvmDescriptors.internalToFqName(superInternal), k -> new TreeSet<>())
                    .add(implFq);
        }

        ScanResult toResult() {
            return new ScanResult(types, crossPackageTypes, methods, fields, implementorsBySuperFq, scannedCount > 0);
        }
    }
}
