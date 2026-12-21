package io.github.kigsmtua.milau.sample;

import io.github.kigsmtua.milau.core.client.JobClient;
import io.github.kigsmtua.milau.core.job.JobId;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Signs users up, and leaves the welcome email to a background job. */
@RestController
public class SignupController {

    /**
     * A sign-up request.
     *
     * @param email the new user's email address
     */
    public record Signup(String email) {
    }

    /**
     * The new user, and the job that welcomes them.
     *
     * @param userId the new user's id
     * @param welcomeJobId the id of the job that sends the welcome email
     */
    public record SignedUp(long userId, String welcomeJobId) {
    }

    private final JdbcClient jdbc;
    private final JobClient jobs;
    private final WelcomeMailer mailer;

    /**
     * Creates the controller.
     *
     * @param jdbc where users are stored
     * @param jobs creates jobs; the starter configures it
     * @param mailer sends welcome emails, in a job
     */
    public SignupController(JdbcClient jdbc, JobClient jobs, WelcomeMailer mailer) {
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.mailer = mailer;
    }

    /**
     * Signs a user up and enqueues their welcome email.
     *
     * @param signup the request
     * @return the user and the welcome job
     */
    @PostMapping("/signups")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SignedUp signUp(@RequestBody Signup signup) {
        long userId = jdbc.sql("INSERT INTO users (email) VALUES (:email) RETURNING id")
                .param("email", signup.email())
                .query(Long.class)
                .single();
        // A lambda job: Milau stores the call, WelcomeMailer#sendWelcome(long) with the user id, and a
        // server later calls it on the WelcomeMailer bean.
        JobId welcome = jobs.enqueue(() -> mailer.sendWelcome(userId));
        return new SignedUp(userId, welcome.toString());
    }
}
