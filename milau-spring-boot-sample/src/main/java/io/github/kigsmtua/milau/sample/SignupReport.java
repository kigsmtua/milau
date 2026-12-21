package io.github.kigsmtua.milau.sample;

import io.github.kigsmtua.milau.core.client.Recurring;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Reports each day's sign-ups. */
@Component
public class SignupReport {

    private final JdbcClient jdbc;

    /**
     * Creates the report.
     *
     * @param jdbc where users and reports are
     */
    public SignupReport(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Counts today's sign-ups so far into the report for today. A recurring job runs it every day at
     * 23:55 UTC; the starter finds the annotation and the master server makes one run per day, however
     * many instances run.
     */
    @Recurring(id = "signups.daily-report", cron = "55 23 * * *")
    public void reportToday() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        jdbc.sql("""
                INSERT INTO signup_reports (day, signups)
                SELECT :day, count(*) FROM users WHERE created_at >= :day AND created_at < :next
                ON CONFLICT (day) DO UPDATE SET signups = excluded.signups
                """)
                .param("day", today)
                .param("next", today.plusDays(1))
                .update();
    }
}
