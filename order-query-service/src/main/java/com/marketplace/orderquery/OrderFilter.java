package com.marketplace.orderquery;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;

/** The query parameters of the seller's order list. Every one is optional. */
record OrderFilter(
        @Nullable OrderStatus status,
        @Size(max = 100) @Nullable String q,
        @DateTimeFormat(iso = ISO.DATE) @Nullable LocalDate from,
        @DateTimeFormat(iso = ISO.DATE) @Nullable LocalDate to,
        @PositiveOrZero @Digits(integer = 17, fraction = 2) @Nullable BigDecimal minTotal,
        @PositiveOrZero @Digits(integer = 17, fraction = 2) @Nullable BigDecimal maxTotal) {
}
