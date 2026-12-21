package io.github.kigsmtua.milau.core.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CronScheduleTest {

    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    /** The days the daylight saving time tests cover: all of 2026. */
    private static final int DAYS = 365;

    /** Zones with daylight saving time in both hemispheres, a 30-minute shift and a midnight change. */
    private static final List<ZoneId> DST_ZONES = List.of(
            ZoneId.of("America/New_York"), ZoneId.of("Europe/London"), ZoneId.of("Europe/Paris"),
            ZoneId.of("Australia/Sydney"), ZoneId.of("Australia/Lord_Howe"), ZoneId.of("America/Santiago"));

    @Nested
    class Parsing {

        @Test
        void normalizesWhitespaceAndCase() {
            CronSchedule schedule = Schedule.cron("  0   9 * *\tmon-fri ");

            assertThat(schedule.expression()).isEqualTo("0 9 * * MON-FRI");
            assertThat(schedule).isEqualTo(Schedule.cron("0 9 * * MON-FRI"));
            assertThat(schedule).hasSameHashCodeAs(Schedule.cron("0 9 * * MON-FRI"));
        }

        @Test
        void macrosKeepTheirName() {
            assertThat(Schedule.cron("@DAILY").expression()).isEqualTo("@daily");
            assertThat(Schedule.cron("@daily")).isNotEqualTo(Schedule.cron("0 0 * * *"));
        }

        @Test
        void utcIsOneZoneHoweverItIsWritten() {
            CronSchedule utc = Schedule.cron("@hourly");

            assertThat(Schedule.cron("@hourly", ZoneId.of("UTC"))).isEqualTo(utc);
            assertThat(Schedule.cron("@hourly", ZoneId.of("+00:00"))).isEqualTo(utc);
            assertThat(utc.zone()).isEqualTo(ZoneOffset.UTC);
            assertThat(Schedule.cron("@hourly", ZoneId.of("Europe/Paris"))).isNotEqualTo(utc);
        }

        @Test
        void errorsNameTheExpressionAndTheField() {
            assertThatThrownBy(() -> Schedule.cron("0 25 * * *"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("'0 25 * * *'")
                    .hasMessageContaining("hour");
            assertThatThrownBy(() -> Schedule.cron("0 0 31 2 *"))
                    .hasMessageContaining("never fires");
            assertThatThrownBy(() -> Schedule.cron("@reboot"))
                    .hasMessageContaining("unknown macro");
        }

        @Test
        void parseTellsIntervalsFromCronExpressions() {
            assertThat(Schedule.parse("PT15M", null)).isEqualTo(Schedule.every(Duration.ofMinutes(15)));
            assertThat(Schedule.parse("0 9 * * *", ZoneId.of("Europe/Paris")))
                    .isEqualTo(Schedule.cron("0 9 * * *", ZoneId.of("Europe/Paris")));
            assertThat(Schedule.parse("0 9 * * *", null)).isEqualTo(Schedule.cron("0 9 * * *"));
            assertThatThrownBy(() -> Schedule.parse("PT15M", ZoneOffset.UTC))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("no time zone");
        }

        @Test
        void theTextFormReadsBackToAnEqualSchedule() {
            for (Schedule schedule : List.of(
                    Schedule.cron("*/5 9-17 * * MON-FRI", ZoneId.of("Africa/Nairobi")),
                    Schedule.cron("@weekly"),
                    Schedule.cron("0 0 L * *", ZoneId.of("+03:00")),
                    Schedule.every(Duration.ofHours(6)))) {
                assertThat(Schedule.parse(schedule.expression(), schedule.zone())).isEqualTo(schedule);
            }
        }
    }

    @Nested
    class NextSlot {

        @Test
        void isAlwaysAWholeSecondStrictlyAfter() {
            CronSchedule everySecond = Schedule.cron("* * * * * *");

            assertThat(everySecond.nextAfter(Instant.parse("2026-01-01T00:00:00.000001Z")))
                    .isEqualTo(Instant.parse("2026-01-01T00:00:01Z"));
            assertThat(everySecond.nextAfter(Instant.parse("2026-01-01T00:00:01Z")))
                    .isEqualTo(Instant.parse("2026-01-01T00:00:02Z"));
        }

        @Test
        void findsARareSlotFarAhead() {
            // The fifth Monday of February: only a Feb 29 that is a Monday has one.
            CronSchedule rare = Schedule.cron("0 0 ? FEB MON#5");

            assertThat(rare.nextAfter(START)).isEqualTo(Instant.parse("2044-02-29T00:00:00Z"));
        }

        @Test
        void intervalSlotsAreMultiplesOfTheIntervalSinceTheEpoch() {
            IntervalSchedule hourly = Schedule.every(Duration.ofHours(1));

            assertThat(hourly.nextAfter(Instant.parse("2026-01-01T10:20:30Z")))
                    .isEqualTo(Instant.parse("2026-01-01T11:00:00Z"));
            assertThat(hourly.nextAfter(Instant.parse("1969-12-31T23:30:00Z"))).isEqualTo(Instant.EPOCH);
            assertThatThrownBy(() -> Schedule.every(Duration.ofMillis(1500)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> Schedule.every(Duration.ZERO))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    /**
     * Daylight saving time, over a whole year in zones that cover both hemispheres, a 30-minute
     * shift and a change at midnight.
     */
    @Nested
    class DaylightSavingTime {

        /** A wall-clock time runs at most once a day: never twice when the clocks fall back. */
        @ParameterizedTest
        @ValueSource(strings = {"30 1 * * *", "0 1 * * *", "45 1 * * *", "0 2 * * *", "30 2 * * *", "0 0 * * *",
                "*/15 1 * * *", "0 23 * * *"})
        void aFixedTimeRunsOnceADayAtThatWallClockTime(String expression) {
            for (ZoneId zone : DST_ZONES) {
                CronSchedule schedule = Schedule.cron(expression, zone);
                var localTimes = new HashSet<LocalDateTime>();
                for (Instant slot : slotsOfYear(schedule)) {
                    LocalDateTime local = LocalDateTime.ofInstant(slot, zone);
                    assertThat(localTimes.add(local))
                            .as("%s in %s runs twice at %s", expression, zone, local)
                            .isTrue();
                    assertThat(matchesTime(expression, local.toLocalTime()))
                            .as("%s in %s ran at %s", expression, zone, local)
                            .isTrue();
                }
            }
        }

        /**
         * A time skipped when the clocks spring forward does not run that day, and runs on every other
         * day of the year.
         */
        @Test
        void aTimeInTheSpringForwardGapIsSkippedThatDayOnly() {
            for (ZoneId zone : DST_ZONES) {
                for (Instant gapStart : gapsOfYear(zone)) {
                    LocalDateTime before = LocalDateTime.ofInstant(gapStart.minusSeconds(1), zone);
                    LocalTime inGap = before.toLocalTime().plusSeconds(1).plusMinutes(15);
                    CronSchedule schedule = Schedule.cron(inGap.getMinute() + " " + inGap.getHour() + " * * *", zone);
                    List<Instant> slots = slotsOfYear(schedule);
                    long days = slots.stream().map(slot -> LocalDateTime.ofInstant(slot, zone).toLocalDate()).distinct()
                            .count();
                    assertThat(slots).as("%s in %s", schedule, zone).hasSize((int) days);
                    assertThat(slots).noneMatch(slot -> LocalDateTime.ofInstant(slot, zone).toLocalDate()
                            .equals(before.toLocalDate().plusDays(before.toLocalTime().isAfter(inGap) ? 1 : 0)));
                    assertThat(days).as("days %s in %s runs on", schedule, zone).isEqualTo(DAYS - 1);
                }
            }
        }

        /**
         * A schedule that matches every hour follows real time: it never pauses for the repeated
         * hour. Lord Howe's clocks move by 30 minutes, so there a slot at minute 0 can be 90 real
         * minutes from the one before; a half-hourly schedule still keeps real time.
         */
        @ParameterizedTest
        @ValueSource(strings = {"0 * * * *", "*/30 * * * *", "0,30 * * * *", "15 */1 * * *"})
        void anHourlyScheduleKeepsRealTimeThroughEveryChange(String expression) {
            Duration step = expression.startsWith("0 ") || expression.startsWith("15 ")
                    ? Duration.ofHours(1)
                    : Duration.ofMinutes(30);
            for (ZoneId zone : DST_ZONES) {
                if (zone.getId().equals("Australia/Lord_Howe") && step.equals(Duration.ofHours(1))) {
                    continue;
                }
                List<Instant> slots = slotsOfYear(Schedule.cron(expression, zone));
                for (int i = 1; i < slots.size(); i++) {
                    Duration gap = Duration.between(slots.get(i - 1), slots.get(i));
                    assertThat(gap).as("%s in %s between %s and %s", expression, zone, slots.get(i - 1), slots.get(i))
                            .isLessThanOrEqualTo(step)
                            .isPositive();
                }
            }
        }

        private static List<Instant> slotsOfYear(Schedule schedule) {
            var slots = new ArrayList<Instant>();
            Instant end = START.plus(Duration.ofDays(DAYS));
            for (Instant slot = schedule.nextAfter(START.minusSeconds(1)); slot.isBefore(end);
                    slot = schedule.nextAfter(slot)) {
                assertThat(slots.isEmpty() || slot.isAfter(slots.getLast())).isTrue();
                slots.add(slot);
            }
            return slots;
        }

        private static List<Instant> gapsOfYear(ZoneId zone) {
            var gaps = new ArrayList<Instant>();
            var rules = zone.getRules();
            for (var transition = rules.nextTransition(START);
                    transition != null && transition.getInstant().isBefore(START.plus(Duration.ofDays(365)));
                    transition = rules.nextTransition(transition.getInstant())) {
                if (transition.isGap() && transition.getDuration().compareTo(Duration.ofMinutes(30)) >= 0) {
                    gaps.add(transition.getInstant());
                }
            }
            assertThat(gaps).as("spring-forward changes in %s", zone).hasSize(1);
            return gaps;
        }

        private static boolean matchesTime(String expression, LocalTime time) {
            String[] fields = expression.split(" ");
            return fieldMatches(fields[0], time.getMinute()) && fieldMatches(fields[1], time.getHour())
                    && time.getSecond() == 0;
        }

        private static boolean fieldMatches(String field, int value) {
            if (field.startsWith("*/")) {
                return value % Integer.parseInt(field.substring(2)) == 0;
            }
            return field.equals("*") || Integer.parseInt(field) == value;
        }
    }
}
