package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsClickHit;
import com.admire.cars.runner.entity.AdsClickTrack;
import com.admire.cars.runner.entity.AdsNormalInfo;
import com.admire.cars.runner.entity.ShiftLink;
import com.admire.cars.runner.repository.AdsClickHitRepository;
import com.admire.cars.runner.repository.AdsClickTrackRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 点击ID台账: 记录每个生成的 subid 属于哪个 normaltask, 并统计真实点击
 * Click id ledger: binds every generated subid to a normal task and counts real hits
 */
@Slf4j
@Service
public class AdsClickTrackService {

    private final AdsClickTrackRepository adsClickTrackRepository;
    private final AdsClickHitRepository adsClickHitRepository;

    public AdsClickTrackService(AdsClickTrackRepository adsClickTrackRepository,
                                AdsClickHitRepository adsClickHitRepository) {
        this.adsClickTrackRepository = adsClickTrackRepository;
        this.adsClickHitRepository = adsClickHitRepository;
    }

    // /api/click 每次命中记一行 gclid + 关键词; 宏没被 Google 替换时 (原样 {gclid}) 当空值
    // One row per /api/click hit with gclid and keyword; unreplaced macros such as {gclid} are stored as empty
    @Transactional
    public void recordHit(AdsClickTrack track, String gclid, String keyword, String matchType,
                          String network, String device) {
        AdsClickHit hit = new AdsClickHit();
        hit.setClickId(track.getClickId());
        hit.setAdsOwner(track.getAdsOwner());
        hit.setNormalAdsId(track.getNormalAdsId());
        hit.setCampaignName(track.getCampainName());
        hit.setGclid(macroValue(gclid, 255));
        hit.setKeyword(macroValue(keyword, 255));
        hit.setMatchType(macroValue(matchType, 16));
        hit.setNetwork(macroValue(network, 16));
        hit.setDevice(macroValue(device, 16));
        hit.setHitTime(LocalDateTime.now());
        adsClickHitRepository.save(hit);
        log.info("CLICK_HIT_RECORDED clickId={} normalAdsId={} keyword={} matchType={} hasGclid={}",
                hit.getClickId(), hit.getNormalAdsId(), hit.getKeyword(), hit.getMatchType(), hit.getGclid() != null);
    }

    static String macroValue(String value, int max) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return null;
        }
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    // 生成 ShiftLink 时落一条点击ID / persist the click id when a shift link is generated
    @Transactional
    public AdsClickTrack recordIssued(String clickId, AdsNormalInfo ads, ShiftLink link, String affiliateUrl) {
        if (!StringUtils.hasText(clickId) || ads == null || link == null) {
            log.warn("CLICK_TRACK_SKIP clickId={} adsId={} linkId={}",
                    clickId, ads == null ? null : ads.getId(), link == null ? null : link.getId());
            return null;
        }
        String normalized = clickId.trim();
        AdsClickTrack track = adsClickTrackRepository.findByClickId(normalized).orElseGet(AdsClickTrack::new);
        track.setClickId(normalized);
        track.setNormalAdsId(ads.getId());
        track.setShiftLinkId(link.getId());
        track.setCampainName(ads.getCampainName());
        track.setPlatformName(ads.getPlatformName());
        track.setAdsOwner(ads.getAdsOwner());
        track.setAffiliateUrl(affiliateUrl);
        track.setFullUrl(link.getFullUrl());
        track.setLandingPageUrl(link.getLandingPageUrl());
        AdsClickTrack saved = adsClickTrackRepository.save(track);
        log.info("CLICK_TRACK_ISSUED clickId={} normalAdsId={} shiftLinkId={} campaign={} owner={}",
                normalized, ads.getId(), link.getId(), ads.getCampainName(), ads.getAdsOwner());
        return saved;
    }

    // 换链启用该链时记上线时间, 用于估算订单点击时间 / record when rotation put the link live, used to estimate click time
    @Transactional
    public void markActivated(Long shiftLinkId, LocalDateTime at) {
        if (shiftLinkId == null) {
            return;
        }
        for (AdsClickTrack track : adsClickTrackRepository.findByShiftLinkId(shiftLinkId)) {
            track.setActivatedAt(at);
            adsClickTrackRepository.save(track);
            log.info("CLICK_TRACK_ACTIVATED clickId={} shiftLinkId={} at={}", track.getClickId(), shiftLinkId, at);
        }
    }

    // 点击上报显示该链用完时记时间和冻结的点击数 / record the used-up time and the frozen link clicks
    @Transactional
    public void markUsedUp(Long shiftLinkId, long linkClicks, LocalDateTime at) {
        if (shiftLinkId == null) {
            return;
        }
        for (AdsClickTrack track : adsClickTrackRepository.findByShiftLinkId(shiftLinkId)) {
            track.setUsedUpAt(at);
            track.setLinkClicks(linkClicks);
            adsClickTrackRepository.save(track);
            log.info("CLICK_TRACK_USED_UP clickId={} shiftLinkId={} linkClicks={} at={}",
                    track.getClickId(), shiftLinkId, linkClicks, at);
        }
    }

    // /api/click 命中时累加真实点击 / count a real hit when the click redirect endpoint is used
    @Transactional
    public Optional<AdsClickTrack> recordRealClick(String clickId) {
        if (!StringUtils.hasText(clickId)) {
            return Optional.empty();
        }
        Optional<AdsClickTrack> found = adsClickTrackRepository.findByClickId(clickId.trim());
        found.ifPresent(track -> {
            long current = track.getClickCount() == null ? 0L : track.getClickCount();
            track.setClickCount(current + 1);
            track.setLastClickTime(LocalDateTime.now());
            adsClickTrackRepository.save(track);
            log.info("CLICK_TRACK_HIT clickId={} normalAdsId={} clickCount={}",
                    track.getClickId(), track.getNormalAdsId(), current + 1);
        });
        if (found.isEmpty()) {
            log.warn("CLICK_TRACK_UNKNOWN clickId={}", clickId.trim());
        }
        return found;
    }
}
