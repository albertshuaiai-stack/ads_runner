package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.ShiftLink;
import com.admire.cars.runner.entity.User;
import com.admire.cars.runner.util.AffiliateUrlUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
public class AdsApiConsumeService {

    private static final String MATRIX_ADS_TYPE = "Matrix";
    private static final String NORMAL_ADS_TYPE = "Normal";
    // 无可用链时回退裸落地页占位符, 避免最后一条链被过度点击 / bare landing page when no link is available
    private static final String BARE_LANDING_TEMPLATE = "{lpurl}";

    private final UserService userService;

    private final ShiftLinkConsumeAsyncService shiftLinkConsumeAsyncService;

    private final ShiftLinkRotationHelper rotationHelper;

    public AdsApiConsumeService(
            UserService userService,
            ShiftLinkConsumeAsyncService shiftLinkConsumeAsyncService,
            ShiftLinkRotationHelper rotationHelper) {
        this.userService = userService;
        this.shiftLinkConsumeAsyncService = shiftLinkConsumeAsyncService;
        this.rotationHelper = rotationHelper;
    }

    @Transactional(readOnly = true)
    public String consumeMatrixAds(String campaignName, String apiKey) {
        return consume(campaignName, apiKey, MATRIX_ADS_TYPE);
    }

    @Transactional(readOnly = true)
    public String consumeNormalAds(String campaignName, String apiKey) {
        return consume(campaignName, apiKey, NORMAL_ADS_TYPE);
    }

    // 两种类型同一套规则: 取当前在用的链生成模板; 拉取不消耗点击, 消耗只由点击上报推进
    // Same rule for both types; fetching never consumes, only click reports move rotation forward
    private String consume(String campaignName, String apiKey, String adsType) {
        if (!StringUtils.hasText(campaignName)) {
            throw new IllegalArgumentException("campaignName is required");
        }

        User user = userService.getEnabledUserByApiKey(apiKey);
        String normalizedCampaignName = campaignName.trim();
        String adsOwner = user.getUserPhoneNumber();

        List<ShiftLink> links = rotationHelper.loadPool(adsOwner, normalizedCampaignName, adsType);
        Optional<ShiftLink> selected = rotationHelper.selectForTemplate(
                links, rotationHelper.capacity(adsType), MATRIX_ADS_TYPE.equals(adsType));
        if (selected.isEmpty()) {
            // 链全部用完时回退裸落地页, 不再复用最后一条链 / all links exhausted, fall back to bare landing page
            log.warn("no available shift link type={} campaign={} owner={}, fallback to bare lpurl",
                    adsType, normalizedCampaignName, adsOwner);
            return BARE_LANDING_TEMPLATE;
        }

        ShiftLink selectedLink = selected.get();
        String shiftLink = buildTrackingTemplate(selectedLink);
        shiftLinkConsumeAsyncService.recordLogOnly(selectedLink.getId());
        return shiftLink;
    }

    // 生成跟踪模板: 优先用库里 landingPageUrl 在 fullUrl 定位(保住 ?url={lpurl} 这类参数值落地页),
    // 失配(历史脏数据: 品牌官网带斜杠 vs 联盟链接无斜杠)时退回从 fullUrl 推导, 不再 fail-fast 报 400。
    // Prefer the stored landingPageUrl so query-parameter landing pages keep working; fall back to
    // deriving from fullUrl when the stored value is stale (trailing-slash mismatch), instead of HTTP 400.
    private String buildTrackingTemplate(ShiftLink selectedLink) {
        String fullUrl = selectedLink.getFullUrl();
        String storedLanding = selectedLink.getLandingPageUrl();
        // 库里 landing 失配/为空 -> 走兜底。打 WARN 标出哪些 offer 之前数据有问题、现在已被兜底处理
        // log the offers whose stored landing base is stale so we can see which ones the fallback is fixing
        if (!AffiliateUrlUtil.landingBaseMatches(fullUrl, storedLanding)) {
            log.warn("TRACKING_TEMPLATE_LANDING_FALLBACK shiftLinkId={} adsName={} adsOwner={} "
                            + "storedLanding={} derivedLanding={} fullUrl={}",
                    selectedLink.getId(), selectedLink.getAdsName(), selectedLink.getAdsOwner(),
                    storedLanding, AffiliateUrlUtil.landingBase(fullUrl), fullUrl);
        }
        String template = AffiliateUrlUtil.buildTrackingTemplate(fullUrl, storedLanding);
        if (template.equals("{lpurl}")) {
            log.warn("TRACKING_TEMPLATE_BARE_LPURL shiftLinkId={} adsName={} fullUrl={}",
                    selectedLink.getId(), selectedLink.getAdsName(), fullUrl);
        }
        return template;
    }

}
