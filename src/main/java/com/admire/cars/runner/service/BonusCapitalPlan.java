package com.admire.cars.runner.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

import static java.math.BigDecimal.ZERO;
import static com.admire.cars.runner.service.BonusRiskStore.PLATFORM;

/** Optional, explicit opt-in to execution. All money is USD, aggregated by offer. */
public record BonusCapitalPlan(BigDecimal otherReserveUsd, List<Offer> offers) {
    public record Offer(String offerId, BigDecimal limitUsd, BigDecimal days, BigDecimal recoveredUsd,
                        BigDecimal testCapUsd, boolean proven) {}

    void validate(BigDecimal pool) {
        if (pool == null || offers == null || offers.isEmpty() || offers.size() > 500) {
            throw new IllegalArgumentException("Unified limits require a pool and 1-500 offer plans");
        }
        amount(otherReserveUsd, false);
        var seen = new HashSet<String>();
        for (Offer row : offers) {
            if (row == null || row.offerId == null || !row.offerId.matches("[0-9]{1,64}")
                    || !seen.add(row.offerId) || row.days == null || row.days.signum() <= 0
                    || row.days.scale() > 0 || row.days.compareTo(BigDecimal.valueOf(999999999)) > 0
                    || row.proven != (row.testCapUsd == null)) {
                throw new IllegalArgumentException("Check offer IDs, whole collection days and test/proven stage");
            }
            amount(row.limitUsd, true);
            amount(row.recoveredUsd, false);
            if (!row.proven) amount(row.testCapUsd, true);
        }
    }

    private static void amount(BigDecimal value, boolean positive) {
        if (value == null || value.signum() < 0 || (positive && value.signum() == 0)
                || value.scale() > 6 || value.compareTo(new BigDecimal("1000000000000")) >= 0) {
            throw new IllegalArgumentException("Invalid unified limit or recovered principal");
        }
    }

    /** Restrict the existing forecast, never replace it with a higher ceiling. */
    void constrain(BonusRiskSettings.Policy policy, Map<String, BonusDailyBudget> caps,
                   Map<String, BigDecimal> costs, Map<String, BigDecimal> today,
                   Map<String, BigDecimal> budgets, BigDecimal advance,
                   Map<String, BonusRiskStore.Hold> holds, Map<String, String> breaches) {
        Map<String, Offer> plans = new HashMap<>();
        BigDecimal occupied = otherReserveUsd;
        for (Offer plan : offers) {
            String id = plan.offerId;
            plans.put(id, plan);
            BigDecimal cost = costs.getOrDefault(id, ZERO);
            if (plan.recoveredUsd.compareTo(cost) > 0) {
                breaches.putIfAbsent(PLATFORM, "Recovered principal exceeds recorded cost: " + id);
                return;
            }
            BigDecimal held = cost.subtract(plan.recoveredUsd);
            occupied = occupied.add(held);
            if (!caps.containsKey(id)) continue;
            var limit = caps.get(id);
            if (!plan.proven) {
                // The lifetime test line includes today's spend. Convert it to a full-day ceiling.
                BigDecimal testRoom = plan.testCapUsd.subtract(cost);
                limit = limit.restrict(today.get(id).add(testRoom), "test spend");
                if (testRoom.signum() <= 0) breaches.putIfAbsent(id, "Cumulative test spend reached");
            }
            BigDecimal pace = plan.limitUsd.subtract(held).max(ZERO)
                    .divide(plan.days, 2, RoundingMode.DOWN);
            caps.put(id, limit.restrict(pace, "offer capital"));
        }
        // Omitted offers never get a free allocation. Even paused historical costs consume the pool.
        for (var entry : costs.entrySet()) {
            if (!plans.containsKey(entry.getKey())) {
                occupied = occupied.add(entry.getValue());
                if (budgets.containsKey(entry.getKey())) breaches.putIfAbsent(entry.getKey(), "Missing offer plan");
            }
        }
        BigDecimal available = policy.getMaxInFlightUsd().subtract(occupied);
        if (available.signum() <= 0) breaches.putIfAbsent(PLATFORM, "Overall in-flight limit reached");
        if (breaches.containsKey(PLATFORM)) return;

        Map<String, BigDecimal> live = new HashMap<>();
        budgets.forEach((id, budget) -> {
            var hold = holds.get(id);
            if (!breaches.containsKey(id) && (hold == null || "REVIEWED".equals(hold.state()))
                    && caps.get(id).cap().compareTo(today.get(id)) > 0) live.put(id, budget);
        });
        if (policy.getPlatformDailyUsd() != null) {
            BigDecimal spent = today.values().stream().reduce(ZERO, BigDecimal::add);
            share(caps, live, today, id -> 1, policy.getPlatformDailyUsd().subtract(spent), "platform daily");
        }
        ToIntFunction<String> days = id -> plans.get(id).days.intValueExact();
        if (policy.getAdvanceUsd() != null) {
            share(caps, live, Map.of(), days, policy.getAdvanceUsd().subtract(advance.max(ZERO)), "platform advance");
        }
        share(caps, live, Map.of(), days, available, "overall in-flight");
    }

    // Reserve current demand first. If it fits, split only the surplus by unused capacity;
    // otherwise scale demand proportionally. Strictly below the shared threshold, rounded down.
    private static void share(Map<String, BonusDailyBudget> caps, Map<String, BigDecimal> live,
                              Map<String, BigDecimal> spent, ToIntFunction<String> days,
                              BigDecimal room, String reason) {
        BigDecimal usable = room.setScale(2, RoundingMode.CEILING).subtract(new BigDecimal("0.01")).max(ZERO);
        BigDecimal demand = ZERO;
        BigDecimal maximum = ZERO;
        for (var row : live.entrySet()) {
            String id = row.getKey();
            BigDecimal base = spent.getOrDefault(id, ZERO);
            BigDecimal cap = caps.get(id).cap();
            BigDecimal factor = BigDecimal.valueOf(days.applyAsInt(id));
            maximum = maximum.add(cap.subtract(base).max(ZERO).multiply(factor));
            demand = demand.add(row.getValue().min(cap).subtract(base).max(ZERO).multiply(factor));
        }
        if (maximum.compareTo(usable) <= 0) return;
        boolean shortage = demand.compareTo(usable) > 0;
        for (var row : live.entrySet()) {
            String id = row.getKey();
            BigDecimal base = spent.getOrDefault(id, ZERO);
            var original = caps.get(id);
            BigDecimal wanted = row.getValue().min(original.cap()).max(base);
            BigDecimal ceiling = shortage
                    ? base.add(wanted.subtract(base).multiply(usable).divide(demand, 2, RoundingMode.DOWN))
                    : wanted.add(original.cap().subtract(wanted).multiply(usable.subtract(demand))
                            .divide(maximum.subtract(demand), 2, RoundingMode.DOWN));
            caps.put(id, original.restrict(ceiling, reason));
        }
    }
}
