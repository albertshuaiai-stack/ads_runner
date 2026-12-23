package com.admire.cars.runner.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import static java.math.BigDecimal.ZERO;

/** A forecast of commission decisions, separate from the cash-receipt ledger. */
final class BonusPendingWindow {
    static final int CONFIRMATION_DAYS = 45;
    private final BigDecimal[] releases = new BigDecimal[CONFIRMATION_DAYS];
    private BigDecimal outstanding = ZERO;

    void add(BigDecimal amount, LocalDate ordered, LocalDate today) {
        outstanding = outstanding.add(amount);
        if (ordered == null) return;
        long age = ChronoUnit.DAYS.between(ordered, today);
        // A missing, future or overdue date is not evidence that funds are about to clear.
        if (age <= 0 || age >= CONFIRMATION_DAYS) return;
        int day = CONFIRMATION_DAYS - (int) age;
        releases[day] = releases[day] == null ? amount : releases[day].add(amount);
    }

    BigDecimal outstanding() {
        return outstanding;
    }

    record Pace(BigDecimal available, int days) {
        BigDecimal dailyUsd() {
            return available.divide(BigDecimal.valueOf(days), 6, RoundingMode.HALF_UP);
        }

        BigDecimal dailySpend(BigDecimal cost, BigDecimal commission) {
            return available.multiply(cost).divide(commission.multiply(BigDecimal.valueOf(days)), 2, RoundingMode.DOWN);
        }
    }

    // For each prefix of the next 45 days, spend must fit BEFORE the next expected release.
    // Compare fractions exactly; only round when converting to an actionable budget.
    Pace pace(BigDecimal ceiling) {
        if (ceiling == null) return null;
        BigDecimal available = ceiling.subtract(outstanding).max(ZERO);
        Pace tightest = new Pace(available, 1);
        for (int days = 2; days <= CONFIRMATION_DAYS; days++) {
            if (releases[days - 1] != null) available = available.add(releases[days - 1]);
            if (available.multiply(BigDecimal.valueOf(tightest.days()))
                    .compareTo(tightest.available().multiply(BigDecimal.valueOf(days))) < 0) {
                tightest = new Pace(available, days);
            }
        }
        return tightest;
    }
}
