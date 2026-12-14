package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsCampaignCost;
import com.admire.cars.runner.entity.AdsDailyStat;
import com.admire.cars.runner.entity.AdsNormalInfo;
import com.admire.cars.runner.entity.AdsNormalPostBack;
import com.admire.cars.runner.repository.AdsCampaignCostRepository;
import com.admire.cars.runner.repository.AdsDailyStatRepository;
import com.admire.cars.runner.repository.AdsNormalInfoRepository;
import com.admire.cars.runner.repository.AdsNormalPostBackRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * 订单确认率与现金流: 按 offer 统计 Approved/Pending/Rejected, 预测待确认佣金何时到账
 * Approval rate and cash flow: per-offer order buckets and when pending commission is expected to arrive
 */
@Slf4j
@Service
public class ApprovalStatsService {

    // 已判定订单 (approved + rejected) 少于这个数时用默认确认率 / below this many decided orders the default rate is used
    static final int MIN_DECIDED_FOR_OBSERVED_RATE = 5;
    // 下单到佣金到账的默认天数 (验证期 + 平台结算) / default days from order to payout (validation + network payment)
    static final int DEFAULT_PAYOUT_DAYS = 75;
    static final int SPEND_WINDOW_DAYS = 30;
    static final int[] AGE_BUCKETS = {30, 60, 90};

    private final AdsNormalPostBackRepository postBackRepository;
    private final AdsNormalInfoRepository normalInfoRepository;
    private final AdsCampaignCostRepository campaignCostRepository;
    private final AdsDailyStatRepository dailyStatRepository;
    private final PostBackAttributionService attributionService;

