package dev.bondflow.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 생성기 캘린더. 근거: L1(2026-01-02 ~ 2026-01-29, 20영업일), B8·H8(주말·공휴일은 비영업일, 지급일은 다음 영업일).
 * 공휴일 목록은 앱의 calendar/kr-holidays.csv와 같은 내용이어야 한다(SeedLoader가 business_day와 비교한다).
 */
@DisplayName("합성 데이터 캘린더 L1")
class SeedCalendarTest {

    private final SeedCalendar calendar = SeedCalendar.load();

    @Test
    @DisplayName("2026-01-01(신정)과 주말은 비영업일, 2026-01-02(금)은 영업일, 설날 2026-02-16~18은 비영업일")
    void holidaysAndWeekends() {
        assertFalse(calendar.isBusinessDay(LocalDate.of(2026, 1, 1)));
        assertTrue(calendar.isBusinessDay(LocalDate.of(2026, 1, 2)));
        assertFalse(calendar.isBusinessDay(LocalDate.of(2026, 1, 3)));
        assertFalse(calendar.isBusinessDay(LocalDate.of(2026, 1, 4)));
        assertTrue(calendar.isBusinessDay(LocalDate.of(2026, 1, 5)));
        assertFalse(calendar.isBusinessDay(LocalDate.of(2026, 2, 16)));
        assertFalse(calendar.isBusinessDay(LocalDate.of(2026, 2, 17)));
        assertFalse(calendar.isBusinessDay(LocalDate.of(2026, 2, 18)));
        assertTrue(calendar.isBusinessDay(LocalDate.of(2026, 2, 19)));
    }

    @Test
    @DisplayName("nextOrSame은 영업일이면 그날, 아니면 다음 영업일. next는 항상 그 뒤 첫 영업일")
    void nextAndNextOrSame() {
        assertEquals(LocalDate.of(2026, 1, 2), calendar.nextOrSame(LocalDate.of(2026, 1, 2)));
        assertEquals(LocalDate.of(2026, 1, 5), calendar.nextOrSame(LocalDate.of(2026, 1, 3)));
        assertEquals(LocalDate.of(2026, 1, 2), calendar.nextOrSame(LocalDate.of(2026, 1, 1)));
        assertEquals(LocalDate.of(2026, 1, 5), calendar.next(LocalDate.of(2026, 1, 2)));
        assertEquals(LocalDate.of(2026, 1, 6), calendar.next(LocalDate.of(2026, 1, 5)));
        assertEquals(LocalDate.of(2026, 2, 19), calendar.next(LocalDate.of(2026, 2, 13)));
        assertEquals(LocalDate.of(2026, 3, 3), calendar.nextOrSame(LocalDate.of(2026, 3, 1)));
    }

    @Test
    @DisplayName("L1: 2026-01-02 ~ 2026-01-29 영업일은 정확히 20일이고 10번째가 2026-01-15")
    void periodHasTwentyBusinessDays() {
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate d = LocalDate.of(2026, 1, 2); !d.isAfter(LocalDate.of(2026, 1, 29)); d = d.plusDays(1)) {
            if (calendar.isBusinessDay(d)) {
                days.add(d);
            }
        }
        assertEquals(20, days.size());
        assertEquals(LocalDate.of(2026, 1, 15), days.get(9));
    }
}
