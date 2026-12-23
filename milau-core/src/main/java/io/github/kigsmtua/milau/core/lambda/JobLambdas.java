package io.github.kigsmtua.milau.core.lambda;

import io.github.kigsmtua.milau.core.client.IocJobLambda;
import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.client.JobLambda;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapperException;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.io.Serializable;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Turns a {@link JobLambda} or {@link IocJobLambda} into the {@link MethodCall} a lambda job stores.
 * {@link io.github.kigsmtua.milau.core.client.JobClient} and
 * {@link io.github.kigsmtua.milau.core.client.RecurringJobClient} use it; call it directly to see what
 * a lambda would store.
 *
 * <p>It reads the lambda's serialized form, which the compiler provides for serializable lambdas,
 * then the bytecode of the lambda's body with {@code java.lang.classfile}, to find the one method the
 * lambda calls and where each argument comes from. That reading is cached per lambda expression, so
 * enqueueing the same lambda again only computes its arguments. Each argument is written as JSON and
 * read back at once, so an argument that would not survive the trip fails here rather than when the
 * job runs. Thread-safe.
 */
public final class JobLambdas {

    private JobLambdas() {
    }

    /**
     * Reads a job lambda.
     *
     * @param lambda a {@link JobLambda} or {@link IocJobLambda}, written as a lambda or method
     *     reference
     * @param jsonMapper writes the arguments as JSON and reads them back
     * @return the call the job makes
     * @throws UnsupportedJobLambdaException if the lambda is not one method call with arguments Milau
     *     can store
     */
    public static MethodCall toMethodCall(Serializable lambda, JsonMapper jsonMapper) {
        Objects.requireNonNull(lambda, "lambda");
        Objects.requireNonNull(jsonMapper, "jsonMapper");
        SerializedLambda serialized = serializedForm(lambda);
        ClassLoader loader = lambda.getClass().getClassLoader();
        LambdaPlan plan = LambdaPlan.of(serialized, loader);
        List<Object> values = plan.arguments(serialized);
        Method method = plan.method();
        Class<?>[] parameters = method.getParameterTypes();
        String target = LambdaPlan.describe(plan.owner(), method.getName());
        var parameterTypes = new ArrayList<String>();
        var argumentTypes = new ArrayList<String>();
        var arguments = new ArrayList<String>();
        for (int i = 0; i < parameters.length; i++) {
            Object value = values.get(i);
            if (parameters[i] == JobContext.class && value != null) {
                throw new UnsupportedJobLambdaException("argument " + (i + 1) + " of " + target
                        + " is a JobContext, which only a running job has; pass null, and the server supplies it");
            }
            String argumentType = JvmTypes.argumentType(parameters[i], value);
            String what = "argument " + (i + 1) + " of " + target + " ("
                    + (value == null ? "null" : "a " + value.getClass().getName()) + ")";
            String json;
            try {
                json = jsonMapper.toJson(value);
            } catch (JsonMapperException e) {
                throw new UnsupportedJobLambdaException(what + " cannot be written as JSON: " + e.getMessage(), e);
            }
            checkReadsBack(what, method, i, value, json, argumentType, loader, jsonMapper);
            parameterTypes.add(JvmTypes.name(parameters[i]));
            argumentTypes.add(argumentType);
            arguments.add(json);
        }
        return new MethodCall(plan.owner().getName(), method.getName(), parameterTypes, argumentTypes, arguments);
    }

    /** Reads an argument back as the server will, and fails if it does not come back as written. */
    private static void checkReadsBack(String what, Method method, int index, Object value, String json,
            String argumentType, ClassLoader loader, JsonMapper jsonMapper) {
        Object read;
        Class<?> readClass;
        try {
            Type readType = JvmTypes.readType(method, index, argumentType, loader);
            readClass = JvmTypes.load(argumentType, loader);
            read = JvmTypes.coerce(jsonMapper.fromJson(json, readType), readClass);
        } catch (ClassNotFoundException e) {
            throw new UnsupportedJobLambdaException(what + " has a type that cannot be loaded by name", e);
        } catch (JsonMapperException e) {
            throw new UnsupportedJobLambdaException(what + " cannot be read back from its JSON " + json
                    + " as " + argumentType + ": " + e.getMessage(), e);
        }
        if (!JvmTypes.readsBackAs(JvmTypes.coerce(value, readClass), read)) {
            throw new UnsupportedJobLambdaException(what + " would be read back from its JSON " + json + " as "
                    + (read == null ? "null" : "a " + read.getClass().getName())
                    + "; give the parameter the argument's own type");
        }
    }

    /**
     * Returns the serialized form the compiler generates for a serializable lambda, without
     * serializing what it captured: the object stream is stopped at the lambda itself.
     */
    private static SerializedLambda serializedForm(Serializable lambda) {
        try (var capture = new Capture()) {
            capture.writeObject(lambda);
            if (capture.form instanceof SerializedLambda serialized) {
                return serialized;
            }
            throw new UnsupportedJobLambdaException("Milau cannot make a job of a "
                    + lambda.getClass().getName() + ": it is not a lambda or a method reference. Write the job"
                    + " as a lambda, such as () -> service.method(a, b)");
        } catch (IOException e) {
            throw new UnsupportedJobLambdaException(
                    "cannot read the lambda " + lambda.getClass().getName() + ": " + e.getMessage(), e);
        }
    }

    /** An object stream that keeps the replacement of the first object written and writes nothing. */
    private static final class Capture extends ObjectOutputStream {

        private Object form;
        private boolean seen;

        Capture() throws IOException {
            super(OutputStream.nullOutputStream());
            enableReplaceObject(true);
        }

        @Override
        protected Object replaceObject(Object object) {
            if (!seen) {
                seen = true;
                form = object;
            }
            return null;
        }
    }
}
