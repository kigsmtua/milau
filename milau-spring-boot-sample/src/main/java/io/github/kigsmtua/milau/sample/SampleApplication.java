package io.github.kigsmtua.milau.sample;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A sample application of Milau's Spring Boot starter. A sign-up enqueues a lambda job that sends the
 * welcome email, and a recurring job reports each day's sign-ups. Jobs are kept in PostgreSQL, the
 * application's DataSource, and run by the background job server the starter starts.
 */
@SpringBootApplication
public class SampleApplication {

    /** Spring Boot creates the application. */
    public SampleApplication() {
    }

    /**
     * Runs the application.
     *
     * @param args the command line
     */
    public static void main(String[] args) {
        SpringApplication.run(SampleApplication.class, args);
    }
}
