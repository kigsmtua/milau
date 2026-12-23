package io.github.kigsmtua.milau.core.lambda;

import io.github.kigsmtua.milau.core.client.JobContext;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runs lambda jobs, those of type {@value MethodCall#JOB_TYPE}: finds the method the job's
 * {@link MethodCall} names, reads the arguments back with the method's parameter types, gets the
 * object to call it on from a {@link JobActivator} unless the method is static, and calls it. A
 * background job server uses one for every lambda job. A parameter of type {@link JobContext} gets the
 * running job's context, whatever the job stored for it.
 *
 * <p>Job storage is trusted: whoever can write a job can name any method of the application's classes.
 * As a safeguard, the runner refuses methods of the Java platform itself, and reads an argument as a
 * class other than its parameter's only if that class is a subtype of the parameter type and is an
 * application class or plain platform data ({@code String}, boxed primitives, {@code BigDecimal},
 * {@code BigInteger}, {@code UUID}, {@code java.time} values, {@code List}, {@code Set}, {@code Map},
 * {@code Collection}).
 *
 * <p>Thread-safe.
 */
public final class MethodJobRunner {

    private final JobActivator activator;
    private final JsonMapper jsonMapper;
    private final ClassLoader classLoader;
    /** Resolved methods by handler. A handler that fails to resolve is not cached, so a deploy fixes it. */
    private final ConcurrentHashMap<String, Target> targets = new ConcurrentHashMap<>();

    /**
     * Creates a runner.
     *
     * @param activator supplies the objects methods are called on
     * @param jsonMapper reads the arguments
     * @param classLoader loads the classes jobs name
     */
    public MethodJobRunner(JobActivator activator, JsonMapper jsonMapper, ClassLoader classLoader) {
        this.activator = Objects.requireNonNull(activator, "activator");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
        this.classLoader = Objects.requireNonNull(classLoader, "classLoader");
    }

    /**
     * Runs a lambda job: makes the call its args describe.
     *
     * @param job a job of type {@value MethodCall#JOB_TYPE}
     * @throws Exception whatever the method throws, or why the call could not be made: an
     *     {@link IllegalStateException} if the class or method no longer exists or an argument cannot
     *     be read
     */
    public void run(Job job) throws Exception {
        Objects.requireNonNull(job, "job");
        if (!MethodCall.JOB_TYPE.equals(job.type())) {
            throw new IllegalArgumentException(
                    "job " + job.id() + " has type " + job.type() + ", not " + MethodCall.JOB_TYPE);
        }
        MethodCall call = MethodCall.fromArgs(job.args(), jsonMapper);
        Target target = targets.get(call.handler());
        if (target == null) {
            target = resolve(call);
            targets.putIfAbsent(call.handler(), target);
        }
        Method method = target.method();
        boolean isStatic = Modifier.isStatic(method.getModifiers());
        int offset = isStatic ? 0 : 1;
        Object[] arguments = new Object[call.arguments().size() + offset];
        for (int i = 0; i < call.arguments().size(); i++) {
            if (method.getParameterTypes()[i] == JobContext.class) {
                arguments[i + offset] = JobContext.current().orElseGet(() -> JobContext.of(job));
                continue;
            }
            String argumentType = call.argumentTypes().get(i);
            try {
                arguments[i + offset] = jsonMapper.fromJson(call.arguments().get(i),
                        JvmTypes.readType(method, i, argumentType, classLoader));
            } catch (ClassNotFoundException | RuntimeException e) {
                throw new IllegalStateException("cannot read argument " + (i + 1) + " of " + call.handler()
                        + " as " + argumentType + ": " + e.getMessage(), e);
            }
        }
        if (!isStatic) {
            Object instance = activator.activate(target.owner());
            if (!target.owner().isInstance(instance)) {
                throw new IllegalStateException("the JobActivator returned "
                        + (instance == null ? "null" : "a " + instance.getClass().getName()) + " for "
                        + target.owner().getName());
            }
            arguments[0] = instance;
        }
        try {
            target.handle().invokeWithArguments(arguments);
        } catch (Exception | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(call.handler() + " threw " + t, t);
        }
    }

    private Target resolve(MethodCall call) {
        Class<?> owner;
        Class<?>[] parameterTypes = new Class<?>[call.parameterTypes().size()];
        try {
            owner = JvmTypes.load(call.className(), classLoader);
            for (int i = 0; i < parameterTypes.length; i++) {
                parameterTypes[i] = JvmTypes.load(call.parameterTypes().get(i), classLoader);
            }
        } catch (ClassNotFoundException | LinkageError e) {
            throw new IllegalStateException("cannot load a class of " + call.handler()
                    + ": is the code that created the job deployed on this server?", e);
        }
        Method method = JvmTypes.findMethod(owner, call.methodName(), parameterTypes)
                .orElseThrow(() -> new IllegalStateException("there is no method " + call.handler()
                        + ": was it renamed or removed after the job was created?"));
        if (JvmTypes.isPlatform(owner) || JvmTypes.isPlatform(method.getDeclaringClass())) {
            throw new IllegalStateException("refusing to call " + call.handler()
                    + ": lambda jobs never call methods of the Java platform");
        }
        try {
            if (!method.trySetAccessible() && !Modifier.isPublic(method.getModifiers())) {
                throw new IllegalStateException(
                        "cannot call " + call.handler() + ": its module does not open it to Milau");
            }
            // Fixed arity: a varargs method gets its array as one argument, as the job stored it.
            MethodHandle handle = MethodHandles.lookup().unreflect(method).asFixedArity();
            return new Target(owner, method, handle);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("cannot call " + call.handler(), e);
        }
    }

    /** A resolved method and the class it is called through. */
    private record Target(Class<?> owner, Method method, MethodHandle handle) {
    }
}
