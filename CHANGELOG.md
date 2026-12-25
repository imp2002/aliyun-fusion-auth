# 更新日志

简体中文 | [English](doc/changelog.en.md)

## 0.2.5

- 修复 iOS 端阿里云闭源 SDK（`AlicomFusionAuth 1.2.14/1.2.15`）内部 `ACMMonitor` 在自有 `NSOperationQueue` 拷贝 `monitorArray` 与 `ACMCacheManager` 回调在独立 GCD 队列清空 `monitorArray` 发生跨线程竞态，进而抛出 `NSRangeException: range {0, 5} extends beyond bounds for empty array` 导致闪退的问题：在 `AFSDKCleanup` 中仅针对已验证版本的 `ACMMonitor.setMonitorArray:` 注入带 `NSRecursiveLock` 保护的 `NSMutableArray` 包装，不影响其他任何类，并补充 macOS 原生并发压力测试。

## 0.2.4

- 修复 iOS 一键登录主按钮与协议弹窗按钮因斜向渐变图按默认平铺（Tile）拉伸而出现竖向蓝色条纹的问题，改为纯色品牌蓝 `#0092FF` / `#007CE0` 配合 `UIImageResizingModeStretch`。
- 重构 iOS 与 Android 一键登录二次协议确认弹窗为底部上滑浮动卡片样式（对齐 Flutter 底部 Sheet：24pt 圆角、顶部拖拽条、清晰居中的可点击蓝色协议链接、底部满宽 50pt 按钮与「暂不同意」关闭入口），修复 iOS 弹窗中协议正文被按钮遮挡且底部留白过大的问题。

## 0.2.3

- 修复 Android 应用内短信认证交接阶段调用 `FusionSmsActivity.setVisible(false)` 导致 Android 6.0+ 在 `FusionSmsActivity` 重新 `onResume()` 时抛出 `IllegalStateException: did not call finish() prior to onResume() completing` 的崩溃。
- 为 Android 后台保活的 `FusionSmsActivity` 增加作用域绑定的 `ActivityLifecycleCallbacks`（随会话 `release()` 严格反注册）：一旦主页面退出导致底层短信页重新露面，立即无动画 `finish()` 并清理会话；若系统回收/重建该 Activity 则及时失效会话，杜绝空白露底、悬空引用与卡死。
- 优化 Android 一键登录页 `alignOverlay`：缓存「换号」胶囊坐标依赖尺寸，消除 `OnGlobalLayoutListener` 热路径重复测量与文本宽度计算；同步加固协议页 `WebView` 销毁前解绑父容器及 URL `userInfo` 校验。
- 修复 Dart 层 `app_sms_ready` 晚于 `cancel()` 抵达时残留 `_smsSessionId` 及短信终端错误未同步清空会话状态的竞态问题。

## 0.2.2

- 修复 iOS 全屏一键登录页协议勾选栏因 `contentView` 导航栏偏移而被推至屏幕底部之外不可见的问题，改为紧贴次级入口下方展示并绘制浅/深色自适配圆形勾选图标。
- Android 与 iOS 原生一键登录页全面对齐 Flutter 视觉语言（`#FFFFFF`/`#111214` 底色、居中 64×64 品牌圆角手机徽标、淡入淡出过渡动画）：「换号」以精致浅蓝胶囊标签展示在脱敏手机号右侧，主按钮下方精简为 `密码登录 | 邮箱验证码登录`。
- Android 与 iOS 双端统一支持 `retainNumberPage` 原地按钮内「登录中…」状态，避免点击一键登录后提前关闭原生页并闪回底层加载页。
- 禁止 iOS 短信验证码失败后继续向未支持的「用户主动发短信（上行短信）」节点推进，避免阿里云后台产生无效上行短信失败记录。

## 0.2.1

- 发布说明同 `0.2.0`：支持 `allowSmsFallback`、`darkMode` 覆盖、原生一键确认协议弹窗、Android/iOS 全屏一键登录页重构及 iOS 控制器清理加固；修复发布流水线不再阻塞于 macOS 托管队列。

