# Persistent sessions and source-owned image adoption — 2026-10-31

Release `20261031-session-photo-ecd6e87d2571-r1` combines two fixes on the exact previously deployed source. It retains phone registration, supplier-model source identities, language support and the existing business flows.

- Replace the sole JVM-memory session implementation with the existing Redis service. Preserve the opaque random bearer format and fixed eight-hour expiry; reads do not extend lifetime. Store only the existing current-user payload under a SHA-256 token key. Login, logout, SSO and request contracts remain unchanged, and every protected request still reloads current account and object permissions.
- Preserve the current session during temporary network/502/503 profile failures. A small recovery view retries the original route through the existing profile and permission checks. Genuine 401 handling remains unchanged. The first move from old memory sessions may require one normal login; no existing token is read, copied or synthesized.
- Let the existing catalog editor choose original files owned by that source, even when no current row adopts them. Reuse attachment ACL, source/supplier checks, cost restrictions, existing row patches and audit. The thin read-only source-file endpoint paginates before returning metadata; no new write API, table or dependency is added.

The combined normal build passed 86 backend cases, including real isolated Redis and temporary PostgreSQL transactions, and 184 distinct frontend cases across eight files. Type checking and complete Maven/Vite builds passed. A real local Spring/Vue normal-login session survived termination of the first JVM, a temporary-offline recovery screen, a newly started JVM, retry and full page reload without another login or reading/injecting a token. Image acceptance separately exercised the unchanged real Vue editor with a local API-boundary fixture, two consecutive image swaps, refreshed rows, and 1788/1000/900-pixel windows; real backend file authorization and pagination were verified by temporary-PG tests. This boundary test is not represented as production authorization proof.

All 112 migration resources and 95 runtime dependencies are byte-identical to the previous program. Eighteen paths change: production +187/-87 lines and tests +356/-27. The old memory implementation and map-only test are removed; ordinary login APIs, real 401 behavior and other editor callers retain their existing active contracts. No duplicate write path or parallel session provider is introduced.

Source manifest: `251386bfcaf064ee318b69d3197084d4d2b2c0b76694e2e94176281c3276e327`.
Backend JAR: `ecd6e87d25719c6546334aeb247fd50b41f75b68a5756f1059781bf7ab83d595`.
Frontend index: `a3a081c71fbae8b4b40ac694d7a7ca3aa8fbef1a2f1c07861cf0a06ffc15299b`.

Existing accounts, permissions, configuration, business data, source files and links are retained. No new backup, migration, business import or production test fixture is created. Runtime configuration, credentials, source spreadsheets/images and private operational evidence are excluded from this public repository. Program recovery uses existing parent images and keeps all database/files; returning to the former memory session provider may require normal login.

## Explicit confirmation of a resolved phone model — 2026-10-31

Release `20261031-model-confirm-7ac53cc0bd7f-r1` updates the frontend only. A catalog row can display a dynamically resolved model while its stored explicit association is empty. Completing the existing model picker must count as an explicit edit even if the visible ID matches the computed initial value. The editor forwards the picker's existing confirm event and includes that field in the same incremental changes object used by save and unsaved-change guards. Viewing, picker cancellation and photo/price-only edits do not trigger adoption. Existing version, permission, transaction and audit checks are unchanged.

Two Vue files change (+5/-5 lines); two existing test files add 28 lines and five distinct regression cases. Three assertions first failed against the old behavior. Final verification passed 186 frontend cases, type checking, the complete Vite build and a normal local Spring/Vue UI save-and-reload, with cancellation verified not to write. No backend build was needed. The production backend process and Redis were not restarted, and the existing normal authenticated session survived the frontend refresh.

Source manifest: `ed366cdd8fdbbf1c685c619cb9e08421980ab53a13db319f8244420265f5ffab` (1374 inputs).
Unchanged backend JAR: `ecd6e87d25719c6546334aeb247fd50b41f75b68a5756f1059781bf7ab83d595`.
Frontend index: `7ac53cc0bd7f346fc2b640d8a4e5cb5426df0fd2d5853e37a9bf684d610f32bd`.

No schema, dependency, credentials, business import, backup or production test fixture is added. Existing static assets are retained for already-open pages. No duplicate write path or replacement picker is introduced. Only exact candidate source is published; unrelated shared-worktree edits are excluded. Private operational evidence, supplier documents and images are not part of this repository.

## 2026-11-27 三个样品台账的分页、供应商与批量操作

