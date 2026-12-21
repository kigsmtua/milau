package io.github.kigsmtua.milau.core.schedule;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * A cron expression read in a time zone. Milau's own parser; the dialect is specified in
 * {@code docs/scheduling.md} and pinned by a conformance corpus that other SDKs can run too.
 *
 * <p>Five fields ({@code minute hour day-of-month month day-of-week}) or six, with seconds first.
 * Each field takes {@code *}, numbers, ranges {@code a-b}, steps <code>&#42;/n</code>, {@code a-b/n}
 * and {@code a/n}, and comma-separated lists of these. Months and days of the week also take names
 * ({@code JAN}, {@code MON}), in any case. Day of week runs from 0 (Sunday) to 7 (Sunday again).
 * {@code ?} means {@code *} in the two day fields. The day-of-month field also takes {@code L}
 * (the last day), {@code L-n}, {@code LW} (the last weekday) and {@code nW} (the weekday nearest
 * day {@code n}); the day-of-week field takes {@code nL} (the last such day of the month) and
 * {@code n#k} (the {@code k}th such day). The macros {@code @yearly}, {@code @annually},
 * {@code @monthly}, {@code @weekly}, {@code @daily}, {@code @midnight} and {@code @hourly} stand
 * for their usual expressions.
 *
 * <p>When both day fields are restricted (neither starts with {@code *} or {@code ?}), a day
 * matches if either matches, as in classic cron: {@code 0 0 1 * MON} fires on the first of the
 * month and on every Monday. Otherwise a day must match both.
 *
 * <p>Daylight saving time: a wall-clock time that does not exist because the clocks spring forward
 * is skipped. A wall-clock time that happens twice because the clocks fall back fires once, at its
 * first occurrence, unless the schedule matches every hour of the day: such a schedule (for
 * example {@code 0 * * * *} or <code>&#42;/15 * * * *</code>) follows real time and fires in both passes of
 * the repeated hour, so it never pauses for an hour.
 *
 * <p>Immutable and thread-safe. Two schedules are equal when their normalized expressions and zones
 * are.
 */
public final class CronSchedule implements Schedule {

    /** The Gregorian calendar repeats every 400 years, so a search that long finds any match. */
    private static final int SEARCH_YEARS = 400;

    private static final LocalDateTime NEVER_FIRES_PROBE = LocalDateTime.of(2001, 1, 1, 0, 0);

    private static final Map<String, String> MACROS = Map.of(
            "@yearly", "0 0 1 1 *",
            "@annually", "0 0 1 1 *",
            "@monthly", "0 0 1 * *",
            "@weekly", "0 0 * * 0",
            "@daily", "0 0 * * *",
            "@midnight", "0 0 * * *",
            "@hourly", "0 * * * *");

    private static final List<String> MONTH_NAMES = List.of(
            "JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC");

    private static final List<String> DAY_NAMES = List.of("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT");

    private static final int ALL_HOURS = (1 << 24) - 1;

    private final String expression;
    private final ZoneId zone;
    private final long seconds;
    private final long minutes;
    private final int hours;
    private final int months;
    private final DayRule days;

    /**
     * Parses a cron expression.
     *
     * @param expression a cron expression with five or six fields, or a macro
     * @param zone the zone whose wall-clock times the expression names
     * @throws IllegalArgumentException if the expression is invalid or never fires
     */
    public CronSchedule(String expression, ZoneId zone) {
        Objects.requireNonNull(expression, "expression");
        // normalized(), so UTC written as "UTC", "Z" or "+00:00" is one zone.
        this.zone = Objects.requireNonNull(zone, "zone").normalized();
        String trimmed = expression.strip();
        boolean macro = trimmed.startsWith("@");
        String fieldsText = macro ? MACROS.get(trimmed.toLowerCase(Locale.ROOT)) : trimmed;
        if (fieldsText == null) {
            throw invalid(expression, "unknown macro " + trimmed + "; expected one of " + MACROS.keySet());
        }
        String[] fields = fieldsText.isEmpty() ? new String[0] : fieldsText.toUpperCase(Locale.ROOT).split("\\s+");
        if (fields.length != 5 && fields.length != 6) {
            throw invalid(expression, "expected 5 fields (minute hour day-of-month month day-of-week) or 6 "
                    + "(with seconds first), got " + fields.length);
        }
        this.expression = macro ? trimmed.toLowerCase(Locale.ROOT) : String.join(" ", fields);
        int first = fields.length - 5;
        try {
            this.seconds = first == 1 ? Field.SECOND.parse(fields[0]) : 1L;
            this.minutes = Field.MINUTE.parse(fields[first]);
            this.hours = (int) Field.HOUR.parse(fields[first + 1]);
            this.months = (int) Field.MONTH.parse(fields[first + 3]);
            this.days = DayRule.parse(fields[first + 2], fields[first + 4]);
        } catch (IllegalArgumentException e) {
            throw invalid(expression, e.getMessage());
        }
        if (nextLocal(NEVER_FIRES_PROBE, NEVER_FIRES_PROBE.toLocalDate().plusYears(SEARCH_YEARS)) == null) {
            throw invalid(expression, "it never fires: no date matches its day and month fields");
        }
    }

    @Override
    public String expression() {
        return expression;
    }

    @Override
    public ZoneId zone() {
        return zone;
    }

    @Override
    public Instant nextAfter(Instant after) {
        Objects.requireNonNull(after, "after");
        Instant start = after.truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
        ZoneRules rules = zone.getRules();
        LocalDateTime from = LocalDateTime.ofInstant(start, zone);
        LocalDate limit = from.toLocalDate().plusYears(SEARCH_YEARS);
        Instant next = null;
        LocalDateTime local = from;
        while (next == null) {
            LocalDateTime match = nextLocal(local, limit);
            if (match == null) {
                break;
            }
            next = instantOf(match, rules, start);
            local = match.plusSeconds(1);
        }
        if (hours == ALL_HOURS) {
            // Every hour matches, so the schedule follows real time: the second pass of a repeated
            // hour after `start` has slots of its own, which the wall-clock search above skips.
            ZoneOffsetTransition transition = rules.nextTransition(start);
            if (transition != null && transition.isOverlap()) {
                LocalDateTime match = nextLocal(transition.getDateTimeAfter(), limit);
                if (match != null && match.isBefore(transition.getDateTimeBefore())) {
                    Instant secondPass = match.toInstant(transition.getOffsetAfter());
                    if (next == null || secondPass.isBefore(next)) {
                        next = secondPass;
                    }
                }
            }
        }
        if (next == null) {
            throw new IllegalStateException("cron expression '" + expression + "' has no slot after " + after
                    + " in " + zone);
        }
        return next;
    }

    /**
     * Returns the instant a matching wall-clock time stands for, if it is at or after {@code start}:
     * none in a gap, the first occurrence in an overlap, or the second occurrence when the first is
     * before {@code start} and the schedule matches every hour.
     */
    private Instant instantOf(LocalDateTime match, ZoneRules rules, Instant start) {
        List<ZoneOffset> offsets = rules.getValidOffsets(match);
        if (offsets.isEmpty()) {
            return null;
        }
        Instant first = match.toInstant(offsets.getFirst());
        Instant second = first;
        for (ZoneOffset offset : offsets) {
            Instant candidate = match.toInstant(offset);
            if (candidate.isBefore(first)) {
                first = candidate;
            }
            if (candidate.isAfter(second)) {
                second = candidate;
            }
        }
        if (!first.isBefore(start)) {
            return first;
        }
        if (hours == ALL_HOURS && !second.isBefore(start)) {
            return second;
        }
        return null;
    }

    /** The first wall-clock time at or after {@code from} that matches, up to {@code limit}. */
    private LocalDateTime nextLocal(LocalDateTime from, LocalDate limit) {
        LocalDate date = from.toLocalDate();
        LocalTime floor = from.toLocalTime().truncatedTo(ChronoUnit.SECONDS);
        while (!date.isAfter(limit)) {
            if ((months & (1 << date.getMonthValue())) == 0) {
                date = date.withDayOfMonth(1).plusMonths(1);
                floor = LocalTime.MIDNIGHT;
                continue;
            }
            if (days.matches(date)) {
                LocalTime time = firstTimeAtOrAfter(floor);
                if (time != null) {
                    return date.atTime(time);
                }
            }
            date = date.plusDays(1);
            floor = LocalTime.MIDNIGHT;
        }
        return null;
    }

    private LocalTime firstTimeAtOrAfter(LocalTime floor) {
        for (int hour = nextBit(hours, floor.getHour()); hour < 24; hour = nextBit(hours, hour + 1)) {
            boolean sameHour = hour == floor.getHour();
            for (int minute = nextBit(minutes, sameHour ? floor.getMinute() : 0); minute < 60;
                    minute = nextBit(minutes, minute + 1)) {
                boolean sameMinute = sameHour && minute == floor.getMinute();
                int second = nextBit(seconds, sameMinute ? floor.getSecond() : 0);
                if (second < 60) {
                    return LocalTime.of(hour, minute, second);
                }
            }
        }
        return null;
    }

    /** The lowest set bit at or above {@code from}, or 64 if there is none. */
    private static int nextBit(long bits, int from) {
        return from >= 64 ? 64 : Long.numberOfTrailingZeros(bits & (-1L << from));
    }

    private static IllegalArgumentException invalid(String expression, String why) {
        return new IllegalArgumentException("invalid cron expression '" + expression + "': " + why);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof CronSchedule that && expression.equals(that.expression) && zone.equals(that.zone);
    }

    @Override
    public int hashCode() {
        return Objects.hash(expression, zone);
    }

    @Override
    public String toString() {
        return expression + " (" + zone + ")";
    }

    // ---------------------------------------------------------------- fields

    /** A field of plain values, ranges, steps and lists. */
    private enum Field {
        SECOND("second", 0, 59, List.of()),
        MINUTE("minute", 0, 59, List.of()),
        HOUR("hour", 0, 23, List.of()),
        DAY_OF_MONTH("day-of-month", 1, 31, List.of()),
        MONTH("month", 1, 12, MONTH_NAMES),
        DAY_OF_WEEK("day-of-week", 0, 7, DAY_NAMES);

        private final String label;
        private final int min;
        private final int max;
        private final List<String> names;

        Field(String label, int min, int max, List<String> names) {
            this.label = label;
            this.min = min;
            this.max = max;
            this.names = names;
        }

        /** Parses the whole field into a bit set of its values. */
        long parse(String text) {
            long bits = 0;
            for (String part : text.split(",", -1)) {
                bits |= parsePart(part);
            }
            return bits;
        }

        /** Parses one list element: {@code *}, a value, a range, each with an optional step. */
        long parsePart(String part) {
            if (part.isEmpty()) {
                throw new IllegalArgumentException(label + " field has an empty list element");
            }
            String range = part;
            int step = 1;
            int slash = part.indexOf('/');
            if (slash >= 0) {
                range = part.substring(0, slash);
                step = number(part.substring(slash + 1), "step");
                if (step < 1) {
                    throw new IllegalArgumentException(label + " step must be at least 1: " + part);
                }
            }
            int low;
            int high;
            if (range.equals("*") || range.equals("?")) {
                if (range.equals("?") && this != DAY_OF_MONTH && this != DAY_OF_WEEK) {
                    throw new IllegalArgumentException("? is only allowed in the day fields, not " + label);
                }
                low = min;
                high = max;
            } else {
                int dash = range.indexOf('-');
                if (dash >= 0) {
                    low = value(range.substring(0, dash));
                    high = value(range.substring(dash + 1));
                    if (low > high) {
                        throw new IllegalArgumentException(label + " range " + range + " runs backwards");
                    }
                } else {
                    low = value(range);
                    high = slash >= 0 ? max : low;
                }
            }
            long bits = 0;
            for (int v = low; v <= high; v += step) {
                bits |= 1L << (this == DAY_OF_WEEK && v == 7 ? 0 : v);
            }
            return bits;
        }

        /** A number or, in the month and day-of-week fields, a name. */
        int value(String text) {
            int index = names.indexOf(text);
            int value = index >= 0 ? index + min : number(text, "value");
            if (value < min || value > max) {
                throw new IllegalArgumentException(label + " value " + text + " is outside " + min + "-" + max);
            }
            return value;
        }

        int number(String text, String what) {
            if (text.isEmpty() || text.length() > 4 || !text.chars().allMatch(c -> c >= '0' && c <= '9')) {
                throw new IllegalArgumentException(label + " " + what + " '" + text + "' is not a number"
                        + (names.isEmpty() ? "" : " or a name such as " + names.get(1)));
            }
            return Integer.parseInt(text);
        }
    }

    /**
     * The day-of-month and day-of-week fields together, with their special forms.
     *
     * @param domDays plain days of the month, bits 1-31
     * @param domLastOffsets {@code L-n} entries, bit {@code n}; {@code L} is bit 0
     * @param domLastWeekday whether {@code LW} is present
     * @param domNearestWeekday {@code nW} entries, bit {@code n}
     * @param dowDays plain days of the week, bits 0 (Sunday) to 6
     * @param dowLast {@code nL} entries, bit {@code n}
     * @param dowNth {@code n#k} entries: for each day of the week, bit {@code k}
     * @param domStar whether the day-of-month field starts with {@code *} or {@code ?}
     * @param dowStar whether the day-of-week field starts with {@code *} or {@code ?}
     */
    private record DayRule(
            long domDays, long domLastOffsets, boolean domLastWeekday, long domNearestWeekday,
            int dowDays, int dowLast, int[] dowNth, boolean domStar, boolean dowStar) {

        static DayRule parse(String dom, String dow) {
            long domDays = 0;
            long lastOffsets = 0;
            boolean lastWeekday = false;
            long nearest = 0;
            for (String part : dom.split(",", -1)) {
                if (part.equals("L")) {
                    lastOffsets |= 1L;
                } else if (part.equals("LW")) {
                    lastWeekday = true;
                } else if (part.startsWith("L-")) {
                    int offset = Field.DAY_OF_MONTH.number(part.substring(2), "offset");
                    if (offset > 30) {
                        throw new IllegalArgumentException("day-of-month offset in " + part + " is above 30");
                    }
                    lastOffsets |= 1L << offset;
                } else if (part.endsWith("W") && part.length() > 1) {
                    int day = Field.DAY_OF_MONTH.value(part.substring(0, part.length() - 1));
                    nearest |= 1L << day;
                } else {
                    domDays |= Field.DAY_OF_MONTH.parsePart(part);
                }
            }
            int dowDays = 0;
            int last = 0;
            int[] nth = new int[7];
            for (String part : dow.split(",", -1)) {
                int hash = part.indexOf('#');
                if (hash >= 0) {
                    int day = Field.DAY_OF_WEEK.value(part.substring(0, hash)) % 7;
                    int k = Field.DAY_OF_WEEK.number(part.substring(hash + 1), "occurrence");
                    if (k < 1 || k > 5) {
                        throw new IllegalArgumentException("day-of-week occurrence in " + part + " must be 1-5");
                    }
                    nth[day] |= 1 << k;
                } else if (part.endsWith("L") && part.length() > 1) {
                    last |= 1 << (Field.DAY_OF_WEEK.value(part.substring(0, part.length() - 1)) % 7);
                } else if (part.equals("L")) {
                    throw new IllegalArgumentException("day-of-week L needs a day, such as 5L for the last Friday");
                } else {
                    dowDays |= (int) Field.DAY_OF_WEEK.parsePart(part);
                }
            }
            return new DayRule(domDays, lastOffsets, lastWeekday, nearest, dowDays, last, nth,
                    dom.startsWith("*") || dom.startsWith("?"), dow.startsWith("*") || dow.startsWith("?"));
        }

        boolean matches(LocalDate date) {
            boolean dom = dayOfMonthMatches(date);
            boolean dow = dayOfWeekMatches(date);
            return domStar || dowStar ? dom && dow : dom || dow;
        }

        private boolean dayOfMonthMatches(LocalDate date) {
            int day = date.getDayOfMonth();
            if ((domDays & (1L << day)) != 0) {
                return true;
            }
            int length = date.lengthOfMonth();
            int fromEnd = length - day;
            if ((domLastOffsets & (1L << fromEnd)) != 0) {
                return true;
            }
            if (domLastWeekday && day == nearestWeekday(date, length)) {
                return true;
            }
            if (domNearestWeekday != 0) {
                for (int n = nextBit(domNearestWeekday, 1); n <= length; n = nextBit(domNearestWeekday, n + 1)) {
                    if (day == nearestWeekday(date, n)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean dayOfWeekMatches(LocalDate date) {
            int dow = date.getDayOfWeek().getValue() % 7;
            if ((dowDays & (1 << dow)) != 0) {
                return true;
            }
            int day = date.getDayOfMonth();
            if ((dowLast & (1 << dow)) != 0 && day + 7 > date.lengthOfMonth()) {
                return true;
            }
            return (dowNth[dow] & (1 << ((day - 1) / 7 + 1))) != 0;
        }

        /** The weekday nearest day {@code n} of the date's month, without leaving the month. */
        private static int nearestWeekday(LocalDate date, int n) {
            int length = date.lengthOfMonth();
            DayOfWeek dayOfWeek = date.withDayOfMonth(n).getDayOfWeek();
            if (dayOfWeek == DayOfWeek.SATURDAY) {
                return n == 1 ? 3 : n - 1;
            }
            if (dayOfWeek == DayOfWeek.SUNDAY) {
                return n == length ? n - 2 : n + 1;
            }
            return n;
        }
    }
}
