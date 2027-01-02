# MuseSpace 1.9.12 交付记录

日期：2027-01-02。按 `BRIEF-1.9.12.md` 接续中断的工作树，审查并补齐两处缺口，完成可执行的源码检查。**未提交、未合并 main、未签名；本次没有生成或验收 1.9.12 APK。**

分支 `test-1.9.12`，HEAD 保持 `a4384d4`（1.9.11 基线）。版本为 `versionCode 592`、`versionName/xVersion 1.9.12`；checkin 和探针扫描 marker 已更新为 `v1912`。

## 功能与审查结果

- **只读探针**：沿用 DEX 大小写不敏感解析，输出 BGH、DHP、3U8 的实际描述符、字段、方法签名和 invoke 目标；BGH 及 A04/A06 的直接目标再展开一层，跨 DEX 处理。未增加 guest 类加载、初始化、调用或字段值读取，不输出消息内容、token 值或字符串原文。
- **5uF 调用方**：两遍扫描先收集目标定义，再扫描静态无参 void 方法及 `run()V` 的显式 DEX 调用点，保留 source/dex、调用方、pc、opcode 和完整目标签名。结果带 `scan_complete`、原因、遗漏数、已完成来源、已扫类数及比例。超时、解析失败、输出预算和一层目标上限均明示；类数分母标为 `known_dex`，未发现的 DEX 不冒充已扫完。
- **预算与缓存**：旧探针生产路径保持关闭，新三类 dump、调用方及一层展开有独立输出预算。1.9.12 可以替换旧版缓存；同版保留已有证据。此次补充了独立的调用方完整性保护，避免“一层 dump 已截断但调用方完整”的缓存被调用方不完整的报告覆盖，并增加回归用例。
- **NAS 优先导出**：固定 HTTPS 主机，`PUT /shared/tasks/diag/diag-<毫秒时间>-<UUID>.txt`，原始 UTF-8 正文，三个认证头及 `User-Agent: MuseSpace/1.9.12`。仓库未找到另一套工作区 API 映射，采用简报默认路径并已写代码注释。禁止跟随重定向，不读取或记录响应正文、认证头或异常消息。
- **回退与保留**：先把本次完整快照原子写入私有 `noBackupFilesDir/diagnostics-pending/`，再尝试 NAS；凭证缺失或失败时将同一份字节交给原 SAF/Drive 路径。NAS 接受或回退文件读回核对成功后删除本次快照；否则保留。没有已连接的回退文件时显示设置入口及本机保留状态。
- **设置与结果**：三项凭证存 MODE_PRIVATE SharedPreferences；项目没有现成加密存储依赖，未新增依赖。凭证文件排除云备份和设备迁移；输入遮蔽，不回填值，不保存 View 状态，不参与自动填充，弹窗设置 FLAG_SECURE。UI 显示通道和固定原因类别。此次补齐首次开启自动导出失败时的最近投递结果提示。
- **边界**：诊断生成内容保持原有流程，仅投递与探针内容按简报扩展；未修改通知发送/取消行为、右划处理或 attach 逻辑，未重新启用轮询通知。diff 人工审查和常见密钥模式检查未发现真实凭证；测试使用明确的 `TEST_*_1912` 假值。

## Leo 首次配置

1. 在宿主 app 的 **Settings → NAS 诊断导出** 填写 Access Client ID、Client Secret、工作区钥匙，点击保存。留空保留原值；“清除”清空三项。保存后每次上传自动使用，不需要反复输入。
2. 在帮助页打开 **Diagnostics → Export → 上传诊断（NAS 优先 / Drive 回退）**。只做手动 NAS 上传无需先选择 Drive 文件。
3. 要启用自动导出及 Drive 回退，在 Diagnostics 选择 **Auto export**，通过系统选择器在 Drive 创建回退文件并授权读写。自动导出沿用约 15 分钟的系统任务；每次先尝试 NAS。
4. 成功显示“NAS：上传成功（服务器已接受）”；失败显示 NAS 原因类别和回退结果。`authentication` 表示 401/403，`redirect` 表示重定向，另有 `missing_credentials`、`timeout`、`tls`、`network` 等类别。Drive 的“本机文件核对成功”不等于已确认云端同步。

以上入口沿用现有 Diagnostics 的 Android 14 / API 34 门槛。凭证保存本身不自动开启周期上传；自动导出仍要求明确选择回退文件。Stop sync 停止周期导出，凭证保留供以后手动上传使用。

## 文件清单

