package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsScriptAction;
import com.admire.cars.runner.entity.User;
import com.admire.cars.runner.repository.AdsScriptActionRepository;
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
 * 脚本操作队列: 每日复盘 / 出词流水线生成操作, 人工批准后由 Google Ads 脚本执行并回写结果
 * Script action queue: the daily review and the keyword pipeline create actions, the Google Ads script runs approved ones
 */
@Slf4j
@Service
public class AdsScriptActionService {

    // Google Ads 关键词上限 80 字符 / 10 个词 / Google Ads keyword limit: 80 chars, 10 words
    static final int MAX_KEYWORD_CHARS = 80;
    static final int MAX_KEYWORD_WORDS = 10;
    static final String INTENT_PREFIX = "non-buying intent: ";

    private final AdsScriptActionRepository repository;
    private final AdsAdvisorService advisorService;
    private final PostBackAttributionService attributionService;
    private final UserService userService;

    public AdsScriptActionService(AdsScriptActionRepository repository,
                                  AdsAdvisorService advisorService,
                                  PostBackAttributionService attributionService,
                                  UserService userService) {
        this.repository = repository;
        this.advisorService = advisorService;
        this.attributionService = attributionService;
        this.userService = userService;
    }

    public record ParsedKeyword(String text, String matchType) {
    }

    public record ImportItem(String campaignName, String keyword, String matchType) {
    }

    public record ScriptResult(Long id, String status, String message) {
    }

    // ---------- admin side ----------