    public ApprovalStatsService(AdsNormalPostBackRepository postBackRepository,
                                AdsNormalInfoRepository normalInfoRepository,
                                AdsCampaignCostRepository campaignCostRepository,
                                AdsDailyStatRepository dailyStatRepository,
                                PostBackAttributionService attributionService) {
        this.postBackRepository = postBackRepository;
        this.normalInfoRepository = normalInfoRepository;
        this.campaignCostRepository = campaignCostRepository;
        this.dailyStatRepository = dailyStatRepository;
        this.attributionService = attributionService;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> stats(String adsOwnerParam, Long currentUserId) {
        String owner = attributionService.resolveOwnerForRead(adsOwnerParam, currentUserId);
        LocalDate today = LocalDate.now();
        List<AdsNormalPostBack> orders = postBackRepository.findByAdsOwner(owner);
        List<AdsNormalInfo> tasks = owner == null
                ? normalInfoRepository.findAllByOrderByIdDesc()
                : normalInfoRepository.findByAdsOwnerOrderByIdDesc(owner);
        List<AdsCampaignCost> ledger = owner == null
                ? campaignCostRepository.findAll()
                : campaignCostRepository.findByAdsOwner(owner);
        List<AdsDailyStat> daily = dailyStatRepository.findSince(owner, today.minusDays(SPEND_WINDOW_DAYS - 1L));

        Map<String, Optional<BigDecimal>> rateCache = new HashMap<>();
        BiFunction<String, BigDecimal, Double> usd = (currency, amount) -> {
            if (amount == null) {
                return null;
            }
            String code = StringUtils.hasText(currency) ? currency.trim().toUpperCase(Locale.ROOT) : "USD";
            return rateCache.computeIfAbsent(code, c -> Optional.ofNullable(attributionService.toUsd(c, BigDecimal.ONE)))
                    .map(rate -> amount.multiply(rate).doubleValue()).orElse(null);
        };
        double lifetimeSpend = 0;
        boolean spendComplete = true;
        for (AdsCampaignCost row : ledger) {
            Double value = usd.apply(row.getCostCurrency(), row.getLifetimeCost());
            if (value == null) {
                spendComplete = false;
            } else {
                lifetimeSpend += value;
            }
        }
        double spend30 = 0;
        for (AdsDailyStat stat : daily) {
            Double value = usd.apply(stat.getCurrency(), stat.getCost());
            if (value != null) {
                spend30 += value;
            }
        }
        Map<String, Object> result = compute(orders, tasks, today);
        Map<String, Object> cashFlow = castMap(result.get("cashFlow"));
        cashFlow.put("lifetimeSpendUsd", round(lifetimeSpend));
        cashFlow.put("lifetimeSpendComplete", spendComplete);
        cashFlow.put("spendLast30Usd", round(spend30));
        double approved = ((Number) cashFlow.get("approvedCommission")).doubleValue();
        double expected = ((Number) cashFlow.get("expectedFromPending")).doubleValue();
        cashFlow.put("netPositionUsd", round(approved + expected - lifetimeSpend));
        cashFlow.put("cashOutstandingUsd", round(lifetimeSpend - approved));
        result.put("adsOwner", owner);
        log.info("APPROVAL_STATS_BUILT owner={} orders={} offers={} lifetimeSpend={} spend30={}",
                owner, orders.size(), ((List<?>) result.get("offers")).size(), round(lifetimeSpend), round(spend30));
        return result;
    }

    // 纯计算, 便于测试 / pure computation for tests
    static Map<String, Object> compute(List<AdsNormalPostBack> orders, List<AdsNormalInfo> tasks, LocalDate today) {
        Map<Long, AdsNormalInfo> taskById = new HashMap<>();
        for (AdsNormalInfo task : tasks) {
            taskById.put(task.getId(), task);
        }
        Map<String, OfferAgg> offers = new LinkedHashMap<>();
        OfferAgg total = new OfferAgg("ALL", null, null);
        double[] agingCount = new double[AGE_BUCKETS.length + 2];
        double[] agingCommission = new double[AGE_BUCKETS.length + 2];
        for (AdsNormalPostBack order : orders) {
            AdsNormalInfo task = order.getNormalAdsId() == null ? null : taskById.get(order.getNormalAdsId());
            String campaign = task != null && StringUtils.hasText(task.getCampainName())
                    ? task.getCampainName().trim()
                    : StringUtils.hasText(order.getAdvertiserShopName()) ? order.getAdvertiserShopName().trim() + " (unmatched)" : "(unknown)";
            String platform = StringUtils.hasText(order.getAffiliateSite()) ? order.getAffiliateSite()
                    : task == null ? null : task.getPlatformName();
            OfferAgg agg = offers.computeIfAbsent(campaign.toLowerCase(Locale.ROOT),
                    k -> new OfferAgg(campaign, platform, task == null ? null : task.getId()));
            String bucket = AdsAdvisorService.statusBucket(order.getStatus());
            double commission = order.getUserCommissionAmount() == null ? 0 : order.getUserCommissionAmount().doubleValue();
            LocalDate orderDate = AdsAdvisorService.orderDate(order.getOrderTime());
            agg.add(bucket, commission, orderDate, today);
            total.add(bucket, commission, orderDate, today);
            if ("PENDING".equals(bucket)) {
                int index = agingIndex(orderDate, today);
                agingCount[index]++;
                agingCommission[index] += commission;
            }
        }

        double defaultRate = AdsPlanEvaluator.DEFAULT_APPROVAL_RATE;
        List<Map<String, Object>> offerRows = new ArrayList<>();
        double expectedFromPending = 0;
        Map<String, Double> forecast = new LinkedHashMap<>();
        for (String key : List.of("overdue", "next30", "next31to60", "next61to90", "later", "noOrderDate")) {
            forecast.put(key, 0.0);
        }
        for (OfferAgg agg : offers.values()) {
            double rate = agg.rateUsed(defaultRate);
            double expected = agg.pendingCommission * rate;
            expectedFromPending += expected;
            for (Map.Entry<LocalDate, Double> pending : agg.pendingByDate.entrySet()) {
                String slot = payoutSlot(pending.getKey(), today);
                forecast.merge(slot, pending.getValue() * rate, Double::sum);
            }
            forecast.merge("noOrderDate", agg.pendingNoDate * rate, Double::sum);
            offerRows.add(agg.view(defaultRate, expected));
        }
        offerRows.sort(Comparator.comparingDouble((Map<String, Object> row) -> -((Number) row.get("orders")).doubleValue()));

        List<Map<String, Object>> aging = new ArrayList<>();
        String[] labels = {"0-30 days", "31-60 days", "61-90 days", "over 90 days", "no order date"};
        for (int i = 0; i < labels.length; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", labels[i]);
            row.put("orders", (long) agingCount[i]);
            row.put("commission", round(agingCommission[i]));
            aging.add(row);
        }

        Map<String, Object> cashFlow = new LinkedHashMap<>();
        cashFlow.put("approvedCommission", round(total.approvedCommission));
        cashFlow.put("pendingCommission", round(total.pendingCommission));
        cashFlow.put("rejectedCommission", round(total.rejectedCommission));
        cashFlow.put("expectedFromPending", round(expectedFromPending));
        cashFlow.put("payoutDays", DEFAULT_PAYOUT_DAYS);
        Map<String, Object> forecastView = new LinkedHashMap<>();
        forecast.forEach((key, value) -> forecastView.put(key, round(value)));
        cashFlow.put("forecast", forecastView);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", today.toString());
        result.put("defaultApprovalRate", defaultRate);
        result.put("minDecidedForObservedRate", MIN_DECIDED_FOR_OBSERVED_RATE);
        result.put("totals", total.view(defaultRate, expectedFromPending));
        result.put("pendingAging", aging);
        result.put("cashFlow", cashFlow);
        result.put("offers", offerRows);
        return result;
    }

    static int agingIndex(LocalDate orderDate, LocalDate today) {
        if (orderDate == null) {
            return AGE_BUCKETS.length + 1;
        }
        long age = ChronoUnit.DAYS.between(orderDate, today);
        for (int i = 0; i < AGE_BUCKETS.length; i++) {
            if (age <= AGE_BUCKETS[i]) {
                return i;
            }
        }
        return AGE_BUCKETS.length;
    }

    // 预计到账日 = 下单日 + 结算天数, 已过期还没确认的单单独列出 / payout = order date + payout days; past due shown separately
    static String payoutSlot(LocalDate orderDate, LocalDate today) {
        long days = ChronoUnit.DAYS.between(today, orderDate.plusDays(DEFAULT_PAYOUT_DAYS));
        if (days < 0) {
            return "overdue";
        }
        if (days <= 30) {
            return "next30";
        }
        if (days <= 60) {
            return "next31to60";
        }
        if (days <= 90) {
            return "next61to90";
        }
        return "later";
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    private static final class OfferAgg {
        final String campaign;
        final String platform;
        final Long normalAdsId;
        long approved;
        long pending;
        long rejected;
        double approvedCommission;
        double pendingCommission;
        double rejectedCommission;
        double pendingNoDate;
        LocalDate oldestPending;
        final Map<LocalDate, Double> pendingByDate = new HashMap<>();

        OfferAgg(String campaign, String platform, Long normalAdsId) {
            this.campaign = campaign;
            this.platform = platform;
            this.normalAdsId = normalAdsId;
        }

        void add(String bucket, double commission, LocalDate orderDate, LocalDate today) {
            switch (bucket) {
                case "APPROVED" -> {
                    approved++;
                    approvedCommission += commission;
                }
                case "REJECTED" -> {
                    rejected++;
                    rejectedCommission += commission;
                }
                default -> {
                    pending++;
                    pendingCommission += commission;
                    if (orderDate == null) {
                        pendingNoDate += commission;
                    } else {
                        pendingByDate.merge(orderDate, commission, Double::sum);
                        if (oldestPending == null || orderDate.isBefore(oldestPending)) {
                            oldestPending = orderDate;
                        }
                    }
                }
            }
        }

        // 按订单数算确认率: 佣金金额会被大单拉偏 / rate by order count, amounts are skewed by single large orders
        Double observedRate() {
            long decided = approved + rejected;
            return decided == 0 ? null : (double) approved / decided;
        }

        double rateUsed(double defaultRate) {
            Double observed = observedRate();
            return observed != null && approved + rejected >= MIN_DECIDED_FOR_OBSERVED_RATE ? observed : defaultRate;
        }

        Map<String, Object> view(double defaultRate, double expected) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("campaignName", campaign);
            row.put("platformName", platform);
            row.put("normalAdsId", normalAdsId);
            row.put("orders", approved + pending + rejected);
            row.put("approved", approved);
            row.put("pending", pending);
            row.put("rejected", rejected);
            row.put("approvedCommission", round(approvedCommission));
            row.put("pendingCommission", round(pendingCommission));
            row.put("rejectedCommission", round(rejectedCommission));
            Double observed = observedRate();
            row.put("observedApprovalRate", observed == null ? null : round(observed * 10000) / 10000);
            row.put("approvalRateUsed", rateUsed(defaultRate));
            row.put("rateSource", observed != null && approved + rejected >= MIN_DECIDED_FOR_OBSERVED_RATE ? "OBSERVED" : "DEFAULT");
            row.put("expectedFromPending", round(expected));
            row.put("oldestPendingDate", oldestPending == null ? null : oldestPending.toString());
            return row;
        }
    }
}
