package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsSyncConfig;
import com.admire.cars.runner.entity.User;
import com.admire.cars.runner.repository.AdsSyncConfigRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 广告组同步配置: 出词流水线推送 JSON, 手动 Ad Sync 脚本按系列名拉取并回写结果
 * Ad-group sync configs: the keyword pipeline uploads JSON; the manual Ad Sync script fetches by campaign and reports results
 */
@Slf4j
@Service
public class AdsSyncConfigService {

    private final AdsSyncConfigRepository repository;
    private final PostBackAttributionService attributionService;
    private final UserService userService;
    private final ObjectMapper objectMapper;
    private final BonusRiskService riskService;
    private final BonusRiskStore riskStore;

    public AdsSyncConfigService(AdsSyncConfigRepository repository,
                                PostBackAttributionService attributionService,
                                UserService userService,
                                ObjectMapper objectMapper, BonusRiskService riskService, BonusRiskStore riskStore) {
        this.repository = repository;
        this.attributionService = attributionService;
        this.userService = userService;
        this.objectMapper = objectMapper;
        this.riskService = riskService;
        this.riskStore = riskStore;
    }

    public record SyncResultItem(
            String campaignName,
            String status,
            String message
    ) {
    }

    // ---------- admin / pipeline (JWT) ----------

    @Transactional(readOnly = true)
    public Map<String, Object> list(String adsOwnerParam, Long currentUserId) {
        String owner = attributionService.resolveOwnerForRead(adsOwnerParam, currentUserId);
        List<Map<String, Object>> items = new ArrayList<>();
        for (AdsSyncConfig row : repository.findByAdsOwnerOrderByCampaignNameAsc(owner)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("campaignName", row.getCampaignName());
            item.put("offerId", row.getOfferId());
            item.put("country", row.getCountry());
            item.put("sourceGeneratedAt", row.getSourceGeneratedAt());
            item.put("lastSyncStatus", row.getLastSyncStatus());
            item.put("lastSyncMessage", row.getLastSyncMessage());
            item.put("lastSyncAt", row.getLastSyncAt());
            item.put("updateDate", row.getUpdateDate());
            items.add(item);
        }
        return Map.of("adsOwner", owner, "count", items.size(), "items", items);
    }

    // 整国配置 upsert: 每项就是完整 campaign 对象 (含 campaignName / adGroups / negatives)
    // Upsert a country's configs; each item is the full campaign object (campaignName / adGroups / negatives)
    @Transactional
    public Map<String, Object> importConfigs(String adsOwnerParam, Long currentUserId,
                                             String sourceGeneratedAt, List<Map<String, Object>> campaigns) {
        String owner = attributionService.resolveOwnerForWrite(adsOwnerParam, currentUserId);
        int received = campaigns == null ? 0 : campaigns.size();
        int upserted = 0;
        int invalid = 0;
        for (Map<String, Object> item : campaigns == null ? List.<Map<String, Object>>of() : campaigns) {
            if (item == null || !StringUtils.hasText(str(item.get("campaignName")))) {
                invalid++;
                continue;
            }
            String name = str(item.get("campaignName")).trim();
            AdsSyncConfig row = repository.findByAdsOwnerAndCampaignName(owner, name).orElseGet(AdsSyncConfig::new);
            row.setAdsOwner(owner);
            row.setCampaignName(name);
            row.setOfferId(trimTo(str(item.get("offerId")), 64));
            row.setCountry(trimTo(str(item.get("country")), 8));
            row.setPayload(toJson(item));
            row.setSourceGeneratedAt(trimTo(sourceGeneratedAt, 64));
            repository.save(row);
            upserted++;
        }
        log.info("ADS_SYNC_IMPORT owner={} received={} upserted={} invalid={}", owner, received, upserted, invalid);
        return Map.of("received", received, "upserted", upserted, "invalid", invalid, "total", repository.countByAdsOwner(owner));
    }

    // ---------- script side (api_key) ----------