    @Transactional(readOnly = true)
    public Map<String, Object> list(String adsOwnerParam, String status, Long currentUserId) {
        String owner = attributionService.resolveOwnerForRead(adsOwnerParam, currentUserId);
        String statusFilter = StringUtils.hasText(status) ? status.trim().toUpperCase(Locale.ROOT) : null;
        List<AdsScriptAction> rows = repository.search(owner, statusFilter);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String s : List.of(AdsScriptAction.STATUS_PROPOSED, AdsScriptAction.STATUS_APPROVED,
                AdsScriptAction.STATUS_APPLIED, AdsScriptAction.STATUS_SKIPPED, AdsScriptAction.STATUS_FAILED,
                AdsScriptAction.STATUS_REJECTED)) {
            counts.put(s, 0L);
        }
        repository.findByOwner(owner).forEach(a -> counts.merge(a.getStatus(), 1L, Long::sum));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("adsOwner", owner);
        result.put("counts", counts);
        result.put("items", rows);
        return result;
    }

    // 从每日复盘生成: STOP -> 暂停系列; 否定词候选 -> 否定词. 都是 PROPOSED, 要人工批准
    // From the daily review: STOP -> pause; negative candidates -> negatives. All PROPOSED, approval required
    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> generateFromReview(String adsOwnerParam, Long currentUserId) {
        Map<String, Object> review = advisorService.review(adsOwnerParam, currentUserId);
        String owner = attributionService.resolveOwnerForRead(adsOwnerParam, currentUserId);
        Set<String> existing = existingKeys(repository.findByOwner(owner));
        List<AdsScriptAction> created = new ArrayList<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) review.get("tasks")) {
            String rowOwner = (String) row.get("adsOwner");
            String campaign = (String) row.get("campaignName");
            if (!StringUtils.hasText(rowOwner) || !StringUtils.hasText(campaign)) {
                continue;
            }
            if (AdsReviewRules.STOP.equals(row.get("decision"))) {
                String reason = "Advisor STOP: " + String.join("; ", (List<String>) row.getOrDefault("reasons", List.of()));
                addIfNew(created, existing, newAction(rowOwner, campaign, AdsScriptAction.TYPE_PAUSE_CAMPAIGN, null, null,
                        AdsScriptAction.SOURCE_ADVISOR_STOP, reason, AdsScriptAction.STATUS_PROPOSED));
            }
            for (Map<String, Object> candidate : (List<Map<String, Object>>) row.getOrDefault("negativeCandidates", List.of())) {
                ParsedKeyword negative = negativeFromCandidate((String) candidate.get("term"), (String) candidate.get("reason"));
                if (negative == null) {
                    continue;
                }
                String reason = candidate.get("reason") + " (term `" + candidate.get("term") + "`, clicks "
                        + candidate.get("clicks") + ", cost " + candidate.get("cost") + ")";
                addIfNew(created, existing, newAction(rowOwner, campaign, AdsScriptAction.TYPE_ADD_NEGATIVE,
                        negative.text(), negative.matchType(), AdsScriptAction.SOURCE_SEARCH_TERM, reason,
                        AdsScriptAction.STATUS_PROPOSED));
            }
        }
        repository.saveAll(created);
        log.info("SCRIPT_ACTIONS_GENERATED owner={} created={}", owner, created.size());
        return Map.of("created", created.size(), "items", created);
    }

    // 出词流水线的否定词: 规则已自检过, 直接 APPROVED / pipeline negatives are self-checked, so they start APPROVED
    @Transactional
    public Map<String, Object> importNegatives(String adsOwnerParam, Long currentUserId, List<ImportItem> items) {
        String owner = attributionService.resolveOwnerForWrite(adsOwnerParam, currentUserId);
        Set<String> existing = existingKeys(repository.findByOwner(owner));
        List<AdsScriptAction> created = new ArrayList<>();
        int invalid = 0;
        for (ImportItem item : items == null ? List.<ImportItem>of() : items) {
            ParsedKeyword parsed = item == null ? null : parseKeyword(item.keyword(), item.matchType());
            if (parsed == null || !StringUtils.hasText(item.campaignName())) {
                invalid++;
                continue;
            }
            AdsScriptAction action = newAction(owner, item.campaignName().trim(), AdsScriptAction.TYPE_ADD_NEGATIVE,
                    parsed.text(), parsed.matchType(), AdsScriptAction.SOURCE_PIPELINE, "keyword pipeline negatives",
                    AdsScriptAction.STATUS_APPROVED);
            action.setApprovedAt(LocalDateTime.now());
            addIfNew(created, existing, action);
        }
        repository.saveAll(created);
        log.info("SCRIPT_ACTIONS_IMPORTED owner={} received={} created={} invalid={}",
                owner, items == null ? 0 : items.size(), created.size(), invalid);
        return Map.of("received", items == null ? 0 : items.size(), "created", created.size(), "invalid", invalid);
    }

    @Transactional
    public int approve(Collection<Long> ids, Long currentUserId) {
        return transition(ids, currentUserId, AdsScriptAction.STATUS_APPROVED,
                Set.of(AdsScriptAction.STATUS_PROPOSED, AdsScriptAction.STATUS_FAILED, AdsScriptAction.STATUS_REJECTED));
    }

    @Transactional
    public int reject(Collection<Long> ids, Long currentUserId) {
        return transition(ids, currentUserId, AdsScriptAction.STATUS_REJECTED,
                Set.of(AdsScriptAction.STATUS_PROPOSED, AdsScriptAction.STATUS_APPROVED, AdsScriptAction.STATUS_FAILED));
    }

    private int transition(Collection<Long> ids, Long currentUserId, String target, Set<String> allowedFrom) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        String scope = attributionService.resolveOwnerForRead(null, currentUserId);
        int changed = 0;
        for (AdsScriptAction action : repository.findAllById(ids)) {
            if (scope != null && !scope.equals(action.getAdsOwner())) {
                continue;
            }
            if (!allowedFrom.contains(action.getStatus())) {
                continue;
            }
            action.setStatus(target);
            action.setResultMessage(null);
            if (AdsScriptAction.STATUS_APPROVED.equals(target)) {
                action.setApprovedAt(LocalDateTime.now());
            }
            changed++;
        }
        log.info("SCRIPT_ACTIONS_TRANSITION target={} requested={} changed={}", target, ids.size(), changed);
        return changed;
    }

    // ---------- script side (api_key) ----------

    // 脚本一小时跑多次、Normal/Matrix 两份脚本可能同时在跑: 领走的操作在这段时间内不再下发, 避免重复执行;
    // 超时没回写的 (脚本中途失败) 下一次运行会重新拿到
    // Scripts run several times an hour and Normal/Matrix copies may overlap: a fetched action is not handed out
    // again within this window, so it never runs twice; actions without a result come back after the window
    static final int CLAIM_MINUTES = 15;

    static boolean claimable(LocalDateTime lastSeenAt, LocalDateTime now) {
        return lastSeenAt == null || !lastSeenAt.isAfter(now.minusMinutes(CLAIM_MINUTES));
    }

    // 旧脚本: 不带系列列表, 领走全部 / older scripts send no campaign list and claim everything
    @Transactional
    public List<Map<String, Object>> approvedForScript(String apiKey) {
        return claimForScript(apiKey, null);
    }

    // 脚本带上本账户的系列名, 只领这些系列的操作: 分账户安装时一个账户不会把别的账户的操作锁住
    // The script sends its account's campaign names and only claims those, so one account never locks another's actions
    @Transactional
    public List<Map<String, Object>> claimForScript(String apiKey, Collection<String> campaignNames) {
        User user = userService.getEnabledUserByApiKey(apiKey);
        LocalDateTime now = LocalDateTime.now();
        Set<String> campaigns = null;
        if (campaignNames != null) {
            campaigns = new HashSet<>();
            for (String name : campaignNames) {
                if (StringUtils.hasText(name)) {
                    campaigns.add(name.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        List<Map<String, Object>> result = new ArrayList<>();
        int claimed = 0;
        for (AdsScriptAction action : repository.findByAdsOwnerAndStatusOrderByIdAsc(
                user.getUserPhoneNumber(), AdsScriptAction.STATUS_APPROVED)) {
            if (campaigns != null && !campaigns.contains(action.getCampaignName().trim().toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (!claimable(action.getLastSeenAt(), now)) {
                claimed++;
                continue;
            }
            action.setLastSeenAt(now);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", action.getId());
            item.put("campaignName", action.getCampaignName());
            item.put("actionType", action.getActionType());
            item.put("keywordText", action.getKeywordText());
            item.put("matchType", action.getMatchType());
            result.add(item);
        }
        log.info("SCRIPT_ACTIONS_FETCHED owner={} campaigns={} count={} skippedClaimed={}", user.getUserPhoneNumber(),
                campaigns == null ? "all" : campaigns.size(), result.size(), claimed);
        return result;
    }

    // 预览模式只记录脚本"将会做什么", 状态保持 APPROVED / preview only records what the script would do
    @Transactional
    public Map<String, Object> applyResults(String apiKey, boolean preview, List<ScriptResult> results) {
        User user = userService.getEnabledUserByApiKey(apiKey);
        String owner = user.getUserPhoneNumber();
        Map<Long, ScriptResult> byId = new LinkedHashMap<>();
        for (ScriptResult result : results == null ? List.<ScriptResult>of() : results) {
            if (result != null && result.id() != null) {
                byId.put(result.id(), result);
            }
        }
        int updated = 0;
        LocalDateTime now = LocalDateTime.now();
        for (AdsScriptAction action : repository.findAllById(byId.keySet())) {
            if (!owner.equals(action.getAdsOwner()) || !AdsScriptAction.STATUS_APPROVED.equals(action.getStatus())) {
                continue;
            }
            ScriptResult result = byId.get(action.getId());
            String message = truncate(result.message(), 500);
            action.setLastSeenAt(now);
            if (preview) {
                action.setResultMessage("preview: " + (message == null ? "" : message));
            } else {
                String status = normalizeResultStatus(result.status());
                action.setStatus(status);
                action.setResultMessage(message);
                if (AdsScriptAction.STATUS_APPLIED.equals(status)) {
                    action.setAppliedAt(now);
                }
            }
            updated++;
        }
        log.info("SCRIPT_ACTIONS_RESULTS owner={} preview={} received={} updated={}", owner, preview, byId.size(), updated);
        return Map.of("received", byId.size(), "updated", updated, "preview", preview);
    }

    static String normalizeResultStatus(String status) {
        String value = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case AdsScriptAction.STATUS_APPLIED, AdsScriptAction.STATUS_SKIPPED -> value;
            default -> AdsScriptAction.STATUS_FAILED;
        };
    }

    // ---------- keyword helpers ----------

    // 支持带匹配符号的写法: [word] 精确, "word" 词组; 没符号时用 matchType, 默认词组
    // Accepts operator syntax: [word] exact, "word" phrase; otherwise matchType, default phrase
    static ParsedKeyword parseKeyword(String raw, String matchTypeHint) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String text = raw.trim();
        String matchType;
        if (text.length() > 2 && text.startsWith("[") && text.endsWith("]")) {
            matchType = AdsScriptAction.MATCH_EXACT;
            text = text.substring(1, text.length() - 1);
        } else if (text.length() > 2 && text.startsWith("\"") && text.endsWith("\"")) {
            matchType = AdsScriptAction.MATCH_PHRASE;
            text = text.substring(1, text.length() - 1);
        } else {
            matchType = AdsScriptAction.MATCH_EXACT.equalsIgnoreCase(String.valueOf(matchTypeHint).trim())
                    ? AdsScriptAction.MATCH_EXACT : AdsScriptAction.MATCH_PHRASE;
        }
        text = text.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (text.isEmpty() || text.length() > MAX_KEYWORD_CHARS || text.split(" ").length > MAX_KEYWORD_WORDS
                || text.matches(".*[\\[\\]\"].*")) {
            return null;
        }
        return new ParsedKeyword(text, matchType);
    }

    // 只有意图词生成否定词 (词组, 挡住所有带它的搜索). "非品牌搜索" 不生成: 12-14 第一批 68 条里 67 条是
    // 品牌拼写变体 (task rabb、uefy)、产品线 (oclip、delta 2、posturepedic) 或主力品牌词 ([nobl luggage] 230 次点击)
    // Only intent words become (phrase) negatives. "Not a brand search" no longer does: 67 of the first 68 were brand
    // misspellings, product lines or core brand terms; those stay visible in the daily review only
    static ParsedKeyword negativeFromCandidate(String term, String reason) {
        if (!StringUtils.hasText(reason) || !reason.startsWith(INTENT_PREFIX)) {
            return null;
        }
        return parseKeyword(reason.substring(INTENT_PREFIX.length()), AdsScriptAction.MATCH_PHRASE);
    }

    // 任何状态的同一条操作都算已存在: 被拒绝过的不再重复提议 / any status counts, rejected ones are not proposed again
    static String key(String owner, String campaign, String type, String keyword, String matchType) {
        return String.join("\u0000", owner == null ? "" : owner,
                campaign == null ? "" : campaign.trim().toLowerCase(Locale.ROOT), type,
                keyword == null ? "" : keyword.toLowerCase(Locale.ROOT), matchType == null ? "" : matchType);
    }

    private static Set<String> existingKeys(List<AdsScriptAction> actions) {
        Set<String> keys = new HashSet<>();
        for (AdsScriptAction a : actions) {
            keys.add(key(a.getAdsOwner(), a.getCampaignName(), a.getActionType(), a.getKeywordText(), a.getMatchType()));
        }
        return keys;
    }

    private static void addIfNew(List<AdsScriptAction> created, Set<String> existing, AdsScriptAction action) {
        if (existing.add(key(action.getAdsOwner(), action.getCampaignName(), action.getActionType(),
                action.getKeywordText(), action.getMatchType()))) {
            created.add(action);
        }
    }

    private static AdsScriptAction newAction(String owner, String campaign, String type, String keyword,
                                             String matchType, String source, String reason, String status) {
        AdsScriptAction action = new AdsScriptAction();
        action.setAdsOwner(owner);
        action.setCampaignName(campaign.trim());
        action.setActionType(type);
        action.setKeywordText(keyword);
        action.setMatchType(matchType);
        action.setSource(source);
        action.setReason(truncate(reason, 500));
        action.setStatus(status);
        return action;
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
