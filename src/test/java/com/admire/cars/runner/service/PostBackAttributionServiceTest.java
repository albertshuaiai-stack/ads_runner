package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsCampaignCost;
import com.admire.cars.runner.entity.AdsClickTrack;
import com.admire.cars.runner.entity.AdsNormalInfo;
import com.admire.cars.runner.entity.AdsNormalPostBack;
import com.admire.cars.runner.entity.ExchangeRate;
import com.admire.cars.runner.repository.AdsCampaignCostRepository;
import com.admire.cars.runner.repository.AdsClickTrackRepository;
import com.admire.cars.runner.repository.AdsDailyStatRepository;
import com.admire.cars.runner.repository.AdsNormalInfoRepository;
import com.admire.cars.runner.repository.AdsNormalPostBackRepository;
import com.admire.cars.runner.repository.ExchangeRateRepository;
import com.admire.cars.runner.repository.ShiftLinkRepository;
import com.admire.cars.runner.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PostBackAttributionServiceTest {

    @Mock
    private AdsNormalPostBackRepository postBackRepository;
    @Mock
    private AdsClickTrackRepository clickTrackRepository;
    @Mock
    private AdsNormalInfoRepository adsNormalInfoRepository;
    @Mock
    private ShiftLinkRepository shiftLinkRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private ExchangeRateRepository exchangeRateRepository;
    @Mock
    private AdsDailyStatRepository adsDailyStatRepository;
    @Mock
    private AdsCampaignCostRepository campaignCostRepository;

    private PostBackAttributionService service;

    private static final String OWNER = "13800000000";
    private static final String ORDER_NO = "order-1";
    private static final String CLICK_ID = "11111111-2222-3333-4444-555555555555";

    @BeforeEach
    void setUp() {
        service = new PostBackAttributionService(postBackRepository, clickTrackRepository,
                adsNormalInfoRepository, shiftLinkRepository, userRepository, exchangeRateRepository,
                adsDailyStatRepository, campaignCostRepository);
    }

    private AdsNormalPostBack postBack(String subId) {
        AdsNormalPostBack postBack = new AdsNormalPostBack();
        postBack.setAdsOwner(OWNER);
        postBack.setOrderNo(ORDER_NO);
        postBack.setSubId(subId);
        return postBack;
    }

    private void mockFound(AdsNormalPostBack postBack) {
        when(postBackRepository.findByAdsOwnerAndOrderNo(OWNER, ORDER_NO)).thenReturn(Optional.of(postBack));
    }

    @Test
    void attribute_exactSubId_matchesClickIdAndNormalTask() {
        AdsNormalPostBack postBack = postBack(CLICK_ID);
        mockFound(postBack);
        AdsClickTrack track = new AdsClickTrack();
        track.setClickId(CLICK_ID);
        track.setNormalAdsId(12L);
        track.setShiftLinkId(34L);
        when(clickTrackRepository.findByClickId(CLICK_ID)).thenReturn(Optional.of(track));

        service.attribute(OWNER, ORDER_NO);

        assertEquals("MATCHED", postBack.getMatchStatus());
        assertEquals("EXACT_SUB_ID", postBack.getMatchRule());
        assertEquals(CLICK_ID, postBack.getClickId());
        assertEquals(12L, postBack.getNormalAdsId());
        assertEquals(34L, postBack.getShiftLinkId());
    }

    @Test
    void attribute_uuidInsideValue_stillMatches() {
        AdsNormalPostBack postBack = postBack("prefix_" + CLICK_ID + "_suffix");
        mockFound(postBack);
        AdsClickTrack track = new AdsClickTrack();
        track.setClickId(CLICK_ID);
        track.setNormalAdsId(9L);
        when(clickTrackRepository.findByClickId("prefix_" + CLICK_ID + "_suffix")).thenReturn(Optional.empty());
        when(clickTrackRepository.findByClickId(CLICK_ID)).thenReturn(Optional.of(track));

        service.attribute(OWNER, ORDER_NO);

        assertEquals("MATCHED", postBack.getMatchStatus());
        assertEquals("UUID_IN_VALUE", postBack.getMatchRule());
        assertEquals(9L, postBack.getNormalAdsId());
    }

    @Test
    void attribute_taskMarker_matchesNormalTaskOnly() {
        AdsNormalPostBack postBack = postBack("n12");
        mockFound(postBack);
        AdsNormalInfo task = new AdsNormalInfo();
        task.setId(12L);
        task.setAdsOwner(OWNER);
        when(clickTrackRepository.findByClickId(anyString())).thenReturn(Optional.empty());
        when(adsNormalInfoRepository.findById(12L)).thenReturn(Optional.of(task));

        service.attribute(OWNER, ORDER_NO);

        assertEquals("PARTIAL", postBack.getMatchStatus());
        assertEquals("NORMAL_ADS_ID", postBack.getMatchRule());
        assertEquals(12L, postBack.getNormalAdsId());
        assertNull(postBack.getClickId());
    }

    @Test
    void attribute_advertiserShopId_fallsBackToNormalTask() {
        AdsNormalPostBack postBack = postBack("platform-click-123");
        postBack.setAdvertiserShopId("319");
        mockFound(postBack);
        AdsNormalInfo task = new AdsNormalInfo();
        task.setId(7L);
        task.setCampainName("tequbic");
        task.setAffiliteUrl("https://www.bonusarrive.com/clink?a=319&c=429&subid={subid}");
        when(clickTrackRepository.findByClickId(anyString())).thenReturn(Optional.empty());
        when(adsNormalInfoRepository.findByAdsOwnerOrderByIdDesc(OWNER)).thenReturn(List.of(task));

        service.attribute(OWNER, ORDER_NO);

        assertEquals("PARTIAL", postBack.getMatchStatus());
        assertEquals("ADVERTISER_SHOP_ID", postBack.getMatchRule());
        assertEquals(7L, postBack.getNormalAdsId());
        assertNull(postBack.getClickId());
    }

    @Test
    void attribute_campaignName_fallsBackWhenShopIdMissing() {
        AdsNormalPostBack postBack = postBack("platform-click-456");
        postBack.setAdvertiserShopName("earlybeauty");
        mockFound(postBack);
        AdsNormalInfo task = new AdsNormalInfo();
        task.setId(21L);
        task.setCampainName("earlybeauty");
        task.setAffiliteUrl("https://www.bonusarrive.com/clink?a=48445&c=429&subid={subid}");
        when(clickTrackRepository.findByClickId(anyString())).thenReturn(Optional.empty());
        when(adsNormalInfoRepository.findByAdsOwnerOrderByIdDesc(OWNER)).thenReturn(List.of(task));

        service.attribute(OWNER, ORDER_NO);

        assertEquals("PARTIAL", postBack.getMatchStatus());
        assertEquals("ADVERTISER_SHOP_ID", postBack.getMatchRule());
        assertEquals(21L, postBack.getNormalAdsId());
    }

    @Test
    void attribute_alreadyMatched_isNotRecomputed() {
        AdsNormalPostBack postBack = postBack(null);
        postBack.setMatchStatus("MATCHED");
        postBack.setMatchRule("MANUAL_BIND");
        postBack.setClickId(CLICK_ID);
        postBack.setNormalAdsId(12L);
        mockFound(postBack);

        service.attribute(OWNER, ORDER_NO);

        assertEquals("MATCHED", postBack.getMatchStatus());
        assertEquals("MANUAL_BIND", postBack.getMatchRule());
        assertEquals(CLICK_ID, postBack.getClickId());
        assertEquals(12L, postBack.getNormalAdsId());
    }

    @Test
    void attribute_noCandidate_keepsUnmatched() {
        AdsNormalPostBack postBack = postBack("platform-click-9988");
        mockFound(postBack);
        when(clickTrackRepository.findByClickId(anyString())).thenReturn(Optional.empty());
        when(adsNormalInfoRepository.findByAdsOwnerOrderByIdDesc(OWNER)).thenReturn(List.of());

        service.attribute(OWNER, ORDER_NO);

        assertEquals("UNMATCHED", postBack.getMatchStatus());
        assertEquals("NONE", postBack.getMatchRule());
        assertNull(postBack.getNormalAdsId());
    }

    private static AdsCampaignCost ledgerRow(String key, String name, String cost, Long normalAdsId) {
        AdsCampaignCost row = new AdsCampaignCost();
        row.setAdsOwner(OWNER);
        row.setCampaignKey(key);
        row.setCampaignName(name);
        row.setLifetimeCost(new BigDecimal(cost));
        row.setCostCurrency("CNY");
        row.setNormalAdsId(normalAdsId);
        return row;
    }

    // 删除任务 / 删除重建广告后, 历史投入仍计入统计 / history survives task deletion and campaign recreation
    @Test
    @SuppressWarnings("unchecked")
    void stats_keepsAdCostOfDeletedTasksAndRecreatedCampaigns() {
        AdsNormalInfo task = new AdsNormalInfo();
        task.setId(11L);
        task.setAdsOwner(OWNER);
        task.setCampainName("momcozy");
        // 任务字段只剩新 campaign 的花费, 应以台账为准 / the task field only holds the new campaign's cost
        task.setLastReportCost(new BigDecimal("20"));
        task.setCostCurrency("CNY");
        when(adsNormalInfoRepository.findByAdsOwnerOrderByIdDesc(OWNER)).thenReturn(List.of(task));
        when(campaignCostRepository.findByAdsOwner(OWNER)).thenReturn(List.of(
                ledgerRow("ID:1", "momcozy", "100", 11L),
                ledgerRow("ID:2", "Momcozy", "20", 11L),
                ledgerRow("NAME:protonvpn", "protonvpn", "30", 25L),
                ledgerRow("ID:9", "matrixonly", "500", null)));
        ExchangeRate rate = new ExchangeRate();
        rate.setRate(new BigDecimal("0.14"));
        when(exchangeRateRepository.findTopByFromCurrencyAndToCurrencyOrderByEffectiveDateDescCreateDateDescIdDesc("CNY", "USD"))
                .thenReturn(Optional.of(rate));

        Map<String, Object> stats = service.stats(OWNER, null);

        Map<String, Object> row = ((List<Map<String, Object>>) stats.get("tasks")).get(0);
        assertEquals(0, new BigDecimal("120").compareTo((BigDecimal) row.get("adCost")));
        assertEquals("CNY", row.get("costCurrency"));
        assertEquals(0, new BigDecimal("16.80").compareTo((BigDecimal) row.get("adCostUsd")));
        assertEquals(2, row.get("adCostCampaigns"));
        // 总花费 = momcozy 两个 campaign + 已删除任务 protonvpn, 从未绑定 Normal 任务的 matrixonly 不计
        // total = both momcozy campaigns + deleted protonvpn task; the never-bound matrix campaign is excluded
        assertEquals(0, new BigDecimal("21.00").compareTo((BigDecimal) stats.get("adCostUsd")));
        assertEquals(0, new BigDecimal("4.20").compareTo((BigDecimal) stats.get("deletedTaskAdCostUsd")));
        assertEquals(1, stats.get("deletedTaskCampaigns"));
        assertEquals(0, stats.get("unconvertedCostTasks"));
    }

    // 台账还没有记录时退回任务字段 / falls back to the task field before the ledger has a row
    @Test
    @SuppressWarnings("unchecked")
    void stats_fallsBackToTaskFieldWithoutLedger() {
        AdsNormalInfo task = new AdsNormalInfo();
        task.setId(5L);
        task.setAdsOwner(OWNER);
        task.setCampainName("xppen");
        task.setLastReportCost(new BigDecimal("10"));
        task.setCostCurrency("USD");
        when(adsNormalInfoRepository.findByAdsOwnerOrderByIdDesc(OWNER)).thenReturn(List.of(task));
        when(campaignCostRepository.findByAdsOwner(OWNER)).thenReturn(List.of());

        Map<String, Object> stats = service.stats(OWNER, null);

        Map<String, Object> row = ((List<Map<String, Object>>) stats.get("tasks")).get(0);
        assertEquals(0, new BigDecimal("10").compareTo((BigDecimal) row.get("adCostUsd")));
        assertEquals(0, new BigDecimal("10").compareTo((BigDecimal) stats.get("adCostUsd")));
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) stats.get("deletedTaskAdCostUsd")));
    }

    private static Map<String, Object> dailyRow(String date, String campaign, Long taskId,
                                                long clicks, String cost, long orders, String commission) {
        Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("date", date);
        row.put("campaignName", campaign);
        if (taskId != null) {
            row.put("normalAdsId", taskId);
            row.put("taskStatus", "PAUSED");
        }
        row.put("impressions", clicks * 10);
        row.put("adClicks", clicks);
        row.put("adCostUsd", new BigDecimal(cost));
        row.put("orderCount", orders);
        row.put("orderAmount", BigDecimal.ZERO);
        row.put("commission", new BigDecimal(commission));
        return row;
    }

    // 以今天为终点每 7 天一段, 同段同 offer 合并, 超出范围的天丢弃
    // 7-day windows end today, same offer merges within a window, days outside the range are dropped
    @Test
    @SuppressWarnings("unchecked")
    void buildWeeklyRows_groupsSevenDayWindowsEndingToday() {
        java.time.LocalDate today = java.time.LocalDate.of(2026, 12, 2);
        List<Map<String, Object>> daily = List.of(
                dailyRow("2026-12-02", "momcozy", 11L, 5, "2.00", 1, "3.00"),
                dailyRow("2026-11-26", "momcozy", 11L, 3, "1.00", 0, "0"),
                dailyRow("2026-11-26", "(unmatched orders)", null, 0, "0", 2, "1.50"),
                dailyRow("2026-11-25", "momcozy", 11L, 4, "4.00", 1, "1.00"),
                dailyRow("2026-11-10", "momcozy", 11L, 9, "9.00", 0, "0"));

        Map<String, Object> weekly = PostBackAttributionService.buildWeeklyRows(daily, today, 2);

        List<Map<String, Object>> weeks = (List<Map<String, Object>>) weekly.get("weeks");
        assertEquals(2, weeks.size());
        assertEquals("2026-11-19", weeks.get(0).get("weekFrom"));
        assertEquals("2026-11-25", weeks.get(0).get("weekTo"));
        assertEquals("2026-11-26", weeks.get(1).get("weekFrom"));
        assertEquals("2026-12-02", weeks.get(1).get("weekTo"));

        List<Map<String, Object>> rows = (List<Map<String, Object>>) weekly.get("rows");
        assertEquals(3, rows.size());
        Map<String, Object> current = rows.stream()
                .filter(r -> "2026-11-26".equals(r.get("weekFrom")) && Long.valueOf(11L).equals(r.get("normalAdsId")))
                .findFirst().orElseThrow();
        assertEquals(8L, current.get("adClicks"));
        assertEquals(2L, current.get("activeDays"));
        assertEquals("PAUSED", current.get("taskStatus"));
        assertEquals(0, new BigDecimal("3.00").compareTo((BigDecimal) current.get("adCostUsd")));
        assertEquals(0, new BigDecimal("0.00").compareTo((BigDecimal) current.get("profitUsd")));
        assertEquals(0, BigDecimal.ONE.compareTo((BigDecimal) current.get("roas")));
        assertEquals(1, rows.stream().filter(r -> "(unmatched orders)".equals(r.get("campaignName"))).count());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dailySince_keepsOnlyRecentDays() {
        List<Map<String, Object>> daily = List.of(
                dailyRow("2026-11-20", "momcozy", 11L, 1, "1", 0, "0"),
                dailyRow("2026-11-27", "momcozy", 11L, 1, "1", 0, "0"),
                dailyRow("2026-12-02", "momcozy", 11L, 1, "1", 0, "0"));

        Map<String, Object> result = PostBackAttributionService.dailySince(daily, java.time.LocalDate.of(2026, 11, 26));

        assertEquals(List.of("2026-11-27", "2026-12-02"), result.get("days"));
        assertEquals(2, ((List<Map<String, Object>>) result.get("rows")).size());
    }

    @Test
    void describeOrders_estimatesClickTimeFromLinkGoLiveAndAddsOfferId() {
        java.time.LocalDateTime activated = java.time.LocalDateTime.of(2026, 12, 2, 10, 0);
        java.time.LocalDateTime usedUp = java.time.LocalDateTime.of(2026, 12, 2, 11, 0);
        AdsClickTrack track = new AdsClickTrack();
        track.setClickId(CLICK_ID);
        track.setAffiliateUrl("https://www.bonusarrive.com/link?ad=133280&c=4216&subid={subid}");
        track.setCreateDate(activated.minusMinutes(20));
        track.setActivatedAt(activated);
        track.setUsedUpAt(usedUp);
        when(clickTrackRepository.findByClickIdIn(java.util.Set.of(CLICK_ID))).thenReturn(List.of(track));

        AdsNormalPostBack noClickTime = postBack(CLICK_ID);
        noClickTime.setClickId(CLICK_ID);
        noClickTime.setClickTime("0");
        AdsNormalPostBack withClickTime = postBack(CLICK_ID);
        withClickTime.setClickId(CLICK_ID);
        withClickTime.setClickTime("2026-12-03 09:59:12");

        List<com.admire.cars.runner.dto.PostBackOrderView> views = service.describeOrders(
                new org.springframework.data.domain.PageImpl<>(List.of(noClickTime, withClickTime))).getContent();

        assertEquals("133280", views.get(0).getOfferId());
        assertEquals("LINK_ACTIVATED", views.get(0).getClickTimeSource());
        assertEquals(activated, views.get(0).getEstimatedClickTime());
        assertEquals(usedUp, views.get(0).getClickTimeTo());
        assertEquals("NETWORK", views.get(1).getClickTimeSource());
        assertNull(views.get(1).getEstimatedClickTime());
    }

    @Test
    void postBackOrderView_serializesOrderFieldsFlat() throws Exception {
        AdsNormalPostBack order = postBack(CLICK_ID);
        com.admire.cars.runner.dto.PostBackOrderView view = new com.admire.cars.runner.dto.PostBackOrderView(order);
        view.setOfferId("133280");

        String json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(view);

        assertEquals(true, json.contains("\"orderNo\":\"" + ORDER_NO + "\""));
        assertEquals(true, json.contains("\"offerId\":\"133280\""));
        assertEquals(false, json.contains("\"order\":"));
    }

    @Test
    void isOrderTimeCopy_flagsClickTimeEqualToOrLaterThanOrderTime() {
        assertEquals(true, PostBackAttributionService.isOrderTimeCopy("2026-12-03 06:18:57", "2026-12-03 06:18:57"));
        assertEquals(true, PostBackAttributionService.isOrderTimeCopy("2026-12-03 06:18:30", "2026-12-03 06:18:57"));
        assertEquals(true, PostBackAttributionService.isOrderTimeCopy("2026-12-03 06:20:00", "2026-12-03 06:18:57"));
        assertEquals(false, PostBackAttributionService.isOrderTimeCopy("2026-12-03 05:40:00", "2026-12-03 06:18:57"));
        assertEquals(true, PostBackAttributionService.isOrderTimeCopy("1764713937", "1764713937"));
        // 格式不同不比较 / different formats are not compared
        assertEquals(false, PostBackAttributionService.isOrderTimeCopy("1764713937", "2026-12-03 06:18:57"));
    }

    @Test
    void describeOrders_ignoresNetworkClickTimeCopiedFromOrderTime() {
        java.time.LocalDateTime activated = java.time.LocalDateTime.of(2026, 12, 3, 5, 0);
        AdsClickTrack track = new AdsClickTrack();
        track.setClickId(CLICK_ID);
        track.setActivatedAt(activated);
        track.setUsedUpAt(activated.plusHours(1));
        when(clickTrackRepository.findByClickIdIn(java.util.Set.of(CLICK_ID))).thenReturn(List.of(track));
        AdsNormalPostBack order = postBack(CLICK_ID);
        order.setClickId(CLICK_ID);
        order.setOrderTime("2026-12-03 06:18:57");
        order.setClickTime("2026-12-03 06:18:57");

        com.admire.cars.runner.dto.PostBackOrderView view = service.describeOrders(
                new org.springframework.data.domain.PageImpl<>(List.of(order))).getContent().get(0);

        assertEquals("LINK_ACTIVATED", view.getClickTimeSource());
        assertEquals(activated, view.getEstimatedClickTime());
        assertEquals(true, view.isNetworkClickTimeIgnored());
    }

    @Test
    void hasNetworkClickTime_rejectsZeroAndEpochStart() {
        assertEquals(false, PostBackAttributionService.hasNetworkClickTime("0"));
        assertEquals(false, PostBackAttributionService.hasNetworkClickTime("1970-01-01 08:00:00"));
        assertEquals(false, PostBackAttributionService.hasNetworkClickTime(" "));
        assertEquals(true, PostBackAttributionService.hasNetworkClickTime("1764727152"));
        assertEquals(true, PostBackAttributionService.hasNetworkClickTime("2026-12-03 09:59:12"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void clickSummary_listsClickIdsWithOrdersEvenAfterTheLinkIsPurged() {
        AdsClickTrack track = new AdsClickTrack();
        track.setId(7L);
        track.setClickId(CLICK_ID);
        track.setAdsOwner(OWNER);
        track.setShiftLinkId(99L);
        track.setLinkClicks(1L);
        track.setAffiliateUrl("https://www.bonusarrive.com/link?ad=560038&c=4216&subid={subid}");
        when(postBackRepository.aggregateByClickId(OWNER)).thenReturn(
                List.<Object[]>of(new Object[]{CLICK_ID, 2L, new BigDecimal("30"), new BigDecimal("3")}));
        when(clickTrackRepository.findByClickIdIn(List.of(CLICK_ID))).thenReturn(List.of(track));
        when(postBackRepository.aggregateTotal(OWNER)).thenReturn(
                List.<Object[]>of(new Object[]{3L, new BigDecimal("40"), new BigDecimal("4"), 0L}));

        Map<String, Object> result = service.clickSummary(OWNER, null, 500);

        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("clicks");
        assertEquals(1, rows.size());
        assertEquals(2L, rows.get(0).get("orderCount"));
        assertEquals(1L, rows.get(0).get("linkClicks"));
        assertEquals("560038", rows.get(0).get("offerId"));
        assertEquals(2L, result.get("ordersWithClickId"));
        assertEquals(1L, result.get("ordersWithoutClickId"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void clickSummaryPage_filtersTotalsAndReturnsOnlyTheRequestedPage() {
        List<AdsClickTrack> recent = new java.util.ArrayList<>();
        for (long id = 1; id <= 5; id++) {
            AdsClickTrack track = new AdsClickTrack();
            track.setId(id);
            track.setClickId("c" + id);
            track.setAdsOwner(OWNER);
            track.setNormalAdsId(id <= 3 ? 10L : 20L);
            track.setPlatformName(id <= 3 ? "BonusArrive" : "Yeahpromos");
            track.setCampainName(id <= 3 ? "Eufy" : "Lisa");
            track.setLinkClicks(id % 2);
            track.setCreateDate(java.time.LocalDateTime.of(2026, 12, 1, 0, 0).plusHours(id));
            recent.add(track);
        }
        when(clickTrackRepository.findRecent(eq(OWNER), any())).thenReturn(recent);
        when(postBackRepository.aggregateByClickId(OWNER)).thenReturn(
                List.<Object[]>of(new Object[]{"c3", 1L, new BigDecimal("20"), new BigDecimal("2")}));

        Map<String, Object> result = service.clickSummaryPage(OWNER, null, "BonusArrive", null, false,
                "created", "desc", 1, 2);

        List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        assertEquals(1, content.size());
        assertEquals("c1", content.get(0).get("clickId"));
        assertEquals(3, result.get("totalElements"));
        assertEquals(2, result.get("totalPages"));
        assertEquals(null, result.get("clicks"));
        Map<String, Object> totals = (Map<String, Object>) result.get("totals");
        assertEquals(3, totals.get("links"));
        assertEquals(2L, totals.get("clickedLinks"));
        assertEquals(1L, totals.get("orders"));

        Map<String, Object> clicked = service.clickSummaryPage(OWNER, null, null, null, true, "orderCount", "desc", 0, 20);
        List<Map<String, Object>> clickedRows = (List<Map<String, Object>>) clicked.get("content");
        assertEquals(3, clickedRows.size());
        assertEquals("c3", clickedRows.get(0).get("clickId"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void statsRowPager_sortsWithEmptyValuesLastAndClampsThePage() {
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        rows.add(new java.util.HashMap<>(Map.of("name", "b", "roas", new BigDecimal("1.5"))));
        java.util.HashMap<String, Object> empty = new java.util.HashMap<>();
        empty.put("name", "a");
        empty.put("roas", null);
        rows.add(empty);
        rows.add(new java.util.HashMap<>(Map.of("name", "c", "roas", new BigDecimal("0.2"))));

        Map<String, Object> asc = StatsRowPager.page(rows, "roas", "asc", 0, 10);
        Map<String, Object> desc = StatsRowPager.page(rows, "roas", "desc", 0, 10);
        Map<String, Object> beyond = StatsRowPager.page(rows, "name", "asc", 9, 2);

        assertEquals(List.of("c", "b", "a"), ((List<Map<String, Object>>) asc.get("content")).stream().map(r -> r.get("name")).toList());
        assertEquals(List.of("b", "c", "a"), ((List<Map<String, Object>>) desc.get("content")).stream().map(r -> r.get("name")).toList());
        assertEquals(1, beyond.get("number"));
        assertEquals(List.of("c"), ((List<Map<String, Object>>) beyond.get("content")).stream().map(r -> r.get("name")).toList());
    }
}
