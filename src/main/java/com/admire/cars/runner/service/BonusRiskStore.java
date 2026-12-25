package com.admire.cars.runner.service;

import com.admire.cars.runner.entity.AdsNormalInfo;
import com.admire.cars.runner.entity.AdsNormalPostBack;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** All state is scoped to a single owner and BonusArrive offer, not a mutable campaign name. */
@Service
@RequiredArgsConstructor
public class BonusRiskStore {
    static final String PLATFORM = "*";
    record Hold(String scope, String state, String reason, long changedMs) {
        boolean locked() { return "LOCKED".equals(state); }
    }

    private final JdbcTemplate db;
    private final BonusRiskConfig settings;

    // Serialize callback, manual review and applied fetch for this owner. Never clear a hold on a read.
    void serialize(String owner) {
        db.update("""
                INSERT INTO ADS_BONUS_HOLD (ADS_OWNER,SCOPE_ID,HOLD_STATE,REASON,CHANGED_MS)
                VALUES (?, '*', 'CLEAR', '', 0) ON DUPLICATE KEY UPDATE SCOPE_ID = '*'
                """, owner);
    }

    Map<String, Hold> holds(String owner, boolean forUpdate) {
        return holds(owner, forUpdate, settings.forOwner(owner));
    }

    Map<String, Hold> holds(String owner, boolean forUpdate, BonusRiskSettings.Policy policy) {
        Map<String, Hold> result = new LinkedHashMap<>();
        db.query("""
                SELECT SCOPE_ID,HOLD_STATE,REASON,CHANGED_MS FROM ADS_BONUS_HOLD
                WHERE ADS_OWNER=? AND HOLD_STATE <> 'CLEAR'
                """ + (forUpdate ? " FOR UPDATE" : ""), rs -> {
            Hold h = new Hold(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4));
            result.put(h.scope(), h);
        }, owner);
        for (String offer : policy.getBlockedOffers()) {
            result.put(offer, new Hold(offer, "LOCKED", "Explicit exclusion", 0));
        }
        return result;
    }

    void save(String owner, Hold hold) {
        db.update("""
                INSERT INTO ADS_BONUS_HOLD (ADS_OWNER,SCOPE_ID,HOLD_STATE,REASON,CHANGED_MS) VALUES (?,?,?,?,?)
                ON DUPLICATE KEY UPDATE HOLD_STATE=?,REASON=?,CHANGED_MS=?
                """, owner, hold.scope(), hold.state(), hold.reason(), hold.changedMs(),
                hold.state(), hold.reason(), hold.changedMs());
    }

    // Called inside the order-update transaction, before the old status is overwritten.
    void onUpdate(AdsNormalPostBack before, AdsNormalPostBack after, long now) {
        // Same status buckets as the budget evaluation, so "Declined" or "Invalid" also count as rejections.
        if (!"PENDING".equals(AdsAdvisorService.statusBucket(before.getStatus()))
                || !"REJECTED".equals(AdsAdvisorService.statusBucket(after.getStatus()))
                || !"BonusArrive".equalsIgnoreCase(before.getAffiliateSite())
                || (StringUtils.hasText(after.getAffiliateSite()) && !"BonusArrive".equalsIgnoreCase(after.getAffiliateSite()))) {
            return;
        }
        String owner = before.getAdsOwner();
        String offer = StringUtils.hasText(before.getAdvertiserShopId())
                ? before.getAdvertiserShopId() : after.getAdvertiserShopId();
        if (!StringUtils.hasText(offer) && before.getNormalAdsId() != null) {
            var urls = db.queryForList("""
                    SELECT AFFILITE_URL FROM ADS_NORMAL_INFO WHERE ADS_OWNER=? AND ID=?
                    AND LOWER(PLATFORM_NAME)='bonusarrive'
                    """, String.class, owner, before.getNormalAdsId());
            if (!urls.isEmpty()) offer = PostBackAttributionService.offerIdOf(urls.get(0));
        }
        if (!StringUtils.hasText(offer) || PLATFORM.equals(offer)) return;
        var policy = settings.forOwner(owner);
        serialize(owner);
        // Locking reads see concurrent commits even under MySQL REPEATABLE READ.
        if (!db.queryForList("""
                SELECT EVENT_MS FROM ADS_BONUS_REJECTION
                WHERE ADS_OWNER=? AND OFFER_ID=? AND ORDER_NO=? FOR UPDATE
                """, Long.class, owner, offer, before.getOrderNo()).isEmpty()) return;
        db.update("INSERT INTO ADS_BONUS_REJECTION (ADS_OWNER,OFFER_ID,ORDER_NO,EVENT_MS) VALUES (?,?,?,?)",
                owner, offer, before.getOrderNo(), now);
        Hold old = holds(owner, true, policy).get(offer);
        if (old != null && old.locked()) return;
        var rejected = new HashSet<>(db.queryForList("""
                SELECT ORDER_NO FROM ADS_BONUS_REJECTION
                WHERE ADS_OWNER=? AND OFFER_ID=? AND EVENT_MS>? FOR UPDATE
                """, String.class, owner, offer, now - policy.getWindow().toMillis()));
        int count = rejected.size();
        String reason = "Pending -> Rejected: " + count;
        boolean locked;
        if (policy.getLockPercent() != null) {
            int pool = count + remainingPending(owner, offer, rejected);
            // The first rejection is always reviewable, even when it is the only order.
            locked = count >= 2 && BigDecimal.valueOf(100L * count)
                    .compareTo(policy.getLockPercent().multiply(BigDecimal.valueOf(pool))) >= 0;
            reason += "/" + pool + " (lock at " + policy.getLockPercent().toPlainString() + "%)";
        } else {
            locked = policy.getLockAfter() != null && count >= policy.getLockAfter();
        }
        locked &= policy.isEnabled();
        save(owner, new Hold(offer, locked ? "LOCKED" : "PAUSED",
                reason + " in " + policy.getWindow(), now));
    }

    private int remainingPending(String owner, String offer, Set<String> rejected) {
        // onUpdate runs before the current order is written. Exclude it and any replayed order by ID.
        Set<String> remaining = new HashSet<>();
        db.query("""
                SELECT p.ORDER_NO, p.ADVERTISER_SHOP_ID, t.AFFILITE_URL, p.STATUS
                FROM ADS_NORMAL_POST_BACK p LEFT JOIN ADS_NORMAL_INFO t
                ON t.ID=p.NORMAL_ADS_ID AND t.ADS_OWNER=p.ADS_OWNER AND LOWER(t.PLATFORM_NAME)='bonusarrive'
                WHERE p.ADS_OWNER=? AND LOWER(p.AFFILIATE_SITE)='bonusarrive'
                AND (p.ADVERTISER_SHOP_ID=? OR p.ADVERTISER_SHOP_ID IS NULL OR p.ADVERTISER_SHOP_ID='')
                """, rs -> {
            if (!"PENDING".equals(AdsAdvisorService.statusBucket(rs.getString(4)))) return;
            String id = rs.getString(1);
            String shop = rs.getString(2);
            if (!StringUtils.hasText(shop)) shop = PostBackAttributionService.offerIdOf(rs.getString(3));
            if (offer.equals(shop) && StringUtils.hasText(id) && !rejected.contains(id)) remaining.add(id);
        }, owner, offer);
        return remaining.size();
    }

    // A review is not an enable instruction. Fresh spend/commission data must still pass on the next applied run.
    @Transactional
    public void review(String owner, String scope, long changedMs) {
        serialize(owner);
        Hold old = holds(owner, true).get(scope);
        if (old == null || !"PAUSED".equals(old.state()) || changedMs != old.changedMs()) {
            throw new IllegalArgumentException("Only a current temporary hold can be reviewed");
        }
        save(owner, new Hold(scope, "REVIEWED", old.reason(), System.currentTimeMillis()));
    }

    void checkLaunch(AdsNormalInfo task) {
        if (!"BonusArrive".equalsIgnoreCase(task.getPlatformName())) return;
        var policy = settings.forOwner(task.getAdsOwner());
        if (!policy.isEnabled()) return;
        String offer = PostBackAttributionService.offerIdOf(task.getAffiliteUrl());
        if (policy.getCapitalPlan() != null && policy.getCapitalPlan().offers().stream()
                .noneMatch(row -> row.offerId().equals(offer))) {
            throw new IllegalArgumentException("Add a capital plan before launching this BonusArrive offer");
        }
        Map<String, Hold> active = holds(task.getAdsOwner(), false, policy);
        if (active.containsKey(PLATFORM) || active.containsKey(offer)
                || (offer == null && !active.isEmpty())) {
            throw new IllegalArgumentException("BonusArrive risk hold: cannot create or activate this offer");
        }
    }
}
