# Lambda jobs

A lambda job is a job written as one method call. It needs no request class and no handler:

```java
JobClient client = new JobClient(storage);

client.enqueue(() -> mailer.sendWelcome(userId, "en-GB"));                     // JobLambda
client.<Mailer>enqueue(mailer -> mailer.sendWelcome(userId, "en-GB"));         // IocJobLambda
client.schedule(Instant.parse("2027-01-01T09:00:00Z"), Reports::rebuildAll);   // method references work too

RecurringJobClient recurring = new RecurringJobClient(storage);
recurring.createOrUpdate("reports.daily", Schedule.cron("0 9 * * *", ZoneId.of("Africa/Nairobi")),
        () -> reports.rebuild("sales"));

try (BackgroundJobServer server = BackgroundJobServer.builder(storage)   // no handlers needed
        .jobActivator(type -> applicationContext.getBean(type))         // optional: your IoC container
        .build()
        .start()) {
    // ...
}
```

The lambda never runs where you write it. When the job is created, Milau reads the lambda's bytecode, finds the one method it calls and works out each argument. It stores that call as data. A background job server later finds the method again, reads the arguments back, gets an object to call the method on, and calls it.

Everything here is clean-room Milau code, built on two JDK features: the serialized form javac and Kotlin generate for serializable lambdas (`java.lang.invoke.SerializedLambda`), and the class-file API that became final in Java 24 (`java.lang.classfile`). It needs no agent, no bytecode library and no preview features.

## What a job lambda may contain

A job lambda is **exactly one method call**. Each argument must be one of:

- a captured local variable or parameter, such as `userId`;
- a constant, such as `"en-GB"`, `42`, `true` or `String.class`;
- a field read from either of those, or a static field, such as `this.tenant`, `order.id` or `Region.DEFAULT`, read when the job is created.

Casts, widening and narrowing (`(long) count`) and the compiler's boxing and unboxing are allowed too. A block lambda can copy values into local variables first.

The call can be:

| Lambda | Method is called on |
|---|---|
| `() -> mailer.sendWelcome(id)` | a `Mailer` from the server's `JobActivator` |
| `() -> this.mailer.sendWelcome(id)` | the same: only the field's type, `Mailer`, is stored |
| `mailer::sendDigest` | the same |
| `client.<Mailer>enqueue(m -> m.sendWelcome(id))` | the same; the lambda's parameter is the service |
| `() -> Reports.purge(30)`, `Reports::purgeAll` | nothing: a static method |

**The object the method is called on is not stored**, only the type the lambda called it through. Whatever state `mailer` had when you enqueued the job is gone. When the job runs, the server's `JobActivator` supplies a `Mailer`. Put everything the job needs in the arguments.

Milau rejects anything else **when the job is created**, with an `UnsupportedJobLambdaException` (an `IllegalArgumentException`) that says what it found, where, and how to fix it:

| Lambda | Rejected because |
|---|---|
| `() -> m.send(a + b)` | it computes a value (`iadd`) |
| `() -> m.send("Dear " + name)` | it joins strings |
| `() -> m.send(user.getEmail())` | it calls `getEmail()` and then `send()`: one call only |
| `() -> m.send(vip ? a : b)` | it has a condition |
| `() -> m.send(new Letter(a))` | it creates a `Letter` |
| `() -> m.sendAll("a", "b")` | varargs create an array; pass an array or list variable |
| `() -> { m.a(); m.b(); }` | it calls two methods |
| `(Mailer m) -> other.forward(m)` | the service may only be the object the method is called on |
| `(Mailer m) -> m.send(m.defaultTo)` | it reads a field of the service |
| `() -> Thread.sleep(10)` | it calls a method of the Java platform |
| `Letter::new` | it is a constructor reference |
| `new JobLambda() { ... }` | it is an anonymous class, not a lambda or method reference |

Compute such values into variables before the lambda:

```java
String email = user.getEmail();
client.enqueue(() -> mailer.send(email, "Dear " + name));   // still rejected: it joins strings
String greeting = "Dear " + name;
client.enqueue(() -> mailer.send(email, greeting));         // fine
```

The bytecode of each lambda expression is read once and cached, so enqueueing the same lambda again only works out its arguments.

## Arguments

Each argument is written as JSON with the client's `JsonMapper` (Jackson by default). Milau then reads it back at once, as the server will, and rejects the lambda if it does not come back as written. A bad argument therefore fails when the job is created, not when it runs.

Arguments are read back with the method's declared parameter types, generics included, so `List<Order>` comes back as a list of `Order`s. These work:

- primitives and their boxes, `String`, `BigDecimal`, `BigInteger`, `UUID`, `java.time` values, enums, `Class` literals;
- records and beans;
- arrays, and lists, sets and maps of any of these, declared with their element types;
- `null` for any reference parameter.

A parameter of type `JobContext` is special: pass `null` for it, and the server supplies the running job's context, through which the method can [log and report progress](job-logs.md). Any other context is rejected when the job is created.

When the parameter type is wider than the argument, the argument's own class is stored too. This covers a record passed for an `Object` or type-variable (`<T>`) parameter, a `Circle` passed for a `Shape`, and a `Long` passed for a `Number`, so they read back as what they were. This covers application classes and the JDK value types above. It does not cover a collection's elements, so a `List<Order>` passed for a `T` parameter is rejected. Declare the parameter as `List<Order>` instead.

