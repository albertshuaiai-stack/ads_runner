package com.admire.cars.runner.service;

import com.admire.cars.runner.service.BonusRiskSettings.Policy;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class BonusRiskConfig {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final BonusRiskSettings defaults;

    public record Config(String owner, Long revision, Rules rules) {}

    public record Rules(Boolean enabled, BigDecimal windowHours, BigDecimal lockPercent, BigDecimal lockAfter, String zone,
                        Set<String> blockedOffers, BigDecimal offerPendingUsd, BigDecimal platformPendingUsd,
                        BigDecimal offerDailyUsd, BigDecimal platformDailyUsd, BigDecimal advanceUsd,
                        BigDecimal openingCostUsd, BigDecimal settledUsd, BigDecimal maxInFlightUsd,
                        BonusCapitalPlan capitalPlan) {
        static Rules from(Policy p) {
            var hours = BigDecimal.valueOf(p.getWindow().toMillis())
                    .divide(BigDecimal.valueOf(3_600_000), 9, RoundingMode.HALF_UP).stripTrailingZeros();
            return new Rules(p.isEnabled(), hours, p.getLockPercent(),
                    p.getLockAfter() == null ? null : BigDecimal.valueOf(p.getLockAfter()),
                    p.getZone().getId(), p.getBlockedOffers(), p.getOfferPendingUsd(), p.getPlatformPendingUsd(),
                    p.getOfferDailyUsd(), p.getPlatformDailyUsd(), p.getAdvanceUsd(), p.getOpeningCostUsd(),
                    p.getSettledUsd(), p.getMaxInFlightUsd(), p.getCapitalPlan());
        }

        Policy toPolicy() {
            if (enabled == null || windowHours == null || zone == null || blockedOffers == null
                    || openingCostUsd == null || settledUsd == null) {
                throw new IllegalArgumentException("Incomplete BonusArrive policy");
            }
            if (blockedOffers.size() > 500 || blockedOffers.stream().anyMatch(id -> id == null || !id.matches("[0-9]{1,64}"))) {
                throw new IllegalArgumentException("Expected up to 500 numeric offer IDs");
            }
            var p = new Policy();
            p.setEnabled(enabled);
            try {
                p.setZone(ZoneId.of(zone));
                p.setWindow(Duration.ofHours(windowHours.intValueExact()));
                p.setLockPercent(lockPercent);
                if (lockPercent == null && lockAfter != null) p.setLockAfter(lockAfter.intValueExact());
            } catch (ArithmeticException | DateTimeException ex) {
                throw new IllegalArgumentException("Check the time zone and use whole hours and rejection counts");
            }
            p.setBlockedOffers(blockedOffers);
            p.setOfferPendingUsd(offerPendingUsd);
            p.setPlatformPendingUsd(platformPendingUsd);
            p.setOfferDailyUsd(offerDailyUsd);
            p.setPlatformDailyUsd(platformDailyUsd);
            p.setAdvanceUsd(advanceUsd);
            p.setMaxInFlightUsd(maxInFlightUsd);
            p.setCapitalPlan(capitalPlan);
            p.setOpeningCostUsd(openingCostUsd);
            p.setSettledUsd(settledUsd);
            p.validateLimits();
            for (var amount : new BigDecimal[]{offerPendingUsd, platformPendingUsd, offerDailyUsd,
                    platformDailyUsd, advanceUsd, openingCostUsd, settledUsd, maxInFlightUsd}) {
                if (amount != null && (amount.scale() > 6 || amount.compareTo(new BigDecimal("1000000000000")) >= 0)) {
                    throw new IllegalArgumentException("USD amounts require at most 12 integer and 6 fractional digits");
                }
            }
            return p;
        }
    }

    private Config stored(String owner) {
        return db.query("SELECT REVISION, POLICY_JSON FROM ADS_BONUS_POLICY WHERE ADS_OWNER=?", rs -> {
            if (!rs.next()) return null;
            try {
                return new Config(owner, rs.getLong(1), mapper.readValue(rs.getString(2), Rules.class));
            } catch (JsonProcessingException ex) {
                throw new IllegalStateException("Invalid saved BonusArrive policy", ex);
            }
        }, owner);
    }

    Policy forOwner(String owner) {
        Config config = stored(owner);
        return config == null ? defaults.forOwner(owner) : config.rules().toPolicy();
    }

    Config read(String owner) {
        Config config = stored(owner);
        return config == null ? new Config(owner, 0L, Rules.from(defaults.forOwner(owner))) : config;
    }

    @Transactional
    public Config save(String owner, Long userId, Config config) {
        if (userId == null || !owner.equals(config.owner()) || config.rules() == null
                || config.revision() == null || config.revision() < 0) {
            throw new IllegalArgumentException("Check the selected owner and reload the configuration");
        }
        config.rules().toPolicy();
        long revision = config.revision();
        String conflict = "Configuration changed. Reload before saving again.";
        try {
            String json = mapper.writeValueAsString(config.rules());
            if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 65535) {
                throw new IllegalArgumentException("BonusArrive policy exceeds 65535 bytes");
            }
            if (revision == 0) {
                db.update("INSERT INTO ADS_BONUS_POLICY (ADS_OWNER, REVISION, POLICY_JSON, UPDATED_BY, UPDATED_MS) VALUES (?,1,?,?,?)",
                        owner, json, userId, System.currentTimeMillis());
            } else if (db.update("""
                    UPDATE ADS_BONUS_POLICY SET REVISION=REVISION+1, POLICY_JSON=?, UPDATED_BY=?, UPDATED_MS=?
                    WHERE ADS_OWNER=? AND REVISION=?
                    """, json, userId, System.currentTimeMillis(), owner, revision) != 1) {
                throw new IllegalArgumentException(conflict);
            }
        } catch (DuplicateKeyException ex) {
            throw new IllegalArgumentException(conflict);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Invalid BonusArrive policy", ex);
        }
        log.info("BONUS_RISK_CONFIG owner={} userId={} revision={} enabled={}", owner, userId, revision + 1, config.rules().enabled());
        return new Config(owner, revision + 1, config.rules());
    }
}