## 0.2.0

- 新增 `allowSmsFallback` 配置项：设为 `false` 时，Android 与 iOS 均彻底隐藏一键登录页的切验证码/换号按钮，且运营商取号失败时不再自动推进至短信节点，直接返回 `one_click_unavailable` 交由业务按策略回落（如密码登录）。
- 新增 `darkMode` 显式深浅色覆盖，修复 Android 端在 App 手动切换深浅色时与系统主题错位导致的白屏闪烁问题，同时修复 Android 状态栏图标深浅色反转（`setLightColor(!isDark)`）。
- 重构 Android 一键登录页覆盖布局：消除 `OnGlobalLayoutListener` 每次布局无条件重绘/遍历视图树的抖动；动态按参数渲染「换号 / 密码登录 / 邮箱登录」入口及分割线；接入原生一键确认协议弹窗（未勾选点击直接弹出同意并登录）与扩大协议点击热区；主按钮增加按压态反馈与 26dp 粗体脱敏号码。
- 重构 iOS 全屏原生一键登录页（不再依赖透明弹窗卡片硬拼 Flutter 坐标）：严格水平居中、支持 `greeting` 问候语与 `darkMode` 深浅色同步、接入原生一键确认协议弹窗（`privacyAlertIsNeedShow` + `privacyAlertIsNeedAutoLogin`）与纯蓝竖线分隔入口；同时修复 `AFLoginCard` 历史调用方的水平居中与仅邮箱入口布局。
- 加固 iOS `AFDismissOwnedController`：在原生控制器处于 `isBeingPresented` 且无 `transitionCoordinator` 时进行有界重试并递归收起子弹窗，彻底杜绝原生授权浮层残留在首页上方。

## 0.1.7（2026-10-24）

- iOS 保留登录按钮的加载效果和操作遮罩，直到原生窗口确认关闭后才释放，避免 SDK 清理期间按钮闪回并重新响应操作。

## 0.1.6（2026-10-24）

- 新增 `snapshotNumberPage()`，为保留的 iOS 号码授权页返回内存 PNG 和 Flutter 坐标，供登录路由承接原生关闭过程。
- 调用方可先绘制快照，再等待 `cancel` 完成后导航，避免独立的原生号码卡片晚于首页消失；退出时释放解码图像。
- 快照不创建新认证请求，不修改协议、短信、原厂 SDK 或 Android 流程；已取消请求的迟到快照会被拒绝。

## 0.1.5（2026-10-24）

- 新增仅用于 iOS 登录的 `retainNumberPage`：返回凭证后继续保留原生号码授权页，供应用完成服务端核验和页面过渡，再通过 `cancel` 释放。
- 已勾选后点击一键登录，在原按钮内显示“登录中”和转圈，保留号码及协议，拦截重复操作；新增 `FusionAuthStage.authorizing` 和结果 `numberPageRetained`。
- 保留页面仍由原请求持有，禁止并发认证，忽略重复凭证和完成回调；取消、引擎分离和会话超时仍会清理原生视图、动画及 SDK。默认调用、Android 和融合短信行为保持兼容。

## 0.1.4（2026-10-24）

- 原生号码授权页的协议文字统一为 13 号（iOS 卡片继续跟随文字缩放），运营商协议和应用协议名称使用《书名号》，保留原有链接与勾选逻辑。
- 原生 UI 使用整体协议字号配置，前缀与各协议名称同字号；应用自有的 Flutter 协议组件不受影响。

## 0.1.3（2026-10-24）

- 新增可选 `onStageChanged` 回调和 `FusionAuthStage`：区分号码页已展示与切换短信，避免应用将等待登录误当成持续取号。
- 应用短信交接等待回调完成后再收起原生界面，允许应用先绘制手机号表单，避免换号时露出旧的取号加载提示。
- 状态通知按认证请求隔离，忽略重复、逆序及过期通知；不改变协议授权、融合短信会话或凭证核验。原厂 SDK 二进制版本不变。