Kotlin data classes need Jackson to know their constructor parameters: compile with `-java-parameters` or register `jackson-module-kotlin`.

## The stored form

A lambda job is a job of the reserved type **`jvm:method`**. Its args name the method and hold the arguments:

```json
{
  "schemaVersion": 1,
  "id": "01a29819-624b-7c3a-8f2e-4d1c9a7b6e50",
  "type": "jvm:method",
  "queue": "default",
  "name": "Mailer.sendWelcome",
  "args": {
    "handler": "com.acme.Mailer#sendWelcome(long,java.lang.String)",
    "argumentTypes": ["long", "java.lang.String"],
    "arguments": [42, "en-GB"]
  },
  "labels": [],
  "metadata": {},
  "maxRetries": 10,
  "createdAt": "2026-12-21T10:15:30.123456Z"
}
```

| Member | Meaning |
|---|---|
| `handler` | The class the method is called through, `#`, the method name, and its parameter types in parentheses, separated by commas. Types are written as `Class.getTypeName()` gives them: `long`, `java.lang.String`, `com.acme.Outer$Inner`, `int[]`. The parameter types pick the overload. |
| `argumentTypes` | For each argument, the type to read it back as: the parameter type, or the argument's own class when the parameter type is wider (see above). |
| `arguments` | The arguments as JSON values, in order. Numbers keep their exact value. |

The job's default name is the method's, such as `Mailer.sendWelcome`. `JobOptions.withName` overrides it.

The descriptor is the same language-neutral [job descriptor](job-descriptor.md) as any other job. Only a JVM can run a `jvm:method` job, but any SDK, dashboard or tool can read one. `MethodCall` reads and writes these args. `JobLambdas.toMethodCall(lambda, jsonMapper)` shows what a lambda would store without creating a job.

No `@JobType` may use `jvm:method`: `JobRequest.typeOf` and the handler registry refuse it.

## Running lambda jobs

Every `BackgroundJobServer` runs `jvm:method` jobs. `BackgroundJobServer.builder(storage)` makes one without handlers. For each job, the server:

1. loads the class and finds the method by name and parameter types, on the class, its superclasses or its interfaces. The method is cached per handler. A class or method that is gone fails the attempt with an `IllegalStateException` that says so, and the job is retried like any failure, so a rolling deploy can catch up;
2. reads each argument back with its stored type, and supplies the job's context for a `JobContext` parameter;
3. asks the `JobActivator` for an instance of the class, unless the method is static;
4. calls the method with a `MethodHandle`. A method that returns completes the job. A method that throws fails the attempt with that exception, and the retry policy decides what happens next. `JobContext.current()` works inside the method as in any handler.

### `JobActivator`

The activator supplies the object a job's method is called on. It is asked once per run, with the type the lambda called the method through:

```java
BackgroundJobServer.builder(storage)
        .jobActivator(type -> applicationContext.getBean(type))   // Spring, Guice, Micronaut, ...
        .build();
```

The default, `JobActivator.noArgConstructor()`, creates a new instance per run with the class's no-argument constructor, which may be private. It cannot create interfaces, abstract classes or inner classes, and says so. An IoC container is the usual answer for those.

The [Spring Boot starter](spring-boot.md) configures a `SpringJobActivator`: it returns the bean of the type, the primary one if there are several, and falls back to the no-argument constructor for a type no bean has.

### Trust and safeguards

Job storage is trusted. Whoever can write a job can name any method of the application's classes and pass it arguments, just as they could enqueue any job type for its handler. As a safeguard, the server:

- never calls a method declared by a class of the Java platform (one loaded by the boot or platform class loader), such as `System.exit`;
- reads an argument as a type other than its parameter's only if that type is a subtype of the parameter type, and is an application class or plain JDK data (`String`, boxed primitives, `BigDecimal`, `BigInteger`, `UUID`, `java.time` values, `List`, `Set`, `Map`, `Collection`).

The client checks the same rules when a job is created.

## Kotlin

Kotlin lambdas passed as a `JobLambda` or `IocJobLambda` work the same way. The Kotlin compiler generates the same serializable form for them:

```kotlin
client.enqueue(JobLambda { mailer.sendWelcome(userId, "en-GB") })
client.enqueue(IocJobLambda<Mailer> { it.sendWelcome(userId, "en-GB") })
client.enqueue(JobLambda { sendReport(region) })   // a top-level function: a static method of its file class
```

Two Kotlin features compile to more than one call and are rejected: string templates (`"Dear $name"`), and calls that leave out arguments with default values, which go through a compiler-generated `$default` method. Pass every argument.

## Tests

The lambda corpus in `milau-core`'s tests covers each shape above. Every lambda is made into a job, run, and must call the same method with equal arguments. The corpus covers captured locals and fields, constants, static and instance methods, method references, IoC lambdas, every primitive and boxed type, records, enums, collections, arrays, generics, overloads, and Kotlin lambdas from a Kotlin test source set (`src/test/kotlin`). It also checks each rejection and its message. The published `milau-core` jar contains no Kotlin code and does not depend on Kotlin.
