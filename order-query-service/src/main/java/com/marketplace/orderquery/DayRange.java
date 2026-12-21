package com.marketplace.orderquery;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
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
