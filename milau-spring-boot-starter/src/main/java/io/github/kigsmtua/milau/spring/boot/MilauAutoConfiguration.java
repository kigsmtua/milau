package io.github.kigsmtua.milau.spring.boot;

import org.springframework.boot.autoconfigure.AutoConfiguration;

/** Milau auto-configuration. Registers no beans until the core API lands. */
@AutoConfiguration
public final class MilauAutoConfiguration {

    /** Creates the auto-configuration; Spring calls this. */
    public MilauAutoConfiguration() {
    }
}
