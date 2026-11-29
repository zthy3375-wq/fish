# 邯院通非商业转向核查

核查日期为 2026-11-30（北京时间）。主线基线为 [`dca5582`](https://github.com/zthy3375-wq/fish/tree/dca558241f342d3899ad5e73628a085593a3f5a0)，已发布 iPhone 源码抽查基线为 [`f387938`](https://github.com/zthy3375-wq/fish/tree/f387938236416025d81b4036e5c8613ed4a60e3b)。

## 检查范围与处置

| 范围 | 核查结果 |
| --- | --- |
| 主线 Android、SwiftUI、Vue/Web、配置与依赖 | 未发现校屿入口、商家入驻、会员、付费推广、首页广告轮播、优惠券或交易抽成的现行实现。独立 iPhone 发行分支的快照亦未发现这批试验模块 |
| 主线 CloudBase、API 路由、SQL、测试与部署定义 | 未发现试验商家接口、`hyt_commerce` 数据库结构、商家角色或上线配置。试验分支的文档描述隔离部署方案，生产部署和收费关闭。本轮以源码和发布记录为核查范围 |
| 文档与规划 | README、维护指引与状态文档记录免费、无商业广告的长期方向。V1.0/V2.0 融资档案独立保留。历史研究文档标明当时的许可，链接现行说明 |
| 正常校园消费 | 保留趣智、胖乖及其他第三方的现有充值、支付、订单、服务入口与相关测试。胖乖资料中的商户小票、设备运营商和支付渠道属于第三方业务 |
| 教务、学习通、快递、地图、社区、私信与关注、荣誉与成就、管理、个人安排与小组件 | 路由、原生业务、数据库、账号权限与存储规则沿用主线基线。本次客户端改动限于关于页声明、Web 元数据和许可资源打包 |
| 下载与更新网站 | 核对独立站点的 `public/download.html` 并准备未上线的声明补丁。版本元数据、APK 和后台路由保持原有代码 |

**删除文件清单为空。** 商业代码从未进入本次核查的主线基线。关闭试验草稿 [PR #122](https://github.com/zthy3375-wq/fish/pull/122)，保留原分支及提交。更新分支没有 SQL 迁移、数据库操作、生产配置或发布工作流改动。

## 历史保留和后续清理确认项

| 历史对象 | 位置或范围 |
| --- | --- |
| 商业试验分支 | [`feat/campus-commerce-v1-20261127` / `509133b`](https://github.com/zthy3375-wq/fish/tree/509133be01cc1a984c410328e388afe5a0962d3b)，含 `merchant/`、`src/components/commerce/`、`src/services/commerce.ts`、iOS `Features/Commerce/`、`cloudbase/commerce-schema.sql`、`cloudbase/functions/community/commerce.mjs`、`docs/commerce/`、测试与相关入口 |
| 试验构建与隔离环境 | 分支说明中的 Android 并装包 `org.handancampus.app.commercepreview`、iOS Debug、商家工作台、隔离 CloudBase 环境与试验数据。仓库留有构建方案，仍可访问的环境及制品归属需在实际停用或清理前确认 |
| 融资资料 | 《校屿天使轮融资资料 V1.0》《校屿天使轮融资资料 V2.0》及对应 ZIP，保留各自原位。它们不属于 `fish` 主线发布资料 |

## 权属与许可

主线从首个提交 `41f0716` 开始带有 MIT。审查基线的非合并提交在 Git 中归于 `zthy3375-wq`，可见提交说明未发现共同作者标注。原版声明仍为 `Copyright (c) 2026 Handan Campus contributors`。Git 署名、提交或管理员身份只能提供来源线索。私下共同创作、委托、转让、资源归属或其他授权需由对应权利人确认。授权未核实的内容不纳入新许可。

`LICENSE` 使用 [PolyForm 官方 1.0.0 文本](https://polyformproject.org/licenses/noncommercial/1.0.0)，`licenses/MIT.txt` 原样保留调整前的授权与署名。新原创改动经过权利人确认才适用新许可。历史授予的 MIT 权利和第三方声明继续有效。参见 [许可适用说明](../LICENSING.md) 与 [贡献规范](../CONTRIBUTING.md)。

## 变更文件

| 变更 | 路径 |
| --- | --- |
| 新增 | `LICENSING.md`、`licenses/MIT.txt`、`docs/NONCOMMERCIAL-TRANSITION.md` |
| 修改许可、维护和开发资料 | `LICENSE`、`THIRD_PARTY_NOTICES.md`、`README.md`、`CONTRIBUTING.md`、`AGENTS.md`、`docs/README.md`、`docs/STATUS.md`、`docs/RESEARCH.md`、`docs/OPEN-SOURCE-STRATEGY.md` |
| 修改应用声明和许可资源 | `src/App.vue`、`index.html`、`public/manifest.webmanifest`、`package.json`、`package-lock.json`、`vite.config.ts`、`ios-native/Hanyuantong/Views/ProfileView.swift`、`ios-native/Scripts/generate_project.py`、`ios-native/Hanyuantong.xcodeproj/project.pbxproj` |
| 修改回归测试 | `ios-native/UITests/NativeSmokeTests.swift`。从已知位置以短距离滚动寻找资料和备份入口，覆盖 SwiftUI 列表自动恢复位置的情况 |
| 网站独立草稿 | `public/download.html`（下载站源码仓库） |

在审批 PR 中记录前端、后端、Android 与 iOS 检查和证据。真实学校账号、验证码、现实支付、扫码出水和生产社区账号不用于本轮自动化验收。
