package dev.bondflow.app.calendar;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.core.io.Resource;

/** 공휴일 CSV(date,name)와 주말로 영업일을 판정한다. #으로 시작하는 줄과 빈 줄은 무시한다. */
public final class HolidayCalendar {

    private final Set<LocalDate> holidays;

    public HolidayCalendar(Set<LocalDate> holidays) {
        this.holidays = Set.copyOf(holidays);
    }

    public static HolidayCalendar load(Resource csv) {
        Set<LocalDate> dates = new TreeSet<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(csv.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                String date = trimmed.split(",", 2)[0].strip();
                try {
                    dates.add(LocalDate.parse(date));
                } catch (RuntimeException e) {
                    throw new IllegalStateException("invalid holiday date at line " + lineNo + ": " + line, e);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read holiday calendar " + csv, e);
        }
        return new HolidayCalendar(dates);
    }

    public boolean isBusinessDay(LocalDate date) {
        DayOfWeek dow = date.getDayOfWeek();
        return dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY && !holidays.contains(date);
    }
}
