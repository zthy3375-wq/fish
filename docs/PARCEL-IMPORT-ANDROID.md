# 校园取件 Android 独立测试

## 当前可用路径

在官方物流详情选择分享，接收方选「导入到校园取件」。也可以从首页「取快递」进入右上角设置，选择一张物流截图或粘贴本人包裹文本。可在断网环境使用。先逐项核对运单号和取件码，再勾选保存。页面可按待取、运输中、已完成和待核对查看。点击卡片显示驿站、入库时间及来源已提供的轨迹。取件码旁的按钮只复制该码。淘宝、拼多多出库身份码沿用原有官方入口。

识别引擎使用 Tesseract4Android 4.9.0 和随 APK 打包的简体中文模型。构建时按固定提交下载模型并校验 SHA-256。手机识别无需模型下载、网络访问或购物账号授权。图片处理在工作线程进行，限制输入文件、像素和识别等待时间。只保存用户确认的字段，原图和原始分享文本均不写入包裹库。包裹库使用 Android Keystore 和 AES-GCM 保存，可在设置中清除。[引擎文档](https://github.com/adaptech-cz/Tesseract4Android) · [模型与许可证](https://github.com/tesseract-ocr/tessdata_fast/tree/87416418657359cb625c412a48b6e1d6d41c29bd)

两次导入同一完整运单可补全字段；同一个取件码可属于多条运单。遮盖的数字保持原样。仅有部分号码时保留独立来源记录；相同内容再次导入且缺少完整运单时由用户决定是否另存一件。无入库时间、轨迹或取件码的页面保留缺失值。页面下拉重新读取本机记录；确认过的旧截图可能已经过时。多列、长图、过小字体、隐藏字段以及购物链接的分享摘要，均可能导致无法识别或只能识别部分信息。核对页可放弃不匹配的行。

## 五个参考项目的源码核查

| 项目和版本 | 核查的位置和发现 | 对邯院通的意义 |
| --- | --- | --- |
| Parcly，GPL-3.0，7f38825 | 淘宝连接器先读驿站包裹，再读已买订单和物流详情，解析运单和取件字段。拼多多连接器编排订单列表、详情及轨迹，多路数据经连接器管理器汇总。同步优化器会跳过已完结包裹和近期已查详情。内置商城页面拦截离开商城的跳转。见[淘宝](https://github.com/Granter-z/parcly/blob/7f38825/lib/platform/connectors/taobao_connector.dart)、[拼多多](https://github.com/Granter-z/parcly/blob/7f38825/lib/platform/connectors/pdd_connector.dart)、[会话处理](https://github.com/Granter-z/parcly/blob/7f38825/lib/ui/screens/pdd/pdd_web_screen.dart)、[合并测试](https://github.com/Granter-z/parcly/blob/7f38825/test/package_merge_sync_test.dart)。 | 可参考完整运单匹配和终态缓存。其商城方案要求改变购物入口，未证明原生拼多多与第三方网页能长期同时登录。 |
| ParcelHelper，GPL-3.0，3065526 | Swift 服务按账号读取会话；菜鸟包裹列表解析驿站、运单和取件字段，轨迹单独查询。拼多多分别处理驿站包裹与网页订单，网页同步开关初值为 false；查件服务有独立的快递鸟凭据配置。见[菜鸟查询](https://github.com/O96u/ParcelHelper/blob/3065526/App/CainiaoSyncService.swift)、[拼多多驿站](https://github.com/O96u/ParcelHelper/blob/3065526/App/PddSyncService.swift)、[保护开关](https://github.com/O96u/ParcelHelper/blob/3065526/App/PlatformAccounts.swift)、[物流服务](https://github.com/O96u/ParcelHelper/blob/3065526/App/NativeTracking.swift)、[数据模型测试](https://github.com/O96u/ParcelHelper/blob/3065526/Tests/ParcelModelTests.swift)。 | 新建独立网页存储可隔离本应用的多个账号；依然没有平台发放双端会话或允许独立校园 App 使用同一数据通道的证据。 |
| HandyCode，MIT，6643086 | Android 原生页承载官方网页，按域名、URL 和页面状态处理登录、返回和刷新。菜鸟布局脚本从既有页面元素呈现内容，保留官方交互。见[菜鸟页面](https://github.com/xianhe51920/handycode/blob/6643086/app/src/main/java/com/fairycrane/handycode/CainiaoPage.java)、[拼多多页面](https://github.com/xianhe51920/handycode/blob/6643086/app/src/main/java/com/fairycrane/handycode/PddPage.java)、[加载保护](https://github.com/xianhe51920/handycode/blob/6643086/app/src/main/java/com/fairycrane/handycode/TaobaoLoadGuard.java)、[页面测试](https://github.com/xianhe51920/handycode/blob/6643086/tests/cainiao-layout.test.mjs)。 | 官方页面和身份码入口能服务出库。源码未给出独立校园应用可授权取得全量待取列表的接口。 |
| 码上闪记，GPL-3.0，2944322 | 分享接收器接图片和文本，端侧中文 OCR 提供文字行及位置，解析器按卡片邻近关系、上下文、号码形状识别，测试覆盖同屏多码。快递100辅助类发 GET，请求形式与官方驿站取件码文档要求的企业签名 POST 不一致。见[分享入口](https://github.com/zixij644-elaborate/pickup-code-app/blob/2944322/app/src/main/java/com/pickupcode/app/share/ShareReceiver.kt)、[识别器](https://github.com/zixij644-elaborate/pickup-code-app/blob/2944322/app/src/main/java/com/pickupcode/app/extractor/CodeExtractor.kt)、[查码调用](https://github.com/zixij644-elaborate/pickup-code-app/blob/2944322/app/src/main/java/com/pickupcode/app/kuaidi100/Kuaidi100Verifier.kt)、[多码测试](https://github.com/zixij644-elaborate/pickup-code-app/blob/2944322/app/src/test/java/com/pickupcode/app/extractor/MultiCodeAddressTest.kt)。 | 分享路径可由用户直接授权。仓库中存在请求函数不足以证明该调用有效或邯院通获得权限。 |
| Pickup Code Launcher，MIT，5bd6e21 | 批量导图入口逐张解码、校正方向、调用中文 ML Kit，交由 ParcelParser 生成草稿并由 ParcelStore 去重。另有阈值分割、连通域与数字 CNN 的 PickupOcr。快捷入口与图片解析分开。见[实际导图调用](https://github.com/On-aroll/pickup-code-launcher/blob/5bd6e21/app/src/main/java/cn/pickup/launcher/ParcelImporter.java)、[解析器](https://github.com/On-aroll/pickup-code-launcher/blob/5bd6e21/app/src/main/java/cn/pickup/launcher/ParcelParser.java)、[数字 OCR](https://github.com/On-aroll/pickup-code-launcher/blob/5bd6e21/app/src/main/java/cn/pickup/launcher/PickupOcr.java)、[解析测试](https://github.com/On-aroll/pickup-code-launcher/blob/5bd6e21/app/src/test/java/cn/pickup/launcher/ParcelParserTest.java)。 | 数字模型覆盖有限，邯院通独立实现包含中文标签、货架字母和运单的联合识别。本次未移植上述五个项目的源码。 |

## 线上数据源资格与覆盖

| 来源 | 可以核实的能力 | 本次接入状态 |
| --- | --- | --- |
| 淘宝 | 官方开放平台说明商家授权后可查该商家的订单。参考项目使用消费者网页会话，渠道不同。[官方授权说明](https://developer.alibaba.com/docs/doc.htm?articleId=118848&docType=1&treeId=780) | 未核实适用于邯院通的全量买家订单及驿站数据授权。未发起真实账号请求。 |
| 拼多多 | 两个参考项目各自记录了网页登录与官方 App 会话可能互斥。缺少平台会话策略与本项目账号双端实测。 | 安卓导入不建立拼多多登录、保活或后台请求。官方 App 的七个会话场景均未在真实账号上验证，登录互斥的服务端原因尚未独立证实。 |
| 菜鸟取件码 | 业务产品说明可凭运单号及收件手机号鉴权取单票驿站码，列明多个末端品牌。未查得本项目的消费者包裹目录授权、邯郸学院站实测覆盖或公开的项目成交价及配额。[产品页](https://tech.cainiao.com/productv2/ProductIndex/6) | 查单条件明确，当前项目无已开通凭据，未发起真实请求。 |
| 快递鸟 | 物流轨迹 API 可以增购取件码产品，同时返回驿站和取件码。官方要求企业账户、购买对应产品并在查询中请求返回该字段，明确列有菜鸟。具体取件码套餐单价、限流和本校到码率未核实。[官方升级说明](https://www.kdniao.com/message/detail/128168) | 未开通或购买。轨迹试用额度无法证明有取件码授权。 |
| 快递100 | 轨迹与驿站取件码分别有文档。轨迹查询同单至少间隔半小时，每日不超过 48 次。云平台有 4500 元／30 万次的实时轨迹套餐示例；具体取件码价格及可查订单范围需单独核实。取件码查询要求企业版授权码、签名、快递公司及运单号。[轨迹限制](https://api.kuaidi100.com/document/5f0ffb5ebc8da837cbd8aefc.html) · [轨迹套餐](https://cloud.kuaidi100.com/platform/productdetail/32164353180.shtml) · [驿站取件码](https://api.kuaidi100.com/document/qujianmaapi) | 当前没有本项目的已启用取件码产品凭据。没有借用其他项目的密钥，也没有用未经授权的运单做探测。 |

## 手机验收条件

安装包名为 `org.handancampus.app.parcelpilot`。本人在淘宝与拼多多各找一个仍在邯郸学院驿站的包裹，比较原平台与邯院通显示的运单尾号、取件码、驿站和入库时间；再次分享、关闭并重新打开、切换到原 App 验证登录及出库码，并在取件后导入更新状态。另用一张包含两件包裹的本人原图确认关联、识别与去重。反馈仅需系统版本、来源、识别条数、字段是否一致及遇到的操作步骤，无需上传原图、完整号码或凭据。

本机导入读取用户实际给出的内容；不会根据运单号猜测取件码，无法补全平台隐藏字段。Android 阶段还需要上述真实包裹及官方 App 环境，iOS 移植留待此阶段验收。

## 2026-11-29 验收记录

本次交付使用独立包名，APK 为 46,289,826 字节，SHA-256 为 `586a79158b633efe03f3ce191c2e15334d2fc09307c69f1b44304c7a29c784eb`。已检查 Android 签名、四种 ABI、内置中文模型和许可证。取件引擎及原生页面在 `0f20ae3` 通过独立 CI。测试分支后续为断网冷启动增加了入口，首页等待校园信息期间也显示同一个「取快递」按钮。CI 使用单独生成的临时签名。[构建、设备测试和截图](https://github.com/zthy3375-wq/fish/actions/runs/46219115068)

| 验收项 | 实际观测 |
| --- | --- |
| 图片输入 | 在 Android 10（API 29）模拟器关闭 Wi-Fi 和移动数据，把含两件包裹的合成 PNG 写入媒体库，经系统图片分享入口启动取件页。离线 OCR 同时识别两组完整号码，界面核对两组运单和取件码均对应，勾选保存后显示两张卡。 |
| 文本输入与去重 | 通过系统文本分享导入另一条合成记录，核对页、详情页和复制入口可用。重复分享后条数保持为一。检查包裹专用存储文件未见样例运单和取件码明文。 |
| 缓存与交互 | 验证了分类切换、包裹详情、返回、强制停止后再次打开、下拉重新读取、设置中清除导入记录。在未安装两款购物 App 的模拟器上分别点击了两个出库码入口，记录了分发尝试。空状态、导入后及设置的三张截图来自设备上实际运行的 Activity。 |
| 回归 | Android 取件相关 30 项通过，包含解析、合并、会话错误分支、官方跳转选择、剪贴板和原生页面。前端 61 个测试文件、548 项通过。对参考项目另在隔离目录运行了 ParcelHelper 菜鸟身份页测试和 HandyCode 的三项页面测试。 |
| 实际校园订单 | 本轮真实待取包裹样本为 0。邯郸学院驿站的淘宝件、拼多多件、实物取走后的状态以及两款官方 App 内的出库身份码仍需本人手机验收。 |
| 拼多多会话 | 未发起第三方网页登录，未读取官方 App 会话，未执行拼多多后台同步。原 App 已登录后授权、授权后重开、购物后同步、反复切换、重启、后台同步、长期存续七项均无双登录真机结果。 |

交付前在 Android 10 模拟器重新安装上方校验值对应的 APK。冷启动显示「正在准备你的校园信息…」时，实际点击首页「取快递」后前台切换到 `ParcelDirectoryActivity`。重新关闭网络并运行双包裹系统分享、保存、详情及重开测试，设备报告 `OK (1 test)`。另从取件设置打开系统文件选择器，选中独立生成的单件测试图片，回到核对页后逐项匹配了图中运单号和取件码。两次使用的图片均为合成测试输入。[最终分支的独立构建、设备测试与回归结果](https://github.com/zthy3375-wq/fish/actions/runs/46220322441)

## 按运单主动查件的独立验证（2026-11-29）

本分支在现有快递100取件码工具中增加了实时轨迹查询。账号凭据仅在执行查询的服务端进程读取。提供完整运单号和已知承运商时，单次调用官方实时查询接口，校验回包的运单号与承运商后返回状态与带时间的轨迹。仅提供运单号时，可以在具备单号识别权限的账号上显式开启识别。出现多个候选会停止，不逐家试查。实时轨迹不生成驿站名或取件码。[轨迹文档](https://api.kuaidi100.com/document/5f0ffb5ebc8da837cbd8aefc.html) · [智能识别权限](https://api.kuaidi100.com/document/5f1106542977d50a94e10241)

- 无单号连通性验证可运行 `node scripts/parcel-kuaidi100.mjs --probe-tracking`。实际执行时快递100返回业务码 400，提示数据不完整。对快递鸟同样发送不含用户和运单的请求，得到缺少 EBusinessID 的业务错误。二者均未返回真实包裹。
- 独立验证了快递100官方开发者工具 1.1.2 的免费路径。使用工具文档的示例单号，HTTPS 调用返回示例号码、7 处日期和每日免费调用提示。无效字符串对照未返回带日期的节点。示例与本校订单无关联，无法据此评估轨迹、驿站或取件码准确率。官方定位为 AI Agent，每日 10 次。未取得将共享额度用于校园 App 对外服务的确认。[官方说明](https://api.kuaidi100.com/document/skills-product-docs)
- 本人真实运单联调需在 [快递100注册](https://api.kuaidi100.com/register) 后，在「我的服务 / 单量总览」确认物流查询试用余额，在「我的信息 → 企业信息」获取 customer、key。由测试进程以 `KUAIDI100_CUSTOMER` 和 `KUAIDI100_KEY` 安全注入。经本人明确同意，使用 `node scripts/parcel-kuaidi100.mjs --live-tracking`，从标准输入传入 JSON，字段为 `trackingNumber`、`carrier`，必要时可提供 `receiverPhone`；若开通官方识别权限，可省略 `carrier` 并传 `detectCarrier: true`。只查询一票，终端仅显示事件数量和状态是否返回。同一运单至少间隔半小时。尚未获得可用于项目的凭据及经授权实件。[试用规则](https://api.kuaidi100.com/document/ceshidanlaing) · [后台流程](https://api.kuaidi100.com/document/5eb9f5a886b0df41883139f3)
- 快递100独立取码产品要求预充值且在入站前订阅，回调有取件码后再读取。快递鸟独立取码产品也要求入站前订阅；新版轨迹可附加取件码，厂商未在升级公告确认能补查已入站且未订阅的学生包裹。其新人活动列出 7 天 0 元、100 次快递查询，以及 1288 元组合方案（含 100 单取件码）。菜鸟物流科技按运单和收件手机号鉴权，公布覆盖 140+ 末端驿站，未查到邯郸学院站的实单覆盖或公开固定报价。[快递100取件码](https://api.kuaidi100.com/document/qujianmaapi) · [快递鸟订阅说明](https://www.kdniao.com/message/detail/125733) · [快递鸟套包](https://www.kdniao.com/activity/newRegister) · [菜鸟单票服务](https://tech.cainiao.com/productv2/ProductIndex/6)
- 此次尚无 Android 内真实查件结果。已安装测试版的截图识别和原生页面未改动，未部署云函数或购买单量。
