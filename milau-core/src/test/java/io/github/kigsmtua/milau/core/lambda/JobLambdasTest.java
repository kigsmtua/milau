package io.github.kigsmtua.milau.core.lambda;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.kigsmtua.milau.core.client.IocJobLambda;
import io.github.kigsmtua.milau.core.client.JobLambda;
import io.github.kigsmtua.milau.core.job.Job;
import io.github.kigsmtua.milau.core.job.JobConstraints;
import io.github.kigsmtua.milau.core.job.JobDescriptor;
import io.github.kigsmtua.milau.core.job.JobId;
import io.github.kigsmtua.milau.core.json.JacksonJsonMapper;
import io.github.kigsmtua.milau.core.json.JsonMapper;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.BaseService;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.ChildService;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Circle;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.EmailNotifier;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Greeter;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Invocation;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Notifier;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Order;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.OrderRepository;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Priority;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Repository;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.Square;
import io.github.kigsmtua.milau.core.lambda.corpus.Corpus.StaticJobs;
import java.io.IOException;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The Java lambda corpus: each lambda is turned into a job's {@link MethodCall}, stored as a job's
 * args, and run by a {@link MethodJobRunner}, which must call the same method with equal arguments.
 */
class JobLambdasTest {

    private static final String GREETER = Greeter.class.getName();

    private final JsonMapper jsonMapper = new JacksonJsonMapper();
    private final MethodJobRunner runner = new MethodJobRunner(JobActivator.noArgConstructor(), jsonMapper,
            JobLambdasTest.class.getClassLoader());

    // Fields of the test instance, read by lambdas that capture `this`.
    private final String title = "Prof.";
    private final Greeter fieldGreeter = new Greeter();

    @AfterEach
    void forgetCalls() {
        Corpus.drain();
    }

    // ------------------------------------------------------------------ what is stored

    @Test
    void storesTheMethodItsParameterTypesAndTheArgumentsAsJson() {
        Greeter greeter = new Greeter();
        String name = "Ada";
        int times = 3;

        MethodCall call = call(() -> greeter.greetTwice(name, times));

        assertThat(call.className()).isEqualTo(GREETER);
        assertThat(call.methodName()).isEqualTo("greetTwice");
        assertThat(call.handler()).isEqualTo(GREETER + "#greetTwice(java.lang.String,int)");
        assertThat(call.parameterTypes()).containsExactly("java.lang.String", "int");
        assertThat(call.argumentTypes()).containsExactly("java.lang.String", "int");
        assertThat(call.arguments()).containsExactly("\"Ada\"", "3");
        assertThat(call.displayName()).isEqualTo("Corpus$Greeter.greetTwice");
        assertThat(call.toArgs(jsonMapper)).isEqualTo("{\"handler\":\"" + GREETER
                + "#greetTwice(java.lang.String,int)\",\"argumentTypes\":[\"java.lang.String\",\"int\"],"
                + "\"arguments\":[\"Ada\",3]}");
    }

    @Test
    void theCapturedObjectIsNotStoredOnlyItsType() {
        Greeter greeter = new Greeter();
        greeter.prefix = "changed";

        MethodCall call = call(() -> greeter.greet("x"));

        assertThat(call.toArgs(jsonMapper)).doesNotContain("changed");
        assertThat(call.className()).isEqualTo(GREETER);
    }

    // ------------------------------------------------------------------ captured values

    @Test
    void capturedLocals() throws Exception {
        Greeter greeter = new Greeter();
        String name = "Ada";
        int times = 2;

        assertThat(run(() -> greeter.greetTwice(name, times))).isEqualTo(invocation("greetTwice", "Ada", 2));
    }

    @Test
    void constants() throws Exception {
        Greeter greeter = new Greeter();

        assertThat(run(() -> greeter.greetTwice("hello", 7))).isEqualTo(invocation("greetTwice", "hello", 7));
    }

