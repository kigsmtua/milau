package io.github.kigsmtua.milau.core.client;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Names the logical job type of a {@link JobRequest} class. The name, not the Java class, is what
 * is stored with the job, so a request class can be renamed or moved, and code in another language
 * can create or run the same jobs.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface JobType {

    /**
     * Returns the job type, such as {@code email.send-welcome}: up to 128 characters of
     * {@code [A-Za-z0-9._:-]}, starting with a letter or digit.
     *
     * @return the job type
     */
    String value();
}
