package io.github.kigsmtua.milau.core.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.server.BackgroundJobServer;
import io.github.kigsmtua.milau.core.storage.memory.InMemoryJobStorage;
import java.time.Duration;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MilauJmxTest {

    private final MBeanServer mbeans = MBeanServerFactory.newMBeanServer();
    private final InMemoryJobStorage storage = new InMemoryJobStorage();
    private final MilauJmx jmx = new MilauJmx(mbeans);
    private final BackgroundJobServer server = BackgroundJobServer.builder(storage)
            .name("node \"1\", *")
            .queues("default", "emails")
            .workerCount(3)
            .pollInterval(Duration.ofMillis(20))
            .build();

    @AfterEach
    void close() {
        jmx.close();
        server.close();
    }

    @Test
    void showsAServer() throws Exception {
        ObjectName name = jmx.register(server);

        assertThat(name.getDomain()).isEqualTo("io.github.kigsmtua.milau");
        assertThat(ObjectName.unquote(name.getKeyProperty("name"))).isEqualTo(server.info().id());
        assertThat(attribute(name, "Id")).isEqualTo(server.info().id());
        assertThat(attribute(name, "Name")).isEqualTo("node \"1\", *");
        assertThat(attribute(name, "Queues")).isEqualTo(new String[] {"default", "emails"});
        assertThat(attribute(name, "WorkerCount")).isEqualTo(3);
        assertThat(attribute(name, "State")).isEqualTo("NEW");
        assertThat(attribute(name, "Master")).isEqualTo(false);

        server.start();
        new JobClient(storage).enqueue(() -> work());

        await(() -> attribute(name, "SucceededCount").equals(1L));
        assertThat(attribute(name, "State")).isEqualTo("RUNNING");
        assertThat(attribute(name, "Master")).isEqualTo(true);
        assertThat(attribute(name, "RetriedCount")).isEqualTo(0L);
        assertThat(attribute(name, "FailedCount")).isEqualTo(0L);
        await(() -> attribute(name, "RunningJobCount").equals(0));
    }

    @Test
    void pausesAndResumesAServer() throws Exception {
        ObjectName name = jmx.register(server);

        mbeans.invoke(name, "pause", null, null);
        assertThat(server.isPaused()).isTrue();
        assertThat(attribute(name, "Paused")).isEqualTo(true);

        mbeans.invoke(name, "resume", null, null);
        assertThat(server.isPaused()).isFalse();
    }

    @Test
    void countsWhatIsInStorage() {
        ObjectName name = jmx.register("jobs", storage, Duration.ZERO);
        assertThat(attribute(name, "EnqueuedJobs")).isEqualTo(-1L);
        // Any read starts a refresh, so only the first read of an MBean is sure to come before the counts.
        assertThat(attribute(jmx.register("unread", storage), "Servers")).isEqualTo(-1L);

        var client = new JobClient(storage);
        client.enqueue(() -> work());
        client.schedule(Instant.now().plusSeconds(3600), () -> work());
        storage.heartbeat(server.info());

        await(() -> attribute(name, "EnqueuedJobs").equals(1L));
        await(() -> attribute(name, "ScheduledJobs").equals(1L));
        await(() -> attribute(name, "Servers").equals(1L));
        for (String state : new String[] {"Processing", "Succeeded", "Failed", "Deleted"}) {
            assertThat(attribute(name, state + "Jobs")).as(state).isEqualTo(0L);
        }
    }

    @Test
    void refusesTheSameNameTwiceAndUnregistersEverythingOnClose() {
        ObjectName serverName = jmx.register(server);
        ObjectName storageName = jmx.register("jobs", storage);
        assertThatThrownBy(() -> jmx.register("jobs", storage)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> jmx.register(server)).isInstanceOf(IllegalStateException.class);

        jmx.close();

        assertThat(mbeans.isRegistered(serverName)).isFalse();
        assertThat(mbeans.isRegistered(storageName)).isFalse();
    }

    public static void work() {
    }

    private Object attribute(ObjectName name, String attribute) {
        try {
            return mbeans.getAttribute(name, attribute);
        } catch (Exception e) {
            throw new AssertionError(attribute, e);
        }
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met within 20 seconds");
            }
            Thread.onSpinWait();
        }
    }
}
