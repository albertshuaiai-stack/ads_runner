# BonusArrive 风控与 Ad Sync

**部署本身不会修改 Google Ads。** 每个 owner 的风控默认关闭，脚本的降预算、暂停和广告组修改开关也都默认关闭。先更新后端（Liquibase 091、092）和管理前端，再从 `Ad Sync (Manual)` 重新复制脚本。旧脚本无法下调预算。

## 1. 配置与预览

**现在填写**：在 `ads_front` 运行 `npm run dev -- --host 127.0.0.1 --port 5186 --strictPort`，打开[本地草稿](http://127.0.0.1:5186/risk-draft.html)。保存只写入当前浏览器；另点「导出 JSON」保留文件。草稿不携带 Owner、版本和启用授权。

**正式配置**：进入 `Ads Advisor → BonusArrive 风控`，管理员先选 Owner。直接填表或导入 JSON，核对后保存。导入会替换表单并取消勾选启用，不会自动提交。已启用的账户若要保持启用，须重新勾选再保存。关闭期间仍记录拒单及临停状态，但新阈值不会触发永久锁定。已有锁定不会因改配置被清除。

配置按 Owner 单独保存，无需重启。`GET / PUT /api/ads-sync/risk/config` 使用后台登录态和版本校验；遇到版本冲突，先导出草稿，再重新读取并核对。资金上限留空不检查，期初花费、净到账留空按 0。保存并启用后，后台立即使用新规则；Google Ads 暂停仍需脚本执行。

**部署检查**：本项目仅依赖 `liquibase-core` 时，若 `spring.liquibase.enabled=true` 且没有自动运行迁移的 Spring Bean，启动时仅补建风控表。禁用自动迁移的环境需先执行 `db/changelog/db.changelog-bonus-risk.xml`，确认 `ADS_BONUS_POLICY`、`ADS_BONUS_HOLD`、`ADS_BONUS_REJECTION` 均存在。

### 自动日额度与禁投比例

- 同一 Offer 跨系列、跨账户共用日额度。未出单或缺少正佣金、有效花费时为 **$10**。有数据后，毛 ROAS =（Approved + Pending 佣金）÷ 累计广告费，含能匹配该 Offer 的历史花费，不含拒单佣金。这是估算回报，不是已收回的现金。
- **只限制最高日预算，不自动提额**。每次执行按下单日加 45 天，找出下一批预计确认的正佣金 Pending。用 `当前剩余 Pending 额度 ÷ 毛 ROAS ÷ 距下一批预计确认的天数` 计算上限，向下取到美分，不再按完整 45 天平摊。仍受 `10 × ROAS`、平台日上限等更低限制约束。未设单个 Offer Pending 上限时，最多 $10。
- **超上限才改，改到上限的 80%**。上限只用于兜住设置错误：同一 Offer 在投系列的预算合计不超过上限就不改；超过时一次降到上限的 80%，留出 Google 超投的余量。之后上限需再下降 20% 以上才会再次调整，避免反复改预算。临停仍以上限本身为线：当日实际花费达到上限即临停。
- 例：上限 $1,000、Pending $700、毛 ROAS 为 3。若订单都是昨天生成的，预计还需 44 天，日预算上限 `300 ÷ 3 ÷ 44 = $2.27`；若已有 40 天账龄，日预算上限是 `300 ÷ 3 ÷ 5 = $20`。当前预算 $12 或 $20 均不改，$25 下调至 $16。此后上限在 $16～$20 间波动不再改；降到 $14.28 时才再降到 $11.42。
- 45 天是确认周期假设，不是到账日。任何一笔正佣金都可能成为最近一批，批次很小也不代表会释放全部额度。逾期、日期缺失或异常的订单继续占用全额，不预支其释放。没有有效的未来确认日时回退到 45 天；上例若全部逾期，日预算最多 `300 ÷ 3 ÷ 45 = $2.22`。实际 Pending 达线优先暂停。
- 若设平台 Pending 上限，再按同一方法计算全平台可新增 Pending，包含无法归属的待确认金额。若在投且有可用 ROAS 的 Offer 合计预计超出额度，按各自计划花费等比例下调，不重复分配平台额度。未出单的 Offer 无法预测新增佣金，仍按首单前规则和实际触线保护执行。
- 在投系列的日预算合计超过额度时，按当前预算占比分摊，折回账户币种向下取整。仅下调，绝不补涨。共享预算、非日预算、低于可用货币单位或写后校验失败需要人工处理，查看 `budget check failed`。已受限系列优先暂停，不改预算。实际花费触线仍走临停和人工复核，不因跨日自动恢复。
- **永久禁投比例**：同 Offer 窗口内去重新转拒笔数 ÷（该笔数 + 仍在 Pending 的不同订单数）。在新转拒时判断，当前订单只计一次。首笔临停；至少 2 笔且比例达到设定值才永久锁定。例如 2 笔转拒、8 笔仍待确认，比例为 20%。留空只临停。旧草稿会保留其他金额，但不把笔数换算成百分比。旧后台设置在重新保存前保留原笔数规则和更低的固定上限。

### 可选：服务器初始值

尚未在后台保存过的 Owner 读取 Spring 配置，保存后数据库中的整套规则优先。以下为**演练示例**，不要直接作为正式资金阈值。用真实 owner 替换 `example-owner`；同一 owner 的全部 BonusArrive 系列共用一套规则。

```properties
ads.bonus-risk.owners[example-owner].enabled=false
ads.bonus-risk.owners[example-owner].window=24h
ads.bonus-risk.owners[example-owner].lock-percent=20
ads.bonus-risk.owners[example-owner].zone=UTC
ads.bonus-risk.owners[example-owner].offer-pending-usd=100
ads.bonus-risk.owners[example-owner].platform-pending-usd=300
ads.bonus-risk.owners[example-owner].platform-daily-usd=30
ads.bonus-risk.owners[example-owner].advance-usd=150
ads.bonus-risk.owners[example-owner].opening-cost-usd=0
ads.bonus-risk.owners[example-owner].settled-usd=0
# 已经人工确认禁止投放的 offer，独立于历史拒单推算：
# ads.bonus-risk.owners[example-owner].blocked-offers=5994
```

- 除自动日额度外，缺省上限项不参与判断。`lock-percent` 取 0.01～100，不填仅临停（旧 `lock-after` 仅作兼容）。打开 `enabled` 之前先校准所有需要的参数。打开后，后台已生效的锁定也会阻止创建或激活相关 Normal 任务。
- 回调收到同一订单的 `Pending → Rejected`（Declined、Invalid、Cancelled 等拒单写法同样计入，与预算统计口径一致）时记录首次变化，按 owner、offer、订单号去重。部署前的拒单、首次收到即拒绝的订单、历史导入、Approved 不推算为新增拒单。风控开关控制拦截，关闭期间仍保存后续状态变化。批量锁定写入数据库；跨日、重启、手动复核不会清除。明确禁投的历史案例需单独配置。
- 待确认金额按原额而非预测确认率计算。累计垫资按「实时累计广告费 + 未被实时数据覆盖的历史台账 − 本轮期初累计成本 − 本轮实际净到账」计算，三者统一为 USD。后两项需要按结算凭证人工配置，不能填 Approved 或 Pending。首次启用先核对起算点，避免把以前的累计花费当作本轮新增。
- 对同一 owner 使用覆盖全部投放账户的 MCC 运行；只运行一个子账户无法得知其他账户今天的实时消耗。脚本按账户时区读取小时花费，按 `RISK_TIME_ZONE` 统一日界线，与服务器 `zone` 保持一致（默认 UTC）。建议选与各账户整小时对齐的时区。汇率来自后端。
- 系列按名称匹配。确保 Normal 任务的 `platformName` 与联盟 URL 中的 offer ID 正确；配置行可补充已知 BonusArrive offer 的其他系列。未映射到平台的系列无法自动识别。MCC 中重复的系列名、缺汇率、日期不一致等错误需先处理，不能把失败当作检查通过。

## 2. 在 Google Ads 执行

1. 先在测试环境打开 owner 配置。保持三个开关均为 `false`。预览核对 `would lower budget`、`capUSD`、`ROAS`、`pendingRoomUSD`、`would pause`、系列名及 Offer ID。`paceScope` 表示预算受单 Offer 还是平台周转约束，`pendingPerDayUSD` 是该范围每日可新增佣金，`limitingDays` 是距下一批预计确认的天数（无有效日期则为 45），并非预计到账天数。Google 原生预览不提交资金锁定，不执行真实降预算或暂停。看到 `risk checks disabled` 表示后台未启用。
2. 确认无误且获准后，在完整 MCC 的 Google Ads 脚本中安排每日运行。`APPLY_BUDGET_CAPS = true` 允许降低超额预算，`APPLY_RISK_PAUSES = true` 允许实际暂停。建议同时使用；只开降预算不会处理已触线的暂停指令。保持 `APPLY_CHANGES = false` 避免改动广告组。风控不受每次 25 个配置的限制。Google Ads 平均每日预算不是单日实际花费的硬上限。
3. 实跑会保存资金触线状态。脚本调用 `campaign.pause()` 后复查，回写 `PAUSED` 或 `FAILED`。已有暂停不重复写；预览标 `PREVIEW`。有配置的系列查 `/api/ads-sync`，没有同步配置的看脚本日志和服务端 `ADS_SYNC_NO_CONFIG_RESULT`。失败后修正并复跑，核实 Google Ads 实际状态。后端拒绝本次检查（快照不完整、时区或日期不一致、缺汇率等）时脚本直接报错 `ads-sync fetch failed`，Google Ads 显示运行失败，不会当作检查通过。

**手动运行不是实时拦截。** 拒单变化在回调时记录，金额判断和 Google Ads 暂停在下次运行时执行。未运行、报告滞后、脚本超时、失败或用户在 Google Ads 直接启用，都可能继续消耗。需要定时检查时可另存只暂停的副本，保持 `APPLY_CHANGES = false`，按获准的周期运行；设置预算时预留检查间隔和上报延迟。

## 3. 临停后的人工复核

使用管理后台登录态调用以下接口（不能用脚本 API key 复核），管理员按需加 `?adsOwner=...`。

1. `GET /api/ads-sync/risk`：取 `scope`（offer ID 或平台 `*`）、`state`、`reason`、`changedMs`。这是后台限制状态，不是 Google Ads 执行回执。
2. 确认投放授权、拒单原因及资金风险后，仅对 `PAUSED` 发送 `POST /api/ads-sync/risk/review`，例如 `{"scope":"123","changedMs":1234567890000,"permissionConfirmed":true}`。版本必须来自刚查询的记录。锁定 `LOCKED` 不可复核解锁。
3. `REVIEWED` 只是已提交复核。使用完整 MCC 再执行一次开启暂停开关的脚本，复查各项限额；新拒单或再次触线会阻止恢复。复查后确认 offer 和平台均不再受限，才可人工在 Google Ads 恢复。**脚本永不自动启用系列。**

## 本地验证

- `ads_runner`：`.\mvnw.cmd "-Dtest=BonusRiskServiceTest,AdsSyncConfigServiceTest,AdsNormalPostBackServiceTest" test`
- `ads_front`：`node --test test/ad-sync-risk.test.mjs test/bonus-risk-config.test.mjs`，再执行 `npm run build`。
