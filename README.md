# 邯院通 · Hanyuantong

邯院通是由学生独立开发、面向邯郸学院同学的非商业校园助手，旨在改善校园生活体验。项目免费使用，不植入商业广告，不开展以盈利为目的的运营。邯院通并非学校或校园服务商的官方应用。

项目将持续维护现有校园服务，并逐步建立面向后续学生开发者的维护与传承机制。学校公益支持、学生创新实践经费和非商业维护支持属于项目可接受的资源。趣智、胖乖等第三方服务的充值和消费仍按服务方自己的规则办理。

## 当前开发基线

苹果端最低支持 **iOS 16.0**。所有者于2026-11-17取消iOS15.4兼容；对应兼容分支及未签名测试IPA停止使用，后续开发以本基线为准。

| 项目 | 状态 |
| --- | --- |
| Android 线上版本 | 1.3.1 / 191，已发布强制更新；最低支持版本 191 |
| Android 正式版源码 | 1.3.1 / 191。整合社区荣誉与成就收藏，更新桌面图标 |
| iPhone | `ios-native/` 原生 Swift/SwiftUI，最低 iOS 16；模拟器与未签名构建验证，不等于真机可安装 |
| 集成分支 | `main`。版本合并与面向用户的更新推送独立进行 |

[身份荣誉与成就](docs/community-honors/README.md) · [schema 10 后台启用](docs/COMMUNITY-ACTIVATION-20261116.md) · [阅读与发帖设计](docs/COMMUNITY-READING-DESIGN.md) · [关注、粉丝与私信](docs/COMMUNITY-MESSAGES.md) · [安卓社区页面优化](docs/COMMUNITY-ANDROID-POLISH.md) · [搭子招募](docs/COMMUNITY-BUDDIES.md) · [投票与评论配图](docs/COMMUNITY-POLLS-COMMENTS.md) · [关注用户与动态](docs/COMMUNITY-FOLLOWING.md) · [兴趣分区与首页整理](docs/COMMUNITY-DISCOVERY.md) · [头像与轻量回应](docs/COMMUNITY-PARTICIPATION.md) · [社区回访功能与验证](docs/COMMUNITY-RETURN.md) · [树洞开发与验证](docs/TREEHOLE.md) · [1.2.4 发布记录](docs/ANDROID-1.2.4-RELEASE.md) · [按周调课说明](docs/COURSE-ADJUSTMENTS.md) · [两端优化验收](docs/ANDROID-IOS-REVIEW-20261114.md) · [状态与历史](docs/STATUS.md) · [文档导航](docs/README.md) · [苹果构建](ios-native/README.md)

[产品优化交付与截图](docs/product-quality/RESULTS.md) · [设计规范](DESIGN.md) · [验证记录](docs/product-quality/VALIDATION.md)

[本轮管理中心范围](docs/admin-center/BRIEF.md) · [验证与上线边界](docs/admin-center/VALIDATION.md) · [管理中心复核](docs/admin-center/FINISH-REVIEW.md)

[上一轮社区设计与范围](docs/community-redesign/BRIEF.md) · [社区验证与APK证据](docs/community-redesign/VALIDATION.md) · [社区独立复核](docs/community-redesign/FINISH-REVIEW.md)

[上一轮首页设计与范围](docs/home-redesign/BRIEF.md) · [验证记录](docs/home-redesign/VALIDATION.md)

## 功能与架构

最新 [test.18 社区与触控验收](docs/community-redesign/VALIDATION.md)：社区215、私信/粉丝27、触控72项通过；本轮改动与设备待验范围见记录。历史[test.15复核](docs/COMMUNITY-TEST15-REVIEW.md)保留供追溯。