    @Test
    void fieldsOfThisAndOfCapturedObjects() throws Exception {
        Greeter greeter = new Greeter();

        assertThat(run(() -> greeter.greet(title))).isEqualTo(invocation("greet", "Prof."));
        assertThat(run(() -> greeter.greet(greeter.prefix))).isEqualTo(invocation("greet", "Dr."));
        assertThat(run(() -> fieldGreeter.greet("via a field"))).isEqualTo(invocation("greet", "via a field"));
    }

    @Test
    void qualifiedReadsOfConstantFinalFields() throws Exception {
        // javac compiles `this.title` and `greeter.SALUTATION` as a null check of the object
        // (Objects.requireNonNull, result discarded) followed by the constant.
        Greeter greeter = new Greeter();

        assertThat(run(() -> greeter.greet(this.title))).isEqualTo(invocation("greet", "Prof."));
        assertThat(run(() -> greeter.greet(greeter.SALUTATION))).isEqualTo(invocation("greet", "Dear"));
        assertRejected(() -> greeter.greet(java.util.Objects.requireNonNull(title)),
                "it uses the result of Objects.requireNonNull()");
        // An explicit null guard is a second call, not javac's constant-field check: running the
        // job without it would drop the check the lambda makes.
        String maybe = null;
        assertRejected(() -> {
            java.util.Objects.requireNonNull(maybe);
            greeter.greet(title);
        }, "a job lambda calls exactly one method");
        assertRejected(() -> {
            Object checked = java.util.Objects.requireNonNull(maybe);
            greeter.greet(title);
        }, "a job lambda calls exactly one method");
        // The same bytecode as a constant-field read: requireNonNull(maybe); pop; constant; the call.
        assertRejected(() -> {
            java.util.Objects.requireNonNull(maybe);
            StaticJobs.run("purge", 30);
        }, "a job lambda calls exactly one method");
    }

    @Test
    void staticFieldsAreReadWhenTheJobIsCreated() throws Exception {
        Greeter greeter = new Greeter();
        StaticJobs.current = "at enqueue";
        Job job = job(call(() -> greeter.greet(StaticJobs.current)));
        StaticJobs.current = "later";

        runner.run(job);

        assertThat(Corpus.drain()).containsExactly(invocation("greet", "at enqueue"));
        assertThat(run(() -> greeter.greet(StaticJobs.REGION))).isEqualTo(invocation("greet", "eu-west"));
    }

    @Test
    void localVariablesInABlockLambda() throws Exception {
        Greeter greeter = new Greeter();
        String name = "Ada";

        assertThat(run(() -> {
            String copy = name;
            int times = 3;
            greeter.greetTwice(copy, times);
        })).isEqualTo(invocation("greetTwice", "Ada", 3));
    }

    // ------------------------------------------------------------------ argument types

    @Test
    void everyPrimitiveTypeCapturedAndConstant() throws Exception {
        Greeter greeter = new Greeter();
        boolean z = true;
        byte b = 1;
        char c = 'k';
        short s = 2;
        int i = 3;
        long l = 4L;
        float f = 5.5f;
        double d = 6.25;
        Invocation expected = invocation("primitives", true, (byte) 1, 'k', (short) 2, 3, 4L, 5.5f, 6.25);

        assertThat(run(() -> greeter.primitives(z, b, c, s, i, l, f, d))).isEqualTo(expected);
        assertThat(run(() -> greeter.primitives(true, (byte) 1, 'k', (short) 2, 3, 4L, 5.5f, 6.25)))
                .isEqualTo(expected);
    }

    @Test
    void extremePrimitiveValues() throws Exception {
        Greeter greeter = new Greeter();
        long big = Long.MAX_VALUE;
        double tiny = Double.MIN_VALUE;

        assertThat(run(() -> greeter.primitives(false, Byte.MIN_VALUE, '\u00e9', Short.MAX_VALUE,
                Integer.MIN_VALUE, big, Float.MAX_VALUE, tiny)))
                .isEqualTo(invocation("primitives", false, Byte.MIN_VALUE, '\u00e9', Short.MAX_VALUE,
                        Integer.MIN_VALUE, Long.MAX_VALUE, Float.MAX_VALUE, Double.MIN_VALUE));
    }

