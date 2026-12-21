package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.client.JobHandler;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.JobRequest;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.ResolvableType;

/** Registers every {@link JobHandler} bean in a {@link JobHandlerRegistry}. */
final class JobHandlerBeans {

    private JobHandlerBeans() {
    }

    /**
     * Builds a registry of every JobHandler bean, each under the job type of the request type it
     * handles.
     *
     * @throws IllegalStateException if a handler's request type cannot be told, such as a lambda bean
     *     declared as a raw {@code JobHandler}
     */
    static JobHandlerRegistry registry(ConfigurableListableBeanFactory beanFactory) {
        JobHandlerRegistry.Builder builder = JobHandlerRegistry.builder();
        for (String name : beanFactory.getBeanNamesForType(JobHandler.class, true, true)) {
            JobHandler<?> handler = beanFactory.getBean(name, JobHandler.class);
            register(builder, requestType(beanFactory, name, handler), handler);
        }
        return builder.build();
    }

    /** The request type a JobHandler bean handles: from its declaration, else from its class. */
    static Class<? extends JobRequest> requestType(ConfigurableListableBeanFactory beanFactory, String name,
            JobHandler<?> handler) {
        Class<?> requestType = null;
        if (beanFactory.containsBeanDefinition(name)) {
            requestType = requestTypeOf(beanFactory.getMergedBeanDefinition(name).getResolvableType());
        }
        if (requestType == null) {
            requestType = requestTypeOf(ResolvableType.forClass(AopUtils.getTargetClass(handler)));
        }
        if (requestType == null || !JobRequest.class.isAssignableFrom(requestType)) {
            throw new IllegalStateException("cannot tell which JobRequest the JobHandler bean '" + name
                    + "' handles; declare the bean with its request type, such as JobHandler<SendWelcomeEmail>");
        }
        return requestType.asSubclass(JobRequest.class);
    }

    /** The concrete request class, or null when the type leaves it open (a raw type resolves to the bound). */
    private static Class<?> requestTypeOf(ResolvableType type) {
        Class<?> resolved = type.as(JobHandler.class).getGeneric(0).resolve();
        return resolved == null || resolved.isInterface() ? null : resolved;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void register(JobHandlerRegistry.Builder builder, Class<? extends JobRequest> requestType,
            JobHandler<?> handler) {
        builder.register((Class) requestType, (JobHandler) handler);
    }
}