每页提供 50、200、1000、2000 和自定义整数。三个入口共用同一账号的选择，切换页长回到第一页并保留已勾选的样品。筛选、明细和批量工具均沿用原业务权限，库位和“未设库位”互斥。供应商简称来自供应商资料的 `data.shortName`，缺少简称时使用全称，历史资料缺失时保留可用的登记名称或编码。全称和简称都可搜索，样品码仍使用原供应商短码。

前端样品台账、寄样、标签、照片及本地化回归 183 项通过。后端查询及 PostgreSQL 样品、寄样验证共 89 项，涵盖权限、供应商改名、名称与短码分离、分域候选和分页边界。Chromium 使用 4230 种模拟样品按每页 2000 条翻页，实际渲染 2000、2000、230 行。复核手机横屏、固定分页、无选中时的批量按钮和资料简称的显示与查找。

## 2026-11-27 BOM 产品、型号与工序用料

按组织及 CRM 产品身份统计产品并分页，进入产品后按机型身份和商业版本分组。颜色保留独立品目，可直接打开工序用料。查询按账号的可见范围执行，来源资料、价格和工程操作沿用各自权限。

工程确认沿用原发布事务，按来源配方锁定版本并校验预览时的正式选择和适用品目。隔离 PostgreSQL 覆盖两个候选并发确认、撤销竞争、适用范围变化及回退。网页回归覆盖选色、同码异型号、逐级返回和确认目标。

## 2026-11-27 工艺管理按产品查看路线

从产品进入路线，按真实节点和连接浏览并行工序。工序库显示质检、报工、用料和设备要求，可返回引用路线。同一模板在同一路线参与多次，只计一条引用，各节点保留自己的名称、设备和前后关系。节点级要求与工序定义的版本各自可见。窄屏复杂路线以工序和前置工序表呈现。

当前目录和图读取同一已提交批次，按产品对象范围过滤，排除已删除归属。相同端点跨批次复用时，当前关系、条件和标签取本批来源值。既有图接口默认返回历史 PLM 数据，继续服务项目编辑与 BOM；当前视图显式选择本期，详情按需加载。历史维护仍服务旧版本和项目深链接，退出条件取决于这些业务入口的后续迁移。

业务和界面源码增加 611 行、删除 44 行，测试及夹具增加 157 行、删除 3 行。新增 5 项前端与 1 项数据库业务测试，涵盖产品搜索、工序身份、引用返回、条件依赖、迟到响应、对象范围与跨批次记录。前端 45 项、后端 45 项通过，含隔离 PostgreSQL 和完整来源快照核验。生产源码类型检查及 Vite 构建通过；运行基线工作树的全量类型检查仍有系统用户测试的既有 mock 类型错误。Chrome 独立复核中西文、320px 窄屏、浏览器后退、跨产品跳转和设备覆盖。

组织 main 的干净源码构建另行执行前端 40 项、后端 45 项回归及前端全量类型检查，均通过。两个变更后的后端类与发布候选逐字节一致。

## 2026-12-01 图纸与 3D 文件分类开发验收

默认进入图片相册。供应商按授权范围内的资料简称显示，进入后按真实款式归组。实物图和原表附图依据已提交的导入来源或目录引用区分。多款共图展示一次，任一关联款式都能搜到。研发图片按关联项目浏览。二维图、3D 模型和工程效果图使用工程入口，选品表及其他文档使用文档入口。用途无法确定的资料进入待归类。

在现有附件库上增加文件族分类历史。服务端校验文件授权、全族最新版本和分类修订，分类和撤销均记录实际操作人。撤销恢复前一次分类，刷新后仍可从文件详情办理。分类只更新检索用途，文件二进制、版本、正式发布范围和合作目录引用沿用原记录。迁移增加分类历史表和来源图片查询索引。

旧文档查询省略分类参数时保留原契约。全部文件和项目、SKU、模具深链接复用同一个台账，保留关联维护、版本和发布操作。现有项目与供应商接口继续使用附件文件分类字段。两类字段分别支持业务资料和文件库检索，本次没有移除旧入口。缩略图沿用授权图片预览队列，进入相册时按需加载，复用原文件预览和下载。

前端 35 项、后端 70 项回归通过。新增 3 项前端和 6 项 PostgreSQL 用例，扩充现有访问控制用例。覆盖同款分组、多款共图、旧版本附件、项目分页、供应商及附件范围、持久归类和撤销。Chrome 使用本地接口夹具验证翻图、刷新后撤销及 320px 布局。前端类型检查和前后端构建通过。独立审查发现的入口授权、版本边界和计数问题均已修复。当前完成开发验收。