    @Test
    void boxedValuesAndNull() throws Exception {
        Greeter greeter = new Greeter();
        Integer count = 9;
        Long none = null;

        assertThat(run(() -> greeter.boxed(true, count, none, 2.5, 'x')))
                .isEqualTo(invocation("boxed", true, 9, null, 2.5, 'x'));
    }

    @Test
    void autoboxingAndUnboxing() throws Exception {
        Greeter greeter = new Greeter();
        int primitive = 4;
        Integer boxed = 5;

        assertThat(run(() -> greeter.boxed(null, primitive, 6L, null, null)))
                .isEqualTo(invocation("boxed", null, 4, 6L, null, null));
        assertThat(run(() -> greeter.greetTwice("x", boxed))).isEqualTo(invocation("greetTwice", "x", 5));
    }

    @Test
    void wideningAndNarrowingConversions() throws Exception {
        Greeter greeter = new Greeter();
        int small = 5;
        long large = 7;

        assertThat(run(() -> greeter.overloaded((long) small))).isEqualTo(invocation("overloaded(long)", 5L));
        assertThat(run(() -> greeter.overloaded((int) large))).isEqualTo(invocation("overloaded(int)", 7));
    }

    @Test
    void recordsAndEnums() throws Exception {
        Greeter greeter = new Greeter();
        Order order = new Order("o-1", new BigDecimal("19.990"), List.of("book", "pen"));

        assertThat(run(() -> greeter.order(order))).isEqualTo(invocation("order", order));
        assertThat(run(() -> greeter.priority(Priority.LOW))).isEqualTo(invocation("priority", Priority.LOW));
        Priority high = Priority.HIGH;
        assertThat(call(() -> greeter.priority(high)).argumentTypes()).containsExactly(Priority.class.getName());
        assertThat(run(() -> greeter.priority(high))).isEqualTo(invocation("priority", Priority.HIGH));
    }

    @Test
    void collectionsKeepTheirElementTypes() throws Exception {
        Greeter greeter = new Greeter();
        List<Order> orders = List.of(new Order("o-1", BigDecimal.ONE, List.of()), new Order("o-2", BigDecimal.TEN,
                List.of("x")));
        Map<String, Integer> counts = new LinkedHashMap<>(Map.of("a", 1));
        Set<String> tags = new LinkedHashSet<>(List.of("x", "y"));

        assertThat(run(() -> greeter.orders(orders))).isEqualTo(invocation("orders", orders));
        assertThat(run(() -> greeter.counts(counts))).isEqualTo(invocation("counts", counts));
        assertThat(run(() -> greeter.tags(tags))).isEqualTo(invocation("tags", tags));
    }

    @Test
    void arrays() throws Exception {
        Greeter greeter = new Greeter();
        long[] ids = {3, 1, 2};

        Invocation invocation = run(() -> greeter.ids(ids));

        assertThat(invocation.method()).isEqualTo("ids");
        assertThat((long[]) invocation.arguments().getFirst()).containsExactly(3, 1, 2);
        assertThat(call(() -> greeter.ids(ids)).parameterTypes()).containsExactly("long[]");
    }

    @Test
    void timesIdsAndExactDecimals() throws Exception {
        Greeter greeter = new Greeter();
        Instant at = Instant.parse("2026-12-21T10:15:30.123456Z");
        UUID id = UUID.fromString("01a29819-624b-7c3a-8f2e-4d1c9a7b6e50");
        BigDecimal amount = new BigDecimal("12345678901234567890.0000000001");
        LocalDate day = LocalDate.of(2027, 2, 28);

        assertThat(run(() -> greeter.when(at, id, amount, day))).isEqualTo(invocation("when", at, id, amount, day));
    }

