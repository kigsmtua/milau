package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.lambda.JobActivator;
import java.util.Objects;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;

/**
 * A {@link JobActivator} that calls lambda jobs on Spring beans: for {@code () -> mailer.send(42)}
 * or {@code client.<Mailer>enqueue(m -> m.send(42))}, the {@code Mailer} bean.
 *
 * <p>The bean is looked up by type every run, so scoped and prototype beans behave as Spring defines
 * them. When several beans have the type, the primary one is used, and with no primary one the run
 * fails. When no bean has the type, a new instance is made with the type's no-argument constructor,
 * as {@link JobActivator#noArgConstructor()} does. Thread-safe.
 */
public final class SpringJobActivator implements JobActivator {

    private final BeanFactory beanFactory;
    private final JobActivator fallback = JobActivator.noArgConstructor();

    /**
     * Creates an activator that looks beans up in a bean factory.
     *
     * @param beanFactory the bean factory, normally the application context
     */
    public SpringJobActivator(BeanFactory beanFactory) {
        this.beanFactory = Objects.requireNonNull(beanFactory, "beanFactory");
    }

    @Override
    public Object activate(Class<?> type) throws Exception {
        try {
            return beanFactory.getBean(type);
        } catch (NoUniqueBeanDefinitionException e) {
            throw e;
        } catch (NoSuchBeanDefinitionException e) {
            return fallback.activate(type);
        }
    }
}
