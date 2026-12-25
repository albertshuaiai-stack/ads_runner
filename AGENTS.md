# ads_runner — 换链系统后端

Spring Boot 3 + Java 17，包根 `com.admire.cars.runner`。部署形态：Windows 服务器 `C:\ads_app\ads_runner-0.0.1-SNAPSHOT.jar`，端口 8080，profile=prod，MySQL + Quartz JDBC 存储（重启后任务不丢）。

**AI 回复一律用中文**（说明、总结、进度汇报都用中文；代码、命令、文件名、报错原文保持原样）。

## 系统全景（本仓库是其中一环）

广告联盟链接自动换链系统，共三个独立仓库（都在 GitHub，工作区通常放在 `TestTool/` 下并排）：
- **ads_runner（本仓库）**：后端服务，定时生成联盟链接、换链调度、点击/花费上报、postback 归因统计。
- **ads_front**：管理后台前端（React 19 + Vite，track.lunalvabeau.com），任务/链接/统计管理，并生成贴到 Google Ads 的脚本模板。
- **lunalvabeau_site**：对外联盟导购内容站（React 静态站，lunalvabeau.com），投放落地载体。

数据流：Google Ads 脚本（ads_front 生成）每小时拉 `/api/normal/ads`、`/api/matrix/ads` 模板并上报累计点击/花费到 `/api/track/report`；联盟订单 postback 回调归因；用户在 ads_front 看投入产出。

## 核心业务概念（设计意图）

### 1. 联盟链接池（ShiftLink）与换链
- 每条 `ShiftLink` = 一次联盟跳转的完整 URL（fullUrl 必须包含 landingPageUrl 片段，取模板时该片段替换为 `{lpurl}` 交给 Google Ads）。**换链池不看链接状态**（停投由任务层控制），生成时状态固定 RUNNING；实体字段保留只为兼容历史数据。
- **换链只由真实点击驱动**（`/api/track/report` 上报的 campaign 累计点击），脚本拉取模板、定时任务执行频率都不消耗。规则实现在 `ShiftLinkRotationHelper`（唯一实现）：
  - **最新优先（newest-first）**：在用链达到阈值后，换到"最新生成且从未启用过的链"（按 id 最大），中间被跳过的旧链由每日清理删除。
  - **Matrix 来源去重**：换链只选 `platformName` 或 `userName`（邮箱）与当前落地页不同的链（两者都相同才算同源，大小写/空格不敏感）；没有不同来源的候选时保持当前链，不换回同源落地页。取模板与点击轮换共用此规则，Normal 不受限制。
  - 链的关键字段：`CLICK_BASE`（启用该链时的累计点击数，最大的 base 即当前在用链）、`DISPLAY_TIMES`（该链在用期间消耗的点击数）。
  - 阈值是全局配置：`shift-link.click-capacity.normal`（当前 1）、`shift-link.click-capacity.matrix`（当前 5，按 `CLICK_BASE` 算距上次换链的点击数），类型判断在 `ShiftLinkClickConfig.capacityFor`。
- 点击上报入口 `TrackReportService.applyCampaignClicks`：换链 + 记录花费 + 累计 Normal 每日额度，同一事务。

### 2. 自动任务（Quartz）
- `NormalAdsAutoTaskJob` / `MatrixAdsAutoTaskJob`：每 N 分钟（任务配置 intervalTime）走代理访问联盟链接，跟完跳转拿到最终 URL 存为新 ShiftLink，同时 `AdsClickTrackService.recordIssued` 落点击 ID 台账（subid=clickId，UUID）。
- **Normal 自动任务结束时只写自己的计数列**（`AdsNormalInfoRepository.updateRunCounters`：成功/失败次数、最近成功时间、计数日期），不能整行 `save`。任务读完记录后要走代理请求十几秒，整行写回会把这期间别处写入的 `GOOGLE_ADS_LAUNCHED`、排名、`LAST_REPORT_CLICKS/COST`、`DAILY_ALLOWANCE` 覆盖回旧值（EufyUS / TaskrabbitNorthAmerica 投放标记一直是 No 的教训，changelog 087 重新回填）。任务里新增要写的字段也走定向 update。
- **任务执行前会读数据库状态，非 RUNNING 直接跳过**（`*_AUTO_TASK_PAUSED_SKIP`）——历史 bug：暂停任务后 Quartz 触发器残留导致继续生成，此为兜底，不要删。
- Normal 每日生成额度 `NormalShiftLinkQuotaService`：每天 base（`shift-link.normal.daily-limit.base`=20）+ 每次点击增量 × multiplier（=25）；Matrix 每日上限 `shift-link.matrix.daily-limit`=24。
- `HousekeepingJob`：每天 04:00 UTC（北京 12:00）清理——Normal 链超 24h 全删、Matrix 链当日前的删、shift_link_log 7 天、ads_task_log 1 天。**注意与 24h 滚动窗口的交互**：最新优先换链正是为了配合这个清理（旧链永远轮不到）。

