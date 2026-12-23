package com.admire.cars.runner.service;

import com.admire.cars.runner.constant.Constant;
import com.admire.cars.runner.entity.AdsNormalInfo;
import com.admire.cars.runner.entity.User;
import com.admire.cars.runner.event.AdsAutoTaskAction;
import com.admire.cars.runner.event.AdsAutoTaskRegistrationEvent;
import com.admire.cars.runner.repository.AdsNormalInfoRepository;
import com.admire.cars.runner.repository.UserRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
@Transactional
public class AdsNormalInfoService {

    // 大小写不敏感匹配 subid= / sub_id= 两种写法, 统一成 subid={subid}; 不误伤 sub2id= / match both spellings, keep sub2id= untouched
    private static final Pattern SUBID_PARAM_PATTERN =
            Pattern.compile("[?&](?:subid|sub_id)=([^&]*)", Pattern.CASE_INSENSITIVE);

    // sub2id 家族: sub2id / sub_id2 / subid2 / the sub2id family of param spellings
    private static final Pattern SUB2ID_PARAM_PATTERN =
            Pattern.compile("[?&](?:sub2id|sub_id2|subid2)=([^&]*)", Pattern.CASE_INSENSITIVE);

    // ADS_NORMAL_INFO.AFFILITE_URL 列长 / column length
    static final int AFFILIATE_URL_MAX = 512;

    private final AdsNormalInfoRepository adsNormalInfoRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final NormalLaunchService normalLaunchService;
    private final BonusRiskStore riskStore;

    // 列表可排序的字段, 空值总排最后 / sortable list fields; empty values always go last
    public static final java.util.Set<String> SORTABLE_FIELDS = java.util.Set.of("overallRank", "platformRank", "googleAdsLaunched");

    public AdsNormalInfoService(
            AdsNormalInfoRepository adsNormalInfoRepository,
            UserRepository userRepository,
            ApplicationEventPublisher eventPublisher,
            NormalLaunchService normalLaunchService,
            BonusRiskStore riskStore) {
        this.adsNormalInfoRepository = adsNormalInfoRepository;
        this.userRepository = userRepository;
        this.eventPublisher = eventPublisher;
        this.normalLaunchService = normalLaunchService;
        this.riskStore = riskStore;
    }

    public AdsNormalInfo create(AdsNormalInfo adsNormalInfo, Long currentUserId) {
        adsNormalInfo.setAdsOwner(resolveAdsOwner(currentUserId));
        validateAndNormalize(adsNormalInfo);
        riskStore.checkLaunch(adsNormalInfo);
        adsNormalInfo.setOverallRank(normalizeRank(adsNormalInfo.getOverallRank()));
        adsNormalInfo.setPlatformRank(normalizeRank(adsNormalInfo.getPlatformRank()));
        if (adsNormalInfo.getOverallRank() != null || adsNormalInfo.getPlatformRank() != null) {
            adsNormalInfo.setRankUpdateDate(LocalDateTime.now());
        }
        adsNormalInfo.setGoogleAdsLaunchedManual(Boolean.FALSE);
        adsNormalInfo.setGoogleAdsLaunched(
                normalLaunchService.hasLaunchHistory(adsNormalInfo.getAdsOwner(), adsNormalInfo.getCampainName()));
        applyLaunchMode(adsNormalInfo, adsNormalInfo.getGoogleAdsLaunchedMode());
        adsNormalInfo.setCreateDate(LocalDateTime.now());
        AdsNormalInfo saved = adsNormalInfoRepository.save(adsNormalInfo);
        publishAutoTaskRegistration(saved);
        return saved;
    }

