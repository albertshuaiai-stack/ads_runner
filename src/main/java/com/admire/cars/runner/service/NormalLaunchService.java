package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsNormalInfo;
import com.admire.cars.runner.repository.AdsCampaignCostRepository;
import com.admire.cars.runner.repository.AdsCampaignSnapshotRepository;
import com.admire.cars.runner.repository.AdsDailyStatRepository;
import com.admire.cars.runner.repository.AdsNormalInfoRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;

/**
 * Normal 任务"是否已在 Google Ads 投放过": 同名 campaign 的脚本上报出现曝光/点击/花费即标记, 之后不回退
 * Marks a normal task as launched once the Google Ads script reports impressions, clicks or cost for its campaign name
 */
@Slf4j
@Service
@Transactional
public class NormalLaunchService {

    private final AdsNormalInfoRepository adsNormalInfoRepository;
    private final AdsCampaignCostRepository campaignCostRepository;
    private final AdsDailyStatRepository dailyStatRepository;
    private final AdsCampaignSnapshotRepository snapshotRepository;

    public NormalLaunchService(AdsNormalInfoRepository adsNormalInfoRepository,
                               AdsCampaignCostRepository campaignCostRepository,
                               AdsDailyStatRepository dailyStatRepository,
                               AdsCampaignSnapshotRepository snapshotRepository) {
        this.adsNormalInfoRepository = adsNormalInfoRepository;
        this.campaignCostRepository = campaignCostRepository;
        this.dailyStatRepository = dailyStatRepository;
        this.snapshotRepository = snapshotRepository;
    }

    // 走实体保存而不是批量 update, 避免同一事务里已加载的任务实体保存时把标记覆盖回去
    // Entity saves instead of a bulk update so task entities already loaded in the transaction cannot overwrite the flag
    public int markLaunched(String adsOwner, String campaignName, String source) {
        if (!StringUtils.hasText(adsOwner) || !StringUtils.hasText(campaignName)) {
            return 0;
        }
        int marked = 0;
        for (AdsNormalInfo task : adsNormalInfoRepository.findByAdsOwnerAndCampainNameOrderByIdDesc(adsOwner, campaignName.trim())) {
            // 手动强制设置的不动 / tasks forced by hand are left alone
            if (Boolean.TRUE.equals(task.getGoogleAdsLaunched()) || Boolean.TRUE.equals(task.getGoogleAdsLaunchedManual())) {
                continue;
            }
            task.setGoogleAdsLaunched(Boolean.TRUE);
            adsNormalInfoRepository.save(task);
            marked++;
            log.info("NORMAL_GOOGLE_ADS_LAUNCHED adsId={} owner={} campaign={} source={}",
                    task.getId(), adsOwner, campaignName, source);
        }
        return marked;
    }

    // 恢复自动时重新判断: 任务自己的上报累计 + 同名历史 / back to auto: the task's own report totals plus same-name history
    @Transactional(readOnly = true)
    public boolean launchedFromReports(AdsNormalInfo task) {
        boolean ownReports = (task.getLastReportClicks() != null && task.getLastReportClicks() > 0)
                || (task.getLastReportCost() != null && task.getLastReportCost().signum() > 0);
        return ownReports || hasLaunchHistory(task.getAdsOwner(), task.getCampainName());
    }

    // 新建/重建同名任务时看历史上报: 删过任务再建、或先在 Google Ads 跑过的 campaign 直接算投放过
    // Report history for a new task: a campaign that already ran (e.g. the task was deleted and recreated) counts as launched
    @Transactional(readOnly = true)
    public boolean hasLaunchHistory(String adsOwner, String campaignName) {
        if (!StringUtils.hasText(adsOwner) || !StringUtils.hasText(campaignName)) {
            return false;
        }
        String name = campaignName.trim();
        return campaignCostRepository.existsByAdsOwnerAndCampaignNameAndLifetimeCostGreaterThan(adsOwner, name, BigDecimal.ZERO)
                || dailyStatRepository.hasActivity(adsOwner, name)
                || snapshotRepository.existsByAdsOwnerAndCampaignNameAndFirstSpendDateIsNotNull(adsOwner, name);
    }
}
