package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsSyncConfig;
import com.admire.cars.runner.entity.User;
import com.admire.cars.runner.repository.AdsSyncConfigRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdsSyncConfigServiceTest {

    @Test
    void heldCampaignIsNotSyncedAndPreviewIsNotRecordedAsApplied() {
        var users = mock(UserService.class);
        var owner = new User();
        owner.setUserPhoneNumber("owner");
        when(users.getEnabledUserByApiKey("key")).thenReturn(owner);
        var config = new AdsSyncConfig();
        config.setCampaignName("Held");
        var configs = List.of(config);
        var repo = mock(AdsSyncConfigRepository.class);
        when(repo.findByAdsOwnerOrderByCampaignNameAsc("owner")).thenReturn(configs);
        var risk = mock(BonusRiskService.class);
        var pauses = List.of(new BonusRiskService.Pause("held", "5994", "LOCKED", "rejected"));
        when(risk.evaluate("owner", Set.of("held"), configs, null))
                .thenReturn(new BonusRiskService.Evaluation(true, pauses, Map.of(), List.of()));
        var service = new AdsSyncConfigService(repo, mock(PostBackAttributionService.class),
                users, new ObjectMapper(), risk, mock(BonusRiskStore.class));
        var result = service.fetchForScript("key", List.of("HELD"), null);
        assertEquals(List.of(), result.get("campaigns"));
        assertEquals(pauses, result.get("pauses"));
        assertEquals(List.of(), result.get("budgets"));
        var confirmation = List.of(new AdsSyncConfigService.SyncResultItem("Held", "PAUSED", "confirmed"));
        service.applyResults("key", true, confirmation);
        assertEquals("PREVIEW", config.getLastSyncStatus());
        service.applyResults("key", false, confirmation);
        assertEquals("PAUSED", config.getLastSyncStatus());
    }

    @Test
    void configsMissingFromTheAccountAreReturnedForCreation() {
        // 一个 offer 拆成多个系列后, 账户里还没有的系列标 missing=true 交给 Ad Sync 批量上传创建
        // after an offer is split into several campaigns, configs not in the account come back with missing=true for bulk upload
        var users = mock(UserService.class);
        var owner = new User();
        owner.setUserPhoneNumber("owner");
        when(users.getEnabledUserByApiKey("key")).thenReturn(owner);
        var inAccount = new AdsSyncConfig();
        inAccount.setCampaignName("EufyUSExact");
        inAccount.setPayload("{\"campaignName\":\"EufyUSExact\"}");
        var missing = new AdsSyncConfig();
        missing.setCampaignName("EufyUSProduct");
        missing.setPayload("{\"campaignName\":\"EufyUSProduct\"}");
        var configs = List.of(inAccount, missing);
        var repo = mock(AdsSyncConfigRepository.class);
        when(repo.findByAdsOwnerOrderByCampaignNameAsc("owner")).thenReturn(configs);
        var risk = mock(BonusRiskService.class);
        when(risk.evaluate("owner", Set.of("eufyusexact"), configs, null))
                .thenReturn(new BonusRiskService.Evaluation(false, List.of(), Map.of(), List.of()));
        var service = new AdsSyncConfigService(repo, mock(PostBackAttributionService.class),
                users, new ObjectMapper(), risk, mock(BonusRiskStore.class));
        @SuppressWarnings("unchecked")
        var campaigns = (List<Map<String, Object>>) service.fetchForScript("key", List.of("EufyUSExact"), null).get("campaigns");
        assertEquals(2, campaigns.size());
        assertEquals("EufyUSExact", campaigns.get(0).get("campaignName"));
        assertEquals(null, campaigns.get(0).get("missing"));
        assertEquals("EufyUSProduct", campaigns.get(1).get("campaignName"));
        assertEquals(Boolean.TRUE, campaigns.get(1).get("missing"));
    }

    @Test
    void normalizesScriptStatuses() {
        assertEquals("APPLIED", AdsSyncConfigService.normalizeStatus("applied"));
        assertEquals("SKIPPED", AdsSyncConfigService.normalizeStatus("SKIPPED"));
        assertEquals("PARTIAL", AdsSyncConfigService.normalizeStatus("partial"));
        assertEquals("FAILED", AdsSyncConfigService.normalizeStatus("FAILED"));
        assertEquals("FAILED", AdsSyncConfigService.normalizeStatus("weird"));
        assertEquals("FAILED", AdsSyncConfigService.normalizeStatus(null));
    }
}