| 文件 | 改动 |
| --- | --- |
| `build.gradle` | 版本 592 / 1.9.12 |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/notification/GmsCheckinTrigger.java` | v1912 marker |
| `Bcore/src/main/java/top/niunaijun/blackbox/core/system/notification/NotificationChecks.java` | 缓存迁移、证据与完整性保护、截断降级 |
| `app/src/main/java/top/niunaijun/blackboxa/view/main/BlackBoxLoader.kt` | 三类及一层链 dump、调用方扫描、预算与覆盖率 |
| `app/src/main/java/top/niunaijun/blackboxa/view/main/NasDiagnostics.kt`（新增） | 私有凭证存取、固定主机 PUT、错误分类 |
| `app/src/main/java/top/niunaijun/blackboxa/view/main/DiagnosticSync.kt` | NAS 优先、同字节回退、持久快照与投递状态 |
| `app/src/main/java/top/niunaijun/blackboxa/view/main/HelpActivity.kt` | 上传入口、通道/结果提示、回退设置入口 |
| `app/src/main/java/top/niunaijun/blackboxa/view/setting/SettingFragment.kt`、`app/src/main/res/xml/setting.xml` | 三项凭证设置 |
| `app/src/main/AndroidManifest.xml`、新增 `app/src/main/res/xml/backup_rules.xml`、`data_extraction_rules.xml` | 凭证备份/迁移排除 |
| `tests/EvidenceTests.java`、`tests/presence_entry_fixture.py` | 缓存保护、三类/一层链/调用方/截断用例 |
| `tests/diagnostic_sync.py`、新增 `tests/kotlin_harness.py`、`tests/diagnostic_ui_compile.py` | 当前源码编译及模拟 NAS/Drive/设置 UI 检查 |
| `tests/notification_liveness_source.py`、`tests/check_candidate.py` | 1.9.12 源码约束及未来 APK 验收规则 |
| `DELIVERY-1.9.12.md`（新增） | 本交付记录 |

接手时已有的 `BRIEF-1.9.12.md`、`artifact.zip` 和 `tests/__pycache__/` 保留；`artifact.zip` 不作为 1.9.12 产物。

## 验证

本轮 **6 项源码测试/编译检查通过，另有 XML 资源编译与 diff 检查通过；1 项 DEX fixture 编译超时，不能记为通过**。日志及结果在 `build/validation-1.9.12/`。

| 检查 | 结果与范围 |
| --- | --- |
| `python3 tests/notification_liveness_source.py` | 通过；版本、只读路径、旧探针/轮询关闭、预算与缓存约束 |
| `python3 tests/notifications.py` | 通过；实际 Java 源码的通知、取消、证据缓存与计数；补丁后复跑也通过，含新增独立调用方完整性回归 |
| `python3 tests/diagnostic_sync.py --source` | 通过；实际当前 Kotlin 源码，模拟 HTTP/SAF：认证头、UA、NAS 无 Drive 成功、设置时 NAS 优先、禁止重定向、失败分类、同字节回退、本机快照、停止/取消及隐私 |
| `python3 tests/diagnostic_ui_compile.py` | 通过；实际 Settings/Help/DiagnosticSync/NasDiagnostics 对 SDK 35 和缓存 AndroidX 编译；Help 补丁后复跑通过。项目协作者和生成绑定为替身 |
| `python3 tests/attachments.py` | 通过；附件二进制、多选、短读、过期、原子失败及容量边界 |
| `python3 tests/exit_signals.py` | 通过；退出信号源码及 JVM 检查 |
| `python3 tests/field_readers.py` | 未通过验证：Kotlin 1.9.23 编译 fixture 达到 120 秒超时，未进入断言执行。本轮初次启动又曾因 PATH 无 JDK 失败；按“两次失败停止”不再重试 |
| SDK 35 `aapt2 compile` | `setting.xml`、`backup_rules.xml`、`data_extraction_rules.xml` 全部通过；Manifest 和上述 XML 解析及备份排除检查通过 |
| `git -c core.whitespace=cr-at-eol diff --check` | 通过；尊重仓库原有 CRLF，不做整文件换行转换 |

复现源码测试的环境（仓库根目录）：

```sh
export PATH="/home/hatch/tools/jdk21/bin:$PATH"
export ANDROID_HOME="/home/hatch/tools/android-sdk"
export GRADLE_USER_HOME="$PWD/build/gradle-cache"
export JAVA_TOOL_OPTIONS='-XX:ActiveProcessorCount=2 -Xmx1024m'
python3 tests/diagnostic_sync.py --source
```

`results-final.json` 记录主要检查，`results-review.json` 记录补丁后的通知/UI 复跑，`audit.json` 记录 XML、版本和 diff 审查。`diagnostic_sync.py` 必须带 `--source` 才是当前源码验证；默认模式读取已有 release class，不能代替本次检查。

上次 `build/validation/field-readers-2.log` 含 1.9.12 fixture 通过记录，但日志时间 02:30 UTC 早于 `BlackBoxLoader.kt` 最后修改时间 02:35 UTC，因此没有把旧结果算作当前源码通过。

## 未验证项与风险

- **完整 APK 构建尚未通过**：上次两份 `build/validation/assemble-release*.log` 都停在 Gradle 启动，错误为 `Could not determine a usable wildcard IP for this machine`。此次不做第三次尝试；未运行依赖新 APK 的 `tests/check_candidate.py`，没有签名或发布。
- **DEX fixture 当前版本需后续验证**：静态源码检查已通过，但上述 120 秒编译超时未证明运行结果。真机的三类实际匹配、5uF 调用方完整率及 60 秒扫描预算效果也未实测。
- **NAS 未做真实服务联调**：HTTP 测试使用本地替身，没有读取或使用真实凭证。默认 PUT 路径需首次真机上传确认；2xx 仅表示服务器接受，未做 NAS 文件读回。
- **静态扫描边界**：调用方只覆盖显式 DEX invokes；通过 Runnable 接口的动态分派、反射和运行时生成代码不推断。缺失/外部一层目标明确输出 unresolved；预算/错误会降级完整性。
- **凭证存储边界**：MODE_PRIVATE SP 是应用私有明文，不是 Keystore 加密存储；已排除系统备份和迁移，UI/日志/诊断不输出值。
- **失败快照**：保留在应用私有目录，不自动重投历史快照，也没有增加清理/查看入口。持续失败可能积累文件；新一轮成功仅删除本次快照，不抹掉旧失败日志。

所有改动仍在工作树，未 stage、未 commit、未签名。
