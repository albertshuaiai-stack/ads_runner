package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsCampaignCost;
import com.admire.cars.runner.entity.AdsNormalInfo;
import com.admire.cars.runner.entity.AdsNormalPostBack;
import com.admire.cars.runner.entity.AdsSyncConfig;
import com.admire.cars.runner.repository.AdsCampaignCostRepository;
import com.admire.cars.runner.repository.AdsNormalInfoRepository;
import com.admire.cars.runner.repository.AdsNormalPostBackRepository;
import com.admire.cars.runner.service.BonusRiskSettings.Policy;
import com.admire.cars.runner.service.BonusRiskStore.Hold;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.admire.cars.runner.service.BonusRiskStore.PLATFORM;
import static java.math.BigDecimal.ZERO;

@Service
@RequiredArgsConstructor
public class BonusRiskService {
    public record Spend(String id, String name, String currency, BigDecimal today, BigDecimal lifetime,
                        BigDecimal budget, boolean budgetMissing) {
        public Spend(String id, String name, String currency, BigDecimal today, BigDecimal lifetime, BigDecimal budget) {
            this(id, name, currency, today, lifetime, budget, false);
        }
        public Spend(String id, String name, String currency, BigDecimal today, BigDecimal lifetime) {
            this(id, name, currency, today, lifetime, null);
        }
    }
    public record Snapshot(boolean apply, String zone, LocalDate day, List<Spend> spend) {}
    public record Pause(String campaignName, String offerId, String state, String reason) {}
    public record Budget(String campaignName, String id, String offerId, String currency, BigDecimal target,
                         BigDecimal capUsd, BigDecimal roas, BigDecimal remainingPendingUsd,
                         BigDecimal pendingPaceUsd, Integer paceDays, boolean platformLimited,
                         String limitingRule, BigDecimal spentTodayUsd, BigDecimal remainingTodayUsd,
                         BigDecimal plannedBudgetUsd, BigDecimal lifetimeCostUsd) {}
    record Evaluation(boolean enabled, List<Pause> pauses, Map<String, Hold> holds, List<Budget> budgets) {}

    private final BonusRiskConfig settings;
    private final BonusRiskStore store;
    private final AdsNormalInfoRepository tasks;
    private final AdsNormalPostBackRepository orders;
    private final AdsCampaignCostRepository ledger;
    private final PostBackAttributionService attribution;
    private final AdsAdvisorService advisor;

    public BonusRiskConfig.Config getConfig(String adsOwner, Long userId) {
        return settings.read(attribution.resolveOwnerForWrite(adsOwner, userId));
    }

    public BonusRiskConfig.Config saveConfig(String adsOwner, Long userId, BonusRiskConfig.Config config) {
        return settings.save(attribution.resolveOwnerForWrite(adsOwner, userId), userId, config);
    }

