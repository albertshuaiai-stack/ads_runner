package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsClickHit;
import com.admire.cars.runner.entity.AdsNormalPostBack;
import com.admire.cars.runner.repository.AdsClickHitRepository;
import com.admire.cars.runner.repository.AdsNormalPostBackRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 订单按点击ID对应到 /api/click 记录的关键词. 一个点击ID在换链前可能被多次点击 (模板每小时才更新),
 * 这时订单按命中次数平分给这些点击, 汇总到关键词层面是无偏估计
 * Orders mapped to keywords through the click id recorded by /api/click. One click id can get several clicks
 * before rotation (templates update hourly); the order is then split evenly, which is unbiased per keyword
 */
@Slf4j
@Service
public class KeywordConversionService {

    static final int DEFAULT_DAYS = 30;
    static final int MAX_DAYS = 90;

    private final AdsClickHitRepository hitRepository;
    private final AdsNormalPostBackRepository postBackRepository;
    private final PostBackAttributionService attributionService;

    public KeywordConversionService(AdsClickHitRepository hitRepository,
                                    AdsNormalPostBackRepository postBackRepository,
                                    PostBackAttributionService attributionService) {
        this.hitRepository = hitRepository;
        this.postBackRepository = postBackRepository;
        this.attributionService = attributionService;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> stats(String adsOwnerParam, Integer days, Long currentUserId) {
        String owner = attributionService.resolveOwnerForRead(adsOwnerParam, currentUserId);
        int window = days == null || days <= 0 ? DEFAULT_DAYS : Math.min(days, MAX_DAYS);
        List<AdsClickHit> hits = hitRepository.findSince(owner, LocalDateTime.now().minusDays(window));
        Map<String, Object> result = compute(hits, postBackRepository.findByAdsOwner(owner));
        result.put("adsOwner", owner);
        result.put("days", window);
        log.info("KEYWORD_CONVERSIONS_BUILT owner={} days={} hits={} rows={}",
                owner, window, hits.size(), ((List<?>) result.get("rows")).size());
        return result;
    }

    static Map<String, Object> compute(List<AdsClickHit> hits, List<AdsNormalPostBack> orders) {
        Map<String, List<AdsClickHit>> byClick = new HashMap<>();
        for (AdsClickHit hit : hits) {
            byClick.computeIfAbsent(hit.getClickId(), k -> new ArrayList<>()).add(hit);
        }
        Map<String, Agg> rows = new LinkedHashMap<>();
        for (AdsClickHit hit : hits) {
            rows.computeIfAbsent(rowKey(hit), k -> new Agg(hit)).hits++;
        }
        long matchedOrders = 0;
        long exactOrders = 0;
        long rejectedSkipped = 0;
        for (AdsNormalPostBack order : orders) {
            List<AdsClickHit> candidates = StringUtils.hasText(order.getClickId()) ? byClick.get(order.getClickId()) : null;
            if (candidates == null || candidates.isEmpty()) {
                continue;
            }
            if ("REJECTED".equals(AdsAdvisorService.statusBucket(order.getStatus()))) {
                rejectedSkipped++;
                continue;
            }
            matchedOrders++;
            boolean exact = candidates.size() == 1;
            if (exact) {
                exactOrders++;
            }
            double share = 1.0 / candidates.size();
            double commission = order.getUserCommissionAmount() == null ? 0 : order.getUserCommissionAmount().doubleValue();
            for (AdsClickHit hit : candidates) {
                Agg agg = rows.get(rowKey(hit));
                agg.orders += share;
                agg.commission += commission * share;
                if (exact) {
                    agg.exactOrders++;
                }
            }
        }
        List<Map<String, Object>> view = new ArrayList<>();
        for (Agg agg : rows.values()) {
            view.add(agg.view());
        }
        view.sort(Comparator.comparing((Map<String, Object> row) -> String.valueOf(row.get("campaignName")))
                .thenComparing(row -> -((Number) row.get("hits")).longValue()));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("hits", (long) hits.size());
        summary.put("clickIds", (long) byClick.size());
        summary.put("avgHitsPerClickId", byClick.isEmpty() ? null : round((double) hits.size() / byClick.size()));
        summary.put("matchedOrders", matchedOrders);
        summary.put("exactOrders", exactOrders);
        summary.put("rejectedOrdersSkipped", rejectedSkipped);
        summary.put("hitsWithGclid", hits.stream().filter(h -> StringUtils.hasText(h.getGclid())).count());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("rows", view);
        return result;
    }

    private static String rowKey(AdsClickHit hit) {
        return String.join("\u0000",
                hit.getCampaignName() == null ? "" : hit.getCampaignName().trim().toLowerCase(Locale.ROOT),
                hit.getKeyword() == null ? "" : hit.getKeyword().trim().toLowerCase(Locale.ROOT),
                hit.getMatchType() == null ? "" : hit.getMatchType());
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static final class Agg {
        final String campaignName;
        final String keyword;
        final String matchType;
        long hits;
        double orders;
        long exactOrders;
        double commission;

        Agg(AdsClickHit hit) {
            this.campaignName = hit.getCampaignName();
            this.keyword = hit.getKeyword();
            this.matchType = hit.getMatchType();
        }

        Map<String, Object> view() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("campaignName", campaignName);
            row.put("keyword", keyword);
            row.put("matchType", matchType);
            row.put("hits", hits);
            row.put("orders", round(orders));
            row.put("exactOrders", exactOrders);
            row.put("commission", round(commission));
            row.put("conversionRate", hits == 0 ? null : Math.round(orders / hits * 10000.0) / 10000.0);
            row.put("commissionPerHit", hits == 0 ? null : round(commission / hits));
            return row;
        }
    }
}
