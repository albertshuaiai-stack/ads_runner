package com.admire.cars.runner.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import static java.math.BigDecimal.ZERO;

/** A forecast of commission decisions, separate from the cash-receipt ledger. */
final class BonusPendingWindow {
    static final int CONFIRMATION_DAYS = 45;
    private int daysToNextDecision = CONFIRMATION_DAYS;
    private BigDecimal outstanding = ZERO;

    void add(BigDecimal amount, LocalDate ordered, LocalDate today) {
        outstanding = outstanding.add(amount);
        if (ordered == null || amount.signum() <= 0) return;
        long age = ChronoUnit.DAYS.between(ordered, today);
        // A missing, future or overdue date is not evidence that funds are about to clear.
        if (age <= 0 || age >= CONFIRMATION_DAYS) return;
        daysToNextDecision = Math.min(daysToNextDecision, CONFIRMATION_DAYS - (int) age);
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

    // Recalculate at every sync. Only today's actual headroom is available; never credit future releases.
    Pace pace(BigDecimal ceiling) {
        if (ceiling == null) return null;
        return new Pace(ceiling.subtract(outstanding).max(ZERO), daysToNextDecision);
    }
}
