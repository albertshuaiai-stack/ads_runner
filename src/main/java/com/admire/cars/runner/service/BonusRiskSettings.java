package com.admire.cars.runner.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

@Component
@ConfigurationProperties("ads.bonus-risk")
@Getter
@Setter
public class BonusRiskSettings {
    // No inferred monetary limits, receipts or bulk-lock threshold.
    private Map<String, Policy> owners = new HashMap<>();

    Policy forOwner(String owner) {
        Policy policy = owners.get(owner);
        if (policy == null) return new Policy();
        return policy;
    }

    @Getter
    @Setter
    public static class Policy {
        private boolean enabled;
        private Duration window = Duration.ofHours(24);
        private BigDecimal lockPercent;
        // Compatibility with policies saved before the switch to percentage-based locking.
        private Integer lockAfter;
        private Set<String> blockedOffers = Set.of();
        private ZoneId zone = ZoneId.of("UTC");
        private BigDecimal offerPendingUsd;
        private BigDecimal platformPendingUsd;
        private BigDecimal offerDailyUsd;
        private BigDecimal platformDailyUsd;
        private BigDecimal advanceUsd;
        // Owner-wide planning limit. The MCC snapshot alone cannot infer other networks' cash exposure.
        private BigDecimal maxInFlightUsd;
        private BonusCapitalPlan capitalPlan;
        private BigDecimal openingCostUsd = BigDecimal.ZERO;
        private BigDecimal settledUsd = BigDecimal.ZERO;

        public void setWindow(Duration value) {
            if (value.toMillis() < 1) throw new IllegalArgumentException("window must be positive");
            window = value;
        }

        public void setLockAfter(Integer value) {
            if (value < 2) throw new IllegalArgumentException("lock-after must be at least two");
            lockAfter = value;
        }

        public void setLockPercent(BigDecimal value) {
            if (value != null && (value.signum() <= 0 || value.compareTo(BigDecimal.valueOf(100)) > 0
                    || value.stripTrailingZeros().scale() > 2)) {
                throw new IllegalArgumentException("Rejection percentage must be 0.01 to 100");
            }
            lockPercent = value;
        }

        void validateLimits() {
            if (capitalPlan != null) capitalPlan.validate(maxInFlightUsd);
            for (BigDecimal limit : new BigDecimal[]{offerPendingUsd, platformPendingUsd, offerDailyUsd,
                    platformDailyUsd, advanceUsd, maxInFlightUsd}) {
                if (limit != null && limit.signum() <= 0) {
                    throw new IllegalArgumentException("Configured risk limits must be positive");
                }
            }
            if (openingCostUsd.signum() < 0 || settledUsd.signum() < 0) {
                throw new IllegalArgumentException("Opening cost and net receipts cannot be negative");
            }
        }
    }
}
