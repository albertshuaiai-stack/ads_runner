package com.admire.cars.runner.dto;

import com.admire.cars.runner.entity.AdsNormalPostBack;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Postback 订单列表行: 订单原字段 + offer ID + 平台未回传点击时间时的估算值
 * Postback order row: raw order fields plus the offer id and an estimated click time when the network sends none
 */
@Getter
@Setter
public class PostBackOrderView {

    @JsonUnwrapped
    private final AdsNormalPostBack order;

    // 归因任务 Affiliate Url 里的 ad= (BonusArrive offer ID) / ad= of the attributed task's affiliate url
    private String offerId;

    // NETWORK=平台回传; NETWORK_ORDER_TIME=平台回传但等于下单时间且没有点击ID可估算; LINK_ACTIVATED=按链上线时间; LINK_CREATED=链上线时间未记录, 按链生成时间(上线略晚于此)
    // NETWORK = sent by the network; LINK_ACTIVATED = link go-live time; LINK_CREATED = go-live not recorded, link creation time
    private String clickTimeSource;

    private LocalDateTime estimatedClickTime;

    // 平台回传了点击时间, 但它就是下单时间, 已改用估算值 / the network click time was just the order time, estimate used instead
    private boolean networkClickTimeIgnored;

    // 点击必然落在 [链上线, 链用完] 内, 未知的一端为空 / the click lies between go-live and used-up; unknown ends are null
    private LocalDateTime clickTimeFrom;

    private LocalDateTime clickTimeTo;

    public PostBackOrderView(AdsNormalPostBack order) {
        this.order = order;
    }
}