    // 脚本带上本账户系列名, 只返回有配置且系列还在账户里的条目
    // The script sends its campaign names; only configs that match an account campaign are returned
    @Transactional
    public Map<String, Object> fetchForScript(String apiKey, Collection<String> campaignNames,
                                              BonusRiskService.Snapshot risk) {
        User user = userService.getEnabledUserByApiKey(apiKey);
        String owner = user.getUserPhoneNumber();
        Set<String> wanted = new HashSet<>();
        if (campaignNames != null) {
            for (String name : campaignNames) {
                if (StringUtils.hasText(name)) {
                    wanted.add(name.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        List<Map<String, Object>> campaigns = new ArrayList<>();
        var configs = repository.findByAdsOwnerOrderByCampaignNameAsc(owner);
        if (wanted.isEmpty()) {
            configs.forEach(row -> wanted.add(BonusRiskService.key(row.getCampaignName())));
        }
        var decision = riskService.evaluate(owner, wanted, configs, risk);
        Set<String> blocked = new HashSet<>();
        decision.pauses().forEach(p -> blocked.add(p.campaignName()));
        // 账户里已有的系列返回配置; 账户里还没有的也返回并标 missing=true, 由 Ad Sync 脚本批量上传新建 (拆分后一个 offer 多个系列)
        // Campaigns present in the account get their config; configs missing from the account are returned with
        // missing=true so the Ad Sync script can create them via bulk upload (one offer now has several campaigns)
        for (AdsSyncConfig row : configs) {
            if (blocked.contains(BonusRiskService.key(row.getCampaignName()))) continue;
            boolean inAccount = wanted.isEmpty() || wanted.contains(row.getCampaignName().trim().toLowerCase(Locale.ROOT));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("campaignName", row.getCampaignName());
            item.put("offerId", row.getOfferId());
            item.put("country", row.getCountry());
            item.put("sourceGeneratedAt", row.getSourceGeneratedAt());
            item.put("payload", parseJson(row.getPayload()));
            if (!inAccount) item.put("missing", true);
            campaigns.add(item);
        }
        long missing = campaigns.stream().filter(c -> Boolean.TRUE.equals(c.get("missing"))).count();
        log.info("ADS_SYNC_FETCH owner={} wanted={} returned={} missing={}", owner, wanted.isEmpty() ? "all" : wanted.size(), campaigns.size(), missing);
        return Map.of("campaigns", campaigns, "riskEnabled", decision.enabled(),
                "pauses", decision.pauses(), "budgets", decision.budgets());
    }

    @Transactional(readOnly = true)
    public Object riskHolds(String adsOwner, Long userId) {
        String owner = attributionService.resolveOwnerForWrite(adsOwner, userId);
        return riskStore.holds(owner, false).values();
    }

    @Transactional
    public Object reviewHold(String adsOwner, Long userId, String scope, long changedMs) {
        String owner = attributionService.resolveOwnerForWrite(adsOwner, userId);
        riskStore.review(owner, scope, changedMs);
        log.info("BONUS_RISK_REVIEW userId={} scope={} previousVersion={}", userId, scope, changedMs);
        return Map.of("state", "REVIEWED", "scope", scope);
    }

    @Transactional
    public Map<String, Object> applyResults(String apiKey, boolean preview, List<SyncResultItem> results) {
        User user = userService.getEnabledUserByApiKey(apiKey);
        String owner = user.getUserPhoneNumber();
        Map<String, SyncResultItem> byName = new LinkedHashMap<>();
        for (SyncResultItem result : results == null ? List.<SyncResultItem>of() : results) {
            if (result != null && StringUtils.hasText(result.campaignName())) {
                byName.put(result.campaignName().trim().toLowerCase(Locale.ROOT), result);
            }
        }
        int updated = 0;
        LocalDateTime now = LocalDateTime.now();
        for (AdsSyncConfig row : repository.findByAdsOwnerOrderByCampaignNameAsc(owner)) {
            SyncResultItem result = byName.remove(row.getCampaignName().trim().toLowerCase(Locale.ROOT));
            if (result == null) {
                continue;
            }
            String status = normalizeStatus(result.status());
            String message = truncate(result.message(), 500);
            if (preview) {
                row.setLastSyncStatus("PREVIEW");
                row.setLastSyncMessage(truncate("preview: " + (message == null ? "" : message), 500));
            } else {
                row.setLastSyncStatus(status);
                row.setLastSyncMessage(message);
            }
            row.setLastSyncAt(now);
            updated++;
        }
        // Normal campaigns without an ad-group payload can still require pausing. Do not create a fake payload.
        for (SyncResultItem result : byName.values()) {
            log.info("ADS_SYNC_NO_CONFIG_RESULT owner={} preview={} campaign={} status={} message={}",
                    owner, preview, truncate(result.campaignName(), 128), normalizeStatus(result.status()),
                    truncate(result.message(), 500));
        }
        int received = byName.size() + updated;
        log.info("ADS_SYNC_RESULTS owner={} preview={} received={} updated={}", owner, preview, received, updated);
        return Map.of("received", received, "updated", updated, "preview", preview);
    }

    static String normalizeStatus(String status) {
        String value = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "APPLIED", "SKIPPED", "FAILED", "PARTIAL", "PAUSED" -> value;
            default -> "FAILED";
        };
    }

    private String toJson(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("invalid sync payload JSON: " + e.getOriginalMessage());
        }
    }

    private Object parseJson(String payload) {
        try {
            return objectMapper.readValue(payload, Object.class);
        } catch (JsonProcessingException e) {
            log.warn("ADS_SYNC_PAYLOAD_PARSE_FAILED error={}", e.getOriginalMessage());
            return payload;
        }
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String trimTo(String value, int max) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String t = value.trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
