package com.admire.cars.runner.controller;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.admire.cars.runner.entity.AdsNormalPostBack;
import com.admire.cars.runner.service.AdsApiConsumeService;
import com.admire.cars.runner.service.AdsNormalPostBackService;
import com.admire.cars.runner.service.PostBackAttributionService;
import com.admire.cars.runner.service.UserService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdsApiConsumeControllerTest {

    @Mock
    private UserService userService;
    @Mock
    private AdsApiConsumeService adsApiConsumeService;
    @Mock
    private AdsNormalPostBackService adsNormalPostBackService;
    @Mock
    private PostBackAttributionService postBackAttributionService;
    @Mock
    private ObjectMapper objectMapper;
    @Mock
    private HttpServletRequest request;

    private static final String CLICK_ID = "11111111-2222-3333-4444-555555555555";

    @Test
    void postback_acceptsWebIdAliasFromGlobalPostbackPage() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);
        when(request.getParameter(anyString())).thenReturn(null);
        when(request.getParameter("web_id")).thenReturn(CLICK_ID);

        ResponseEntity<Map<String, Object>> response = controller.createByJson(
                "api-key", "shop-1", "Shop One", "sign-1", "order-1",
                "2026-11-12 10:00:00", "100.00", "12.50", "Approved",
                null, null, "2026-11-12 09:55:00", request);

        ArgumentCaptor<AdsNormalPostBack> captor = ArgumentCaptor.forClass(AdsNormalPostBack.class);
        verify(adsNormalPostBackService).create(captor.capture(), eq("api-key"));
        assertEquals(CLICK_ID, captor.getValue().getSubId());
        assertEquals("order-1", captor.getValue().getOrderNo());
        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(postBackAttributionService).attribute(captor.getValue().getAdsOwner(), "order-1");
    }

    @Test
    void postback_prefersExplicitSubIdOverAlias() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);

        ResponseEntity<Map<String, Object>> response = controller.createByJson(
                "api-key", null, null, null, "order-2", null, null, null, null,
                CLICK_ID, null, null, request);

        ArgumentCaptor<AdsNormalPostBack> captor = ArgumentCaptor.forClass(AdsNormalPostBack.class);
        verify(adsNormalPostBackService).create(captor.capture(), eq("api-key"));
        assertEquals(CLICK_ID, captor.getValue().getSubId());
        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    void postback_normalizesThreeDecimalAmountsToTwoDecimals() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);

        ResponseEntity<Map<String, Object>> response = controller.createByJson(
                "api-key", "486048", "Olive Young Global", "sign-1", "O261119541319-1",
                "1795050197", "27.000", "1.235", "Pending",
                null, null, "0", request);

        ArgumentCaptor<AdsNormalPostBack> captor = ArgumentCaptor.forClass(AdsNormalPostBack.class);
        verify(adsNormalPostBackService).create(captor.capture(), eq("api-key"));
        assertEquals(new BigDecimal("27.00"), captor.getValue().getOrderAmount());
        assertEquals(new BigDecimal("1.24"), captor.getValue().getUserCommissionAmount());
        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    void partnerboostPostback_returnsOkForPlatformTestPayload() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);

        ResponseEntity<Map<String, Object>> response = controller.createByJson(
                "api-key", "5966", "pb_xxxx", "11-20%", "TEST_MC_ID", "TEST_MERCHANT_NAME",
                "TEST_ORDER_ID", "1796801236", "1", "ABCDEF", "-369.73", "41.4", "Pending",
                CLICK_ID, null);

        ArgumentCaptor<AdsNormalPostBack> captor = ArgumentCaptor.forClass(AdsNormalPostBack.class);
        verify(adsNormalPostBackService).create(captor.capture(), eq("api-key"));
        assertEquals("Partnerboost", captor.getValue().getAffiliateSite());
        assertEquals(new BigDecimal("-369.73"), captor.getValue().getOrderAmount());
        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    void partnerboostPostback_rejectsInvalidAmountWithBadRequest() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);

        ResponseEntity<Map<String, Object>> response = controller.createByJson(
                "api-key", null, null, null, null, null,
                "order-bad", null, null, null, "$12.00", null, null, null, null);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("sale_amount must be a valid decimal number", response.getBody().get("message"));
        verify(adsNormalPostBackService, org.mockito.Mockito.never()).create(any(AdsNormalPostBack.class), anyString());
    }

    @Test
    void admitadPostback_mapsMacroParams() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);

        ResponseEntity<Map<String, Object>> response = controller.createByAdmitad(
                "api-key", "162597", "Proton VPN Many GEOs", "987654321", "ORD-1",
                "2026-12-09 10:00:00", "99.900", "39.96", "pending",
                CLICK_ID, null, "2026-12-09 09:58:00", request);

        ArgumentCaptor<AdsNormalPostBack> captor = ArgumentCaptor.forClass(AdsNormalPostBack.class);
        verify(adsNormalPostBackService).create(captor.capture(), eq("api-key"));
        AdsNormalPostBack saved = captor.getValue();
        assertEquals("Admitad", saved.getAffiliateSite());
        assertEquals("ORD-1", saved.getOrderNo());
        assertEquals("987654321", saved.getSignId());
        assertEquals("162597", saved.getAdvertiserShopId());
        assertEquals(new BigDecimal("99.90"), saved.getOrderAmount());
        assertEquals(new BigDecimal("39.96"), saved.getUserCommissionAmount());
        assertEquals("pending", saved.getStatus());
        assertEquals(CLICK_ID, saved.getSubId());
        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    void admitadPostback_leadWithoutOrderIdUsesActionId() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);

        controller.createByAdmitad("api-key", "18201", null, "555", null,
                null, null, "5", "approved", CLICK_ID, null, null, request);

        ArgumentCaptor<AdsNormalPostBack> captor = ArgumentCaptor.forClass(AdsNormalPostBack.class);
        verify(adsNormalPostBackService).create(captor.capture(), eq("api-key"));
        assertEquals("555", captor.getValue().getOrderNo());
    }

    @Test
    void admitadPostback_testButtonWithRawMacrosReturnsOkAndSavesNothing() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);

        ResponseEntity<Map<String, Object>> response = controller.createByAdmitad("api-key",
                "[[offer_id]]", "[[offer_name]]", "[[action_id]]", "[[order_id]]", null,
                "[[order_sum]]", "[[payment_sum]]", "[[payment_status]]", "[[subid]]", null, "[[click_time]]", request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(userService).getEnabledUserByApiKey("api-key");
        verify(adsNormalPostBackService, org.mockito.Mockito.never()).create(any(AdsNormalPostBack.class), anyString());
    }

    @Test
    void admitadPostback_testButtonWithBadApiKeyIsRejected() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);
        when(userService.getEnabledUserByApiKey("bad")).thenThrow(new IllegalArgumentException("Invalid apiKey"));

        ResponseEntity<Map<String, Object>> response = controller.createByAdmitad("bad",
                "[[offer_id]]", null, "[[action_id]]", "[[order_id]]", null,
                "[[order_sum]]", "[[payment_sum]]", null, "[[subid]]", null, null, request);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("Invalid apiKey", response.getBody().get("message"));
    }

    @Test
    void admitadPostback_rejectsInvalidCommission() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);

        ResponseEntity<Map<String, Object>> response = controller.createByAdmitad("api-key", null, null, "1", "o",
                null, null, "12,5", null, CLICK_ID, null, null, request);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("payment_sum must be a valid decimal number", response.getBody().get("message"));
        verify(adsNormalPostBackService, org.mockito.Mockito.never()).create(any(AdsNormalPostBack.class), anyString());
    }

    @Test
    void postback_logsRejectedPostbackWithReason() {
        AdsApiConsumeController controller = new AdsApiConsumeController(userService,
                adsApiConsumeService, adsNormalPostBackService, postBackAttributionService, objectMapper);
        when(adsNormalPostBackService.create(any(AdsNormalPostBack.class), eq("api-key")))
                .thenThrow(new IllegalArgumentException("orderAmount must have at most 2 decimal places"));

        Logger logger = (Logger) LoggerFactory.getLogger(AdsApiConsumeController.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ResponseEntity<Map<String, Object>> response = controller.createByJson(
                    "api-key", "486048", "Olive Young Global", "sign-2", "O261119541319-2",
                    "1795050197", "27.000", "0.77", "Pending",
                    null, null, "0", request);

            assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
            assertEquals("orderAmount must have at most 2 decimal places", response.getBody().get("message"));
            assertTrue(appender.list.stream().anyMatch(event ->
                    event.getFormattedMessage().contains("POSTBACK_REJECTED")
                            && event.getFormattedMessage().contains("O261119541319-2")));
        } finally {
            logger.detachAppender(appender);
        }
    }
}
