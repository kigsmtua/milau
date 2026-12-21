package io.github.kigsmtua.milau.spring.boot;

import static io.github.kigsmtua.milau.spring.boot.TestServices.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.client.JobHandler;
import io.github.kigsmtua.milau.core.client.JobHandlerRegistry;
import io.github.kigsmtua.milau.core.client.RecurringJobClient;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.job.JobState;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.JobActivator;
import io.github.kigsmtua.milau.core.lambda.MethodCall;
import io.github.kigsmtua.milau.core.recurring.RecurringJob;
import io.github.kigsmtua.milau.core.schedule.Schedule;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.server.JobFilter;
import io.github.kigsmtua.milau.core.server.RetryFilter;
import io.github.kigsmtua.milau.core.storage.JobStorage;
import io.github.kigsmtua.milau.core.storage.ServerStatus;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import io.github.kigsmtua.milau.spring.boot.TestBeans.Greet;
import io.github.kigsmtua.milau.spring.boot.TestBeans.GreetHandler;
import io.github.kigsmtua.milau.spring.boot.TestBeans.Mailer;
import io.github.kigsmtua.milau.spring.boot.TestBeans.NotAHandler;
import io.github.kigsmtua.milau.spring.boot.TestBeans.RecurringWithParameter;
import io.github.kigsmtua.milau.spring.boot.TestBeans.ReportService;
import io.github.kigsmtua.milau.spring.boot.TestBeans.Reports;
import io.github.kigsmtua.milau.spring.boot.TestBeans.ReportsImpl;
import io.github.kigsmtua.milau.spring.boot.TestBeans.StaticReportsImpl;
import io.github.kigsmtua.milau.spring.boot.TestBeans.Tick;
import io.github.kigsmtua.milau.spring.boot.TestBeans.TickHandler;
import io.github.kigsmtua.milau.storage.postgres.PostgresJobStorage;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootExceptionReporter;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Fallback;
import org.springframework.context.annotation.Primary;
import org.springframework.context.support.DefaultLifecycleProcessor;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.io.support.SpringFactoriesLoader;

class MilauAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MilauAutoConfiguration.class))
            .withPropertyValues(
                    "milau.background-job-server.poll-interval=50ms",
                    "milau.background-job-server.heartbeat-interval=200ms",
                    "milau.background-job-server.shutdown-timeout=5s");

    @Test
    void createsTheClientsAndARunningServerOnInMemoryStorageByDefault() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(InMemoryJobStorage.class)
                    .hasSingleBean(JobClient.class)
                    .hasSingleBean(RecurringJobClient.class)
                    .hasSingleBean(JobHandlerRegistry.class)
                    .hasSingleBean(JsonMapper.class)
                    .hasSingleBean(BackgroundJobServer.class);
            assertThat(context.getBean(JobActivator.class)).isInstanceOf(SpringJobActivator.class);
            assertThat(context.getBean(MilauServerLifecycle.class).isRunning()).isTrue();
            BackgroundJobServer server = context.getBean(BackgroundJobServer.class);
            assertThat(context.getBean(JobStorage.class).findServers())
                    .extracting(ServerStatus::id)
                    .containsExactly(server.info().id());
        });
    }

    @Test
    void runsTheJobHandlerBeans() {
        runner.withUserConfiguration(GreetConfig.class).run(context -> {
            context.getBean(JobClient.class).enqueue(new Greet("ada"));

            assertThat(context.getBean(GreetHandler.class).greeted.poll(20, TimeUnit.SECONDS)).isEqualTo("ada");
        });
    }

    @Test
    void runsAHandlerBeanDeclaredAsALambdaWithItsRequestType() {
        runner.withUserConfiguration(LambdaHandlerConfig.class).run(context -> {
            context.getBean(JobClient.class).enqueue(new Greet("grace"));

            await(() -> context.getBean(LambdaHandlerConfig.class).greeted.contains("grace"));
        });
    }

    @Test
    void refusesAHandlerBeanWhoseRequestTypeCannotBeTold() {
        runner.withUserConfiguration(RawHandlerConfig.class).run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("cannot tell which JobRequest the JobHandler bean 'rawHandler' handles"));
    }

    @Test
    void callsLambdaJobsOnBeans() {
        runner.withUserConfiguration(MailerConfig.class).run(context -> {
            JobClient client = context.getBean(JobClient.class);
            Mailer mailer = context.getBean(Mailer.class);

            client.enqueue(() -> mailer.send("ada"));
            client.<Mailer>enqueue(m -> m.send("grace"));

            assertThat(List.of(mailer.sent.poll(20, TimeUnit.SECONDS), mailer.sent.poll(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("ada", "grace");
        });
    }

    @Test
    void registersTheRecurringMethodsOfBeansAndRunsThem() {
        runner.withUserConfiguration(ReportsConfig.class).run(context -> {
            RecurringJobClient recurring = context.getBean(RecurringJobClient.class);

            RecurringJob rebuild = recurring.find("test.reports.rebuild").orElseThrow();
            assertThat(rebuild.definition().schedule())
                    .isEqualTo(Schedule.cron("0 3 * * *", ZoneId.of("Africa/Nairobi")));
            assertThat(rebuild.definition().type()).isEqualTo(MethodCall.JOB_TYPE);
            assertThat(rebuild.definition().name()).isEqualTo("TestBeans$Reports.rebuild");

            recurring.trigger("test.reports.rebuild");
            await(() -> context.getBean(Reports.class).rebuilds.get() == 1);
        });
    }

    @Test
    void findsARecurringMethodOfABeanDeclaredByAnInterfaceCreatedBeforeTheServer() {
        runner.withUserConfiguration(ReportServiceConfig.class).run(context -> {
            assertThat(context.getBean(ReportServiceConfig.class).serverExisted).isFalse();
            assertRecurringReportServiceRuns(context);
        });
    }

    @Test
    void findsARecurringMethodOfABeanDeclaredByAnInterfaceCreatedAfterTheServer() {
        runner.withUserConfiguration(LateReportServiceConfig.class).run(context -> {
            assertThat(context.getBean(LateReportServiceConfig.class).serverExisted).isTrue();
            assertRecurringReportServiceRuns(context);
        });
    }

    private void assertRecurringReportServiceRuns(ApplicationContext context) {
        RecurringJobClient recurring = context.getBean(RecurringJobClient.class);
        RecurringJob rebuild = recurring.find("test.reports-impl.rebuild").orElseThrow();
        assertThat(rebuild.definition().name()).isEqualTo("TestBeans$ReportsImpl.rebuild");

        recurring.trigger("test.reports-impl.rebuild");
        ReportsImpl bean = (ReportsImpl) context.getBean(ReportService.class);
        await(() -> bean.rebuilds.get() == 1);
    }

    @Test
    void runsAStaticRecurringMethodOfAJdkProxiedBean() {
        runner.withUserConfiguration(JdkProxiedStaticReportsConfig.class).run(context -> {
            assertThat(AopUtils.isJdkDynamicProxy(context.getBean(ReportService.class))).isTrue();
            RecurringJobClient recurring = context.getBean(RecurringJobClient.class);
            RecurringJob cleanUp = recurring.find("test.static-reports.clean-up").orElseThrow();
            assertThat(cleanUp.definition().name()).isEqualTo("TestBeans$StaticReportsImpl.cleanUp");

            int before = StaticReportsImpl.CLEAN_UPS.get();
            recurring.trigger("test.static-reports.clean-up");
            await(() -> StaticReportsImpl.CLEAN_UPS.get() == before + 1);
        });
    }

    @Test
    void refusesAnInstanceRecurringMethodOfAJdkProxiedBean() {
        runner.withUserConfiguration(JdkProxiedReportServiceConfig.class).run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("@Recurring on " + ReportsImpl.class.getName() + "#rebuild cannot be run")
                .hasMessageContaining("bean 'reports' is a JDK proxy")
                .hasMessageContaining("spring.aop.proxy-target-class=true"));
    }

    @Test
    void refusesARecurringMethodOfAClassDeclaredAsSeveralBeansWithNoPrimary() {
        runner.withUserConfiguration(TwoReportsConfig.class).run(context -> {
            Throwable failure = context.getStartupFailure();
            while (failure != null && !(failure instanceof IllegalStateException)) {
                failure = failure.getCause();
            }
            assertThat(failure)
                    .hasMessageContaining("@Recurring on " + Reports.class.getName() + "#rebuild cannot be run")
                    .hasMessageContaining("dailyReports")
                    .hasMessageContaining("weeklyReports")
                    .hasMessageContaining("Mark one @Primary");
        });
    }

    @Test
    void aStartingApplicationReportsTheAmbiguousRecurringBeanWithMilausMessage() {
        SpringApplication application = new SpringApplication(TwoReportsConfig.class, MilauAutoConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);

        Throwable failure = catchThrowable(application::run);

        assertThat(failure).hasStackTraceContaining(
                "@Recurring on " + Reports.class.getName() + "#rebuild cannot be run");
        // Spring Boot's failure analyzers would print their own report instead of the failure: none may claim it.
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            List<SpringBootExceptionReporter> reporters = SpringFactoriesLoader.forDefaultResourceLocation()
                    .load(SpringBootExceptionReporter.class,
                            SpringFactoriesLoader.ArgumentResolver.of(ConfigurableApplicationContext.class, context));
            assertThat(reporters).isNotEmpty().noneMatch(reporter -> reporter.reportException(failure));
        }
    }

    @Test
    void runsARecurringMethodOfAClassDeclaredAsSeveralBeansOnThePrimaryOne() {
        runner.withUserConfiguration(TwoReportsWithPrimaryConfig.class).run(context -> {
            RecurringJobClient recurring = context.getBean(RecurringJobClient.class);
            assertThat(recurring.find("test.reports.rebuild")).isPresent();

            recurring.trigger("test.reports.rebuild");
            Reports primary = context.getBean("dailyReports", Reports.class);
            await(() -> primary.rebuilds.get() == 1);
            assertThat(context.getBean("weeklyReports", Reports.class).rebuilds.get()).isZero();
        });
    }

    @Test
    void runsARecurringMethodOfAClassDeclaredAsSeveralBeansOnTheOneThatIsNotAFallback() {
        runner.withUserConfiguration(TwoReportsWithFallbackConfig.class).run(context -> {
            RecurringJobClient recurring = context.getBean(RecurringJobClient.class);
            recurring.trigger("test.reports.rebuild");
            await(() -> context.getBean("dailyReports", Reports.class).rebuilds.get() == 1);
            assertThat(context.getBean("weeklyReports", Reports.class).rebuilds.get()).isZero();
        });
    }

    @Test
    void registersTheRecurringJobOfAProxiedHandler() {
        runner.withUserConfiguration(ProxiedTickConfig.class).run(context -> {
            assertThat(AopUtils.isAopProxy(context.getBean("tickHandler"))).isTrue();
            RecurringJobClient recurring = context.getBean(RecurringJobClient.class);

            RecurringJob ticks = recurring.find("test.ticks").orElseThrow();
            assertThat(ticks.definition().type()).isEqualTo("test.tick");
            assertThat(ticks.definition().schedule()).isEqualTo(Schedule.every(Duration.ofHours(1)));

            recurring.trigger("test.ticks");
            await(() -> context.getBean(ProxiedTickConfig.class).target.ticks.get() == 1);
        });
    }

    @Test
    void refusesRecurringOnABeanClassThatIsNotAHandler() {
        runner.withBean(NotAHandler.class).run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("@Recurring on the class of bean")
                .hasMessageContaining("it is not a JobHandler"));
    }

    @Test
    void refusesARecurringMethodWithParameters() {
        runner.withBean(RecurringWithParameter.class).run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("a recurring method takes no parameters"));
    }

    @Test
    void theServerCanBeTurnedOffSoTheApplicationOnlyCreatesJobs() {
        runner.withPropertyValues("milau.background-job-server.enabled=false").run(context -> {
            assertThat(context).doesNotHaveBean(BackgroundJobServer.class)
                    .doesNotHaveBean(MilauServerLifecycle.class)
                    .hasSingleBean(JobClient.class);
            JobId id = context.getBean(JobClient.class).enqueue(new Greet("ada"));
            assertThat(context.getBean(JobStorage.class).find(id)).map(Job::state).contains(JobState.ENQUEUED);
        });
    }

    @Test
    void theServerTakesItsSettingsFromProperties() {
        runner.withPropertyValues(
                        "milau.background-job-server.name=billing-worker",
                        "milau.background-job-server.queues=default,emails",
                        "milau.background-job-server.worker-count=3")
                .run(context -> {
                    BackgroundJobServer server = context.getBean(BackgroundJobServer.class);
                    assertThat(server.info().name()).isEqualTo("billing-worker");
                    assertThat(server.info().queues()).containsExactly("default", "emails");
                    assertThat(server.info().workerCount()).isEqualTo(3);
                });
    }

    @Test
    void anInvalidServerSettingFailsStartup() {
        runner.withPropertyValues("milau.background-job-server.worker-count=0").run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("workerCount must be at least 1"));
    }

    @Test
    void theApplicationsOwnBeansWin() {
        runner.withUserConfiguration(OwnBeansConfig.class).run(context -> {
            assertThat(context).hasSingleBean(JobStorage.class).hasSingleBean(JsonMapper.class);
            assertThat(context.getBean(JobStorage.class)).isSameAs(context.getBean(OwnBeansConfig.class).storage);
            assertThat(context.getBean(JsonMapper.class)).isSameAs(context.getBean(OwnBeansConfig.class).jsonMapper);
            assertThat(context).hasSingleBean(RecurringJobClient.class);
        });
    }

    @Test
    void appliesTheJobFilterAndRetryFilterBeans() {
        runner.withUserConfiguration(FiltersConfig.class).run(context -> {
            JobId id = context.getBean(JobClient.class).enqueue(new Greet("fails"));

            FiltersConfig filters = context.getBean(FiltersConfig.class);
            await(() -> filters.ran.contains(id));
            JobStorage storage = context.getBean(JobStorage.class);
            await(() -> storage.find(id).map(Job::state).orElseThrow() == JobState.SCHEDULED);
            // The RetryFilter bean's first delay is an hour; the default's is ten seconds.
            Instant retryAt = storage.find(id).orElseThrow().readyAt().orElseThrow();
            assertThat(retryAt).isAfter(Instant.now().plus(Duration.ofMinutes(30)));
        });
    }

    @Test
    void refusesTwoRetryFilterBeans() {
        runner.withUserConfiguration(TwoRetryFiltersConfig.class).run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("there are two RetryFilter beans"));
    }

    @Test
    void closingTheContextLetsRunningJobsFinishAndRemovesTheServer() {
        var storage = new AtomicReference<JobStorage>();
        var id = new AtomicReference<JobId>();
        runner.withUserConfiguration(SlowConfig.class).run(context -> {
            storage.set(context.getBean(JobStorage.class));
            id.set(context.getBean(JobClient.class).enqueue(new Greet("slow")));
            assertThat(context.getBean(SlowConfig.class).started.await(20, TimeUnit.SECONDS)).isTrue();
        });

        assertThat(storage.get().find(id.get())).map(Job::state).contains(JobState.SUCCEEDED);
        assertThat(storage.get().findServers()).isEmpty();
    }

    @Test
    void whenTheShutdownPhaseTimesOutDestroyingTheServerWaitsForItsShutdown() {
        var storage = new AtomicReference<JobStorage>();
        var id = new AtomicReference<JobId>();
        runner.withUserConfiguration(SlowConfig.class, ShortShutdownPhaseConfig.class).run(context -> {
            storage.set(context.getBean(JobStorage.class));
            id.set(context.getBean(JobClient.class).enqueue(new Greet("slow")));
            assertThat(context.getBean(SlowConfig.class).started.await(20, TimeUnit.SECONDS)).isTrue();
        });

        assertThat(storage.get().find(id.get())).map(Job::state).contains(JobState.SUCCEEDED);
        assertThat(storage.get().findServers()).isEmpty();
    }

    @Test
    void aStorageTypeWhoseModuleIsMissingFailsStartup() {
        runner.withClassLoader(new FilteredClassLoader(PostgresJobStorage.class))
                .withPropertyValues("milau.storage.type=postgres")
                .run(context -> assertThat(context)
                        .getFailure()
                        .rootCause()
                        .hasMessageContaining("milau.storage.type is postgres, but milau-storage-postgres is not on "
                                + "the classpath"));
    }

    @Test
    void postgresStorageNeedsADataSource() {
        runner.withPropertyValues("milau.storage.type=postgres").run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("Milau's PostgreSQL storage needs exactly one DataSource bean"));
    }

    @Test
    void redisStorageNeedsAClient() {
        runner.withPropertyValues("milau.storage.type=redis").run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("Milau's Redis storage needs a Jedis UnifiedJedis bean"));
    }

    @Test
    void memoryStorageCanBeChosen() {
        runner.withPropertyValues("milau.storage.type=memory")
                .run(context -> assertThat(context).hasSingleBean(InMemoryJobStorage.class));
    }

    // ------------------------------------------------------------------ configurations

    @Configuration(proxyBeanMethods = false)
    static class GreetConfig {
        @Bean
        GreetHandler greetHandler() {
            return new GreetHandler();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class LambdaHandlerConfig {
        final ConcurrentLinkedQueue<String> greeted = new ConcurrentLinkedQueue<>();

        @Bean
        JobHandler<Greet> greetLambda() {
            return (request, context) -> greeted.add(request.name());
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class RawHandlerConfig {
        @Bean
        @SuppressWarnings("rawtypes")
        JobHandler rawHandler() {
            return (request, context) -> { };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class MailerConfig {
        @Bean
        Mailer mailer() {
            return new Mailer();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ReportsConfig {
        @Bean
        Reports reports() {
            return new Reports();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoReportsConfig {
        @Bean
        Reports dailyReports() {
            return new Reports();
        }

        @Bean
        Reports weeklyReports() {
            return new Reports();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoReportsWithPrimaryConfig {
        @Bean
        @Primary
        Reports dailyReports() {
            return new Reports();
        }

        @Bean
        Reports weeklyReports() {
            return new Reports();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoReportsWithFallbackConfig {
        @Bean
        Reports dailyReports() {
            return new Reports();
        }

        @Bean
        @Fallback
        Reports weeklyReports() {
            return new Reports();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ReportServiceConfig {
        volatile boolean serverExisted;

        @Bean
        ReportService reports(ConfigurableListableBeanFactory beanFactory) {
            serverExisted = beanFactory.containsSingleton("milauBackgroundJobServer");
            return new ReportsImpl();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class LateReportServiceConfig {
        volatile boolean serverExisted;

        @Bean
        @DependsOn("milauBackgroundJobServer")
        ReportService reports(ConfigurableListableBeanFactory beanFactory) {
            serverExisted = beanFactory.containsSingleton("milauBackgroundJobServer");
            return new ReportsImpl();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ShortShutdownPhaseConfig {
        @Bean
        DefaultLifecycleProcessor lifecycleProcessor() {
            var processor = new DefaultLifecycleProcessor();
            processor.setTimeoutPerShutdownPhase(50);
            return processor;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class JdkProxiedStaticReportsConfig {
        @Bean
        ReportService staticReports() {
            return (ReportService) new ProxyFactory(new StaticReportsImpl()).getProxy();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class JdkProxiedReportServiceConfig {
        @Bean
        ReportService reports() {
            return (ReportService) new ProxyFactory(new ReportsImpl()).getProxy();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ProxiedTickConfig {
        final TickHandler target = new TickHandler();

        @Bean
        @SuppressWarnings("unchecked")
        JobHandler<Tick> tickHandler() {
            var factory = new ProxyFactory(target);
            factory.setProxyTargetClass(true);
            return (JobHandler<Tick>) factory.getProxy();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnBeansConfig {
        final InMemoryJobStorage storage = new InMemoryJobStorage();
        final JsonMapper jsonMapper = new JacksonJsonMapper();

        @Bean
        InMemoryJobStorage myStorage() {
            return storage;
        }

        @Bean
        JsonMapper myJsonMapper() {
            return jsonMapper;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class FiltersConfig {
        final ConcurrentLinkedQueue<JobId> ran = new ConcurrentLinkedQueue<>();

        @Bean
        JobHandler<Greet> failingGreeter() {
            return (request, context) -> {
                throw new IllegalStateException("no greetings today");
            };
        }

        @Bean
        JobFilter recordingFilter() {
            return new JobFilter() {
                @Override
                public void afterRun(Job job, Throwable failure) {
                    ran.add(job.id());
                }
            };
        }

        @Bean
        RetryFilter slowRetries() {
            return RetryFilter.exponential(Duration.ofHours(1), Duration.ofHours(2)).withJitter(0);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoRetryFiltersConfig {
        @Bean
        RetryFilter firstRetries() {
            return RetryFilter.defaults();
        }

        @Bean
        RetryFilter secondRetries() {
            return RetryFilter.defaults();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class SlowConfig {
        final CountDownLatch started = new CountDownLatch(1);

        @Bean
        JobHandler<Greet> slowGreeter() {
            return (request, context) -> {
                started.countDown();
                Thread.sleep(1000);
            };
        }
    }
}