### 3. 反爬容错（方案 B）
- `AdsHttpClientTool.isBlockedLandingPage`：最终 URL 匹配落地页前缀且返回 403 时判成功（商家 TLS 指纹反爬，换 IP 无效）。errMsg 写 "landing page returned 403, accepted by url match"。Normal/Matrix/联盟测试三处都接了。
- `AdsHttpClientTool.isRedirectedLandingPage`：请求 URL 已匹配落地页前缀、但商家返回 3xx 继续做 cookie 同步（如 AliExpress 的 `www.aliexpress.us` → `login.aliexpress.*`）时判成功，避免 10 跳耗尽后误报失败。errMsg 写 "landing page returned <status>, accepted by url match"。Normal/Matrix 两处都接了；**落地页必须填实际到达的域名**，否则前缀仍不匹配。
- **取链省流量**：跳转目标（Location/JS/Refresh）已匹配落地页前缀则直接成功、**不再请求商家页**；有 Location/Refresh 时不读 body；需要解析中间页时最多读 64KB（`readBodyForRedirect`）。只为拿到最终 URL，不需要商家 HTML。
- 跳转中间页（ojrq、partnercentric 等）被挡时无法套用，会正常失败。
- `IpProxyService` 基础 OkHttpClient 必须有 `callTimeout`（防代理慢速回传挂死 Quartz 线程 + `@DisallowConcurrentExecution` 导致任务永不再触发）。
- URL 清理 `sanitizeUriValue` 会转义 `{ } " < > ^ \` 空格 `|` `[]` 等非法字符（shein 的 `network={network}` 宏教训）；`findAuthorityPrefixEnd` 按 `/`、`?`、`#` 中最早的分隔符切分，所以 authority 后直接跟 query 的 URL（如 `https://www.lanebryant.com?camp=AFF|RTN`）也会清洗。

### 4. Postback 归因与投入产出统计
- 联盟订单回调 `/api/postback|/api/yp/postback|/api/pb/postback` 落 `ADS_NORMAL_POST_BACK`（成功返回 200，PartnerBoost 测试不认 201；`/api/yp/postback` 额外允许 GET，其他只收 POST），`PostBackAttributionService` 按 subId→clickId→normalAdsId 归因（MATCHED/PARTIAL/UNMATCHED）。
- 统计入口 `PostBackAttributionService.stats`（Conversions 页）：每任务 Orders/Refunded/Conversion/Ad Cost(USD)/Profit/ROAS。
  - 广告花费：脚本上报的 `cost`（账户币种累计值）写入花费台账 `ADS_CAMPAIGN_COST`（`AdsCampaignCostService`，按 Google Ads campaign id 一行，旧脚本无 id 时按名称 `NAME:` 一行），**与 Normal 任务生命周期解耦**：删任务、在 Google Ads 删除/同名重建广告后历史投入都保留。任务花费 = 同名台账行之和；总花费 = 当前任务的台账 + 曾绑定过 Normal 任务（`NORMAL_ADS_ID` 非空）但任务已删除的台账，从未绑定的（如 Matrix）不计。用 `EXCHANGE_RATE` 最新汇率折 USD；佣金按 USD 口径；ROAS=佣金÷花费。`ADS_NORMAL_INFO.LAST_REPORT_COST` 仅保留为兼容/台账缺失时的回退。
  - 暂停（PAUSED）的广告新脚本也上报，但只记花费，不参与换链和额度（避免和同名在投广告的点击混淆）。
  - 按天/按周明细：`buildDailyRows` 一次算出最近 `WEEKLY_WEEKS`(8)×7 天的每天每 offer 行（广告数据来自 `ADS_DAILY_STAT`，订单按 order_time 归一化日期），`daily` 只取最近 7 天，`weekly` 由 `buildWeeklyRows` 按以今天为终点的 7 天窗口合并（同任务按 normalAdsId，否则按 campaignName）。
  - **页面按需接口**（前端只请求当前页，`StatsRowPager` 在后端排序分页，空值总排最后）：`/stats/summary`（卡片/按平台/未归因/归因自检，不算任务行和按天）、`/stats/tasks`、`/stats/daily?date=`、`/stats/day-totals`、`/stats/weekly?weekFrom=&weekSortBy=`、`/click-summary/page`（平台/品牌/只看有点击 的筛选和合计都在后端）。`stats()` 拆成 `taskStats(owner, tasks, withGlobal)` + 按天/按周，按需接口只调用自己需要的部分。旧的全量 `/stats` 只给 `pull_test_results.js` 用。
  - **统计接口统一约定**：凡是按 offer/任务分行的统计行（tasks[]、daily/weekly rows、clickSummary、订单列表等）都要带 `offerId`（`offerIdOf(affiliateUrl)`，取 `ad=`/`a=`/`advertiserid=`），新增统计行同样遵守；列表类接口数据量大时要支持分页，前端统一按翻页展示，不全量渲染。
  - 退单识别：status 命中关键词 reject/refund/cancel/void/decline/revers（不区分大小写）。
