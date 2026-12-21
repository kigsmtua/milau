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
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Greeter;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Invocation;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Order;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.OrderRepository;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Priority;
import io.github.kigsmtua.milau.core.lambda.corpus.KotlinCorpus;
import io.github.kigsmtua.milau.core.lambda.corpus.KotlinCorpusKt;
import io.github.kigsmtua.milau.core.lambda.corpus.KotlinGreeter;
import io.github.kigsmtua.milau.core.lambda.corpus.KotlinJobs;
import io.github.kigsmtua.milau.core.lambda.corpus.Parcel;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The Kotlin lambda corpus: lambdas the Kotlin compiler wrote (see {@code KotlinCorpus.kt}), made
 * into jobs and run, which must call the same method with equal arguments.
 */
class KotlinLambdasTest {

    private final JsonMapper jsonMapper = new JacksonJsonMapper();
    private final MethodJobRunner runner = new MethodJobRunner(JobActivator.noArgConstructor(), jsonMapper,
            KotlinLambdasTest.class.getClassLoader());
    private final KotlinCorpus corpus = new KotlinCorpus(new Greeter());

    @AfterEach
    void forgetCalls() {
        Corpus.drain();
    }

    @Test
    void capturedLocals() throws Exception {
        MethodCall call = call(corpus.capturedLocals("Ada", 2));

        assertThat(call.handler()).isEqualTo(KotlinGreeter.class.getName() + "#greet(java.lang.String,int)");
        assertThat(run(corpus.capturedLocals("Ada", 2))).isEqualTo(invocation("KotlinGreeter.greet", "Ada", 2));
    }

    @Test
    void constantsAndFieldsOfTheCapturingObject() throws Exception {
        assertThat(run(corpus.constants())).isEqualTo(invocation("greetTwice", "constant", 7));
        assertThat(run(corpus.field())).isEqualTo(invocation("greet", "from a field"));
    }

    @Test
    void iocLambdasAndMethodReferences() throws Exception {
        assertThat(run(corpus.ioc("Ada"))).isEqualTo(invocation("KotlinGreeter.greet", "Ada", 2));
        assertThat(call(corpus.ioc("Ada")).className()).isEqualTo(KotlinGreeter.class.getName());
        assertThat(run(corpus.iocMethodReference())).isEqualTo(invocation("nothing"));
        assertThat(run(corpus.boundMethodReference())).isEqualTo(invocation("nothing"));
    }

    @Test
    void everyPrimitiveType() throws Exception {
        assertThat(run(corpus.primitives()))
                .isEqualTo(invocation("primitives", true, (byte) 1, 'k', (short) 2, 3, 4L, 5.5f, 6.25));
    }

    @Test
    void recordsEnumsAndLists() throws Exception {
        assertThat(run(corpus.record()))
                .isEqualTo(invocation("order", new Order("o-1", new BigDecimal("9.99"), List.of("a", "b"))));
        assertThat(run(corpus.enumConstant())).isEqualTo(invocation("priority", Priority.HIGH));
        assertThat(run(corpus.list()))
                .isEqualTo(invocation("orders", List.of(new Order("o-2", BigDecimal.ONE, List.of()))));
    }

    @Test
    void generics() throws Exception {
        Order order = new Order("o-9", BigDecimal.TEN, List.of());

        assertThat(run(corpus.generic(new OrderRepository(), order))).isEqualTo(invocation("save", order));
    }

    @Test
    void nullsDataClassesObjectsAndTopLevelFunctions() throws Exception {
        assertThat(run(corpus.nullArgument())).isEqualTo(invocation("KotlinGreeter.nullable", (Object) null));
        assertThat(run(corpus.dataClass())).isEqualTo(invocation("KotlinJobs.ship", new Parcel("p-1", 12)));
        assertThat(call(corpus.dataClass()).className()).isEqualTo(KotlinJobs.class.getName());
        assertThat(run(corpus.topLevelFunction())).isEqualTo(invocation("topLevel", "top"));
        assertThat(call(corpus.topLevelFunction()).className()).isEqualTo(KotlinCorpusKt.class.getName());
    }

    @Test
    void rejectsDefaultArgumentsAndStringTemplates() {
        assertThatThrownBy(() -> call(corpus.defaultArgument()))
                .isInstanceOf(UnsupportedJobLambdaException.class)
                .hasMessageContaining("which the compiler generated, as Kotlin does for default arguments");
        assertThatThrownBy(() -> call(corpus.stringTemplate("Ada")))
                .isInstanceOf(UnsupportedJobLambdaException.class)
                .hasMessageContaining("Milau cannot make a job of the lambda in " + KotlinCorpus.class.getName())
                .hasMessageContaining("it joins strings");
    }

    private MethodCall call(Serializable lambda) {
        return JobLambdas.toMethodCall(lambda, jsonMapper);
    }

    private Invocation run(Serializable lambda) throws Exception {
        MethodCall call = call(lambda);
        Corpus.drain();
        runner.run(Job.enqueued(new JobDescriptor(JobId.newId(), MethodCall.JOB_TYPE, JobConstraints.DEFAULT_QUEUE,
                call.displayName(), call.toArgs(jsonMapper), List.of(), Map.of(), 0, Instant.now())));
        List<Invocation> calls = Corpus.drain();
        assertThat(calls).hasSize(1);
        return calls.getFirst();
    }

    private static Invocation invocation(String method, Object... arguments) {
        return new Invocation(method, Arrays.asList(arguments));
    }
}
