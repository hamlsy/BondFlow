package dev.bondflow.seed;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import java.util.stream.Collectors;

/** 앱과 같은 공휴일 CSV로 영업일을 판정한다. 적재할 때 DB의 BUSINESS_DAY와 다시 맞춰 본다. */
public final class SeedCalendar {

    private static final String CSV = "/seed-calendar/kr-holidays.csv";

    private final Set<LocalDate> holidays;

    private SeedCalendar(Set<LocalDate> holidays) {
        this.holidays = holidays;
    }

    public static SeedCalendar load() {
        try (InputStream in = SeedCalendar.class.getResourceAsStream(CSV)) {
            if (in == null) {
                throw new IllegalStateException("holiday calendar not found: " + CSV);
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            return new SeedCalendar(reader.lines().map(String::strip)
                    .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                    .map(l -> LocalDate.parse(l.split(",", 2)[0].strip()))
                    .collect(Collectors.toUnmodifiableSet()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public boolean isBusinessDay(LocalDate date) {
        DayOfWeek dow = date.getDayOfWeek();
        return dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY && !holidays.contains(date);
    }

    public LocalDate nextOrSame(LocalDate date) {
        LocalDate d = date;
        while (!isBusinessDay(d)) {
            d = d.plusDays(1);
        }
        return d;
    }

    public LocalDate next(LocalDate date) {
        return nextOrSame(date.plusDays(1));
    }
}
