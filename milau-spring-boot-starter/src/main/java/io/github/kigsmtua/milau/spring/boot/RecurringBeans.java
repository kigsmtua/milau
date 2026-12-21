package io.github.kigsmtua.milau.spring.boot;

import io.github.kigsmtua.milau.core.client.JobHandler;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.Recurring;
import io.github.kigsmtua.milau.core.client.RecurringDeclarations;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.recurring.RecurringJobDefinition;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * Finds the recurring jobs that beans declare with {@link Recurring} and that a
 * {@link JobHandlerRegistry} cannot see by itself: methods of beans, and handler beans whose runtime
 * class is a proxy (with {@code @Transactional}, for example) of the annotated class.
 *
 * <p>It runs once every singleton exists and reads the runtime class of each singleton, so a bean
 * whose factory method declares an interface or a superclass is scanned by its own class, whenever it
 * was created. A bean not created yet, lazy or of another scope, is scanned by the type its
 * definition predicts. A bean behind a JDK proxy is scanned by its target's class; only its static
 * recurring methods can run, since a run cannot reach the target through the proxy.
 */
final class RecurringBeans {

    private RecurringBeans() {
    }

    /**
     * Returns the recurring jobs the beans declare that the server must be given.
     *
     * @throws IllegalArgumentException if an annotation is invalid
     * @throws IllegalStateException if a bean class that is not a JobHandler carries {@link Recurring}
     */
    static List<RecurringJobDefinition> find(ConfigurableListableBeanFactory beanFactory, JobHandlerRegistry handlers,
            JsonMapper jsonMapper) {
        var definitions = new ArrayList<RecurringJobDefinition>();
        proxiedHandlers(handlers, definitions);
        methods(beanFactory, jsonMapper, definitions);
        return definitions;
    }

    /** Handlers whose runtime class is a proxy: the registry looked for the annotation on the proxy class. */
    private static void proxiedHandlers(JobHandlerRegistry handlers, List<RecurringJobDefinition> definitions) {
        for (String type : handlers.types()) {
            Object handler = handlers.find(type).orElseThrow().handler();
            Class<?> target = AopUtils.getTargetClass(handler);
            if (target != handler.getClass()) {
                RecurringDeclarations.ofHandler(target, type).ifPresent(definitions::add);
            }
        }
    }

    private static void methods(ConfigurableListableBeanFactory beanFactory, JsonMapper jsonMapper,
            List<RecurringJobDefinition> definitions) {
        var seen = new HashSet<Class<?>>();
        for (String name : beanFactory.getBeanDefinitionNames()) {
            if (beanFactory.getBeanDefinition(name).isAbstract()) {
                continue;
            }
            Object singleton = beanFactory.getSingleton(name);
            if (singleton instanceof FactoryBean<?>) {
                singleton = null;
            }
            Class<?> type = singleton != null ? AopUtils.getTargetClass(singleton) : beanFactory.getType(name, false);
            if (type == null) {
                continue;
            }
            Class<?> userClass = ClassUtils.getUserClass(type);
            if (!seen.add(userClass) || !AnnotationUtils.isCandidateClass(userClass, Recurring.class)) {
                continue;
            }
            if (userClass.isAnnotationPresent(Recurring.class) && !JobHandler.class.isAssignableFrom(userClass)) {
                throw new IllegalStateException("@Recurring on the class of bean '" + name + "', "
                        + userClass.getName() + ", declares nothing: it is not a JobHandler. Put it on the class "
                        + "of a JobHandler, or on a method with no parameters.");
            }
            boolean jdkProxy = singleton != null && AopUtils.isJdkDynamicProxy(singleton);
            for (Method method : ReflectionUtils.getUniqueDeclaredMethods(userClass,
                    ReflectionUtils.USER_DECLARED_METHODS)) {
                if (!Modifier.isStatic(method.getModifiers()) && method.isAnnotationPresent(Recurring.class)) {
                    if (jdkProxy) {
                        throw new IllegalStateException("@Recurring on " + userClass.getName() + "#"
                                + method.getName() + " cannot be run: bean '" + name + "' is a JDK proxy of its "
                                + "interfaces, so the job could not reach the bean through it. Proxy the bean's "
                                + "class instead (spring.aop.proxy-target-class=true, Spring Boot's default), or "
                                + "put the method on a bean that is not proxied through its interfaces.");
                    }
                    requireOneBean(beanFactory, userClass, method);
                }
                RecurringDeclarations.ofMethod(userClass, method, jsonMapper).ifPresent(definitions::add);
            }
        }
    }

    /** A run resolves the bean by its class, which fails unless one bean, or a single primary one, has it. */
    private static void requireOneBean(ConfigurableListableBeanFactory beanFactory, Class<?> owner, Method method) {
        String[] names = beanFactory.getBeanNamesForType(owner, true, false);
        if (names.length <= 1) {
            return;
        }
        long primaries = Arrays.stream(names)
                .filter(n -> beanFactory.containsBeanDefinition(n) && beanFactory.getBeanDefinition(n).isPrimary())
                .count();
        if (primaries != 1) {
            throw new IllegalStateException("@Recurring on " + owner.getName() + "#" + method.getName()
                    + " cannot be run: its runs resolve the bean by its class, and beans " + Arrays.toString(names)
                    + " all have it with no single primary one. Mark one @Primary, or declare the recurring job "
                    + "with RecurringJobClient or a JobHandler instead.");
        }
    }
}