    @Test
    void classLiterals() throws Exception {
        Greeter greeter = new Greeter();

        assertThat(run(() -> greeter.type(String.class))).isEqualTo(invocation("type", String.class));
    }

    @Test
    void overloadsArePickedByParameterTypes() throws Exception {
        Greeter greeter = new Greeter();

        assertThat(run(() -> greeter.overloaded(1))).isEqualTo(invocation("overloaded(int)", 1));
        assertThat(run(() -> greeter.overloaded(1L))).isEqualTo(invocation("overloaded(long)", 1L));
        assertThat(run(() -> greeter.overloaded("1"))).isEqualTo(invocation("overloaded(String)", "1"));
        assertThat(call(() -> greeter.overloaded(1L)).handler()).isEqualTo(GREETER + "#overloaded(long)");
    }

    @Test
    void genericMethodsStoreTheArgumentsOwnClass() throws Exception {
        Greeter greeter = new Greeter();
        Order order = new Order("o-3", BigDecimal.ONE, List.of());

        MethodCall call = call(() -> greeter.generic(order));

        assertThat(call.parameterTypes()).containsExactly("java.lang.Object");
        assertThat(call.argumentTypes()).containsExactly(Order.class.getName());
        assertThat(run(() -> greeter.generic(order))).isEqualTo(invocation("generic", order));
        List<String> names = List.of("a", "b");
        assertThat(run(() -> greeter.generic(names))).isEqualTo(invocation("generic", names));
    }

    @Test
    void genericServices() throws Exception {
        Order order = new Order("o-4", BigDecimal.TEN, List.of("z"));
        Repository<Order> repository = new OrderRepository();
        OrderRepository orders = new OrderRepository();

        assertThat(run(() -> repository.save(order))).isEqualTo(invocation("save", order));
        assertThat(call(() -> repository.save(order)).className()).isEqualTo(Repository.class.getName());
        assertThat(run(() -> orders.save(order))).isEqualTo(invocation("save", order));
        assertThat(call(() -> orders.save(order)).className()).isEqualTo(OrderRepository.class.getName());
    }

    @Test
    void polymorphicArgumentsKeepTheirClass() throws Exception {
        Greeter greeter = new Greeter();
        Circle circle = new Circle(1.5);
        Square square = new Square(2);
        long count = 12;

        assertThat(run(() -> greeter.shape(circle))).isEqualTo(invocation("shape", circle));
        assertThat(run(() -> greeter.anything(square))).isEqualTo(invocation("anything", square));
        assertThat(run(() -> greeter.number(count))).isEqualTo(invocation("number", 12L));
    }

    // ------------------------------------------------------------------ targets

    @Test
    void staticMethods() throws Exception {
        String key = "k";

        assertThat(run(() -> StaticJobs.run(key, 2))).isEqualTo(invocation("StaticJobs.run", "k", 2));
        assertThat(call(() -> StaticJobs.run(key, 2)).className()).isEqualTo(StaticJobs.class.getName());
    }

    @Test
    void methodReferences() throws Exception {
        Greeter greeter = new Greeter();

        assertThat(run(StaticJobs::cleanup)).isEqualTo(invocation("StaticJobs.cleanup"));
        assertThat(run(greeter::nothing)).isEqualTo(invocation("nothing"));
        assertThat(run(Greeter.class, Greeter::nothing)).isEqualTo(invocation("nothing"));
    }

    @Test
    void varargsWithAnArrayVariable() throws Exception {
        Greeter greeter = new Greeter();
        String[] names = {"a", "b"};

        Invocation invocation = run(() -> greeter.all(names));

        assertThat((String[]) invocation.arguments().getFirst()).containsExactly("a", "b");
    }

