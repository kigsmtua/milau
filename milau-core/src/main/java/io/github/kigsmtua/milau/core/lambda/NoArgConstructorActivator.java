package io.github.kigsmtua.milau.core.lambda;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.util.Objects;

/** {@link JobActivator#noArgConstructor()}: caches one constructor handle per class. */
final class NoArgConstructorActivator implements JobActivator {

    static final NoArgConstructorActivator INSTANCE = new NoArgConstructorActivator();

    private static final ClassValue<MethodHandle> CONSTRUCTORS = new ClassValue<>() {
        @Override
        protected MethodHandle computeValue(Class<?> type) {
            if (type.isInterface() || Modifier.isAbstract(type.getModifiers()) || type.isPrimitive()
                    || type.isArray()) {
                throw new IllegalArgumentException("the default JobActivator cannot create a " + type.getName()
                        + ": it is not a concrete class; configure a JobActivator that supplies one");
            }
            if (type.isMemberClass() && !Modifier.isStatic(type.getModifiers())) {
                throw new IllegalArgumentException("the default JobActivator cannot create a " + type.getName()
                        + ": it is an inner class; make it static or configure a JobActivator");
            }
            try {
                var constructor = type.getDeclaredConstructor();
                if (!constructor.trySetAccessible()) {
                    throw new IllegalArgumentException("the default JobActivator cannot use the constructor of "
                            + type.getName() + ": its module does not open it to Milau");
                }
                return MethodHandles.lookup().unreflectConstructor(constructor)
                        .asType(MethodType.methodType(Object.class));
            } catch (NoSuchMethodException e) {
                throw new IllegalArgumentException("the default JobActivator cannot create a " + type.getName()
                        + ": it has no constructor without arguments; add one or configure a JobActivator", e);
            } catch (IllegalAccessException e) {
                throw new IllegalArgumentException("the default JobActivator cannot use the constructor of "
                        + type.getName(), e);
            }
        }
    };

    private NoArgConstructorActivator() {
    }

    @Override
    public Object activate(Class<?> type) throws Exception {
        Objects.requireNonNull(type, "type");
        MethodHandle constructor = CONSTRUCTORS.get(type);
        try {
            return constructor.invokeExact();
        } catch (Exception | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("constructor of " + type.getName() + " failed", t);
        }
    }

    @Override
    public String toString() {
        return "JobActivator.noArgConstructor()";
    }
}