功能、迁移及本地化变更 +1036/-44 行，测试变更 +327/-9 行。新增代码主要覆盖历史版本的来源查询、相册分组和分类历史。文件上传、版本、授权预览和下载继续使用原实现。

## 2026-12-01 文件库查询提速

文件族版本在一次扫描内统计，目录图片、供应商和项目来源按批次关联。保持已有来源优先级、文件授权、正式版本和分页语义。变更前后用同一份生产数据只读核对，662 份文件的查询结果一致。相册数据库查询从 11.1 秒降至 0.20 秒，待归类的计数和分页各约 0.19 秒。71 项后端回归通过，含隔离 PostgreSQL 和独立审查。

## 2026-12-01 文件相册图片预览压缩

相册按视口加载 480px 缩略图，打开图片按最长边 1600px 生成大图预览。已有文件列表提供图片类型，点击后直接请求经授权的图片预览。小图和压缩收益不足的图片直通，JPG 保留相机方向，透明 PNG 保留透明度。带动画或方向块的 PNG 及其他图片格式使用原预览。原件下载使用原文件与文件名。

预览复用现有附件鉴权和版本身份，生成后缓存在受限内存中，浏览器按会话与尺寸缓存。账号切换清理文件中心和图片预览，迟到的原件下载停止保存。数据库和文件上传流程沿用现有实现。

前端 87 项、后端 78 项验证通过，含隔离 PostgreSQL、压缩、透明度、相机方向、跨账号及原件下载。完成前端类型检查、前后端构建和独立审查。

## 2026-12-04 累计产量型号总览

型号总览使用一张横向表格。型号固定在左侧，已选产品合计固定在右侧，筛选合计固定在底部一行。共模组按原记录查看明细，四位型号编码保留前导零。连续点同一产品表头切换升降序，换列从降序开始。排序结果按账号保存，无记录始终排在有效数量之后。

`GET /api/v1/mold-sales/matrix` 接收可选的 `sortProductKey` 和 `sortDirection`。沿用原产品权限与筛选条件，使用完整产品键区分历史分类。先计算筛选范围内的型号销量，再排序和分页。旧查询省略新增参数时仍按原排序规则读取。

前端 101 项、后端 127 项验证通过，其中 42 项在隔离 PostgreSQL 中执行。依赖指定历史快照的 6 项检查跳过。浏览器以测试数据验证 320 至 1920 像素下的 21 列、最后一列、固定表头与汇总以及跨页升降序。完成前端类型检查、前后端打包和独立代码审查。独立审查发现的首屏重复请求已修正。

代码变更 +414/-62 行，测试变更 +136/-14 行。新增覆盖单产品跨页排序、同列重复切换、历史分类独立排序以及账号排序偏好。原响应式竖排用例替换为 21 列统一表格验证。

## 2026-12-09 新型号套用产品线 BOM

新建型号时按所属产品选择模板，列表显示配方版本、工艺和颜色。已归档且仍在售的产品可选其通用配方。模板按已敲定的颜色编码拷贝所覆盖的材料与工艺，立项保存后直接进入新型号的 BOM 草稿编辑。

复用原项目创建、权限、工艺和用料保存接口。草稿保留精确用量和稳定物料行关联。正式采用走原工程确认。此发布的数据库迁移资源沿用运行版。

前端 114 项、后端 125 项通过，另有 1 项依赖来源快照的可选检查跳过。类型检查、前后端构建和独立审查完成。隔离 PostgreSQL 验证单色模板与多色产品兼容、工序绑定、八位小数保存、单价和历史单位兼容，以及源版本指纹一致。

## 2026-12-09 MES BOM 重新拉取与工艺模板

BOM 管理的用料详情支持按产品重新读取 MES。来源变更保留为新的基线版本，已有草稿、已确认版本和投料记录继续按原版本读取。用料草稿记住所复制的确切 MES 基线。MES 工艺投料、连接或绑定范围实际变化时，先完成工艺对齐。

工程在工艺路线或 BOM 编辑弹窗可套用已有路线模板。复用项目工艺版本、物料保存及金额权限。物料表格每行一条，固定表头。已有 MES 范围的草稿只引用同一来源路线，逐行校验投料节点。

生产接入在 PLM 后端配置 `APP_MES_BOM_EXPORTER=/opt/plm/scripts/export_master_data_snapshot.py` 并沿用 MES 来源账号的 SSH 配置。取数匹配当前 MES 生产入口。数据库迁移新增一个可空来源版本字段。隔离 PostgreSQL 验证草稿和已确认版本保护、版本去重、投料关联及旧版 Flyway 兼容。