    @Test
    void methodsThatReturnAValue() throws Exception {
        Greeter greeter = new Greeter();

        assertThat(run(() -> greeter.compute(21))).isEqualTo(invocation("compute", 21));
    }

    @Test
    void inheritedMethodsAreCalledThroughTheDeclaredType() throws Exception {
        ChildService child = new ChildService();

        MethodCall call = call(() -> child.inherited("x"));

        assertThat(call.className()).isEqualTo(ChildService.class.getName());
        assertThat(run(() -> child.inherited("x"))).isEqualTo(invocation("inherited", "x"));
        BaseService base = child;
        assertThat(call(() -> base.inherited("x")).className()).isEqualTo(BaseService.class.getName());
    }

    @Test
    void iocLambdasCallTheService() throws Exception {
        String name = "Ada";

        assertThat(run(Greeter.class, g -> g.greetTwice(name, 2))).isEqualTo(invocation("greetTwice", "Ada", 2));
        assertThat(call((IocJobLambda<Greeter>) g -> g.greet(name)).className()).isEqualTo(GREETER);
    }

    @Test
    void anActivatorSuppliesInterfaces() throws Exception {
        var notifier = new EmailNotifier();
        var activating = new MethodJobRunner(type -> type == Notifier.class ? notifier : type.getConstructor()
                .newInstance(), jsonMapper, getClass().getClassLoader());
        Job job = job(call((IocJobLambda<Notifier>) n -> n.notify("hello")));

        activating.run(job);

        assertThat(call((IocJobLambda<Notifier>) n -> n.notify("hello")).className()).isEqualTo(Notifier.class.getName());
        assertThat(Corpus.drain()).containsExactly(invocation("EmailNotifier.notify", "hello"));
        assertThatThrownBy(() -> runner.run(job))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a concrete class");
    }

    @Test
    void theMethodsExceptionIsTheJobsFailure() {
        Greeter greeter = new Greeter();

        assertThatThrownBy(() -> run(() -> greeter.fail("boom")))
                .isInstanceOf(IOException.class)
                .hasMessage("boom");
    }

    @Test
    void theSameLambdaExpressionGetsItsOwnCapturedValuesEachTime() throws Exception {
        Greeter greeter = new Greeter();
        for (String name : List.of("a", "b", "c")) {
            assertThat(run(() -> greeter.greet(name))).isEqualTo(invocation("greet", name));
        }
    }

    // ------------------------------------------------------------------ rejected lambdas

    @Test
    void rejectsComputedArguments() {
        Greeter greeter = new Greeter();
        String name = "Ada";
        int n = 1;
        boolean flag = true;

        assertRejected(() -> greeter.greetTwice(name, n + 1), "it computes a value (iadd)");
        assertRejected(() -> greeter.greet("Dr. " + name), "it joins strings");
        assertRejected(() -> greeter.greet(name.trim()), "it calls String.trim() and then greet()");
        assertRejected(() -> greeter.greet(flag ? "a" : "b"), "it has a condition or a loop");
        assertRejected(() -> greeter.order(new Order(name, BigDecimal.ONE, List.of())), "it creates a Corpus$Order");
        assertRejected(() -> greeter.all("a", name), "it creates an array, as varargs calls do");
    }

    @Test
    void rejectsMoreThanOneCall() {
        Greeter greeter = new Greeter();

        assertRejected(() -> {
            greeter.greet("a");
            greeter.greet("b");
        }, "it calls Corpus$Greeter.greet() and then greet(); a job lambda calls exactly one method");
        assertRejected(() -> { }, "it calls no method");
    }

    @Test
    void rejectsTheServiceAsAnArgumentOrItsFields() {
        Greeter other = new Greeter();

        assertRejectedIoc(g -> other.anything(g), "argument 1 of Corpus$Greeter.anything() uses the service");
        assertRejectedIoc(g -> other.greet(g.prefix), "it reads the field prefix of the service");
    }

