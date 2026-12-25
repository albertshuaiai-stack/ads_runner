package com.admire.cars.runner.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static java.math.BigDecimal.TEN;
import static java.math.BigDecimal.ZERO;

/** USD per offer, never per campaign. Pending is exposure, not a cash receipt. */
record BonusDailyBudget(BigDecimal cap, BigDecimal roas, BigDecimal remainingPending,
                        BonusPendingWindow.Pace pace, boolean platformLimited, String reason) {
    static BonusDailyBudget calculate(BigDecimal commission, BigDecimal spend, BonusPendingWindow pending,
                                      BonusRiskSettings.Policy policy) {
        BigDecimal room = policy.getOfferPendingUsd() == null ? null
                : policy.getOfferPendingUsd().subtract(pending.outstanding()).max(ZERO);
        var pace = pending.pace(policy.getOfferPendingUsd());
        BigDecimal roas = null;
        BigDecimal cap = TEN;
        String reason = "initial";
        if (commission.signum() > 0 && spend.signum() > 0) {
            roas = commission.divide(spend, 6, RoundingMode.HALF_UP);
            BigDecimal scaled = TEN.multiply(commission).divide(spend, 2, RoundingMode.DOWN);
            // No explicit pending ceiling: poor returns can reduce the cap but never justify scaling up.
            cap = pace == null ? scaled.min(TEN) : scaled.min(pace.dailySpend(spend, commission));
            reason = cap.compareTo(scaled) == 0 ? "gross ROAS" : pace == null ? "no pending ceiling" : "offer pending";
        }
        if (room != null && room.signum() == 0) cap = ZERO;
        // Retain a tighter legacy ceiling until the owner explicitly saves the new form.
        return new BonusDailyBudget(cap, roas, room, pace, false, reason)
                .restrict(policy.getPlatformDailyUsd(), "platform daily")
                .restrict(policy.getOfferDailyUsd(), "legacy offer daily");
    }

    BonusDailyBudget restrict(BigDecimal ceiling, String source) {
        if (ceiling == null || ceiling.compareTo(cap) >= 0) return this;
        return new BonusDailyBudget(ceiling.max(ZERO), roas,
                remainingPending, pace, platformLimited, source);
    }

    // Share one platform allowance across active offers, rather than granting it to each offer.
    BonusDailyBudget share(BonusPendingWindow.Pace platform, BigDecimal plannedCost, BigDecimal totalProjected) {
        if (totalProjected.multiply(BigDecimal.valueOf(platform.days())).compareTo(platform.available()) <= 0) {
            return this;
        }
        BigDecimal reduced = platform.dailySpend(plannedCost, totalProjected);
        return new BonusDailyBudget(cap.min(reduced), roas, remainingPending, platform, true, "platform pending");
    }

    // Only a budget above the ceiling is changed, and then to 80% of it: normal overdelivery stays
    // below the pause line, and the ceiling must fall by over 20% before the budget is edited again.
    static final BigDecimal HEADROOM = new BigDecimal("0.8");

    BigDecimal target(BigDecimal localBudget, BigDecimal offerBudgetUsd) {
        if (offerBudgetUsd.compareTo(cap) <= 0) return localBudget;
        return localBudget.multiply(cap).multiply(HEADROOM).divide(offerBudgetUsd, 6, RoundingMode.DOWN);
    }
}
