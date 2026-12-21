package io.github.kigsmtua.milau.core.lambda;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Circle;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Greeter;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Invocation;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Running lambda jobs whose args were written by hand, as another SDK or an attacker could. */
class MethodJobRunnerTest {

    private static final String GREETER = Greeter.class.getName();

    private final JsonMapper jsonMapper = new JacksonJsonMapper();
    private final MethodJobRunner runner = new MethodJobRunner(JobActivator.noArgConstructor(), jsonMapper,
            MethodJobRunnerTest.class.getClassLoader());

    @AfterEach
    void forgetCalls() {
        Corpus.drain();
    }

    @Test
    void runsHandWrittenArgs() throws Exception {
        runner.run(job("{\"handler\":\"" + GREETER + "#greetTwice(java.lang.String,int)\","
                + "\"argumentTypes\":[\"java.lang.String\",\"int\"],\"arguments\":[\"Ada\",2]}"));

        assertThat(Corpus.drain()).containsExactly(new Invocation("greetTwice", List.of("Ada", 2)));
    }

    @Test
    void readsAnArgumentAsAStoredSubtype() throws Exception {
        runner.run(job("{\"handler\":\"" + GREETER + "#anything(java.lang.Object)\","
                + "\"argumentTypes\":[\"" + Circle.class.getName() + "\"],\"arguments\":[{\"radius\":2.0}]}"));

        assertThat(Corpus.drain()).containsExactly(new Invocation("anything", List.of(new Circle(2.0))));
    }

    @Test
    void refusesMethodsOfThePlatform() {
        assertThatThrownBy(() -> runner.run(job("{\"handler\":\"java.lang.System#exit(int)\","
                + "\"argumentTypes\":[\"int\"],\"arguments\":[1]}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("refusing to call java.lang.System#exit(int): lambda jobs never call methods of the"
                        + " Java platform");
        assertThatThrownBy(() -> runner.run(job("{\"handler\":\"" + GREETER + "#notify()\","
                + "\"argumentTypes\":[],\"arguments\":[]}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("refusing to call");
    }

    @Test
    void refusesArgumentTypesThatAreNotStorableSubtypes() {
        assertThatThrownBy(() -> runner.run(job("{\"handler\":\"" + GREETER + "#anything(java.lang.Object)\","
                + "\"argumentTypes\":[\"java.lang.ProcessBuilder\"],\"arguments\":[{}]}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot be read as java.lang.ProcessBuilder: it is not a storable subtype");
        assertThatThrownBy(() -> runner.run(job("{\"handler\":\"" + GREETER + "#greet(java.lang.String)\","
                + "\"argumentTypes\":[\"java.lang.Integer\"],\"arguments\":[1]}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not a storable subtype of the parameter type java.lang.String");
        assertThatThrownBy(() -> runner.run(job("{\"handler\":\"" + GREETER + "#greetTwice(java.lang.String,int)\","
                + "\"argumentTypes\":[\"java.lang.String\",\"long\"],\"arguments\":[\"a\",1]}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot read argument 2");
        assertThat(Corpus.drain()).isEmpty();
    }

    @Test
    void reportsMissingClassesAndMethods() {
        assertThatThrownBy(() -> runner.run(job("{\"handler\":\"com.acme.Gone#run()\","
                + "\"argumentTypes\":[],\"arguments\":[]}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot load a class of com.acme.Gone#run(): is the code that created the job deployed"
                        + " on this server?");
        assertThatThrownBy(() -> runner.run(job("{\"handler\":\"" + GREETER + "#greet(int)\","
                + "\"argumentTypes\":[\"int\"],\"arguments\":[1]}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("there is no method " + GREETER + "#greet(int)");
    }

    @Test
    void reportsAnActivatorThatReturnsTheWrongObject() {
        var wrong = new MethodJobRunner(type -> "not a greeter", jsonMapper, getClass().getClassLoader());

        assertThatThrownBy(() -> wrong.run(job("{\"handler\":\"" + GREETER + "#nothing()\","
                + "\"argumentTypes\":[],\"arguments\":[]}")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the JobActivator returned a java.lang.String for " + GREETER);
    }

    @Test
    void refusesJobsOfOtherTypes() {
        Job other = Job.enqueued(new JobDescriptor(JobId.newId(), "email.send", JobConstraints.DEFAULT_QUEUE, "x",
                "{}", List.of(), Map.of(), 0, Instant.now()));

        assertThatThrownBy(() -> runner.run(other))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not jvm:method");
    }

    @Test
    void theDefaultActivatorExplainsWhatItCannotCreate() {
        JobActivator activator = JobActivator.noArgConstructor();

        assertThatThrownBy(() -> activator.activate(Runnable.class)).hasMessageContaining("not a concrete class");
        assertThatThrownBy(() -> activator.activate(Inner.class)).hasMessageContaining("inner class");
        assertThatThrownBy(() -> activator.activate(Circle.class))
                .hasMessageContaining("has no constructor without arguments");
    }

    private Job job(String args) {
        return Job.enqueued(new JobDescriptor(JobId.newId(), MethodCall.JOB_TYPE, JobConstraints.DEFAULT_QUEUE,
                "hand-written", args, List.of(), Map.of(), 0, Instant.now()));
    }

    /** An inner class: the default activator cannot create it. */
    class Inner {
    }
}