    static String key(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    // One fetch for the entire MCC, before any changes. A preview only simulates monetary holds.
    Evaluation evaluate(String owner, Set<String> wanted, List<AdsSyncConfig> configs, Snapshot snapshot) {
        Policy policy = settings.forOwner(owner);
        if (!policy.isEnabled()) return new Evaluation(false, List.of(), Map.of(), List.of());
        policy.validateLimits();
        if (policy.getCapitalPlan() != null && snapshot == null) {
            throw new IllegalArgumentException("Unified limits require a complete MCC spend snapshot");
        }
        boolean apply = snapshot != null && snapshot.apply();
        if (apply) store.serialize(owner);
        Map<String, Hold> active = store.holds(owner, apply, policy);
        Map<String, String> campaigns = new LinkedHashMap<>();
        Set<String> otherNetworks = new HashSet<>();
        Map<Long, String> byTask = new HashMap<>();
        for (AdsNormalInfo task : tasks.findByAdsOwnerOrderByIdDesc(owner)) {
            String name = key(task.getCampainName());
            if (!"BonusArrive".equalsIgnoreCase(task.getPlatformName())) {
                otherNetworks.add(name);
                continue;
            }
            String offer = PostBackAttributionService.offerIdOf(task.getAffiliteUrl());
            if (StringUtils.hasText(offer)) {
                byTask.put(task.getId(), offer);
                campaigns.putIfAbsent(name, offer);
            }
        }
        // Config-only rows do not declare a network. Never apply a platform hold to an unrelated offer.
        Set<String> bonusOffers = new HashSet<>(byTask.values());
        bonusOffers.addAll(active.keySet());
        for (AdsSyncConfig config : configs) {
            String name = key(config.getCampaignName());
            if (!otherNetworks.contains(name) && bonusOffers.contains(config.getOfferId())) {
                campaigns.putIfAbsent(name, config.getOfferId());
            }
        }
        otherNetworks.forEach(campaigns::remove);
        Map<String, BonusPendingWindow> pending = new HashMap<>();
        var platform = new BonusPendingWindow();
        LocalDate today = LocalDate.now(policy.getZone());
        Map<String, BigDecimal> commissions = new HashMap<>();
        Map<String, String> breaches = new LinkedHashMap<>();
        for (AdsNormalPostBack order : orders.findByAdsOwner(owner)) {
            if (!"BonusArrive".equalsIgnoreCase(order.getAffiliateSite())) continue;
            String status = AdsAdvisorService.statusBucket(order.getStatus());
            if ("REJECTED".equals(status)) continue;
            String offer = StringUtils.hasText(order.getAdvertiserShopId())
                    ? order.getAdvertiserShopId() : byTask.get(order.getNormalAdsId());
            if (order.getUserCommissionAmount() != null) {
                BigDecimal amount = order.getUserCommissionAmount().max(ZERO);
                commissions.merge(offer, amount, BigDecimal::add);
                if ("PENDING".equals(status)) {
                    LocalDate ordered = AdsAdvisorService.orderDate(order.getOrderTime(), policy.getZone());
                    platform.add(amount, ordered, today);
                    if (offer != null) {
                        pending.computeIfAbsent(offer, id -> new BonusPendingWindow()).add(amount, ordered, today);
                    }
                }
            }
        }
        pending.forEach((offer, window) -> check(breaches, offer, window.outstanding(), policy.getOfferPendingUsd(), "pending"));
        check(breaches, PLATFORM, platform.outstanding(), policy.getPlatformPendingUsd(), "pending");
        Map<String, String> stops = policy.getCapitalPlan() == null ? Map.of() : advisor.campaignStops(owner);
        List<Budget> budgets = new ArrayList<>();
        if (snapshot != null) {
            Set<String> reported = new HashSet<>();
            if (snapshot.spend() != null) {
                for (Spend row : snapshot.spend()) {
                    if (row == null || !reported.add(key(row.name()))) {
                        throw new IllegalArgumentException("Missing or ambiguous campaign spend");
                    }
                }
            }
            if (!reported.containsAll(wanted)) throw new IllegalArgumentException("Incomplete spend snapshot");
            budgets = checkSpend(owner, policy, snapshot, campaigns, byTask, pending, commissions, breaches,
                    platform.pace(policy.getPlatformPendingUsd()), active, stops);
        }
        long now = System.currentTimeMillis();
        for (var entry : breaches.entrySet()) {
            String scope = entry.getKey();
            Hold old = active.get(scope);
            if (old != null && old.locked()) continue;
            Hold next = new Hold(scope, "PAUSED", entry.getValue(), now);
            if (apply && (old == null || !"PAUSED".equals(old.state()) || !old.reason().equals(next.reason()))) {
                store.save(owner, next);
            }
            active.put(scope, next);
        }
        if (apply) {
            // Review is one-shot. An intervening rejection or limit breach cancels the release.
            Set<String> present = new HashSet<>();
            wanted.forEach(name -> {
                if (campaigns.containsKey(name)) present.add(campaigns.get(name));
            });
            for (Hold hold : List.copyOf(active.values())) {
                if (!"REVIEWED".equals(hold.state())) continue;
                if (present.isEmpty() || (!PLATFORM.equals(hold.scope()) && !present.contains(hold.scope()))) continue;
                if (!PLATFORM.equals(hold.scope()) && breaches.containsKey(PLATFORM)) {
                    Hold blocked = new Hold(hold.scope(), "PAUSED", hold.reason(), now);
                    store.save(owner, blocked);
                    active.put(hold.scope(), blocked);
                } else {
                    store.save(owner, new Hold(hold.scope(), "CLEAR", "Manual review", now));
                    active.remove(hold.scope());
                }
            }
        }
        List<Pause> pauses = new ArrayList<>();
        campaigns.forEach((name, offer) -> {
            if (!wanted.contains(name)) return;
            Hold hold = active.getOrDefault(offer, active.get(PLATFORM));
            if (hold != null) {
                pauses.add(new Pause(name, offer, hold.state(), hold.scope() + ": " + hold.reason()));
            } else if (stops.containsKey(name)) {
                // A campaign STOP is not an offer-wide hold; its siblings retain their own budgets.
                pauses.add(new Pause(name, offer, "PAUSED", stops.get(name)));
            }
        });
        budgets.removeIf(b -> active.containsKey(PLATFORM) || active.containsKey(b.offerId()));
        return new Evaluation(true, pauses, active, budgets);
    }

    private List<Budget> checkSpend(String owner, Policy policy, Snapshot snapshot, Map<String, String> campaigns,
                            Map<Long, String> byTask, Map<String, BonusPendingWindow> pending,
                            Map<String, BigDecimal> commissions, Map<String, String> breaches,
                            BonusPendingWindow.Pace platformPace, Map<String, Hold> active, Map<String, String> stops) {
        if (snapshot.spend() == null || !policy.getZone().getId().equals(snapshot.zone())
                || !LocalDate.now(policy.getZone()).equals(snapshot.day())) {
            throw new IllegalArgumentException("Missing spend or inconsistent risk day/time zone");
        }
        Map<String, BigDecimal> daily = new HashMap<>();
        Map<String, BigDecimal> lifetime = new HashMap<>();
        Map<String, BigDecimal> offerCosts = new HashMap<>();
        Map<String, BigDecimal> offerBudgets = new HashMap<>();
        Map<String, BigDecimal> rates = new HashMap<>();
        Set<String> liveNames = new HashSet<>();
        for (Spend row : snapshot.spend()) {
            String offer = campaigns.get(key(row.name()));
            if (offer == null) continue;
            if (!StringUtils.hasText(row.id()) || row.today() == null || row.lifetime() == null
                    || row.today().signum() < 0 || row.lifetime().signum() < 0) {
                throw new IllegalArgumentException("Incomplete campaign spend");
            }
            daily.merge(offer, usd(row.today(), row.currency(), rates), BigDecimal::add);
            liveNames.add(key(row.name()));
            BigDecimal cost = usd(row.lifetime(), row.currency(), rates);
            if (lifetime.put("ID:" + row.id(), cost) != null) {
                throw new IllegalArgumentException("Duplicate campaign ID");
            }
            offerCosts.merge(offer, cost, BigDecimal::add);
            if (policy.getCapitalPlan() != null && row.budgetMissing()) {
                breaches.putIfAbsent(offer, "Active campaign budget unavailable");
            }
            if (row.budget() != null && !stops.containsKey(key(row.name()))) {
                if (row.budget().signum() <= 0) throw new IllegalArgumentException("Invalid campaign budget");
                offerBudgets.merge(offer, usd(row.budget(), row.currency(), rates), BigDecimal::add);
            }
        }
        check(breaches, PLATFORM, total(daily), policy.getPlatformDailyUsd(), "daily spend");
        // Previously removed campaigns still cost money. A live campaign replaces, not adds to, its ledger entry.
        for (AdsCampaignCost cost : ledger.findByAdsOwner(owner)) {
            String name = key(cost.getCampaignName());
            String offer = byTask.getOrDefault(cost.getNormalAdsId(), campaigns.get(name));
            if (offer == null) continue;
            if (liveNames.contains(name) && cost.getCampaignId() == null
                    && cost.getCampaignKey().equals("NAME:" + cost.getCampaignName())) continue;
            if (!lifetime.containsKey(cost.getCampaignKey())) {
                BigDecimal archived = usd(cost.getLifetimeCost(), cost.getCostCurrency(), rates);
                lifetime.put(cost.getCampaignKey(), archived);
                offerCosts.merge(offer, archived, BigDecimal::add);
            }
        }
        BigDecimal advance = total(lifetime).subtract(policy.getOpeningCostUsd()).subtract(policy.getSettledUsd());
        check(breaches, PLATFORM, advance, policy.getAdvanceUsd(), "unrecovered spend");
        Map<String, BonusDailyBudget> caps = new HashMap<>();
        daily.forEach((offer, spent) -> {
            var limit = BonusDailyBudget.calculate(commissions.getOrDefault(offer, ZERO),
                    offerCosts.get(offer), pending.computeIfAbsent(offer, id -> new BonusPendingWindow()), policy);
            caps.put(offer, limit);
        });
        if (platformPace != null && !breaches.containsKey(PLATFORM)) {
            Map<String, BigDecimal> planned = new HashMap<>();
            BigDecimal projected = ZERO;
            for (var entry : offerBudgets.entrySet()) {
                String offer = entry.getKey();
                var limit = caps.get(offer);
                var hold = active.get(offer);
                if (limit.roas() == null || breaches.containsKey(offer)
                        || (hold != null && !"REVIEWED".equals(hold.state()))) continue;
                BigDecimal cost = entry.getValue().min(limit.cap());
                planned.put(offer, cost);
                projected = projected.add(cost.multiply(limit.roas()));
            }
            for (var entry : planned.entrySet()) {
                String offer = entry.getKey();
                caps.put(offer, caps.get(offer).share(platformPace, entry.getValue(), projected));
            }
        }
        if (policy.getCapitalPlan() != null) {
            policy.getCapitalPlan().constrain(policy, caps, offerCosts, daily, offerBudgets, advance, active, breaches);
        }
        daily.forEach((offer, spent) -> {
            var limit = caps.get(offer);
            check(breaches, offer, spent, limit.cap(), "daily spend (" + limit.reason() + ")");
        });
        List<Budget> result = new ArrayList<>();
        for (Spend row : snapshot.spend()) {
            String offer = campaigns.get(key(row.name()));
            if (offer == null || row.budget() == null || stops.containsKey(key(row.name()))) continue;
            var limit = caps.get(offer);
            var pace = limit.pace();
            var budget = offerBudgets.get(offer);
            var spent = daily.get(offer);
            result.add(new Budget(row.name(), row.id(), offer, row.currency(),
                    limit.target(row.budget(), budget), limit.cap(), limit.roas(), limit.remainingPending(),
                    pace == null ? null : pace.dailyUsd(), pace == null ? null : pace.days(), limit.platformLimited(),
                    limit.reason(), spent, limit.cap().subtract(spent).max(ZERO), limit.target(budget, budget),
                    offerCosts.get(offer)));
        }
        return result;
    }

    private BigDecimal usd(BigDecimal amount, String currency, Map<String, BigDecimal> rates) {
        if (amount == null || !StringUtils.hasText(currency)) throw new IllegalArgumentException("Missing cost/currency");
        BigDecimal rate = rates.computeIfAbsent(currency, code -> attribution.toUsd(code, BigDecimal.ONE));
        if (rate == null || rate.signum() <= 0) throw new IllegalArgumentException("Missing USD rate for " + currency);
        return amount.multiply(rate);
    }

    private static BigDecimal total(Map<String, BigDecimal> values) {
        return values.values().stream().reduce(ZERO, BigDecimal::add);
    }

    private static void check(Map<String, String> breaches, String scope, BigDecimal amount,
                              BigDecimal cap, String label) {
        if (cap != null && amount.compareTo(cap) >= 0) {
            breaches.putIfAbsent(scope, label + " reached USD " + cap.toPlainString());
        }
    }
}