- Click 页 `clickSummary`：返回"已启用过的链 + 最新 500 条 + 所有带订单的点击ID"合并，否则最新链全是排队未用的恒为 0。Normal 链 24h 后被清理，所以"已启用"只看台账 `ADS_CLICK_TRACK.ACTIVATED_AT`（081 之前的数据由 changelog 085 从 `SHIFT_LINK.CLICK_BASE` 回填，查询不再逐行查 ShiftLink；台账有 owner+id / owner+任务 / owner+启用时间 三个组合索引，Post Back 页的查询都靠它们），链点击数在链被删后回退台账 `LINK_CLICKS`；`TrackReportService` 换链时写 `ACTIVATED_AT`，用完时写 `USED_UP_AT`/`LINK_CLICKS`。返回 `ordersWithClickId`/`ordersWithoutClickId` 供前端核对订单数。每行带 `offerId`（affiliate URL 的 `ad=`，即 BonusArrive offer ID）。
- 订单列表 `GET /api/postback` 返回 `PostBackOrderView`（订单字段 `@JsonUnwrapped` 平铺 + `offerId` + 估算点击时间）：平台没回传 click_time（空/`0`/1970）时，按点击ID对应链的上线时间估算 `estimatedClickTime`，区间 `clickTimeFrom`（上线）~`clickTimeTo`（上报显示用完）；旧数据没有上线时间时用链生成时间（`LINK_CREATED`）。

### 5. Normal Task 的 subid 占位符
- 保存（create/update 走 `validateAndNormalize`）时 `ensureSubIdPlaceholder` 规范化 affiliate URL：`subid=`/`sub_id=`（大小写不敏感）统一成 `subid={subid}`，多处只留一处，缺失则追加；`sub2id=` 不动；超 `AFFILIATE_URL_MAX`（512，`ADS_NORMAL_INFO.AFFILITE_URL` 列长）放弃追加。
- 运行时只替换 `{subid}` / `(subid)` / `{adid}`。非 BonusArrive 平台的点击ID要写在平台回传的参数上：PartnerBoost `uid={subid}`（回传 `uid`）、YeahPromos `tag1={subid}`（Postback `Tag_1={tag1}`）；写平台自己的宏（`{uid}`、`{tag_1}`）会原样发出，归因失败。`platformName` 与 postback 的 `AFFILIATE_SITE` 一致：`BonusArrive` / `Partnerboost` / `Yeahpromos`。

- 排名字段 `OVERALL_RANK`（final_top300 的 Final Rank，所有平台）/ `PLATFORM_RANK`（任务平台自己 top300 的 Rank）只做展示。`PUT /api/normal-ads/{id}` 里 0 或负数表示清空；批量同步走 `PUT /api/normal-ads/ranks`（`[{id, overallRank, platformRank}]`，null 清空，只改排名，不动 adsOwner / Quartz，非管理员只能改自己的任务），由 `lunalvabeau_site/bonusarrive_offers/10_sync_normal_ranks.bat` 调用。`GET /api/normal-ads` 支持 `sortBy=overallRank|platformRank|googleAdsLaunched&sortDir=asc|desc`（空值总排最后，再按 id 倒序；其他值按默认 id 倒序）。
- `GOOGLE_ADS_LAUNCHED`（是否已在 Google Ads 投放过）：`NormalLaunchService.markLaunched` 按 owner+campaign 名标记，置 true 后不回退。可手动强制：create/update 请求带 `googleAdsLaunchedMode=YES|NO`（写 `GOOGLE_ADS_LAUNCHED_MANUAL=true`，之后 `markLaunched` 跳过该任务），`AUTO` 取消强制并按 `launchedFromReports`（任务自己的上报累计 + 同名历史）重新判断，不传则不改。触发点：`/api/track/report` 行的累计点击或花费 > 0（暂停的也算）、`/api/track/daily` 有曝光/点击/花费的天或首次花费日期。新建任务时按同名历史（花费台账 >0、每日数据有活动、快照有首次花费日）直接判定，删任务重建不丢。历史任务由 changelog 084 一次性回填（同样的数据源 + 任务上的 `LAST_REPORT_CLICKS/COST`）。

