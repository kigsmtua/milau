package io.github.kigsmtua.milau.core.lambda;

/**
 * Supplies the object a lambda job's method is called on. A background job server asks it once per
 * run of a job whose method is not static, with the type the lambda called the method through: for
 * {@code (Mailer m) -> m.sendWelcome(42)} or {@code () -> mailer.sendWelcome(42)}, {@code Mailer}.
 *
 * <p>Plug in an IoC container by looking the type up in it:
 *
 * <pre>{@code
 * BackgroundJobServer.builder(storage)
 *         .jobActivator(type -> applicationContext.getBean(type))
 *         .build();
 * }</pre>
 *
 * <p>Implementations must be thread-safe: jobs run concurrently.
 */
@FunctionalInterface
public interface JobActivator {

    /**
     * Returns an instance of {@code type} to call a job's method on.
     *
     * @param type the class or interface the job's method was called through
     * @return an instance of {@code type}, never {@code null}
     * @throws Exception if no instance can be supplied; the job's attempt fails
     */
    Object activate(Class<?> type) throws Exception;

    /**
     * Returns the default activator: it creates a new instance for every run with the type's
     * constructor that takes no arguments, which may be private. It cannot create interfaces,
     * abstract classes, or inner (non-static nested) classes.
     *
     * @return the default activator
     */
    static JobActivator noArgConstructor() {
        return NoArgConstructorActivator.INSTANCE;
    }
}
