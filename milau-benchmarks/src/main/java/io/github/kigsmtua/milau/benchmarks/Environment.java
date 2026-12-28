package io.github.kigsmtua.milau.benchmarks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.testcontainers.DockerClientFactory;

/** The machine and software a run was made on. Names no host or user. */
final class Environment {

    private static final double GIB = 1L << 30;

    private Environment() {
    }

    static Map<String, String> describe(boolean docker) {
        var facts = new LinkedHashMap<String, String>();
        facts.put("CPU", cpu() + ", " + Runtime.getRuntime().availableProcessors() + " processors");
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            facts.put("Memory", gib(os.getTotalMemorySize()));
        }
        facts.put("Operating system", System.getProperty("os.name") + " " + System.getProperty("os.version") + " "
                + System.getProperty("os.arch"));
        facts.put("Load average before the run", loadAverage());
        facts.put("Java", System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version")
                + ", heap " + gib(Runtime.getRuntime().maxMemory()));
        if (docker) {
            var info = DockerClientFactory.instance().client().infoCmd().exec();
            facts.put("Docker", info.getServerVersion() + " on " + info.getOperatingSystem() + ", "
                    + info.getNCPU() + " processors, " + gib(info.getMemTotal()));
        }
        return facts;
    }

    static String loadAverage() {
        double load = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
        return load < 0 ? "unknown" : String.format(Locale.ROOT, "%.1f", load);
    }

    private static String gib(long bytes) {
        return String.format(Locale.ROOT, "%.1f GiB", bytes / GIB);
    }

    private static String cpu() {
        try {
            var cpuinfo = Path.of("/proc/cpuinfo");
            if (Files.exists(cpuinfo)) {
                try (var lines = Files.lines(cpuinfo)) {
                    return lines.filter(line -> line.startsWith("model name"))
                            .map(line -> line.substring(line.indexOf(':') + 1).strip())
                            .findFirst()
                            .orElse("unknown CPU");
                }
            }
            if (System.getProperty("os.name").startsWith("Mac")) {
                var process = new ProcessBuilder("sysctl", "-n", "machdep.cpu.brand_string").start();
                return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            }
            return "unknown CPU";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
