package demo;

import java.lang.invoke.ConstantBootstraps;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLongFieldUpdater;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

public final class ReflectiveFields {
    interface StaticIface {
        int IFACE_CONST = 42;
    }

    static class BaseCounter {
        protected volatile int inheritedVal;

        BaseCounter() {
            this.inheritedVal = 1;
        }
    }

    static final class ChildCounter extends BaseCounter implements StaticIface {
        private volatile int vhCount;
        private static int staticVhCount = 1;
        private int getterVal;
        private static int staticGetterVal = 2;
        private int setterOnlyVal;
        private static int staticSetterOnlyVal;
        private int cbField;
        private static int cbStaticField = 3;
        volatile int atomicInt;
        volatile long atomicLong;
        volatile String atomicRef;
        private int declaredField;
        public int publicField;
        private int trulyUnread;
        private int trulyUnused;

        ChildCounter() {
            this.vhCount = 1;
            this.getterVal = 2;
            this.cbField = 3;
            this.atomicInt = 4;
            this.atomicLong = 5L;
            this.atomicRef = "ok";
            this.declaredField = 6;
            this.publicField = 7;
            this.trulyUnread = 8;
        }

        private static final VarHandle INHERITED_VH;
        private static final VarHandle VH_COUNT;
        private static final VarHandle STATIC_VH_COUNT;
        private static final MethodHandle GETTER_VAL;
        private static final MethodHandle STATIC_GETTER_VAL;
        private static final MethodHandle IFACE_GETTER;
        private static final MethodHandle SETTER_ONLY;
        private static final MethodHandle STATIC_SETTER_ONLY;
        private static final VarHandle CB_FIELD;
        private static final VarHandle CB_STATIC_FIELD;
        private static final AtomicIntegerFieldUpdater<ChildCounter> INT_UPDATER =
                AtomicIntegerFieldUpdater.newUpdater(ChildCounter.class, "atomicInt");
        private static final AtomicLongFieldUpdater<ChildCounter> LONG_UPDATER =
                AtomicLongFieldUpdater.newUpdater(ChildCounter.class, "atomicLong");
        private static final AtomicReferenceFieldUpdater<ChildCounter, String> REF_UPDATER =
                AtomicReferenceFieldUpdater.newUpdater(ChildCounter.class, String.class, "atomicRef");
        private static final Field DECLARED_FIELD;
        private static final Field PUBLIC_FIELD;

        static {
            try {
                var lookup = MethodHandles.lookup();
                INHERITED_VH = lookup.findVarHandle(ChildCounter.class, "inheritedVal", int.class);
                VH_COUNT = lookup.findVarHandle(ChildCounter.class, "vhCount", int.class);
                STATIC_VH_COUNT = lookup.findStaticVarHandle(ChildCounter.class, "staticVhCount", int.class);
                GETTER_VAL = lookup.findGetter(ChildCounter.class, "getterVal", int.class);
                STATIC_GETTER_VAL = lookup.findStaticGetter(ChildCounter.class, "staticGetterVal", int.class);
                IFACE_GETTER = lookup.findStaticGetter(ChildCounter.class, "IFACE_CONST", int.class);
                SETTER_ONLY = lookup.findSetter(ChildCounter.class, "setterOnlyVal", int.class);
                STATIC_SETTER_ONLY = lookup.findStaticSetter(ChildCounter.class, "staticSetterOnlyVal", int.class);
                CB_FIELD = ConstantBootstraps.fieldVarHandle(
                        lookup, "cbField", VarHandle.class, ChildCounter.class, int.class);
                CB_STATIC_FIELD = ConstantBootstraps.staticFieldVarHandle(
                        lookup, "cbStaticField", VarHandle.class, ChildCounter.class, int.class);
                DECLARED_FIELD = ChildCounter.class.getDeclaredField("declaredField");
                PUBLIC_FIELD = ChildCounter.class.getField("publicField");
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        static void dumpHandles() {
            System.out.println(""
                    + INHERITED_VH
                    + VH_COUNT
                    + STATIC_VH_COUNT
                    + GETTER_VAL
                    + STATIC_GETTER_VAL
                    + IFACE_GETTER
                    + SETTER_ONLY
                    + STATIC_SETTER_ONLY
                    + CB_FIELD
                    + CB_STATIC_FIELD
                    + INT_UPDATER
                    + LONG_UPDATER
                    + REF_UPDATER
                    + DECLARED_FIELD
                    + PUBLIC_FIELD);
        }
    }

    public static void main(String[] args) {
        var c = new ChildCounter();
        ChildCounter.dumpHandles();
        System.out.println(c);
    }
}