## 2026-12-09 按产品和工艺引用默认 BOM

工程资料的 BOM 模板目录每个产品显示一次。每条工艺独立选用默认配方，按颜色查看原始物料、单位、基准产量和用量。产品优先展示 MES 已标记的默认工艺。工程可在对应工艺内指定默认配方，已有手工模板的启用范围继续生效。没有可用通用清单的产品可直接进入产品 BOM 维护。

从模板新建型号时，PLM 校验所属产品、工艺、版本和生产颜色，再复制所选工艺及适用物料到型号草稿。按工艺校验机型专用料与停用物料。历史整份模板请求保持原颜色范围。新增表仅存工程指定的默认配方，材料与用量继续引用原 BOM 版本。用隔离 PostgreSQL 验证同色带 UV 和不带 UV 可分别套用，型号草稿独立保存八位小数用量。

## 2026-12-09 产品 BOM 模板配置

「工程资料 → BOM 模板」按产品维护模板名称、来源版本和启用状态。配置固定引用该产品的一个可用通用 BOM 版本。同一产品下的新型号复用原有复制逻辑，将适用的用料、颜色和工艺带入各自的草稿。尚未配置模板的产品仍可选择现有通用 BOM。

产品选择沿用受授权范围限制的产品资料列表。用隔离 PostgreSQL 验证两个型号套用同一模板后各自保留独立用量、来源版本不变、跨产品来源被拦截、模板停用与配置修订校验。

## 2026-12-09 产品批量拉取 MES BOM

工程资料的 BOM 模板和 BOM 管理产品列表共用“同步全部 MES BOM”入口。服务端按工程权限和产品授权列出已对齐的产品，一次连接 MES，在同一个只读事务中按产品读取配方。产品详情仍可单独拉取。两种入口复用版本写入、审计和工程校验。模板继续绑定原 BOM 版本。

回归覆盖跨产品授权、MES 主档和配方归属、部分失败后的单产品回滚、重复拉取以及共享物料的来源时间。隔离 PostgreSQL 验证已停用模板的修订、旧配方和已编辑的草稿用量。线上 MES 只读核对 8 个产品及 34 份有效配方。验证通过前端类型检查、构建和 47 项前端测试。后端 121 项通过，2 项依赖旧快照环境的校验跳过。

实测时发现薇武士的来源节点只调整了画布坐标。兼容检查忽略节点位置与更新时间，并通过已安装来源修订定位同一工序。仅调整画布位置时沿用原 BOM 指纹。单独验证重复版本数为 0，并核对报工规则变化仍需工程处理。

用户授权批量拉取时为实际变化的工程资料新增候选。候选复用工艺图和 BOM 版本表，按 MES 原配方、工序、连接、适用条件和确切品目固定内容。兼容的路线直接引用原工艺，同产品中依赖新工艺的配方指向相应工艺候选。同步结果列出新增数量。工程在 BOM 管理查看各版用料和工艺图，通过原工程确认入口核对适用范围。

每次成功读取会记录本次观察到的候选版本，支持同一内容重复拉取以及 MES 从 A 改成 B 后回到 A。工程确认串行核对同一产品，已被替代的候选与其他配方冲突的品目会收到对应提示。验证覆盖历史来源和正式选择、独立工序定义、投料节点、已保存的模板和型号草稿。

12 月 9 日线上从 BOM 模板拉取 8 款产品的 34 份 MES 配方，新增 17 份 BOM 候选和 7 条工艺候选。从 BOM 管理再次同步，两类新增数均为 0。骑士黑色型号的新版本列出注塑 PC 垫圈，副牌 PC 透明用量为 0.02 g。上线前后核对 114 份已有 BOM、70 条工程确认记录、产品模板配置和亮甲 2.0 型号草稿，用量仍为 22.13123456 g。后端 163 项通过，2 项旧快照测试跳过，前端 47 项通过。

## 2026-12-09 产品工艺与工程配方编制

工程资料的 BOM 模板页可为无工艺产品编制默认用料。点「新建工艺路线」后在独立页签编辑，保存自动回到来源单据并选中新路线。工艺管理同时列出没有 MES 路线的产品、本地工艺与 MES 工艺。产品路线可从空白或已有模板创建，工程确认后可显式另存为通用工艺快照。页签保留当前会话的进度，工程表单按用户、产品及来源单据恢复。

颜色配方可留空白或复制同工艺的通用用料，保留精确用量、单位、投料节点和基准产量。多副本按标准颜色和路线副本 ID 选择。工程确认只使配方可供新型号引用，型号取得独立候选 BOM。正式投产颜色、既有客户编码和 SKU 的签发继续使用原业务入口。数据库迁移新增工程配方关联表和通用工艺快照表。