    @Test
    void rejectsArgumentsThatCannotBeComputed() {
        Greeter greeter = new Greeter();
        Integer missing = null;
        Greeter none = null;

        assertRejected(() -> greeter.greetTwice("x", missing),
                "cannot compute argument 2 of Corpus$Greeter.greetTwice(): it is null, but the method takes a int");
        assertRejected(() -> greeter.greet(none.prefix),
                "cannot compute argument 1 of Corpus$Greeter.greet(): it reads the field prefix of null");
    }

    @Test
    void rejectsArgumentsThatDoNotSurviveJson() {
        Greeter greeter = new Greeter();
        var opaque = new Object();
        List<Order> orders = List.of(new Order("o", BigDecimal.ONE, List.of()));

        var unwritable = new Corpus.Unwritable();

        assertRejected(() -> greeter.anything(unwritable), "argument 1 of Corpus$Greeter.anything() (a "
                + Corpus.Unwritable.class.getName() + ") cannot be written as JSON");
        assertRejected(() -> greeter.anything(opaque), "argument 1 of Corpus$Greeter.anything() (a java.lang.Object)"
                + " would be read back from its JSON {} as a java.util.LinkedHashMap");
        assertRejected(() -> greeter.generic(orders), "would be read back from its JSON");
    }

    @Test
    void rejectsMethodsOfThePlatform() {
        Greeter greeter = new Greeter();

        assertRejected(() -> Thread.sleep(10), "it calls java.lang.Thread.sleep(), a method of the Java platform");
        assertRejected(greeter::notifyAll, "it calls java.lang.Object.notifyAll(), a method of the Java platform");
    }

    @Test
    void rejectsWhatIsNotALambda() {
        Greeter greeter = new Greeter();
        @SuppressWarnings("serial")
        JobLambda anonymous = new JobLambda() {
            @Override
            public void run() {
                greeter.nothing();
            }
        };

        assertThatThrownBy(() -> call(anonymous))
                .isInstanceOf(UnsupportedJobLambdaException.class)
                .hasMessageContaining("it is not a lambda or a method reference");
        assertRejected(Greeter::new, "it is a constructor reference");
    }

    // ------------------------------------------------------------------ helpers

    private MethodCall call(JobLambda lambda) {
        return JobLambdas.toMethodCall(lambda, jsonMapper);
    }

    private MethodCall call(Serializable lambda) {
        return JobLambdas.toMethodCall(lambda, jsonMapper);
    }

    private Invocation run(JobLambda lambda) throws Exception {
        return runJob(call(lambda));
    }

    private <S> Invocation run(Class<S> service, IocJobLambda<S> lambda) throws Exception {
        assertThat(service).isNotNull();
        return runJob(call(lambda));
    }

    private Invocation runJob(MethodCall call) throws Exception {
        Corpus.drain();
        runner.run(job(call));
        List<Invocation> calls = Corpus.drain();
        assertThat(calls).hasSize(1);
        return calls.getFirst();
    }

    private Job job(MethodCall call) {
        return Job.enqueued(new JobDescriptor(JobId.newId(), MethodCall.JOB_TYPE, JobConstraints.DEFAULT_QUEUE,
                call.displayName(), call.toArgs(jsonMapper), List.of(), Map.of(), 0, Instant.now()));
    }

    private static Invocation invocation(String method, Object... arguments) {
        return new Invocation(method, Arrays.asList(arguments));
    }

    private void assertRejected(JobLambda lambda, String message) {
        assertThatThrownBy(() -> call(lambda))
                .isInstanceOf(UnsupportedJobLambdaException.class)
                .hasMessageContaining(message);
    }

    private void assertRejectedIoc(IocJobLambda<Greeter> lambda, String message) {
        assertThatThrownBy(() -> call(lambda))
                .isInstanceOf(UnsupportedJobLambdaException.class)
                .hasMessageContaining(message);
    }
}
