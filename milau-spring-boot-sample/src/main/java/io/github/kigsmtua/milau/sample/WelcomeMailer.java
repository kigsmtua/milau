package io.github.kigsmtua.milau.sample;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Sends welcome emails; here, it records them. Lambda jobs call it, on this bean. */
@Service
public class WelcomeMailer {

    private final JdbcClient jdbc;

    /**
     * Creates the mailer.
     *
     * @param jdbc where users and sent emails are
     */
    public WelcomeMailer(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Sends a user the welcome email, once.
     *
     * @param userId the user
     */
    public void sendWelcome(long userId) {
        String email = jdbc.sql("SELECT email FROM users WHERE id = :id")
                .param("id", userId)
                .query(String.class)
                .single();
        // A job runs at least once: make sending idempotent.
        jdbc.sql("INSERT INTO welcome_emails (user_id, email) VALUES (:id, :email) ON CONFLICT (user_id) DO NOTHING")
                .param("id", userId)
                .param("email", email)
                .update();
    }
}
