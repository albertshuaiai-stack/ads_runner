package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsCampaignCost;
import com.admire.cars.runner.entity.AdsCampaignPlan;
import com.admire.cars.runner.entity.AdsCampaignSnapshot;
import com.admire.cars.runner.entity.AdsDailyStat;
import com.admire.cars.runner.entity.AdsNormalInfo;
import com.admire.cars.runner.entity.AdsNormalPostBack;
import com.admire.cars.runner.entity.AdsSearchTermStat;
import com.admire.cars.runner.repository.AdsCampaignCostRepository;
import com.admire.cars.runner.repository.AdsCampaignPlanRepository;
import com.admire.cars.runner.repository.AdsCampaignSnapshotRepository;
import com.admire.cars.runner.repository.AdsDailyStatRepository;
import com.admire.cars.runner.repository.AdsNormalInfoRepository;
import com.admire.cars.runner.repository.AdsNormalPostBackRepository;
import com.admire.cars.runner.repository.AdsSearchTermStatRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 投前方案管理 + 每日复盘 / pre-launch plans and the daily review
 */
@Slf4j
@Service
public class AdsAdvisorService {

    static final int REVIEW_DAYS = 7;
    static final int TERM_CANDIDATE_LIMIT = 15;
    // 美式斜杠日期 / US style slashed date, e.g. 11/17/2026
    private static final java.util.regex.Pattern US_SLASH_DATE =
            java.util.regex.Pattern.compile("(\\d{1,2})/(\\d{1,2})/(\\d{4})");
    // "Nov 17, 2026" 风格 / "MMM d, yyyy" style
    private static final DateTimeFormatter MMM_D_YYYY =
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);

    private final AdsCampaignPlanRepository planRepository;
    private final AdsDailyStatRepository dailyStatRepository;
    private final AdsCampaignSnapshotRepository snapshotRepository;
    private final AdsSearchTermStatRepository searchTermRepository;
    private final AdsNormalInfoRepository normalInfoRepository;
    private final AdsNormalPostBackRepository postBackRepository;
    private final PostBackAttributionService attributionService;
    private final AdsPlanEvaluator planEvaluator;
    private final AdsCampaignCostRepository campaignCostRepository;

    public AdsAdvisorService(AdsCampaignPlanRepository planRepository,
                             AdsDailyStatRepository dailyStatRepository,
                             AdsCampaignSnapshotRepository snapshotRepository,
                             AdsSearchTermStatRepository searchTermRepository,
                             AdsNormalInfoRepository normalInfoRepository,
                             AdsNormalPostBackRepository postBackRepository,
                             PostBackAttributionService attributionService,
                             AdsPlanEvaluator planEvaluator,
                             AdsCampaignCostRepository campaignCostRepository) {
        this.planRepository = planRepository;
        this.dailyStatRepository = dailyStatRepository;
        this.snapshotRepository = snapshotRepository;
        this.searchTermRepository = searchTermRepository;
        this.normalInfoRepository = normalInfoRepository;
        this.postBackRepository = postBackRepository;
        this.attributionService = attributionService;
        this.planEvaluator = planEvaluator;
        this.campaignCostRepository = campaignCostRepository;
    }

    // ---------- plans ----------

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listPlans(String adsOwnerParam, Long currentUserId) {
        String owner = attributionService.resolveOwnerForRead(adsOwnerParam, currentUserId);
        List<Map<String, Object>> result = new ArrayList<>();
        for (AdsCampaignPlan plan : planRepository.findByOwner(owner)) {
            result.add(planView(plan));
        }
        return result;
    }

    public Map<String, Object> evaluate(AdsCampaignPlan input) {
        return planEvaluator.evaluate(input == null ? new AdsCampaignPlan() : input);
    }

    // 有 id 更新该方案, 否则按 owner+广告系列名 新建或覆盖 / update by id, else upsert by owner + campaign name
    @Transactional
    public Map<String, Object> savePlan(AdsCampaignPlan input, String adsOwnerParam, Long currentUserId) {
        if (input == null || !StringUtils.hasText(input.getCampaignName())) {
            throw new IllegalArgumentException("campaignName is required");
        }
        String campaignName = input.getCampaignName().trim();
        AdsCampaignPlan plan;
        if (input.getId() != null) {
            plan = planRepository.findById(input.getId())
                    .orElseThrow(() -> new IllegalArgumentException("plan not found: " + input.getId()));
            checkAccess(plan, currentUserId);
        } else {
            String owner = attributionService.resolveOwnerForWrite(adsOwnerParam, currentUserId);
            plan = planRepository.findByOwnerAndCampaign(owner, campaignName).orElseGet(() -> {
                AdsCampaignPlan created = new AdsCampaignPlan();
                created.setAdsOwner(owner);
                return created;
            });
        }
        if (!campaignName.equals(plan.getCampaignName())) {
            Optional<AdsCampaignPlan> clash = planRepository.findByOwnerAndCampaign(plan.getAdsOwner(), campaignName);
            if (clash.isPresent() && !clash.get().getId().equals(plan.getId())) {
                throw new IllegalArgumentException("a plan for campaign " + campaignName + " already exists");
            }
        }
        copyEditable(input, plan, campaignName);
        AdsCampaignPlan saved = planRepository.save(plan);
        log.info("ADS_PLAN_SAVED id={} owner={} campaign={}", saved.getId(), saved.getAdsOwner(), saved.getCampaignName());
        return planView(saved);
    }

    @Transactional
    public void deletePlan(Long id, Long currentUserId) {
        AdsCampaignPlan plan = planRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("plan not found: " + id));
        checkAccess(plan, currentUserId);
        planRepository.delete(plan);
        log.info("ADS_PLAN_DELETED id={} owner={} campaign={}", id, plan.getAdsOwner(), plan.getCampaignName());
    }

    private void checkAccess(AdsCampaignPlan plan, Long currentUserId) {
        String scope = attributionService.resolveOwnerForRead(null, currentUserId);
        if (scope != null && !scope.equals(plan.getAdsOwner())) {
            throw new IllegalArgumentException("plan does not belong to the current user");
        }
    }

    private void copyEditable(AdsCampaignPlan from, AdsCampaignPlan to, String campaignName) {
        to.setCampaignName(campaignName);
        to.setBrandName(trim(from.getBrandName()));
        to.setCountry(upper(from.getCountry()));
        to.setCommissionType(StringUtils.hasText(from.getCommissionType())
                ? from.getCommissionType().trim().toUpperCase(Locale.ROOT) : AdsCampaignPlan.COMMISSION_FIXED);
        to.setCommissionValue(from.getCommissionValue());
        to.setAvgOrderValue(from.getAvgOrderValue());
        to.setExpectedApprovalRate(from.getExpectedApprovalRate());
        to.setExpectedCpc(from.getExpectedCpc());
        to.setReportLagDays(from.getReportLagDays() == null ? null
                : AdsReviewRules.reportLagDays(from.getReportLagDays()));
        to.setKeywords(from.getKeywords());
        to.setNegativeKeywords(from.getNegativeKeywords());
        to.setNotes(from.getNotes() == null || from.getNotes().length() <= 1000
                ? from.getNotes() : from.getNotes().substring(0, 1000));
    }

    private Map<String, Object> planView(AdsCampaignPlan plan) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("plan", plan);
        view.put("evaluation", planEvaluator.evaluate(plan));
        return view;
    }

    // ---------- daily review ----------

    @Transactional(readOnly = true)
    public Map<String, Object> review(String adsOwnerParam, Long currentUserId) {
        String owner = attributionService.resolveOwnerForRead(adsOwnerParam, currentUserId);
        LocalDate today = LocalDate.now();
        var rows = reviewRows(owner, today);
        Map<String, Long> summary = new LinkedHashMap<>();
        AdsReviewRules.PRIORITY.forEach(decision -> summary.put(decision, 0L));
        rows.forEach(row -> summary.merge((String) row.get("decision"), 1L, Long::sum));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", LocalDateTime.now().withNano(0).toString());
        result.put("today", today.toString());
        result.put("adsOwner", owner);
        result.put("summary", summary);
        result.put("tasks", rows);
        result.put("markdown", reviewMarkdown(today, owner, summary, rows));
        return result;
    }

    // The script has already resolved its owner. Never run an all-owner review from a risk check.
    Map<String, String> campaignStops(String owner) {
        if (!StringUtils.hasText(owner)) throw new IllegalArgumentException("Missing risk owner");
        Map<String, String> stops = new HashMap<>();
        for (var row : reviewRows(owner, LocalDate.now())) {
            if (AdsReviewRules.STOP.equals(row.get("decision"))) {
                stops.put(BonusRiskService.key((String) row.get("campaignName")), "Advisor STOP: " + row.get("reasons"));
            }
        }
        return stops;
    }

    private List<Map<String, Object>> reviewRows(String owner, LocalDate today) {
        LocalDate from7d = today.minusDays(REVIEW_DAYS - 1L);

        List<AdsNormalInfo> tasks = owner == null
                ? normalInfoRepository.findAllByOrderByIdDesc()
                : normalInfoRepository.findByAdsOwnerOrderByIdDesc(owner);
        Map<String, AdsCampaignPlan> plans = new HashMap<>();
        planRepository.findByOwner(owner).forEach(plan -> plans.put(ownerKey(plan.getAdsOwner(), plan.getCampaignName()), plan));
        Map<String, AdsCampaignSnapshot> snapshots = new HashMap<>();
        snapshotRepository.findByOwner(owner).forEach(s -> snapshots.put(ownerKey(s.getAdsOwner(), s.getCampaignName()), s));
        Map<String, List<AdsDailyStat>> daily = new HashMap<>();
        dailyStatRepository.findSince(owner, from7d).forEach(stat ->
                daily.computeIfAbsent(ownerKey(stat.getAdsOwner(), stat.getCampaignName()), k -> new ArrayList<>()).add(stat));
        Map<String, LocalDate> firstSpend = new HashMap<>();
        for (Object[] row : dailyStatRepository.findFirstSpendDates(owner)) {
            firstSpend.merge(ownerKey((String) row[0], (String) row[1]), (LocalDate) row[2],
                    (a, b) -> a.isBefore(b) ? a : b);
        }
        Map<String, LocalDate> ownerFirstStat = new HashMap<>();
        for (Object[] row : dailyStatRepository.findFirstStatDates(owner)) {
            ownerFirstStat.put(row[0] == null ? "" : (String) row[0], (LocalDate) row[1]);
        }
        Map<String, List<AdsSearchTermStat>> terms = latestTerms(searchTermRepository.findSince(owner, today.minusDays(3)));
        Map<Long, List<AdsNormalPostBack>> orders = new HashMap<>();
        postBackRepository.findAttributedByOwner(owner).forEach(order ->
                orders.computeIfAbsent(order.getNormalAdsId(), k -> new ArrayList<>()).add(order));
        Map<String, Optional<BigDecimal>> rateCache = new HashMap<>();
        // 累计花费取自按 campaign 的台账, 删任务/删广告后不清零 / lifetime cost from the ledger, kept after deletions
        Map<String, List<AdsCampaignCost>> ledger = AdsCampaignCostService.groupByCampaign(
                owner == null ? campaignCostRepository.findAll() : campaignCostRepository.findByAdsOwner(owner));

        // 同名 campaign 合并成一行: Google Ads 一个 campaign 只有一份每日数据, 多 task 时把订单/花费汇总
        // Merge tasks sharing a campaign name: Google Ads reports one row per campaign, so sum orders/cost
        Map<String, List<AdsNormalInfo>> grouped = new LinkedHashMap<>();
        for (AdsNormalInfo task : tasks) {
            grouped.computeIfAbsent(ownerKey(task.getAdsOwner(), task.getCampainName()),
                    k -> new ArrayList<>()).add(task);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        int mergedCampaigns = 0;
        for (Map.Entry<String, List<AdsNormalInfo>> entry : grouped.entrySet()) {
            String key = entry.getKey();
            List<AdsNormalInfo> group = entry.getValue();
            if (group.size() > 1) {
                mergedCampaigns++;
            }
            List<AdsNormalPostBack> groupOrders = new ArrayList<>();
            List<Long> taskIds = new ArrayList<>();
            for (AdsNormalInfo task : group) {
                taskIds.add(task.getId());
                groupOrders.addAll(orders.getOrDefault(task.getId(), List.of()));
            }
            AdsCampaignSnapshot snapshot = snapshots.get(key);
            Launch launch = launch(snapshot == null ? null : snapshot.getFirstSpendDate(), firstSpend.get(key),
                    ownerFirstStat.get(group.get(0).getAdsOwner() == null ? "" : group.get(0).getAdsOwner()),
                    group, ledger.get(key));
            Map<String, Object> row = reviewTask(mergeTasks(group, rateCache), plans.get(key), snapshot,
                    daily.getOrDefault(key, List.of()), terms.getOrDefault(key, List.of()),
                    groupOrders, today, from7d, rateCache, ledger.get(key), daysRunning(launch, today));
            row.put("launchDate", launch == null ? null : launch.date().toString());
            row.put("launchSource", launch == null ? null : launch.source());
            row.put("taskIds", taskIds);
            row.put("taskCount", group.size());
            rows.add(row);
        }
        rows.sort(Comparator.comparingInt((Map<String, Object> row) -> AdsReviewRules.priority((String) row.get("decision")))
                .thenComparing(row -> String.valueOf(row.get("campaignName"))));

        log.info("ADS_REVIEW_BUILT owner={} tasks={} rows={} mergedCampaigns={}",
                owner, tasks.size(), rows.size(), mergedCampaigns);
        return rows;
    }

    // 同名任务汇总: 累计花费按各自币种折 USD 后相加, 点击求和, 任一 RUNNING 即视为在投
    // Merge: convert each task's lifetime cost to USD before summing, sum clicks, keep RUNNING if any
    private AdsNormalInfo mergeTasks(List<AdsNormalInfo> group, Map<String, Optional<BigDecimal>> rateCache) {
        AdsNormalInfo first = group.get(0);
        if (group.size() == 1) {
            return first;
        }
        AdsNormalInfo merged = new AdsNormalInfo();
        merged.setId(first.getId());
        merged.setAdsOwner(first.getAdsOwner());
        merged.setCampainName(first.getCampainName());
        merged.setCampainCountry(first.getCampainCountry());
        merged.setPlatformName(first.getPlatformName());
        merged.setLandingPageUrl(first.getLandingPageUrl());
        long clicks = 0L;
        BigDecimal costUsd = null;
        boolean running = false;
        for (AdsNormalInfo task : group) {
            clicks += value(task.getLastReportClicks());
            if ("RUNNING".equalsIgnoreCase(task.getStatus())) {
                running = true;
            }
            if (task.getLastReportCost() != null) {
                Double usd = usd(task.getCostCurrency(), task.getLastReportCost(), rateCache);
                if (usd != null) {
                    costUsd = (costUsd == null ? BigDecimal.ZERO : costUsd).add(BigDecimal.valueOf(usd));
                }
            }
        }
        merged.setLastReportClicks(clicks);
        merged.setStatus(running ? "RUNNING" : first.getStatus());
        if (costUsd != null) {
            // 已经是 USD, reviewTask 再折一次乘以 1 / already USD, reviewTask converts it by 1
            merged.setCostCurrency("USD");
            merged.setLastReportCost(costUsd);
        }
        log.info("ADS_REVIEW_TASKS_MERGED campaign={} taskIds={} clicks={} costUsd={}",
                first.getCampainName(), group.stream().map(AdsNormalInfo::getId).toList(), clicks, costUsd);
        return merged;
    }

    private Map<String, Object> reviewTask(AdsNormalInfo task, AdsCampaignPlan plan, AdsCampaignSnapshot snapshot,
                                           List<AdsDailyStat> daily, List<AdsSearchTermStat> terms,
                                           List<AdsNormalPostBack> orders, LocalDate today, LocalDate from7d,
                                           Map<String, Optional<BigDecimal>> rateCache,
                                           List<AdsCampaignCost> ledgerRows, Integer daysRunning) {
        int lag = AdsReviewRules.reportLagDays(plan == null ? null : plan.getReportLagDays());
        // 延迟窗口含今天, 窗口内的订单与花费都不参与判停 / the lag window includes today
        LocalDate lagStart = today.minusDays(lag - 1L);
        long clicks7d = 0;
        long impressions7d = 0;
        double cost7d = 0;
        double lagCost = 0;
        long lagClicks = 0;
        boolean costConvertible = true;
        LocalDate lastDaily = null;
        LocalDate lastSpend = null;
        Map<String, Long> networkClicks = new TreeMap<>();
        for (AdsDailyStat stat : daily) {
            clicks7d += value(stat.getClicks());
            impressions7d += value(stat.getImpressions());
            if (lag > 0 && !stat.getStatDate().isBefore(lagStart)) {
                lagClicks += value(stat.getClicks());
            }
            Double usd = usd(stat.getCurrency(), stat.getCost(), rateCache);
            if (usd == null) {
                costConvertible = false;
            } else {
                cost7d += usd;
                if (lag > 0 && !stat.getStatDate().isBefore(lagStart)) {
                    lagCost += usd;
                }
            }
            networkClicks.merge(stat.getNetwork(), value(stat.getClicks()), Long::sum);
            if (lastDaily == null || stat.getStatDate().isAfter(lastDaily)) {
                lastDaily = stat.getStatDate();
            }
            if (stat.getCost() != null && stat.getCost().signum() > 0
                    && (lastSpend == null || stat.getStatDate().isAfter(lastSpend))) {
                lastSpend = stat.getStatDate();
            }
        }
        networkClicks.values().removeIf(clicks -> clicks == 0);

        long approved = 0;
        long pending = 0;
        long rejected = 0;
        long orders7d = 0;
        double commissionApproved = 0;
        double commissionPending = 0;
        double commissionTotal = 0;
        double approved7d = 0;
        double pending7d = 0;
        double approvedMatured = 0;
        double pendingMatured = 0;
        Set<String> shopNames = new LinkedHashSet<>();
        for (AdsNormalPostBack order : orders) {
            double commission = order.getUserCommissionAmount() == null ? 0 : order.getUserCommissionAmount().doubleValue();
            String bucket = statusBucket(order.getStatus());
            LocalDate orderDate = orderDate(order.getOrderTime());
            boolean recent = orderDate != null && !orderDate.isBefore(from7d);
            boolean matured = lag == 0 || orderDate == null || orderDate.isBefore(lagStart);
            if (StringUtils.hasText(order.getAdvertiserShopName())) {
                shopNames.add(order.getAdvertiserShopName());
            }
            // 拒单不算有效订单: 不计入订单数、近 7 天订单数和单笔佣金 / rejected orders are not counted as orders
            if (!"REJECTED".equals(bucket)) {
                commissionTotal += commission;
                if (recent) {
                    orders7d++;
                }
            }
            switch (bucket) {
                case "APPROVED" -> {
                    approved++;
                    commissionApproved += commission;
                    if (recent) {
                        approved7d += commission;
                    }
                    if (matured) {
                        approvedMatured += commission;
                    }
                }
                case "REJECTED" -> rejected++;
                default -> {
                    pending++;
                    commissionPending += commission;
                    if (recent) {
                        pending7d += commission;
                    }
                    if (matured) {
                        pendingMatured += commission;
                    }
                }
            }
        }

        Double planNet = null;
        Double planApproval = null;
        if (plan != null) {
            Double commission = AdsPlanEvaluator.commissionPerOrder(plan);
            planApproval = plan.getExpectedApprovalRate() == null ? null : AdsPlanEvaluator.approvalRate(plan);
            if (commission != null && commission > 0) {
                planNet = commission * AdsPlanEvaluator.approvalRate(plan);
            }
        }
        Double lifetimeCost = ledgerRows == null || ledgerRows.isEmpty()
                ? usd(task.getCostCurrency(), task.getLastReportCost(), rateCache)
                : ledgerCostUsd(ledgerRows, rateCache);
        String currency = snapshot == null ? null : snapshot.getCurrency();
        AdsReviewRules.TaskMetrics metrics = new AdsReviewRules.TaskMetrics(
                task.getId(), task.getCampainName(), task.getStatus(),
                value(task.getLastReportClicks()), lifetimeCost,
                !daily.isEmpty(), lastDaily, clicks7d, impressions7d,
                daily.isEmpty() || !costConvertible ? null : cost7d, networkClicks,
                approved + pending, approved, pending, rejected,
                commissionApproved, commissionPending, commissionTotal,
                orders7d, approved7d, pending7d,
                planNet, planApproval,
                snapshot == null ? null : snapshot.getSearchPartners(),
                snapshot == null ? null : snapshot.getDisplayNetwork(),
                snapshot == null ? null : snapshot.getGeoTargetType(),
                snapshot == null ? null : snapshot.getBiddingStrategy(),
                snapshot == null ? null : usd(currency, snapshot.getCpcCeiling(), rateCache),
                snapshot == null ? null : toDouble(snapshot.getBudgetLostShare()),
                snapshot == null ? null : toDouble(snapshot.getRankLostShare()),
                today, daysRunning,
                lag, daily.isEmpty() || !costConvertible ? null : lagCost, daily.isEmpty() ? null : lagClicks,
                approvedMatured, pendingMatured,
                nonBuyingTermCostShare(terms), lastSpend);
        AdsReviewRules.Decision decision = AdsReviewRules.decide(metrics);

        List<String> brandTokens = AdsKeywordRules.brandTokensForNegatives(
                plan == null ? null : plan.getBrandName(), task.getCampainName(), task.getLandingPageUrl(),
                shopNames.toArray(new String[0]));

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("normalAdsId", task.getId());
        row.put("adsOwner", task.getAdsOwner());
        row.put("campaignName", task.getCampainName());
        row.put("country", task.getCampainCountry());
        row.put("platformName", task.getPlatformName());
        row.put("taskStatus", task.getStatus());
        row.put("decision", decision.decision());
        row.put("reasons", decision.reasons());
        row.put("actions", decision.actions());
        row.put("metrics", decision.metrics());
        row.put("hasPlan", plan != null);
        row.put("lastDailyDate", lastDaily == null ? null : lastDaily.toString());
        row.put("settings", settingsView(snapshot));
        row.put("negativeCandidates", negativeCandidates(terms, brandTokens));
        return row;
    }

    private Map<String, Object> settingsView(AdsCampaignSnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("searchPartners", snapshot.getSearchPartners());
        view.put("displayNetwork", snapshot.getDisplayNetwork());
        view.put("geoTargetType", snapshot.getGeoTargetType());
        view.put("biddingStrategy", snapshot.getBiddingStrategy());
        view.put("dailyBudget", snapshot.getDailyBudget());
        view.put("cpcCeiling", snapshot.getCpcCeiling());
        view.put("currency", snapshot.getCurrency());
        view.put("searchImpressionShare", snapshot.getSearchImpressionShare());
        view.put("budgetLostShare", snapshot.getBudgetLostShare());
        view.put("rankLostShare", snapshot.getRankLostShare());
        view.put("reportDate", snapshot.getReportDate() == null ? null : snapshot.getReportDate().toString());
        return view;
    }

    // 按花费排序, 标出不会下单的意图词和非品牌词 / costliest non-buying or non-brand terms as negative candidates
    private List<Map<String, Object>> negativeCandidates(List<AdsSearchTermStat> terms, List<String> brandTokens) {
        List<Map<String, Object>> result = new ArrayList<>();
        List<AdsSearchTermStat> sorted = new ArrayList<>(terms);
        sorted.sort(Comparator.comparing((AdsSearchTermStat t) -> t.getCost() == null ? BigDecimal.ZERO : t.getCost()).reversed());
        for (AdsSearchTermStat term : sorted) {
            if (value(term.getClicks()) == 0) {
                continue;
            }
            String reason = null;
            String intent = AdsKeywordRules.findNegativeIntent(term.getSearchTerm());
            if (intent != null) {
                reason = "non-buying intent: " + intent;
            } else if (!brandTokens.isEmpty() && !AdsKeywordRules.containsBrand(term.getSearchTerm(), brandTokens)) {
                reason = "not a brand search";
            }
            if (reason == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("term", term.getSearchTerm());
            item.put("clicks", value(term.getClicks()));
            item.put("impressions", value(term.getImpressions()));
            item.put("cost", term.getCost());
            item.put("reason", reason);
            result.add(item);
            if (result.size() >= TERM_CANDIDATE_LIMIT) {
                break;
            }
        }
        return result;
    }

    // 搜索词花费里 login/contact 等无效意图词的占比, 无数据返回空 / share of search term spend with non-buying intent
    static Double nonBuyingTermCostShare(List<AdsSearchTermStat> terms) {
        double total = 0;
        double nonBuying = 0;
        for (AdsSearchTermStat term : terms) {
            double cost = term.getCost() == null ? 0 : term.getCost().doubleValue();
            total += cost;
            if (AdsKeywordRules.findNegativeIntent(term.getSearchTerm()) != null) {
                nonBuying += cost;
            }
        }
        return total > 0 ? nonBuying / total : null;
    }

    // 每个广告系列只取最近一天的搜索词快照 / keep only the latest snapshot per campaign
    private Map<String, List<AdsSearchTermStat>> latestTerms(List<AdsSearchTermStat> rows) {
        Map<String, LocalDate> latest = new HashMap<>();
        for (AdsSearchTermStat row : rows) {
            latest.merge(ownerKey(row.getAdsOwner(), row.getCampaignName()), row.getSnapshotDate(),
                    (a, b) -> a.isAfter(b) ? a : b);
        }
        Map<String, List<AdsSearchTermStat>> result = new HashMap<>();
        for (AdsSearchTermStat row : rows) {
            String key = ownerKey(row.getAdsOwner(), row.getCampaignName());
            if (row.getSnapshotDate().equals(latest.get(key))) {
                result.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
            }
        }
        return result;
    }

    // 拒单词优先判断, 避免 "invalid" 命中 "valid" / check rejection words first so "invalid" is not "valid"
    static String statusBucket(String status) {
        String value = status == null ? "" : status.toLowerCase(Locale.ROOT);
        if (value.matches(".*(reject|refund|cancel|void|declin|revers|invalid|deny|denied).*")) {
            return "REJECTED";
        }
        if (value.matches(".*(approv|confirm|paid|settle|effective|valid|complete|lock).*")) {
            return "APPROVED";
        }
        return "PENDING";
    }

    // orderTime 可能是秒/毫秒时间戳、紧凑数字或各种日期字符串, 联盟平台格式不统一
    // order time may be epoch seconds/millis, compact digits or various date strings; networks are inconsistent
    static LocalDate orderDate(String orderTime) {
        return orderDate(orderTime, ZoneId.systemDefault());
    }

    static LocalDate orderDate(String orderTime, ZoneId zone) {
        if (!StringUtils.hasText(orderTime)) {
            return null;
        }
        String value = orderTime.trim();
        // 紧凑 yyyyMMdd / compact yyyyMMdd (before the epoch check: it is 8 digits, not an epoch)
        if (value.matches("\\d{8}")) {
            try {
                return LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE);
            } catch (DateTimeParseException e) {
                // fall through / 继续尝试其它格式
            }
        }
        // 紧凑 yyyyMMddHHmm(ss), 以 20 开头避免和毫秒时间戳混淆 / compact datetime, starts with year 20xx
        if (value.matches("\\d{12}") && value.startsWith("20")) {
            try {
                return LocalDate.parse(value, DateTimeFormatter.ofPattern("yyyyMMddHHmm"));
            } catch (DateTimeParseException e) {
                // fall through / 继续尝试其它格式
            }
        }
        if (value.matches("\\d{14}") && value.startsWith("20")) {
            try {
                return LocalDate.parse(value, DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
            } catch (DateTimeParseException e) {
                // fall through / 继续尝试其它格式
            }
        }
        if (value.matches("\\d{9,13}")) {
            long epoch = Long.parseLong(value);
            Instant instant = value.length() >= 13 ? Instant.ofEpochMilli(epoch) : Instant.ofEpochSecond(epoch);
            return instant.atZone(zone).toLocalDate();
        }
        if (value.length() >= 10) {
            try {
                return LocalDate.parse(value.substring(0, 10).replace('/', '-'));
            } catch (DateTimeParseException e) {
                // fall through / 继续尝试其它格式
            }
        }
        // 美式 MM/dd/yyyy, 联盟平台最常见; 月份>12 时自动按 dd/MM 兜底
        // US style month first (most affiliate feeds); falls back to day-first when month > 12
        java.util.regex.Matcher matcher = US_SLASH_DATE.matcher(value);
        if (matcher.find()) {
            try {
                return LocalDate.of(Integer.parseInt(matcher.group(3)),
                        Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
            } catch (java.time.DateTimeException e) {
                try {
                    return LocalDate.of(Integer.parseInt(matcher.group(3)),
                            Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(1)));
                } catch (java.time.DateTimeException e2) {
                    // fall through / 继续尝试其它格式
                }
            }
        }
        // Nov 17, 2026 风格 / "MMM d, yyyy" style
        try {
            return LocalDate.parse(value.length() >= 12 ? value.substring(0, 12).trim() : value, MMM_D_YYYY);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private Double usd(String currency, BigDecimal amount, Map<String, Optional<BigDecimal>> rateCache) {
        if (amount == null) {
            return null;
        }
        String code = StringUtils.hasText(currency) ? currency.trim().toUpperCase(Locale.ROOT) : "USD";
        Optional<BigDecimal> rate = rateCache.computeIfAbsent(code,
                c -> Optional.ofNullable(attributionService.toUsd(c, BigDecimal.ONE)));
        return rate.map(r -> amount.multiply(r).doubleValue()).orElse(null);
    }

    static final String LAUNCH_GOOGLE_ADS = "GOOGLE_ADS";
    static final String LAUNCH_DAILY_STATS = "DAILY_STATS";
    static final String LAUNCH_FIRST_REPORT = "FIRST_REPORT";
    static final String LAUNCH_TASK_CREATED = "TASK_CREATED";

    // 上架日及其来源 / launch date and where it came from
    record Launch(LocalDate date, String source) {
    }

    // 上架日 = Google Ads 里首次产生花费的日期, 任务创建日只在没有任何 Google Ads 数据时兜底. 优先级:
    // 1) 脚本回看 180 天查到的首次花费日; 2) 每日数据的首个花费日(不在首次上报的 7 天回看窗口内才可信);
    // 3) 每日首花费日与台账首次上报日(脚本第一次看到该系列)取较早者; 4) 任务创建日
    // Launch = first day with spend in Google Ads; task creation only when there is no Google Ads data at all:
    // 1) script first spend (180-day lookback); 2) first spend in the daily stats, trusted outside the owner's
    // first 7-day lookback window; 3) earlier of that and the first ledger report; 4) task creation
    static Launch launch(LocalDate scriptFirstSpend, LocalDate firstSpendDate, LocalDate ownerFirstStatDate,
                         List<AdsNormalInfo> tasks, List<AdsCampaignCost> ledgerRows) {
        if (scriptFirstSpend != null) {
            return firstSpendDate != null && firstSpendDate.isBefore(scriptFirstSpend)
                    ? new Launch(firstSpendDate, LAUNCH_DAILY_STATS) : new Launch(scriptFirstSpend, LAUNCH_GOOGLE_ADS);
        }
        if (firstSpendDate != null && ownerFirstStatDate != null
                && !firstSpendDate.isBefore(ownerFirstStatDate.plusDays(REVIEW_DAYS))) {
            return new Launch(firstSpendDate, LAUNCH_DAILY_STATS);
        }
        LocalDate firstReport = null;
        if (ledgerRows != null) {
            for (AdsCampaignCost row : ledgerRows) {
                firstReport = earlier(firstReport, row.getCreateDate());
            }
        }
        if (firstReport != null && (firstSpendDate == null || firstReport.isBefore(firstSpendDate))) {
            return new Launch(firstReport, LAUNCH_FIRST_REPORT);
        }
        if (firstSpendDate != null) {
            return new Launch(firstSpendDate, LAUNCH_DAILY_STATS);
        }
        LocalDate created = null;
        for (AdsNormalInfo task : tasks) {
            created = earlier(created, task.getCreateDate());
        }
        return created == null ? null : new Launch(created, LAUNCH_TASK_CREATED);
    }

    // 上架当天算第 1 天 / the launch day is day 1
    static Integer daysRunning(Launch launch, LocalDate today) {
        if (launch == null) {
            return null;
        }
        return (int) Math.max(1, java.time.temporal.ChronoUnit.DAYS.between(launch.date(), today) + 1);
    }

    private static LocalDate earlier(LocalDate current, LocalDateTime candidate) {
        if (candidate == null) {
            return current;
        }
        LocalDate date = candidate.toLocalDate();
        return current == null || date.isBefore(current) ? date : current;
    }

    // 同名 campaign 全部台账行折 USD 求和, 任一行缺汇率返回空 / sum ledger rows in USD, null when any rate is missing
    private Double ledgerCostUsd(List<AdsCampaignCost> rows, Map<String, Optional<BigDecimal>> rateCache) {
        double total = 0;
        for (AdsCampaignCost row : rows) {
            Double usd = usd(row.getCostCurrency(), row.getLifetimeCost(), rateCache);
            if (usd == null) {
                return null;
            }
            total += usd;
        }
        return total;
    }

    // ---------- markdown ----------

    @SuppressWarnings("unchecked")
    private String reviewMarkdown(LocalDate today, String owner, Map<String, Long> summary, List<Map<String, Object>> rows) {
        StringBuilder md = new StringBuilder();
        md.append("# Daily ads review ").append(today).append(owner == null ? " (all owners)" : " (owner " + owner + ")").append('\n');
        md.append("Summary: ");
        summary.forEach((decision, count) -> {
            if (count > 0) {
                md.append(decision).append(' ').append(count).append("  ");
            }
        });
        md.append("\n\nRules: no approved or pending order after the stop line (3x net commission per order, or more than $"
                + (int) AdsReviewRules.ZERO_ORDER_STOP_SPEND + " spend / more than "
                + AdsReviewRules.ZERO_ORDER_STOP_CLICKS + " clicks without commission info) on spend outside the "
                + "postback lag = STOP regardless of days; commission counts approved + pending x approval rate; stop line = 3x net commission "
                + "per order with 0 orders; ROAS < 0.3 after the stop line = STOP (WATCH before day 7 when there are orders); "
                + "0.3-1 = OPTIMIZE (converts but costs too much: lower CPC, fix keywords); >= 1 = CONTINUE; >= 1.3 with 5+ orders = SCALE; day 7 + lag with no order in the "
                + "last 7 days = STOP (needs $" + (int) AdsReviewRules.NO_PLAN_STOP_SPEND + " judged spend without "
                + "commission info). Stop checks use judged spend: spend of the last " + AdsReviewRules.DEFAULT_REPORT_LAG_DAYS
                + " days (plan can override) is excluded while orders come in, and polluted traffic (>= 30% non-search "
                + "clicks or >= 40% non-buying term spend) is reduced to its clean share and marked OPTIMIZE. "
                + "Money in USD.\n\n");
        md.append("| Campaign | Country | Decision | Spend | Spend 7d | Clicks | CPC | Break-even CPC | Orders a/p/r | Eff. commission | ROAS | ROAS 7d |\n");
        md.append("|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (Map<String, Object> row : rows) {
            Map<String, Object> m = (Map<String, Object>) row.get("metrics");
            md.append("| ").append(row.get("campaignName")).append(" | ").append(row.get("country"))
                    .append(" | ").append(row.get("decision"))
                    .append(" | ").append(cell(m.get("lifetimeCostUsd"))).append(" | ").append(cell(m.get("cost7dUsd")))
                    .append(" | ").append(cell(m.get("lifetimeClicks"))).append(" | ").append(cell(m.get("cpc")))
                    .append(" | ").append(cell(m.get("breakEvenCpc")))
                    .append(" | ").append(m.get("approved")).append('/').append(m.get("pending")).append('/').append(m.get("rejected"))
                    .append(" | ").append(cell(m.get("effectiveCommission"))).append(" | ").append(cell(m.get("roas")))
                    .append(" | ").append(cell(m.get("roas7d"))).append(" |\n");
        }
        for (Map<String, Object> row : rows) {
            if (AdsReviewRules.PAUSED.equals(row.get("decision"))) {
                continue;
            }
            Object taskIds = row.get("taskIds");
            md.append("\n## ").append(row.get("campaignName")).append(" (task ")
                    .append(taskIds == null ? row.get("normalAdsId") : taskIds)
                    .append(") - ").append(row.get("decision")).append('\n');
            ((List<String>) row.get("reasons")).forEach(reason -> md.append("- Why: ").append(reason).append('\n'));
            ((List<String>) row.get("actions")).forEach(action -> md.append("- Do: ").append(action).append('\n'));
            Map<String, Object> m = (Map<String, Object>) row.get("metrics");
            md.append("- Last 7d: impressions ").append(m.get("impressions7d")).append(", clicks ").append(m.get("clicks7d"))
                    .append(", orders ").append(m.get("orders7d")).append(", networks ").append(m.get("networkClicks7d")).append('\n');
            Map<String, Object> settings = (Map<String, Object>) row.get("settings");
            if (settings != null) {
                md.append("- Settings: ").append(settings).append('\n');
            }
            List<Map<String, Object>> candidates = (List<Map<String, Object>>) row.get("negativeCandidates");
            if (!candidates.isEmpty()) {
                md.append("- Negative keyword candidates:\n");
                candidates.forEach(item -> md.append("  - `").append(item.get("term")).append("` clicks ")
                        .append(item.get("clicks")).append(", cost ").append(item.get("cost"))
                        .append(" (").append(item.get("reason")).append(")\n"));
            }
        }
        return md.toString();
    }

    // ---------- helpers ----------

    private static String ownerKey(String owner, String campaign) {
        return (owner == null ? "" : owner) + "\u0000" + (campaign == null ? "" : campaign.trim().toLowerCase(Locale.ROOT));
    }

    private static long value(Long value) {
        return value == null ? 0L : value;
    }

    private static Double toDouble(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }

    private static String cell(Object value) {
        if (value == null) {
            return "-";
        }
        if (value instanceof Double number) {
            return String.format(Locale.ROOT, "%.2f", number);
        }
        return String.valueOf(value);
    }

    private static String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private static String upper(String value) {
        return StringUtils.hasText(value) ? value.trim().toUpperCase(Locale.ROOT) : null;
    }
}
