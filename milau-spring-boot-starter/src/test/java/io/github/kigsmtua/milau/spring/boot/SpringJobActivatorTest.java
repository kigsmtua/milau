package io.github.kigsmtua.milau.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class SpringJobActivatorTest {

    public static class Mailer {
    }

    public interface Greeter {
    }

    public static class EnglishGreeter implements Greeter {
    }

    public static class FrenchGreeter implements Greeter {
    }

    @Test
    void returnsTheBeanOfTheType() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            var mailer = new Mailer();
            context.registerBean(Mailer.class, () -> mailer);
            context.refresh();

            assertThat(new SpringJobActivator(context).activate(Mailer.class)).isSameAs(mailer);
        }
    }

    @Test
    void returnsThePrimaryBeanOfAnInterface() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(EnglishGreeter.class);
            context.registerBean(FrenchGreeter.class, definition -> definition.setPrimary(true));
            context.refresh();

            assertThat(new SpringJobActivator(context).activate(Greeter.class)).isInstanceOf(FrenchGreeter.class);
        }
    }

    @Test
    void failsWhenSeveralBeansHaveTheTypeAndNoneIsPrimary() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(EnglishGreeter.class);
            context.registerBean(FrenchGreeter.class);
            context.refresh();

            assertThatThrownBy(() -> new SpringJobActivator(context).activate(Greeter.class))
                    .isInstanceOf(NoUniqueBeanDefinitionException.class);
        }
    }

    @Test
    void makesAnInstanceWhenNoBeanHasTheType() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.refresh();

            assertThat(new SpringJobActivator(context).activate(Mailer.class)).isInstanceOf(Mailer.class);
        }
    }
}
