package com.marketplace.orderquery;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** An inclusive range of calendar days in Vietnam, turned into a half-open range of instants. */
record DayRange(@Nullable LocalDate from, @Nullable LocalDate to) {

    static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private static final LocalDate EARLIEST = LocalDate.of(2000, 1, 1);
    private static final LocalDate LATEST = LocalDate.of(2100, 12, 31);

    DayRange {
        check(from);
        check(to);
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from must not be after to");
        }
    }

    private static final int DEFAULT_DAYS = 30;
    private static final int MAX_DAYS = 366;

    /** The summary's range: {@code to} defaults to today, {@code from} to 29 days before {@code to}. */
    static DayRange forSummary(@Nullable LocalDate from, @Nullable LocalDate to, LocalDate today) {
        LocalDate last = to == null ? today : to;
        LocalDate first = from == null ? last.minusDays(DEFAULT_DAYS - 1) : from;
        DayRange range = new DayRange(first, last);
        if (range.days() > MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The range must not exceed " + MAX_DAYS + " days");
        }
        return range;
    }

    /** Number of days, both ends included; only for a range with both ends. */
    long days() {
        return ChronoUnit.DAYS.between(from, to) + 1;
    }

    private static void check(@Nullable LocalDate day) {
        if (day != null && (day.isBefore(EARLIEST) || day.isAfter(LATEST))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Dates must be between " + EARLIEST + " and " + LATEST);
        }
    }

    /** Midnight at the start of {@code from}. */
    @Nullable OffsetDateTime start() {
        return from == null ? null : from.atStartOfDay(ZONE).toInstant().atOffset(ZoneOffset.UTC);
    }

    /** Midnight after {@code to}, exclusive. */
    @Nullable OffsetDateTime end() {
        return to == null ? null : to.plusDays(1).atStartOfDay(ZONE).toInstant().atOffset(ZoneOffset.UTC);
    }
}