| 模块 | Android | iPhone |
| --- | --- | --- |
| 界面 | Vue 3 / TypeScript / Capacitor；原生 Kotlin 服务 | SwiftUI 原生界面，官方认证使用 WKWebView |
| 教务 | 官方登录、课表、成绩、考试、离线缓存 | 对应原生实现；真实账号与设备待验收 |
| 学习通 | 官方登录、按课程读取、验证码恢复 | 原生读取与本机计划；真实完整性待验收 |
| 校园生活 | 趣智、胖乖、扫码与订单状态 | 原生钱包与扫码；支付 SDK、签约和蓝牙走官方入口 |
| 社区内测 | 独立账号、四主分区与兴趣标签、图文、昵称/匿名、楼中楼、头像上传、轻量回应、互动消息、参与/关注讨论、公开主页、举报屏蔽 | 原生对应实现；完整 CI 和真机验收状态见验证记录 |
| 个人安排 | 多学期课表、待办、备份、提醒、小组件 | 课表、待办、兼容备份、通知与 WidgetKit；真机能力配置待验收 |
| 快递与地图 | 官方 App 出库入口、离线校园平面图 | 官方页面与原生取件展示试验、校园平面图；真实取件待验收 |

学校缓存和个人数据独立。登录密码在官方页面输入，原生会话不暴露给界面。读取失败保留同账号、同学期的成功记录。考试按学期隔离，成绩历史独立于课表学期。不会通过查询状态自动创建新订单或重复启动设备。

当前 Android 架构继续维护，iPhone 使用 Swift，Flutter 验证分支停止开发。本分支已实现独立邯院通账号与分区图文树洞，支持昵称或匿名、评论、举报及后台管理；使用本版可用账号和密码直接注册。正式 Android 包名 `org.handancampus.app`，覆盖升级必须使用原签名。

## 开发与验证

GitHub 构建额度不足时，参见[本地免费测试构建](docs/LOCAL-BUILD.md)。

Node.js 22.12+，依赖以锁文件为准：

```sh
npm ci
npm run dev
npm run check
npm run test:ui
```

`check` 包括前端测试、两端共享教务脚本和 iOS 页面读取协议回归、TypeScript、生产构建。页面回归使用合成账号与数据，需要 Playwright Chromium。

Android 需要 JDK 21、SDK 35 和 build-tools 35.0.0：

```sh
npm run android:check
npm run android:apk
```

iPhone 需要 Mac / Xcode：

```sh
python3 ios-native/Scripts/generate_project.py
xcodebuild -project ios-native/Hanyuantong.xcodeproj -scheme Hanyuantong -destination 'platform=iOS Simulator,name=iPhone 16' CODE_SIGNING_ALLOWED=YES CODE_SIGN_IDENTITY=- test
```

共享教务脚本在两端保持逐字节一致。新增 Swift 文件后重新生成工程；CI 同时检查工程可复现性、模拟器回归和未签名设备编译。通知、小组件、官方登录、支付到账和物理设备出水仍需真机验收。

## 分支、测试包和发布

功能开发使用短期分支与 PR。仅在所有者明确要求推送时才更新蒲公英和腾讯云线上版本。构建成功、提交代码、交付测试 APK 均不代表发布授权。CI debug APK 使用测试签名；不能拿它覆盖正式签名包，勿为解决签名冲突卸载用户数据。

历史分支保留追溯；暂停的原生快递与统计试验不自动合入。详细状态以本轮代码和验证记录为准，旧版测试数量不代表本轮通过。

## 贡献与许可

许可调整生效后，经权利人授权的新原创代码采用 [PolyForm Noncommercial License 1.0.0](LICENSE)。历史版本已授予的 [MIT 权利](licenses/MIT.txt) 继续有效。源码范围、品牌和服务权限见 [许可适用说明](LICENSING.md)，第三方内容适用 [各自声明](THIRD_PARTY_NOTICES.md)。

请勿提交密码、Cookie、令牌、个人响应或未脱敏截图。参见 [安全说明](SECURITY.md) 与 [贡献规范](CONTRIBUTING.md)。