### 6. 落地页采集与导入（`LandingImportService` / `LandingCollectorController`）
- 本地工具 `lunalvabeau_site/landing_collector` 采集返利平台落地页，产出 `CashBack/邮箱名/平台/商家.txt`。
- `GET /api/collector/accounts?api_key=`：给采集脚本返回邮箱、`EMAIL_PWD`（邮箱密码）、`BROWSER_TYPE`（1=AdsPower Browser，2=比特浏览器）、`ENV_SERIAL`（该浏览器里的环境编号）、`PLATFORM_PWD`（返利平台密码，各平台共用，登录账号=邮箱地址；为空时采集脚本回退用邮箱密码）、`TWO_FA_URL`、该邮箱各平台 Gmail Link Rule 状态。采集器配置文件只写 emails/platforms/ads，其余全靠这里返回。
- `POST /api/collector/landing-import?api_key=`（上传 bat）与 `POST /api/landing-import`（JWT，后台 Import from Folder）同一逻辑：邮箱不存在跳过；平台不存在自动建；Gmail Link Rule 不存在自动建（Match ID 自增 `GL000001`）；规则 `DISABLED` 整个文件跳过；重复 URL 跳过。服务**不加事务**，每条 ShiftLink 各自提交。
- Gmail Link Rule（`GMAIL_PLATFORM_LINK.STATUS`）RUNNING / DISABLED 手动切换（`PUT /api/gmail-platform-links/{id}/status`）；统计里 DISABLED 视为 LOCKED（优先于返利账号表状态）。手工历史表 `SHIFT_LINK_HISTORY` 前端已下线，但历史数据仍并入统计。