## 0.1.2（2026-10-24）

- 修正 `phoneInputLabel` 的行为：仅自定义换号文案，点击后继续 SDK 融合认证的手机号与验证码输入、短信发送及凭证生成，不再清理会话并返回 `phone_input`。
- 运营商节点失败或进入短信页时继续当前融合认证流程，成功凭证仍须通过业务服务端核验。
- iOS 卡片中的“本机号码一键登录”仅显示在按钮内，脱敏号码居中并为右侧换号预留空间；隐藏重复标题及服务商提示，保留运营商协议。
- 新增可选 `appSms`、`startWithSms`、`smsSessionId`、`sendSmsCode` 和 `submitSmsCode`：应用可以复用现有短信表单，短信仍由融合 SDK 发送并生成服务端验证凭证。
- 回落到应用短信表单时保留原生会话，后端拒绝验证码后支持修改重试；发送成功才完成请求，取消及超时清理待处理操作，并校验协议、会话及发送号码。
- 新增仅用于登录的可选 `deferConsentToNative`，允许未勾选时先获取本机号码，登录、短信发送及提交仍要求明确同意。
- 统一未勾选提醒为“请先阅读并勾选同意下方协议”，加宽提示框；全屏号码页同样居中号码并隐藏服务提示。
- 保留默认原生短信界面；启用应用短信表单需要完整重建原生 App。原厂 SDK 二进制版本不变。

## 0.1.1（2026-10-23）

- 新增 iOS `FusionAuthLoginCard`，通过公开 SDK 接口配置原生登录卡片的位置、颜色和文字缩放，保留脱敏号码及运营商授权。
- 新增登录场景 `phoneInputLabel`：换号或运营商认证不可用后返回 `phone_input`，供应用展示自己的手机号验证码表单。
- 新增 `alternateLoginLabel` 和 `emailLoginLabel`，分别通过 `alternative_login` 和 `email_login` 返回密码等其他方式或邮箱验证码登录入口。
- 切换登录方式前先关闭原生页面并完成会话清理，不生成或提交认证凭证。
- iOS 卡片中的密码和邮箱入口以细竖线分隔，按钮宽度按文案测量；协议放在登录操作下方，加粗并左对齐。
- 未勾选运营商协议时，登录按钮保持正常颜色，点击仅提示勾选；勾选后由 SDK 执行授权。
- 更新中文和英文接入说明，补充卡片布局、取消清理、备用入口及协议交互的回归检查。

## 0.1.0

- 首次发布 `aliyun_fusion_auth`，支持 Android 和 iOS。
- 内置 Android 融合认证 SDK 1.2.16 和 iOS SDK 1.2.15 分发包（其中的 framework 自报版本为 1.2.14）。
- 为登录/注册（`100001`）和重置密码（`100003`）提供类型明确的配置和结果。
- 初始化 SDK 前要求用户明确同意应用隐私政策，并支持配置应用协议。
- 返回供服务端核验的不透明验证凭证，不记录 Token 日志，不提供模拟认证结果。
- 限制认证持续时间，在取消时关闭原生界面，并拒绝重叠请求。
- Android 从短信验证码页面返回修改手机号时，保持认证流程继续。
- 打包 iOS 真机及模拟器 XCFramework 切片、资源包和厂商隐私清单。
- 默认集成不包含可选的友盟设备/风控组件。
- 提供手动配置示例、服务端集成说明和真机验证清单。
- 增加严格 Dart 分析、原生代码格式规则，以及超时和 SDK 事件处理的回归检查。

投入生产前，仍需验证真机运营商认证和完整服务端流程。
# 0.1.8（2026-10-26）

- 优化 Android 原生认证页布局和协议弹窗。
- 支持重置密码场景的短信页面交接。