隔离 PostgreSQL 验证了同产品两个 V1 工艺、工程确认与通用快照、重复申请和重试、八位小数、不同色的新型号草稿、历史来源与正式选择。真实浏览器在隔离环境走通透甲从零建路线、带回草稿、切页刷新恢复用量，以及亮甲复制默认配方、现场新增标准颜色并工程确认。生产验收仅作只读核对。

线上只读验收确认亮甲 2.0 当前配方带回 10 行用料，透甲 2.0 可打开产品工艺编制并返回原标签。发布前后 131 份 BOM、2,735 行用料、70 条正式选择、548 份工艺、179 个 BOM 路线副本的记录校验值一致。

## 2026-12-09 工艺路线列表与画布

新建产品工艺路线默认按工序逐行编辑。画布按需加载，复用 MES 的 X6。工序拖到连线上会插入，拖到空白处可接出分支或汇合。拆分带条件的连接时，由工程人员选择保留规则的一段。两种视图共享草稿，具备权限的工程人员可以就地新增并确认标准工序。

隔离浏览器通过透甲 2.0 验证了普通线插入、空白处新增、端口连接、移动节点、刷新恢复、回填原 BOM 草稿，以及取消和确认删除测试版本。用五节点分支验证拆线后保留原边号、条件和标签。隔离 PostgreSQL 验证了两个并发请求和一次重试只生成一条路线，工序确认失败时整笔回滚。独立代码审查已完成。

线上核对了透甲 2.0 的工序库和亮甲 2.0 的带 UV 历史路线。同名工序以编码区分。仅切换视图可以关闭，实际修改在关闭前要求确认。工艺专项前端 113 项、后端 119 项通过。全量回归另有 1 项开模来源图片预览的旧断言在发布前版本也失败，收样页的 3 项超时在单独重跑该套 84 项时全部通过。

## 2026-12-09 型号与颜色 BOM 编辑

BOM 管理从产品进入型号列表，按权限显示新建型号和发起开模申请。选定标准手机后显示权威机型码，带出项目名称和负责人。项目号沿用现有发号器。只有一条适用工艺时带出默认配方，多条工艺可手动选择。开模申请使用原表单并带入产品和唯一匹配的审批类型。

点击颜色详情中的「编辑 BOM」直接进入物料表。首次保存建立该 SKU 的草稿，继续保存沿用该草稿，工程确认仅对该品目生效。复用原有物料、工序、模板复制、工程权限和审计。新增的 `plm_sku_bom_revision` 记录来源、范围和版本。来源别名归并、精确用量及过期写入校验在服务端执行。

隔离 PostgreSQL 验收使用骑士黑色 `NFA4020129602` 的 18 行物料和一份覆盖 333 个品目的共用配方。黑色首行从 18.5 g 调为 19 g 并确认，逐一比较其余 332 个品目和共用 BOM 指纹。另测八位小数、增删物料、重复请求、两名工程师同时保存和共用来源冲突。浏览器在隔离接口数据上验证了编辑、取消、确认、颜色切换、新型号预填和申请入口。生产权威库只读核对 iPhone 17 Pro（1144）、18 Pro（1217）、Galaxy Z Fold6（1349）和 Moto G37／G47（1304）。

前端专项 208 项、后端专项 182 项通过，前端类型检查与构建通过。业务代码、界面及迁移新增 1,025 行、删减 88 行，测试及夹具新增 339 行、删减 9 行。新增代码主要用于单 SKU 草稿的数据约束、事务保存和直接编辑入口。产品、物料和钉钉申请沿用现有接口。首次发布前采用隔离验收与生产只读核对。

生产后端 `3c8365d`、前端 `7da3580` 已上线。骑士黑色 `NFA4020129602` 的编辑弹窗有 18 行物料，关闭详情后可立即进入新建型号。在线表单分别带出 iPhone 17 Pro 的 1144 和 18 Pro 的 1217。选择骑士 1.0 标准路线会预览默认黑色配方的 17 行，含副牌 PC 透明 18.5 g 和 TPU 原料 49.25 g。该 SKU 的候选版本比通用模板多一行注塑 PC 垫圈用料 0.02 g。

线上两轮验收均取消表单。发布前后 13 组数据的记录数与整行校验值一致，含 131 份 BOM、2,735 行物料和 3,549 条 SKU 来源记录。SKU 版本表共 0 条。前端编辑、跳转与模板专项 32 项通过，服务和数据库健康检查通过。
