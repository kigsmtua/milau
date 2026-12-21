# Milau
[![CI](https://github.com/kigsmtua/milau/actions/workflows/ci.yml/badge.svg)](https://github.com/kigsmtua/milau/actions/workflows/ci.yml) [![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](https://github.com/kigsmtua/milau/blob/master/LICENSE)

> A distributed background job library for the JVM. Named after the famous milau bridge (yes architecture fascinates me).

## Milau 1.0 (in progress)

Milau's core is being rewritten from scratch as 1.0. Nothing is released yet, and there is no job API on `master` today: the build holds only the module skeleton.

- **Java 25 or later.** The modules compile for Java 25, the latest LTS, and CI tests them on Java 25 and on the newest GA JDK.
- **Modules:** `milau-core`, `milau-storage-postgres`, `milau-storage-redis`, `milau-dashboard`, `milau-spring-boot-starter` and `milau-test-fixtures`.
- **Storage:** a storage SPI from day one, with PostgreSQL first and Redis second.
- **Coordinates:** a single `milauGroup` Gradle property sets the groupId, with lowercase artifactIds. `io.github.kigsmtua` is a placeholder until the organisation domain is decided, so nothing is published to Maven Central yet.
- **License:** Apache-2.0.

### Building

```sh
./gradlew build
```

Gradle downloads a JDK 25 toolchain if none is installed. The storage tests start PostgreSQL and Redis with [Testcontainers](https://testcontainers.com/), so Docker must be running; they never use a database or Redis server on your machine.

## Milau 0.1 (superseded)

> **Superseded by 1.0.** The 0.1 code is no longer in the build; it remains in git history and at the `v0.1.0` tag, which was released under the MIT License. The notes below describe that prototype only.

> A distributed task queue supporting priorities and time based exection based on redis.
> The worker only supports one queue and uses Traditional threads based on CPU count.

Know how the 0.1 code behaves:
> - Jobs can be lost. A job is acknowledged before it runs, so a crash mid-job loses it.
> - There are no retries. A job that fails is gone after one attempt.
> - Run only one worker per queue. Several workers on the same queue run the same jobs repeatedly.

**Features (0.1)**
> 1. Jobs are executed at only a specified time in future.
> 2. Each job has 3 queues associated with it
> 3. Redis is the only supported backend

**Installation (0.1)**

Maven central

```xml
<dependency>
  <groupId>io.github.kigsmtua</groupId>
  <artifactId>Milau</artifactId>
  <version>0.1.0</version>
</dependency>
```

**How To Use (0.1)**

```java

@Task(
   queueName = "my-task-queue"
)
Class MyJob implements Runnable {

   private String name;

   public String getName() {
     return this.name;
   }
   public void setName(String name) {
     this.name = name;
   }
   public void run () {
       try {
            /// Sleep for some time to simulate execution
            Thread.sleep(1);
        } catch (InterruptedException e) {
      }
   }
}

Config config = new Config.ConfigBuilder("127.0.0.1", 6379).build();

Map<String , Object> jopProperties = new HashMap<>();
jopProperties.put("name", "johnDoe");

Client client = new Client(config);
client.enqueue(null,  MyJob.class, jopProperties, 0);

Worker worker = new Worker(config, queue);
Thread workerThread = new Thread(worker);
workerThread.start();

```

## Contributing
Please read [CONTRIBUTING.md](https://github.com/kigsmtua/milau/blob/master/CONTRIBUTING.md) and [CODE_OF_CONDUCT.md](https://github.com/kigsmtua/milau/blob/master/CODE_OF_CONDUCT.md)
Contributions are very welcome(the more the merrier)

## Versioning
We use [SemVer](https://semver.org/) for versioning. All releases are taggged please checkout a particular tag if testing as all code goes into master

## License
Milau is licensed under the [Apache License, Version 2.0](LICENSE). Copyright 2018-2026 John Kiragu.
