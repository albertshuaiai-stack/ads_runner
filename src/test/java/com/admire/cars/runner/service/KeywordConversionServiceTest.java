package com.admire.cars.runner.service;

import com.admire.cars.runner.config.ClickRedirectConfig;
import com.admire.cars.runner.entity.AdsClickHit;
import com.admire.cars.runner.entity.AdsNormalPostBack;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeywordConversionServiceTest {

    private static AdsClickHit hit(String clickId, String keyword) {
        AdsClickHit hit = new AdsClickHit();
        hit.setClickId(clickId);
        hit.setCampaignName("TaskrabbitUS");
        hit.setKeyword(keyword);
        hit.setMatchType("e");
        hit.setHitTime(LocalDateTime.now());
        return hit;
    }

    private static AdsNormalPostBack order(String clickId, String status, String commission) {
        AdsNormalPostBack order = new AdsNormalPostBack();
        order.setClickId(clickId);
        order.setStatus(status);
        order.setUserCommissionAmount(new BigDecimal(commission));
        return order;
    }

    @Test
    @SuppressWarnings("unchecked")
    void splitsSharedClickIdsEvenlyAndCountsExactMatches() {
        List<AdsClickHit> hits = List.of(hit("c1", "taskrabbit"), hit("c2", "taskrabbit"), hit("c2", "task rabbit"));
        List<AdsNormalPostBack> orders = List.of(order("c1", "pending", "6"), order("c2", "approved", "10"),
                order("c2", "rejected", "10"), order("other", "pending", "9"));

        Map<String, Object> result = KeywordConversionService.compute(hits, orders);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        Map<String, Object> exactKw = rows.stream().filter(r -> "taskrabbit".equals(r.get("keyword"))).findFirst().orElseThrow();
        Map<String, Object> spaced = rows.stream().filter(r -> "task rabbit".equals(r.get("keyword"))).findFirst().orElseThrow();

        assertEquals(2L, exactKw.get("hits"));
        assertEquals(1.5, (double) exactKw.get("orders"), 1e-9);
        assertEquals(1L, exactKw.get("exactOrders"));
        assertEquals(11.0, (double) exactKw.get("commission"), 1e-9);
        assertEquals(0.5, (double) spaced.get("orders"), 1e-9);

        Map<String, Object> summary = (Map<String, Object>) result.get("summary");
        assertEquals(2L, summary.get("matchedOrders"));
        assertEquals(1L, summary.get("exactOrders"));
        assertEquals(1L, summary.get("rejectedOrdersSkipped"));
    }

    @Test
    void redirectConfigMatchesListedCampaignsOnly() {
        ClickRedirectConfig none = new ClickRedirectConfig("https://track.example.com/", "");
        ClickRedirectConfig some = new ClickRedirectConfig("https://track.example.com", "TaskrabbitUS, EufyUS");
        ClickRedirectConfig all = new ClickRedirectConfig("https://track.example.com", "*");

        assertFalse(none.enabledFor("TaskrabbitUS"));
        assertTrue(some.enabledFor("taskrabbitus"));
        assertFalse(some.enabledFor("Greenlight"));
        assertTrue(all.enabledFor("Greenlight"));
        assertEquals("https://track.example.com/api/click?cid=abc&gclid={gclid}&kw={keyword}&mt={matchtype}"
                + "&net={network}&dev={device}&lp={lpurl}", none.wrap("abc"));
    }

    @Test
    void unreplacedMacrosAreStoredAsEmpty() {
        assertNull(AdsClickTrackService.macroValue("{gclid}", 255));
        assertNull(AdsClickTrackService.macroValue(" ", 255));
        assertEquals("abc", AdsClickTrackService.macroValue(" abc ", 255));
        assertEquals("ab", AdsClickTrackService.macroValue("abc", 2));
    }
}
