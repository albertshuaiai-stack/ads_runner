package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsNormalInfo;
import com.admire.cars.runner.entity.AdsNormalPostBack;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ApprovalStatsServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);

    private static AdsNormalInfo task(long id, String name) {
        AdsNormalInfo task = new AdsNormalInfo();
        task.setId(id);
        task.setCampainName(name);
        task.setPlatformName("BonusArrive");
        return task;
    }

    private static AdsNormalPostBack order(Long taskId, String status, String commission, LocalDate date) {
        AdsNormalPostBack order = new AdsNormalPostBack();
        order.setNormalAdsId(taskId);
        order.setStatus(status);
        order.setUserCommissionAmount(new BigDecimal(commission));
        order.setOrderTime(date == null ? null : date.toString());
        return order;
    }

    @Test
    @SuppressWarnings("unchecked")
    void usesObservedRateOnlyAfterEnoughDecidedOrders() {
        List<AdsNormalPostBack> orders = new ArrayList<>();
        // A: 4 approved + 1 rejected = 5 decided -> observed 80%
        for (int i = 0; i < 4; i++) {
            orders.add(order(1L, "approved", "10", TODAY.minusDays(100)));
        }
        orders.add(order(1L, "rejected", "10", TODAY.minusDays(100)));
        orders.add(order(1L, "pending", "20", TODAY.minusDays(10)));
        // B: only pending -> default 70%
        orders.add(order(2L, "pending", "10", TODAY.minusDays(80)));

        Map<String, Object> result = ApprovalStatsService.compute(orders, List.of(task(1, "Alpha"), task(2, "Beta")), TODAY);
        List<Map<String, Object>> offers = (List<Map<String, Object>>) result.get("offers");
        Map<String, Object> alpha = offers.stream().filter(r -> "Alpha".equals(r.get("campaignName"))).findFirst().orElseThrow();
        Map<String, Object> beta = offers.stream().filter(r -> "Beta".equals(r.get("campaignName"))).findFirst().orElseThrow();

        assertEquals("OBSERVED", alpha.get("rateSource"));
        assertEquals(0.8, (double) alpha.get("approvalRateUsed"), 1e-9);
        assertEquals(16.0, (double) alpha.get("expectedFromPending"), 1e-9);
        assertEquals("DEFAULT", beta.get("rateSource"));
        assertEquals(7.0, (double) beta.get("expectedFromPending"), 1e-9);

        Map<String, Object> cash = (Map<String, Object>) result.get("cashFlow");
        assertEquals(40.0, (double) cash.get("approvedCommission"), 1e-9);
        assertEquals(23.0, (double) cash.get("expectedFromPending"), 1e-9);
        Map<String, Object> forecast = (Map<String, Object>) cash.get("forecast");
        // Beta pending 80 days old: payout day 75 already passed -> overdue
        assertEquals(7.0, (double) forecast.get("overdue"), 1e-9);
        // Alpha pending 10 days old: payout in 65 days
        assertEquals(16.0, (double) forecast.get("next61to90"), 1e-9);
    }

    @Test
    @SuppressWarnings("unchecked")
    void agesPendingOrdersAndKeepsUnmatchedOrdersByShop() {
        AdsNormalPostBack unmatched = order(null, "pending", "5", null);
        unmatched.setAdvertiserShopName("Some Shop");
        Map<String, Object> result = ApprovalStatsService.compute(
                List.of(order(1L, "pending", "3", TODAY.minusDays(45)), unmatched), List.of(task(1, "Alpha")), TODAY);

        List<Map<String, Object>> aging = (List<Map<String, Object>>) result.get("pendingAging");
        assertEquals(1L, aging.get(1).get("orders"));
        assertEquals(1L, aging.get(4).get("orders"));
        List<Map<String, Object>> offers = (List<Map<String, Object>>) result.get("offers");
        assertEquals(2, offers.size());
        assertEquals(true, offers.stream().anyMatch(r -> "Some Shop (unmatched)".equals(r.get("campaignName"))));
    }
}
