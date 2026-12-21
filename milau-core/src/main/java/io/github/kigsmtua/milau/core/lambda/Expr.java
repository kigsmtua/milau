package io.github.kigsmtua.milau.core.lambda;

import java.lang.classfile.TypeKind;
import java.lang.reflect.Field;

/**
 * How a lambda job computes one argument from the values its lambda captured: a tiny expression read
 * from the lambda's bytecode. Only what can be computed without running application code is
 * representable: the captured values, constants, field reads, casts and primitive conversions.
 */
sealed interface Expr {

    /**
     * Computes the value.
     *
     * @param inputs the values the lambda captured
     * @throws RuntimeException if it cannot be computed, such as a field of {@code null}
     */
    Object evaluate(Object[] inputs);

    /** Whether this expression or any part of it is a {@code kind}. */
    default boolean uses(Class<? extends Expr> kind) {
        return kind.isInstance(this);
    }

    /** A value the lambda captured, by position. */
    record Input(int index) implements Expr {
        @Override
        public Object evaluate(Object[] inputs) {
            return inputs[index];
        }
    }

    /** The service an {@code IocJobLambda} receives: known only when the job runs. */
    record Service() implements Expr {
        @Override
        public Object evaluate(Object[] inputs) {
            throw new IllegalStateException("the service is only known when the job runs");
        }
    }

    /** What the lambda's one method call returns: known only when the job runs. */
    record Result() implements Expr {
        @Override
        public Object evaluate(Object[] inputs) {
            throw new IllegalStateException("the method's result is only known when the job runs");
        }
    }

    /** A constant in the bytecode. */
    record Const(Object value) implements Expr {
        @Override
        public Object evaluate(Object[] inputs) {
            return value;
        }
    }

    /** A static field, read when the job is created. */
    record GetStatic(Field field) implements Expr {
        @Override
        public Object evaluate(Object[] inputs) {
            try {
                return field.get(null);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("cannot read the field " + field.getName(), e);
            }
        }
    }

    /** A field of another value, read when the job is created. */
    record GetField(Expr target, Field field) implements Expr {
        @Override
        public Object evaluate(Object[] inputs) {
            Object object = target.evaluate(inputs);
            if (object == null) {
                throw new IllegalArgumentException("it reads the field " + field.getName() + " of null");
            }
            try {
                return field.get(object);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("cannot read the field " + field.getName(), e);
            }
        }

        @Override
        public boolean uses(Class<? extends Expr> kind) {
            return kind.isInstance(this) || target.uses(kind);
        }
    }

    /** A reference cast, as generic code has. */
    record Cast(Expr value, Class<?> type) implements Expr {
        @Override
        public Object evaluate(Object[] inputs) {
            Object object = value.evaluate(inputs);
            if (object != null && !type.isInstance(object)) {
                throw new IllegalArgumentException(
                        "a " + object.getClass().getName() + " is cast to " + type.getName());
            }
            return object;
        }

        @Override
        public boolean uses(Class<? extends Expr> kind) {
            return kind.isInstance(this) || value.uses(kind);
        }
    }

    /**
     * A conversion to a primitive type, boxed or not: a widening or narrowing such as {@code i2l}, or
     * the boxing and unboxing calls the compiler inserts.
     *
     * @param value the value converted
     * @param to the primitive type it is converted to
     * @param box whether the result is boxed; an unboxed {@code null} is an error
     */
    record Convert(Expr value, TypeKind to, boolean box) implements Expr {

        /** A primitive conversion. */
        Convert(Expr value, TypeKind to) {
            this(value, to, false);
        }

        @Override
        public Object evaluate(Object[] inputs) {
            Object object = value.evaluate(inputs);
            Class<?> primitive = primitive(to);
            if (object == null) {
                throw new IllegalArgumentException("it is null, but the method takes a " + primitive.getName());
            }
            return JvmTypes.coerce(object, primitive);
        }

        @Override
        public boolean uses(Class<? extends Expr> kind) {
            return kind.isInstance(this) || value.uses(kind);
        }

        private static Class<?> primitive(TypeKind kind) {
            return switch (kind) {
                case BOOLEAN -> boolean.class;
                case BYTE -> byte.class;
                case CHAR -> char.class;
                case SHORT -> short.class;
                case INT -> int.class;
                case LONG -> long.class;
                case FLOAT -> float.class;
                case DOUBLE -> double.class;
                case REFERENCE, VOID -> throw new IllegalArgumentException("not a primitive type: " + kind);
            };
        }
    }
}
