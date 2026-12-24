package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.*;
import com.admire.cars.runner.repository.*;
import com.admire.cars.runner.service.BonusRiskService.Snapshot;
import com.admire.cars.runner.service.BonusRiskService.Spend;
import com.fasterxml.jackson.databind.ObjectMapper;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static java.math.BigDecimal.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BonusRiskServiceTest {
    private static final String OWNER = "test-owner";
    private final BonusRiskSettings settings = new BonusRiskSettings();
    private final BonusRiskSettings.Policy policy = new BonusRiskSettings.Policy();
    private final AdsNormalPostBackRepository orders = mock(AdsNormalPostBackRepository.class);
    private final AdsNormalInfoRepository tasks = mock(AdsNormalInfoRepository.class);
    private final AdsCampaignCostRepository ledger = mock(AdsCampaignCostRepository.class);
    private final PostBackAttributionService fx = mock(PostBackAttributionService.class);
    private final Set<String> names = Set.of("one", "two", "other", "outside");
    private BonusRiskStore store;
    private BonusRiskService service;
    private BonusRiskConfig config;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setup() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var migration = new SpringLiquibase();
        migration.setDataSource(ds);
        migration.setChangeLog("classpath:db/changelog/db.changelog-091-bonus-risk.xml");
        migration.afterPropertiesSet();
        migration.setChangeLog("classpath:db/changelog/db.changelog-092-bonus-policy.xml");
        migration.afterPropertiesSet();
        policy.setEnabled(true);
        policy.setLockAfter(5);
        settings.getOwners().put(OWNER, policy);
        jdbc = new JdbcTemplate(ds);
        config = new BonusRiskConfig(jdbc, new ObjectMapper(), settings);
        store = new BonusRiskStore(jdbc, config);
        service = new BonusRiskService(config, store, tasks, orders, ledger, fx);
        when(fx.resolveOwnerForWrite(null, 7L)).thenReturn(OWNER);
        var outside = task("Outside", "5994");
        outside.setPlatformName("OtherNetwork");
        when(tasks.findByAdsOwnerOrderByIdDesc(OWNER)).thenReturn(List.of(
                task("One", "5994"), task("Two", "5994"), task("Other", "77"), outside));
        when(fx.toUsd("USD", ONE)).thenReturn(ONE);
        when(fx.toUsd("CNY", ONE)).thenReturn(new BigDecimal("0.14"));
    }

    private static AdsNormalInfo task(String name, String id) {
        var t = new AdsNormalInfo();
        t.setId((long) name.hashCode());
        t.setAdsOwner(OWNER);
        t.setPlatformName("BonusArrive");
        t.setCampainName(name);
        t.setAffiliteUrl("https://example.org/?ad=" + id);
        return t;
    }

    private static AdsNormalPostBack order(String id, String offer, String status, String amount) {
        var o = new AdsNormalPostBack();
        o.setAdsOwner(OWNER);
        o.setAffiliateSite("BonusArrive");
        o.setOrderNo(id);
        o.setAdvertiserShopId(offer);
        o.setStatus(status);
        o.setUserCommissionAmount(new BigDecimal(amount));
        return o;
    }

    private void reject(String id, long ms) {
        store.onUpdate(order(id, "5994", "Pending", "6.00"), order(id, "5994", "Rejected", "0"), ms);
    }

    private BonusRiskService.Evaluation run(boolean apply, Spend... spend) {
        List<Spend> rows = new ArrayList<>(List.of(spend));
        for (String name : names) {
            if (rows.stream().noneMatch(s -> name.equalsIgnoreCase(s.name()))) {
                rows.add(new Spend(name, name, "USD", ZERO, ZERO));
            }
        }
        return service.evaluate(OWNER, names, List.of(),
                new Snapshot(apply, "UTC", LocalDate.now(ZoneOffset.UTC), rows));
    }

    @Test
    void noOrdersMeansTenUsdPerOfferNotPerCampaignAndNoIncrease() {
        var one = new Spend("1", "One", "CNY", ONE, TEN, valueOf(100));
        var two = new Spend("2", "Two", "USD", ONE, TEN, valueOf(6));
        var other = new Spend("3", "Other", "USD", ZERO, ZERO, valueOf(4));
        var result = run(false, one, two, other);
        assertEquals(3, result.budgets().size());
        assertEquals(0, valueOf(40).compareTo(result.budgets().get(0).target())); // 20 USD > 10, lowered to 8 USD
        assertEquals(0, new BigDecimal("2.4").compareTo(result.budgets().get(1).target()));
        assertEquals(valueOf(4), result.budgets().get(2).target());
        assertEquals(TEN, result.budgets().get(0).capUsd());
        assertNull(result.budgets().get(0).roas());
        assertTrue(run(false, new Spend("1", "One", "USD", TEN, TEN, valueOf(20))).budgets().isEmpty());
    }

    @Test
    void postOrderBudgetUsesGrossRoasPendingRoomAndRemovedCampaignCost() {
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of(order("1", "5994", "Pending", "30"),
                order("2", "5994", "Approved", "10"), order("3", "5994", "Rejected", "400")));
        var archived = new AdsCampaignCost();
        archived.setCampaignKey("ID:old");
        archived.setCampaignName("One");
        archived.setLifetimeCost(TEN);
        archived.setCostCurrency("USD");
        when(ledger.findByAdsOwner(OWNER)).thenReturn(List.of(archived));
        var row = new Spend("1", "One", "USD", ZERO, TEN, valueOf(100));
        assertEquals(0, TEN.compareTo(run(false, row).budgets().get(0).capUsd()));
        policy.setOfferPendingUsd(valueOf(100));
        var limit = run(false, row).budgets().get(0);
        assertEquals(0, valueOf(2).compareTo(limit.roas()));
        assertEquals(45, limit.paceDays());
        assertEquals(new BigDecimal("0.77"), limit.capUsd()); // 70 / 45 / 2, no known release dates
        assertEquals(0, new BigDecimal("0.616").compareTo(limit.target())); // 80% of the ceiling
        policy.setOfferPendingUsd(valueOf(35));
        assertEquals(0, new BigDecimal("0.04").compareTo(run(false, row).budgets().get(0).target()));
        policy.setOfferPendingUsd(valueOf(30));
        assertTrue(run(false, row).budgets().isEmpty());
        assertEquals(2, run(false, row).pauses().size());
    }

    @Test
    void nextDecisionSetsACeilingNotATargetAndOverdueOrdersStillOccupyRoom() {
        policy.setOfferPendingUsd(valueOf(1000));
        var row = new Spend("1", "One", "USD", ZERO, valueOf(300), valueOf(100));
        var pending = order("a", "5994", "Pending", "700");
        var approved = order("b", "5994", "Approved", "200");
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of(pending, approved));
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        pending.setOrderTime(today.minusDays(1).toString());
        var fresh = run(false, row).budgets().get(0);
        assertEquals(44, fresh.paceDays());
        assertEquals(new BigDecimal("2.27"), fresh.capUsd()); // 300 / 44 / 3
        pending.setOrderTime(today.minusDays(40).toString());
        var mature = run(false, row).budgets().get(0);
        assertEquals(5, mature.paceDays());
        assertEquals(new BigDecimal("60.000000"), mature.pendingPaceUsd());
        assertEquals(new BigDecimal("20.00"), mature.capUsd()); // 300 / 5 / 3
        assertEquals(valueOf(300), mature.remainingPendingUsd());
        for (int current : List.of(12, 20, 25)) {
            var budget = run(false, new Spend("1", "One", "USD", ZERO, valueOf(300), valueOf(current)))
                    .budgets().get(0);
            assertEquals(new BigDecimal("20.00"), budget.capUsd());
            assertEquals(0, valueOf(current > 20 ? 16 : current).compareTo(budget.target()));
        }
        // After the cut to $16, a ceiling of $16 to $20 leaves it alone; only a fall below $16 edits it again.
        for (int days : List.of(5, 6)) {
            pending.setOrderTime(today.minusDays(45 - days).toString());
            var budget = run(false, new Spend("1", "One", "USD", ZERO, valueOf(300), valueOf(16))).budgets().get(0);
            assertEquals(days == 5 ? new BigDecimal("20.00") : new BigDecimal("16.66"), budget.capUsd());
            assertEquals(0, valueOf(16).compareTo(budget.target()));
        }
        pending.setOrderTime(today.minusDays(38).toString());
        var tighter = run(false, new Spend("1", "One", "USD", ZERO, valueOf(300), valueOf(16))).budgets().get(0);
        assertEquals(new BigDecimal("14.28"), tighter.capUsd()); // 300 / 3 / 7
        assertEquals(0, new BigDecimal("11.424").compareTo(tighter.target()));
        for (String date : List.of(today.minusDays(45).toString(), today.minusDays(46).toString(),
                today.plusDays(1).toString(), "invalid")) {
            pending.setOrderTime(date);
            assertEquals(new BigDecimal("2.22"), run(false, row).budgets().get(0).capUsd());
        }
        pending.setOrderTime(today.minusDays(40).toString());
        policy.setAdvanceUsd(valueOf(300));
        assertEquals(3, run(false, row).pauses().size()); // predicted release never offsets the cash limit
    }

    @Test
    void staggeredOrdersUseNearestPositiveDecisionAndSpendAtTheCapPauses() {
        policy.setOfferPendingUsd(valueOf(1000));
        var first = order("1", "5994", "Pending", "50");
        var second = order("2", "5994", "Pending", "850");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        first.setOrderTime(today.minusDays(40).toString());
        second.setOrderTime(today.minusDays(5).toString());
        var zero = order("3", "5994", "Pending", "0");
        zero.setOrderTime(today.minusDays(44).toString());
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of(second, zero, first));
        var budget = run(false, new Spend("1", "One", "USD", ZERO, valueOf(300), TEN)).budgets().get(0);
        assertEquals(5, budget.paceDays());
        assertEquals(new BigDecimal("20.000000"), budget.pendingPaceUsd());
        assertEquals(new BigDecimal("6.66"), budget.capUsd()); // 100 / 5 / 3, without pre-crediting the $50
        assertEquals(2, run(false, new Spend("1", "One", "USD", budget.capUsd(), valueOf(300), TEN)).pauses().size());
        assertTrue(store.holds(OWNER, false).isEmpty());
        first.setOrderTime(today.minusDays(45).toString());
        var next = run(false, new Spend("1", "One", "USD", ZERO, valueOf(300), TEN)).budgets().get(0);
        assertEquals(40, next.paceDays());
        assertEquals(new BigDecimal("0.83"), next.capUsd()); // overdue $50 is still pending
    }

    @Test
    void platformForecastIsSharedOnceAndUnmappedPendingStillOccupiesRoom() {
        policy.setPlatformPendingUsd(valueOf(1000));
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of(
                order("a", "5994", "Approved", "20"), order("b", "77", "Approved", "10"),
                order("c", null, "Pending", "550")));
        var result = run(false, new Spend("1", "One", "USD", ZERO, TEN, TEN),
                new Spend("2", "Other", "USD", ZERO, TEN, TEN));
        assertEquals(2, result.budgets().size());
        for (var budget : result.budgets()) {
            assertTrue(budget.platformLimited());
            assertEquals(new BigDecimal("3.33"), budget.capUsd()); // total new pending = 3.33 * (2 + 1) <= 450 / 45
        }
    }

    @Test
    void lockPercentageCountsDistinctRejectionsAndRemainingPendingBeforeCallbackWrite() {
        jdbc.execute("CREATE TABLE ADS_NORMAL_INFO (ID BIGINT, ADS_OWNER VARCHAR, PLATFORM_NAME VARCHAR, AFFILITE_URL VARCHAR)");
        jdbc.execute("""
                CREATE TABLE ADS_NORMAL_POST_BACK (ORDER_NO VARCHAR, ADVERTISER_SHOP_ID VARCHAR,
                NORMAL_ADS_ID BIGINT, ADS_OWNER VARCHAR, AFFILIATE_SITE VARCHAR, STATUS VARCHAR)
                """);
        jdbc.update("INSERT INTO ADS_NORMAL_INFO VALUES (1,?,'BonusArrive','https://example.org/?ad=5994')", OWNER);
        for (int i = 1; i <= 5; i++) {
            jdbc.update("INSERT INTO ADS_NORMAL_POST_BACK VALUES (?,?,1,?,'BonusArrive','Pending')",
                    String.valueOf(i), i == 5 ? null : "5994", OWNER);
        }
        jdbc.update("INSERT INTO ADS_NORMAL_POST_BACK VALUES ('6','77',1,?,'BonusArrive','Pending')", OWNER);
        jdbc.update("INSERT INTO ADS_NORMAL_POST_BACK VALUES ('7','5994',1,?,'BonusArrive','Approved')", OWNER);
        policy.setLockPercent(valueOf(40));
        policy.setLockAfter(2);
        config.save(OWNER, 7L, config.read(OWNER));
        reject("1", 10);
        reject("1", 11);
        assertEquals("PAUSED", store.holds(OWNER, false).get("5994").state());
        reject("2", 12);
        var hold = store.holds(OWNER, false).get("5994");
        assertTrue(hold.locked());
        assertTrue(hold.reason().contains("2/5"));
        assertThrows(IllegalArgumentException.class, () -> policy.setLockPercent(ZERO));
        assertThrows(IllegalArgumentException.class, () -> policy.setLockPercent(new BigDecimal("100.01")));
    }

    @Test
    void configOverridesDefaultsForOneOwnerAndIsUsedByScriptAndCallbacks() {
        var initial = service.getConfig(null, 7L);
        assertEquals(0L, initial.revision());
        assertEquals(valueOf(5), initial.rules().lockAfter());
        var edit = new BonusRiskSettings.Policy();
        edit.setPlatformDailyUsd(new BigDecimal("12.50"));
        edit.setLockAfter(2);
        var draft = new BonusRiskConfig.Config(OWNER, 0L, BonusRiskConfig.Rules.from(edit));
        service.saveConfig(null, 7L, draft);
        assertFalse(run(true).enabled());
        assertThrows(IllegalArgumentException.class, () -> service.saveConfig(null, 7L, draft));
        assertEquals(0L, config.read("another").revision());
        assertThrows(IllegalArgumentException.class, () -> service.saveConfig(null, 7L, config.read("another")));
        edit.setEnabled(true);
        var update = new BonusRiskConfig.Config(OWNER, 1L, BonusRiskConfig.Rules.from(edit));
        assertEquals(service.saveConfig(null, 7L, update), service.getConfig(null, 7L));
        assertThrows(IllegalArgumentException.class, () -> service.saveConfig(null, 7L, update));
        assertEquals(3, run(false, new Spend("1", "One", "USD", new BigDecimal("12.50"), valueOf(20))).pauses().size());
        reject("a", 1);
        reject("b", 2);
        assertTrue(store.holds(OWNER, false).get("5994").locked());
        assertThrows(IllegalArgumentException.class, () -> store.checkLaunch(task("new", "5994")));
    }

    @Test
    void invalidEditsDoNotReplaceSavedLimitsOrClearHolds() {
        var original = service.getConfig(null, 7L);
        service.saveConfig(null, 7L, original);
        reject("a", 1);
        policy.setOfferDailyUsd(ZERO);
        assertThrows(IllegalArgumentException.class, () -> config.save(OWNER, 7L,
                new BonusRiskConfig.Config(OWNER, 1L, BonusRiskConfig.Rules.from(policy))));
        policy.setOfferDailyUsd(TEN);
        policy.setBlockedOffers(Set.of("*"));
        assertThrows(IllegalArgumentException.class, () -> config.save(OWNER, 7L,
                new BonusRiskConfig.Config(OWNER, 1L, BonusRiskConfig.Rules.from(policy))));
        assertEquals(original.rules(), config.read(OWNER).rules());
        config.save(OWNER, 7L, config.read(OWNER));
        assertEquals("PAUSED", store.holds(OWNER, false).get("5994").state());
    }

    @Test
    void explicitPolicyExclusionAndIncompleteSpendCannotBeClearedByReview() {
        policy.setBlockedOffers(Set.of("5994"));
        assertEquals("LOCKED", run(true).holds().get("5994").state());
        assertThrows(IllegalArgumentException.class, () -> store.review(OWNER, "5994", 0));
        policy.setOfferDailyUsd(TEN);
        assertThrows(IllegalArgumentException.class, () -> service.evaluate(OWNER, names, List.of(),
                new Snapshot(true, "UTC", LocalDate.now(ZoneOffset.UTC), List.of())));
        policy.setEnabled(false);
        assertFalse(run(true).enabled());
        assertTrue(run(true).pauses().isEmpty());
    }

    @Test
    void pendingAcrossCampaignsAndAcrossPlatformPreviewDoesNotCommit() {
        policy.setOfferPendingUsd(TEN);
        policy.setPlatformPendingUsd(valueOf(15));
        var a = order("1", "5994", "Pending", "4");
        var b = order("2", "5994", "Pending", "6");
        var c = order("3", "77", "Pending", "5");
        var foreign = order("4", "77", "Pending", "900");
        foreign.setAffiliateSite("OtherNetwork");
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of(a, b, foreign));
        assertEquals(2, run(false).pauses().size());
        assertTrue(store.holds(OWNER, false).isEmpty());
        policy.setOfferPendingUsd(valueOf(12));
        assertTrue(run(true).pauses().isEmpty());
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of(a, b, c));
        assertEquals(3, run(true).pauses().size());
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of());
        assertEquals(3, run(true).pauses().size());
        assertTrue(store.holds("other-owner", false).isEmpty());
    }

    @Test
    void firstRejectionReviewRetryRollingCountAndPermanentLock() {
        reject("1", 10);
        var hold = store.holds(OWNER, false).get("5994");
        assertEquals("PAUSED", hold.state());
        assertEquals(2, run(false).pauses().size());
        assertThrows(IllegalArgumentException.class, () -> store.review(OWNER, "5994", 9));
        store.review(OWNER, "5994", hold.changedMs());
        assertEquals(2, run(false).pauses().size());
        assertTrue(run(true).pauses().isEmpty());
        reject("1", 11);
        assertTrue(run(true).pauses().isEmpty());
        for (int i = 2; i <= 4; i++) reject("order" + i, 10 + i);
        assertEquals("PAUSED", store.holds(OWNER, false).get("5994").state());
        reject("5", 15);
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of(order("6", "5994", "Pending", "16.72")));
        policy.setOfferPendingUsd(TEN);
        assertEquals("LOCKED", run(true).holds().get("5994").state());
        policy.setOfferPendingUsd(valueOf(1000));
        reject("later", 100_000_000);
        assertThrows(IllegalArgumentException.class, () -> store.review(OWNER, "5994", 15));
        assertThrows(IllegalArgumentException.class, () -> store.checkLaunch(task("renamed", "5994")));
        assertDoesNotThrow(() -> store.checkLaunch(task("allowed", "77")));
        assertEquals("LOCKED", run(true).pauses().get(0).state());
    }

    @Test
    void firstRejectedSnapshotApprovalsAndOtherOffersDoNotTriggerOrInflateWindow() {
        policy.setLockAfter(2);
        var rejected = order("first", "5994", "Rejected", "0");
        var pending = order("first", "5994", "Pending", "5");
        store.onUpdate(rejected, rejected, 10);
        store.onUpdate(pending, order("first", "5994", "Approved", "5"), 10);
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of(rejected));
        assertTrue(run(true).pauses().isEmpty());
        reject("old", 100);
        store.onUpdate(order("other", "77", "Pending", "1"), order("other", "77", "Rejected", "0"), 86_400_099);
        reject("new", 86_400_100);
        assertFalse(store.holds(OWNER, false).get("5994").locked());
    }

    @Test
    void anyRejectionWordingFromPendingIsRecordedLikeTheBudgetBuckets() {
        store.onUpdate(order("d", "77", "pending", "3"), order("d", "77", "Declined", "0"), 10);
        assertEquals("PAUSED", store.holds(OWNER, false).get("77").state());
        store.onUpdate(order("e", "5994", "Pending", "3"), order("e", "5994", "Approved", "3"), 10);
        assertNull(store.holds(OWNER, false).get("5994"));
    }

    @Test
    void zeroOrdersDailySpendConvertedBeforeAggregationAndStickyOnReview() {
        var a = new Spend("1", "One", "CNY", valueOf(70), valueOf(100));
        var b = new Spend("2", "Two", "USD", new BigDecimal("0.20"), TEN);
        assertTrue(run(false, a).pauses().isEmpty());
        var result = run(true, a, b);
        assertEquals(2, result.pauses().size());
        store.review(OWNER, "5994", result.holds().get("5994").changedMs());
        assertEquals("PAUSED", run(true, a, b).holds().get("5994").state());
        assertEquals(2, run(true).pauses().size());
        policy.setPlatformDailyUsd(TEN);
        assertEquals(3, run(false, a, b).pauses().size());
    }

    @Test
    void cumulativeExposureUsesOnlyActualReceiptsAndCountsEachCampaignOnce() {
        policy.setAdvanceUsd(valueOf(50));
        policy.setOpeningCostUsd(valueOf(40));
        policy.setSettledUsd(TEN);
        policy.setOfferDailyUsd(TEN);
        var archived = new AdsCampaignCost();
        archived.setCampaignName("One");
        archived.setCampaignKey("ID:old");
        archived.setCostCurrency("USD");
        archived.setLifetimeCost(valueOf(30));
        var same = new AdsCampaignCost();
        same.setCampaignName("One");
        same.setCampaignKey("ID:current");
        same.setLifetimeCost(valueOf(65));
        same.setCostCurrency("USD");
        when(ledger.findByAdsOwner(OWNER)).thenReturn(List.of(archived, same));
        when(orders.findByAdsOwner(OWNER)).thenReturn(List.of(order("x", "5994", "Approved", "999")));
        assertTrue(run(false, new Spend("current", "One", "USD", ONE, valueOf(69))).pauses().isEmpty());
        assertEquals(3, run(false, new Spend("current", "One", "USD", ONE, valueOf(70))).pauses().size());
        assertThrows(IllegalArgumentException.class, () -> run(true, new Spend("current", "One", "XXX", ONE, ONE)));
    }
}
