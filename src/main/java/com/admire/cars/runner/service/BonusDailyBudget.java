package com.admire.cars.runner.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static java.math.BigDecimal.TEN;
import static java.math.BigDecimal.ZERO;

/** USD per offer, never per campaign. Pending is exposure, not a cash receipt. */
record BonusDailyBudget(BigDecimal cap, BigDecimal roas, BigDecimal remainingPending) {
    static BonusDailyBudget calculate(BigDecimal commission, BigDecimal spend, BigDecimal pending,
                                      BonusRiskSettings.Policy policy) {
        BigDecimal room = policy.getOfferPendingUsd() == null ? null
                : policy.getOfferPendingUsd().subtract(pending).max(ZERO);
        BigDecimal roas = null;
        BigDecimal cap = TEN;
        if (commission.signum() > 0 && spend.signum() > 0) {
            roas = commission.divide(spend, 6, RoundingMode.HALF_UP);
            BigDecimal scaled = TEN.multiply(commission).divide(spend, 2, RoundingMode.DOWN);
            // No explicit pending ceiling: poor returns can reduce the cap but never justify scaling up.
            cap = room == null ? scaled.min(TEN)
                    : scaled.min(room.multiply(spend).divide(commission, 2, RoundingMode.DOWN));
        }
        if (room != null && room.signum() == 0) cap = ZERO;
        if (policy.getPlatformDailyUsd() != null) cap = cap.min(policy.getPlatformDailyUsd());
        // Retain a tighter legacy ceiling until the owner explicitly saves the new form.
        if (policy.getOfferDailyUsd() != null) cap = cap.min(policy.getOfferDailyUsd());
        return new BonusDailyBudget(cap, roas, room);
    }

    BigDecimal target(BigDecimal localBudget, BigDecimal offerBudgetUsd) {
        if (offerBudgetUsd.compareTo(cap) <= 0) return localBudget;
        return localBudget.multiply(cap).divide(offerBudgetUsd, 6, RoundingMode.DOWN);
    }
}