    @Transactional(readOnly = true)
    public AdsNormalInfo getById(Long id) {
        return adsNormalInfoRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("ADS_NORMAL_INFO not found: " + id));
    }

    // sortBy 为 SORTABLE_FIELDS 之一时按它排序 (空值最后, 再按 id 倒序), pageable 不应再带排序
    // With a SORTABLE_FIELDS sortBy the list is ordered by it (empty last, then id desc); pageable should be unsorted
    public Page<AdsNormalInfo> search(String campainName, String platformName, String status, String adsOwner, Long currentUserId,
                                      String sortBy, String sortDir, Pageable pageable) {
        User currentUser = getCurrentUser(currentUserId);
        boolean admin = isAdmin(currentUser);
        String scopedAdsOwner = admin ? adsOwner : currentUser.getUserPhoneNumber();
        String sortField = sortBy != null && SORTABLE_FIELDS.contains(sortBy) ? sortBy : null;
        boolean ascending = !"desc".equalsIgnoreCase(sortDir);
        Specification<AdsNormalInfo> specification = (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            // count 查询不能带 order by / the count query must not be ordered
            if (sortField != null && query.getResultType() != Long.class && query.getResultType() != long.class) {
                jakarta.persistence.criteria.Path<Object> path = root.get(sortField);
                query.orderBy(
                        criteriaBuilder.asc(criteriaBuilder.selectCase().when(criteriaBuilder.isNull(path), 1).otherwise(0)),
                        ascending ? criteriaBuilder.asc(path) : criteriaBuilder.desc(path),
                        criteriaBuilder.desc(root.get("id")));
            }

            if (StringUtils.hasText(campainName)) {
                predicates.add(criteriaBuilder.like(
                        criteriaBuilder.lower(root.get("campainName")),
                        "%" + campainName.toLowerCase() + "%"));
            }
            if (StringUtils.hasText(platformName)) {
                predicates.add(criteriaBuilder.equal(
                        criteriaBuilder.lower(root.get("platformName")),
                        platformName.toLowerCase()));
            }
            if (StringUtils.hasText(status)) {
                predicates.add(criteriaBuilder.equal(
                        criteriaBuilder.lower(root.get("status")),
                        status.toLowerCase()));
            }
            if (StringUtils.hasText(scopedAdsOwner)) {
                predicates.add(criteriaBuilder.equal(
                        criteriaBuilder.lower(root.get("adsOwner")),
                        scopedAdsOwner.toLowerCase()));
            }

            return predicates.isEmpty()
                    ? criteriaBuilder.conjunction()
                    : criteriaBuilder.and(predicates.toArray(new Predicate[0]));
        };

        return adsNormalInfoRepository.findAll(specification, pageable);
    }

    public AdsNormalInfo update(Long id, AdsNormalInfo updateData, Long currentUserId) {
        AdsNormalInfo existing = getById(id);

        if (updateData.getCampainName() != null) {
            existing.setCampainName(updateData.getCampainName());
        }
        if (updateData.getCampainCountry() != null) {
            existing.setCampainCountry(updateData.getCampainCountry());
        }
        if (updateData.getPlatformName() != null) {
            existing.setPlatformName(updateData.getPlatformName());
        }
        if (updateData.getAffiliteUrl() != null) {
            existing.setAffiliteUrl(updateData.getAffiliteUrl());
        }
        if (updateData.getLandingPageUrl() != null) {
            existing.setLandingPageUrl(updateData.getLandingPageUrl());
        }
        if (updateData.getDynamicProxyInfo() != null) {
            existing.setDynamicProxyInfo(updateData.getDynamicProxyInfo());
        }
        if (updateData.getDynamicProxyInfoBackup() != null) {
            existing.setDynamicProxyInfoBackup(updateData.getDynamicProxyInfoBackup());
        }
        if (updateData.getIntervalTime() != null) {
            existing.setIntervalTime(updateData.getIntervalTime());
        }
        if (updateData.getStatus() != null) {
            existing.setStatus(updateData.getStatus());
        }
        // 0 或负数表示清空排名 / zero or negative clears the rank
        if (updateData.getOverallRank() != null || updateData.getPlatformRank() != null) {
            if (updateData.getOverallRank() != null) {
                existing.setOverallRank(normalizeRank(updateData.getOverallRank()));
            }
            if (updateData.getPlatformRank() != null) {
                existing.setPlatformRank(normalizeRank(updateData.getPlatformRank()));
            }
            existing.setRankUpdateDate(LocalDateTime.now());
        }
        existing.setAdsOwner(resolveAdsOwner(currentUserId));
        applyLaunchMode(existing, updateData.getGoogleAdsLaunchedMode());

        validateAndNormalize(existing);
        if ("RUNNING".equalsIgnoreCase(existing.getStatus())) {
            riskStore.checkLaunch(existing);
        }
        existing.setUpdateDate(LocalDateTime.now());
        AdsNormalInfo saved = adsNormalInfoRepository.save(existing);
        publishAutoTaskRegistration(saved);
        return saved;
    }

    public record RankUpdate(Long id, Integer overallRank, Integer platformRank) {
    }

    public record RankUpdateResult(int updated, List<Long> notFound) {
    }

    // 只改排名, 不动负责人和 Quartz 任务; null / 0 清空排名; 非管理员只能改自己的任务
    // Ranks only: owner and Quartz trigger untouched; null / 0 clears; non-admins can only touch their own tasks
    public RankUpdateResult updateRanks(List<RankUpdate> updates, Long currentUserId) {
        User currentUser = getCurrentUser(currentUserId);
        boolean admin = isAdmin(currentUser);
        List<Long> notFound = new ArrayList<>();
        int updated = 0;
        LocalDateTime now = LocalDateTime.now();
        for (RankUpdate update : updates == null ? List.<RankUpdate>of() : updates) {
            if (update == null || update.id() == null) {
                continue;
            }
            AdsNormalInfo task = adsNormalInfoRepository.findById(update.id()).orElse(null);
            if (task == null || (!admin && !currentUser.getUserPhoneNumber().equalsIgnoreCase(task.getAdsOwner()))) {
                notFound.add(update.id());
                continue;
            }
            task.setOverallRank(normalizeRank(update.overallRank()));
            task.setPlatformRank(normalizeRank(update.platformRank()));
            task.setRankUpdateDate(now);
            adsNormalInfoRepository.save(task);
            updated++;
        }
        log.info("NORMAL_RANK_UPDATE user={} requested={} updated={} notFound={}",
                currentUser.getUserPhoneNumber(), updates == null ? 0 : updates.size(), updated, notFound);
        return new RankUpdateResult(updated, notFound);
    }

    // YES / NO 强制设置, 之后上报不再改; AUTO 取消强制并按上报重新判断; 为空不改
    // YES / NO force the flag and reports stop changing it; AUTO drops the override and re-derives it; empty leaves it as is
    private void applyLaunchMode(AdsNormalInfo task, String mode) {
        if (!StringUtils.hasText(mode)) {
            return;
        }
        switch (mode.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "YES" -> {
                task.setGoogleAdsLaunchedManual(Boolean.TRUE);
                task.setGoogleAdsLaunched(Boolean.TRUE);
            }
            case "NO" -> {
                task.setGoogleAdsLaunchedManual(Boolean.TRUE);
                task.setGoogleAdsLaunched(Boolean.FALSE);
            }
            case "AUTO" -> {
                task.setGoogleAdsLaunchedManual(Boolean.FALSE);
                task.setGoogleAdsLaunched(normalLaunchService.launchedFromReports(task));
            }
            default -> throw new IllegalArgumentException("googleAdsLaunchedMode must be AUTO, YES or NO");
        }
        log.info("NORMAL_GOOGLE_ADS_LAUNCHED_MODE adsId={} campaign={} mode={} launched={}",
                task.getId(), task.getCampainName(), mode, task.getGoogleAdsLaunched());
    }

    private static Integer normalizeRank(Integer rank) {
        return rank == null || rank <= 0 ? null : rank;
    }

    public void delete(Long id) {
        AdsNormalInfo existing = getById(id);
        publishAutoTaskDelete(existing);
        adsNormalInfoRepository.delete(existing);
    }

    private void validateAndNormalize(AdsNormalInfo adsNormalInfo) {
        if (adsNormalInfo == null) {
            throw new IllegalArgumentException("ADS_NORMAL_INFO is required");
        }
        if (!StringUtils.hasText(adsNormalInfo.getCampainName())) {
            throw new IllegalArgumentException("campainName is required");
        }
        if (!StringUtils.hasText(adsNormalInfo.getCampainCountry())) {
            throw new IllegalArgumentException("campainCountry is required");
        }
        if (!StringUtils.hasText(adsNormalInfo.getPlatformName())) {
            throw new IllegalArgumentException("platformName is required");
        }
        if (!StringUtils.hasText(adsNormalInfo.getAdsOwner())) {
            throw new IllegalArgumentException("adsOwner is required");
        }

        User owner = userRepository.findByUserPhoneNumber(adsNormalInfo.getAdsOwner().trim())
                .orElseThrow(() -> new IllegalArgumentException("ADS_USER not found by phone number: " + adsNormalInfo.getAdsOwner()));

        adsNormalInfo.setPlatformName(adsNormalInfo.getPlatformName().trim());
        adsNormalInfo.setAdsOwner(owner.getUserPhoneNumber());
        adsNormalInfo.setCampainName(adsNormalInfo.getCampainName().trim());
        adsNormalInfo.setCampainCountry(adsNormalInfo.getCampainCountry().trim());
        adsNormalInfo.setStatus(normalizeStatus(adsNormalInfo.getStatus()));

        if (adsNormalInfo.getCampainName().length() > 32) {
            throw new IllegalArgumentException("campainName must be at most 32 characters");
        }
        if (adsNormalInfo.getCampainCountry().length() > 8) {
            throw new IllegalArgumentException("campainCountry must be at most 8 characters");
        }
        if (adsNormalInfo.getPlatformName().length() > 32) {
            throw new IllegalArgumentException("platformName must be at most 32 characters");
        }
        if (adsNormalInfo.getAffiliteUrl() != null && adsNormalInfo.getAffiliteUrl().length() > AFFILIATE_URL_MAX) {
            throw new IllegalArgumentException("affiliteUrl must be at most " + AFFILIATE_URL_MAX + " characters");
        }
        if (adsNormalInfo.getLandingPageUrl() != null && adsNormalInfo.getLandingPageUrl().length() > 128) {
            throw new IllegalArgumentException("landingPageUrl must be at most 128 characters");
        }
        if (adsNormalInfo.getDynamicProxyInfo() != null && adsNormalInfo.getDynamicProxyInfo().length() > 256) {
            throw new IllegalArgumentException("dynamicProxyInfo must be at most 256 characters");
        }
        if (adsNormalInfo.getDynamicProxyInfoBackup() != null && adsNormalInfo.getDynamicProxyInfoBackup().length() > 256) {
            throw new IllegalArgumentException("dynamicProxyInfoBackup must be at most 256 characters");
        }
        if (adsNormalInfo.getStatus().length() > 16) {
            throw new IllegalArgumentException("status must be at most 16 characters");
        }
        adsNormalInfo.setAffiliteUrl(ensureSubIdPlaceholder(adsNormalInfo.getAffiliteUrl()));
    }

    // 联盟链接必须带 subid={subid}: 已有 subid= 的把值换成占位符并去重, 完全没有的追加; 避免 subid= 与 subid={subid} 并存
    // The affiliate URL must carry subid={subid}: rewrite an existing subid= value into the placeholder, drop duplicates, append when missing
    static String ensureSubIdPlaceholder(String url) {
        if (!StringUtils.hasText(url)) {
            return url;
        }
        Matcher matcher = SUBID_PARAM_PATTERN.matcher(url);
        List<int[]> spans = new ArrayList<>();
        String firstValue = null;
        while (matcher.find()) {
            spans.add(new int[]{matcher.start(), matcher.end(), matcher.start(1), matcher.end(1)});
            if (firstValue == null) {
                firstValue = url.substring(matcher.start(1), matcher.end(1));
            }
        }
        String normalized;
        if (spans.isEmpty()) {
            String appended = url + (url.contains("?") ? "&" : "?") + "subid={subid}";
            normalized = appended.length() <= AFFILIATE_URL_MAX ? appended : url;
        } else {
            StringBuilder rebuilt = new StringBuilder(url);
            // 从后往前删多余的 subid= 参数, 再把第一处统一成小写 subid={subid} / drop duplicates, then normalize the first to lowercase subid={subid}
            for (int i = spans.size() - 1; i >= 1; i--) {
                rebuilt.delete(spans.get(i)[0], spans.get(i)[1]);
            }
            String normalizedToken = url.charAt(spans.get(0)[0]) + "subid={subid}";
            rebuilt.replace(spans.get(0)[0], spans.get(0)[1], normalizedToken);
            String result = rebuilt.toString();
            normalized = result.length() <= AFFILIATE_URL_MAX ? result : url;
        }
        return ensureSub2IdPlaceholder(normalized);
    }

    // sub2id 冗余位: 空/占位符的统一成 sub2id={subid}(运行时填同一个 clickId), 没有 sub2id 的补上;
    // 有业务值(如 {adid} 任务标记)的不动
    // Mirror slot: normalize empty/placeholder sub2id into sub2id={subid} and append when absent; real values stay
    static String ensureSub2IdPlaceholder(String url) {
        if (!StringUtils.hasText(url)) {
            return url;
        }
        Matcher matcher = SUB2ID_PARAM_PATTERN.matcher(url);
        List<int[]> spans = new ArrayList<>();
        String firstValue = null;
        while (matcher.find()) {
            spans.add(new int[]{matcher.start(), matcher.end(), matcher.start(1), matcher.end(1)});
            if (firstValue == null) {
                firstValue = url.substring(matcher.start(1), matcher.end(1));
            }
        }
        if (spans.isEmpty()) {
            String appended = url + (url.contains("?") ? "&" : "?") + "sub2id={subid}";
            return appended.length() <= AFFILIATE_URL_MAX ? appended : url;
        }
        StringBuilder rebuilt = new StringBuilder(url);
        // 从后往前删多余的 sub2id= 参数 / drop duplicates from the tail
        for (int i = spans.size() - 1; i >= 1; i--) {
            rebuilt.delete(spans.get(i)[0], spans.get(i)[1]);
        }
        String value = firstValue == null ? "" : firstValue.trim();
        boolean blank = value.isEmpty()
                || "{subid}".equalsIgnoreCase(value)
                || "{subid2}".equalsIgnoreCase(value);
        if (blank) {
            String normalizedToken = url.charAt(spans.get(0)[0]) + "sub2id={subid}";
            rebuilt.replace(spans.get(0)[0], spans.get(0)[1], normalizedToken);
        }
        String normalized = rebuilt.toString();
        return normalized.length() <= AFFILIATE_URL_MAX ? normalized : url;
    }

    private String normalizeStatus(String status) {
        String normalized = StringUtils.hasText(status) ? status.trim().toUpperCase() : "RUNNING";
        if (!"PAUSED".equals(normalized) && !"RUNNING".equals(normalized)) {
            throw new IllegalArgumentException("status must be PAUSED or RUNNING");
        }
        return normalized;
    }

    private void publishAutoTaskRegistration(AdsNormalInfo saved) {
        Long intervalTime = saved.getIntervalTime();
        if (intervalTime == null) {
            return;
        }
        if (intervalTime <= 0) {
            throw new IllegalArgumentException("intervalTime must be greater than 0");
        }

        eventPublisher.publishEvent(new AdsAutoTaskRegistrationEvent(
                AdsAutoTaskAction.UPSERT,
                saved.getId(),
                saved.getAdsOwner(),
                Constant.ADS_TYPE_NORMAL,
                intervalTime,
                saved.getStatus(),
                saved.getCampainCountry(),
                saved.getPlatformName(),
                saved.getCampainName()));
    }

    private void publishAutoTaskDelete(AdsNormalInfo existing) {
        eventPublisher.publishEvent(new AdsAutoTaskRegistrationEvent(
                AdsAutoTaskAction.DELETE,
                existing.getId(),
                existing.getAdsOwner(),
                Constant.ADS_TYPE_NORMAL,
                existing.getIntervalTime(),
                existing.getStatus(),
                existing.getCampainCountry(),
                existing.getPlatformName(),
                existing.getCampainName()));
    }

    private String resolveAdsOwner(Long currentUserId) {
        return getCurrentUser(currentUserId).getUserPhoneNumber();
    }

    private User getCurrentUser(Long currentUserId) {
        return userRepository.findById(currentUserId)
                .orElseThrow(() -> new IllegalArgumentException("ADS_USER not found by id: " + currentUserId));
    }

    private boolean isAdmin(User user) {
        return user.getUserRole() != null
                && java.util.Arrays.stream(user.getUserRole().split(","))
                .map(String::trim)
                .anyMatch(role -> "admin".equalsIgnoreCase(role));
    }
}
