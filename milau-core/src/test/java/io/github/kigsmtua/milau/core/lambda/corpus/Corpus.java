package io.github.kigsmtua.milau.core.lambda.corpus;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The services the lambda corpus calls. Every method records its call, so a test can check that the
 * job ran the method it was written with and got the same arguments back. The default
 * {@code JobActivator} creates a new instance per run, so the record is static.
 */
public final class Corpus {

    /** One recorded method call. */
    public record Invocation(String method, List<Object> arguments) {
    }

    private static final List<Invocation> INVOCATIONS = new ArrayList<>();

    private Corpus() {
    }

    /** Records a call. */
    public static synchronized void record(String method, Object... arguments) {
        INVOCATIONS.add(new Invocation(method, Arrays.asList(arguments)));
    }

    /** Returns and forgets every recorded call. */
    public static synchronized List<Invocation> drain() {
        List<Invocation> calls = List.copyOf(INVOCATIONS);
        INVOCATIONS.clear();
        return calls;
    }

    /** An order: a record argument. */
    public record Order(String id, BigDecimal total, List<String> items) {
    }

    /** An enum argument; {@code HIGH} has a body, so its class is a subclass of {@code Priority}. */
    public enum Priority {
        LOW,
        HIGH {
            @Override
            public String toString() {
                return "high!";
            }
        }
    }

    /** A polymorphic argument type. */
    public sealed interface Shape permits Circle, Square {
    }

    /** A shape. */
    public record Circle(double radius) implements Shape {
    }

    /** A shape. */
    public record Square(double side) implements Shape {
    }

    /** A plain service with instance methods of every argument shape. */
    public static class Greeter {

        /** For {@code this.prefix} reads. */
        public String prefix = "Dr.";

        /** A final field initialized with a constant: javac reads {@code greeter.SALUTATION} as the constant. */
        public final String SALUTATION = "Dear";

        public void greet(String name) {
            record("greet", name);
        }

        public void greetTwice(String name, int times) {
            record("greetTwice", name, times);
        }

        public void primitives(boolean z, byte b, char c, short s, int i, long l, float f, double d) {
            record("primitives", z, b, c, s, i, l, f, d);
        }

        public void boxed(Boolean z, Integer i, Long l, Double d, Character c) {
            record("boxed", z, i, l, d, c);
        }

        public void order(Order order) {
            record("order", order);
        }

        public void priority(Priority priority) {
            record("priority", priority);
        }

        public void orders(List<Order> orders) {
            record("orders", orders);
        }

        public void counts(Map<String, Integer> counts) {
            record("counts", counts);
        }

        public void tags(Set<String> tags) {
            record("tags", tags);
        }

        public void ids(long[] ids) {
            record("ids", ids);
        }

        public void when(Instant at, UUID id, BigDecimal amount, LocalDate day) {
            record("when", at, id, amount, day);
        }

        public void overloaded(int value) {
            record("overloaded(int)", value);
        }

        public void overloaded(long value) {
            record("overloaded(long)", value);
        }

        public void overloaded(String value) {
            record("overloaded(String)", value);
        }

        public <T> void generic(T value) {
            record("generic", value);
        }

        public void anything(Object value) {
            record("anything", value);
        }

        public void shape(Shape shape) {
            record("shape", shape);
        }

        public void number(Number number) {
            record("number", number);
        }

        public int compute(int value) {
            record("compute", value);
            return value * 2;
        }

        public void nothing() {
            record("nothing");
        }

        public void fail(String message) throws IOException {
            record("fail", message);
            throw new IOException(message);
        }

        public void all(String... names) {
            record("all", (Object) names);
        }

        public void type(Class<?> type) {
            record("type", type);
        }
    }

    /** A value Jackson cannot write: its getter throws. */
    public static final class Unwritable {

        public String getValue() {
            throw new IllegalStateException("not today");
        }
    }

    /** A service with a subclass: calls go through the declared type. */
    public static class BaseService {

        public void inherited(String value) {
            record("inherited", value);
        }
    }

    /** A service that inherits its method. */
    public static class ChildService extends BaseService {
    }

    /** A service reached through an interface, so only an IoC container can supply it. */
    public interface Notifier {

        void notify(String message);
    }

    /** A notifier. */
    public static final class EmailNotifier implements Notifier {

        @Override
        public void notify(String message) {
            record("EmailNotifier.notify", message);
        }
    }

    /** A generic service. */
    public static class Repository<T> {

        public void save(T item) {
            record("save", item);
        }

        public void saveAll(List<T> items) {
            record("saveAll", items);
        }
    }

    /** A generic service fixed to orders. */
    public static class OrderRepository extends Repository<Order> {
    }

    /** Static methods. */
    public static final class StaticJobs {

        /** For static-field reads. */
        public static final String REGION = "eu-west";

        /** For non-constant static-field reads. */
        public static String current = "initial";

        private StaticJobs() {
        }

        public static void run(String key, int count) {
            record("StaticJobs.run", key, count);
        }

        public static void cleanup() {
            record("StaticJobs.cleanup");
        }
    }
}