### 7. 脚本操作队列、确认率看板、关键词级转化（changelog 088）
- **操作队列 `ADS_SCRIPT_ACTION`**（`AdsScriptActionService` / `ScriptActionController`）：类型 `PAUSE_CAMPAIGN` / `ADD_NEGATIVE`（`MATCH_TYPE` = PHRASE/EXACT）。来源：`ADVISOR_STOP`（复盘判 STOP）和 `SEARCH_TERM`（复盘否定词候选里的**意图词**，按词组；"非品牌搜索"候选不生成操作：首批 68 条里 67 条是品牌拼写变体、产品线或主力品牌词，只在复盘里展示，其品牌词用宽松的 `brandTokensForNegatives`）由 `POST /api/script-actions/generate` 生成，状态 PROPOSED，要人工 `approve`；`PIPELINE`（`bonusarrive_offers/11_push_negatives.bat` 推的 FULL 否定词块，`POST /api/script-actions/import`）直接 APPROVED。同一 owner+系列+类型+词+匹配类型任何状态已存在就不再生成（被拒绝过的不会反复提议）。
- 脚本侧 `POST /api/script/actions/claim`（body `{campaigns:[本账户系列名]}`，只下发并锁定这些系列的 APPROVED 操作）、`POST /api/script/actions/result`（api_key，白名单 `/api/script/**`）；`GET /api/script/actions` 是旧脚本用的，领走全部。脚本 `APPLY_ACTIONS = false` 时回写 `preview: true`，状态保持 APPROVED、只写 `RESULT_MESSAGE`；`true` 时写 APPLIED / SKIPPED（已暂停、否定词已存在）/ FAILED（会挡住本系列关键词等）。MCC 下本账户没有的系列不回写，留给其他账户。**领取锁**：下发时写 `LAST_SEEN_AT`，15 分钟内（`CLAIM_MINUTES`）不再下发同一条，防止一小时多次运行、Normal/Matrix 两份脚本重叠时重复执行；超时没回写的下次重新下发。按系列领取，所以分账户安装时一个账户不会锁住别的账户的操作（12-14 按 owner 整批领取时，第一个运行的账户领走 2822 条只处理了自己的 10 个系列）。
- **广告组同步配置 `ADS_SYNC_CONFIG`**（changelog 089，`AdsSyncConfigService` / `AdsSyncConfigController`）：本地 `output/<cc>_ads_sync_config.json` 经 `bonusarrive_offers/13_push_ads_sync.bat` → `POST /api/ads-sync/import`（JWT）按 owner+campaignName upsert；手动脚本 `Ad Sync (Manual)` → `POST /api/script/ads-sync/fetch` 按本账户系列名拉取 payload，`POST /api/script/ads-sync/result` 回写 `LAST_SYNC_*`。脚本**新增**缺失的广告组/关键词/否定词/RSA/站内链接；RSA/站内链接可用广告组级落地（`14_probe_site_paths` 核验子页）；同文案 sitelink URL 变更会更新；建好三分组后会删默认「广告组 1」/「Ad group 1」；不暂停、不删其它已有关键词；默认 `APPLY_CHANGES=false` 预览（回写 status=PREVIEW）。**拆分后的系列（2026-12-24）**：`fetchForScript` 把账户里还没有的配置标 `missing: true` 一起返回，由 Ad Sync 脚本批量上传新建（见 ads_front AGENTS.md）；表结构不变（仍按 owner+系列名一行，一个 offer 多行）。
- **判停（`AdsReviewRules.decide`，按系列）**：2026-12-24 起按 ROAS 判停（延迟窗口外 judgedRoas < 0.3）前，必须满 7 天且延迟窗口外点击 ≥ 100（`MIN_ROAS_CLICKS`），不满足判 WATCH（含「近 7 天变差」降级也受此限制）；0.3～1 仍只 OPTIMIZE；零单止损（3 倍净佣金 / $15 / 100 次点击）不变。多系列共用一个 offer 时风控限额仍按 offer 合计。
- **确认率与现金流** `GET /api/advisor/approval`（`ApprovalStatsService`）：按任务 campaign 汇总订单（未归因的按商家名单列），确认率 = approved ÷ (approved + rejected) 按单数；已判定 ≥ 5 单用自身确认率，否则 0.7。预计到账 = 下单日 + 75 天，分逾期 / 30 / 60 / 90 天桶；净头寸 = 已确认 + 待确认 × 确认率 − 台账总花费。
- **不要把跟踪模板改成经过自家域名中转（如 `/api/click?...&lp={lpurl}`）**：Google 并行跟踪下用户直接打开最终到达网址，模板只在后台请求；现在的模板是"`{lpurl}` + 联盟参数"，参数随落地页一起打开，商家才能记佣金。指向别的域名的模板只在后台被访问，落地页丢失归属参数（用户实测过）。联盟链接本身也不能当最终到达网址（域名与显示网址不一致会被拒登）。12-14 曾加过按系列开启的 `/api/click` 中转和关键词转化页，12-15 已删除；`/api/click` 本身和 `ADS_CLICK_HIT`（每次命中记 gclid / 关键词）保留，目前没有调用方。

## 安全与对外接口

- `AuthInterceptor`（JWT，header `AMtoken` 或 `Authorization: Bearer`）拦截 `/api/**`，白名单在 `WebConfig`：register/health/login/postback 系列/click/`/api/normal/ads`/`/api/matrix/ads`/`/api/track/report`/`/api/collector/**`。**新对外接口必须加白名单**（`/api/track/report` 忘加导致 401 的教训）。
- 对外接口用 `api_key`（query param）自校验：`UserService.getEnabledUserByApiKey`，遗留 key 是手机号 Base64。

## 目录速查

```
controller/   REST 入口（AdsApiConsumeController 拉模板+postback、TrackReportController 上报）
service/      业务（换链、额度、归因统计、汇率 CurrencyExchange*）
service/proxy/IpProxyService（SOCKS5 代理 + IP 国家校验）
job/          Quartz 任务（两个 AutoTask、Housekeeping）
event/        AdsAutoTaskSchedulerService（Quartz 注册/暂停，upsert 会先重建触发器再暂停——有竞态，靠 job 内状态检查兜底）
config/       ShiftLinkClickConfig 等阈值配置
entity/repository/  JPA
resources/db/changelog/  Liquibase（新变更递增编号 + master 注册）
```

## 测试与坑

- 测试用 H2：`src/test/resources/application.properties` 已配 `MODE=MySQL`（否则 `INSERT IGNORE` 语法挂）。全量 `mvnw test` 改动后必跑。
- 日志只能英文；关键分支要打日志（本项目的排查高度依赖日志）。
- `AdsNormalInfo`/`ShiftLink` 等实体字段新增后，`@AllArgsConstructor` 无调用方，但测试可能手工 new 构造器——改构造器参数要同步测试。
- 已知未修：`CurrencyExchangeService.toUsd` 的 `findLatestRate` 无 LIMIT，多天汇率后会抛异常（统计侧未用它，用的是 `findTopBy...` 最新一条）。
