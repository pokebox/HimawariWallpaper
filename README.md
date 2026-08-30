# 向日葵8号壁纸（Android）

从日本气象厅 **向日葵8号（Himawari-8）** 卫星实时获取地球全圆盘影像，并设为 Android 桌面壁纸。支持最短 15 分钟一次的自动更新、桌面与锁屏双壁纸、多种清晰度与填充方式。

## 截图

| 主界面 | 运行日志 |
|--------|---------|
| ![主界面](screenshots/main.png) | ![运行日志](screenshots/log.png) |

## 功能特性

- **实时卫星影像**：从 NICT `https://himawari8-dl.nict.go.jp/himawari8/img/D531106/` 获取最新影像，卫星每 10 分钟拍摄一次。
- **自动更新壁纸**：支持 15 / 30 / 60 / 120 / 360 分钟间隔，后台自动更新。
- **桌面 + 锁屏**：可同时设为桌面壁纸与锁屏壁纸。
- **清晰度可调**：1 ~ 20 级每边瓦片数（最大 11000×11000 像素），按需选择清晰度与流量消耗。
- **填充方式**：Fill（等比铺满，居中裁剪）、Fit（完整显示，留黑边）、Stretch（拉伸铺满）、Center（原始大小居中）。
- **壁纸铺法**：
  - **单屏固定**：图像完整居中，不随桌面翻页横移；
  - **全尺寸滚动**：壁纸随桌面翻页横向滚动（传统行为）。
- **运行日志页**：完整记录获取时刻、瓦片下载、合成、设壁纸等过程，便于排查网络或 ROM 后台限制问题。
- **常驻保活服务**：为 ColorOS / 一加等激进 ROM 提供前台服务兜底（通知设为最低优先级，不在状态栏显示图标）。

## 安装

直接下载 `app-debug.apk` 安装即可；或按「构建」章节自行编译。

## 使用说明

1. 打开 App，点击 **「立即获取最新图像」** 测试一次更新。
2. 打开 **「开启自动更新」**，选择更新间隔。
3. 主界面会显示 **「下次自动更新时间」**，可直观判断后台调度是否生效。
4. 如使用 **一加 / ColorOS / OPPO / realme** 等系统，且发现到点不更新，请进入系统设置给本应用放行：
   - 允许 **自启动**
   - 允许 **后台运行 / 完全后台行为**
   - 关闭 **深度优化 / 睡眠待机优化**（或将本应用加白名单）

> 自动更新依赖系统闹钟与进程保活，不同 ROM 的后台策略差异很大。本应用已做最大努力（精确闹钟 + 前台服务 + 唤醒锁 + 用户级闹钟），但仍可能被系统级策略拦截。

## 技术栈

- **语言**：Kotlin
- **最低 SDK**：24（Android 7.0）
- **目标 SDK**：36（Android 16）
- **构建工具**：Gradle 8.14 + AGP 8.13.2
- **定时机制**：`AlarmManager` + `ForegroundService` + `BroadcastReceiver`
- **下载/合成**：原生 `HttpURLConnection` + `Bitmap`/Canvas 瓦片拼接

## 构建

环境要求：JDK 17+、Android SDK（compileSdk 36）、Gradle 8.14。SDK 路径写在仓库根目录的
`local.properties`（已被 .gitignore 排除，不会入库）中，例如 `sdk.dir=<你的 Android SDK 路径>`。

```bash
# 使用 Gradle Wrapper（推荐）
./gradlew assembleDebug        # Linux / macOS
gradlew.bat assembleDebug      # Windows

# 若需清理后重新构建
./gradlew clean assembleDebug
```

> 本仓库未随附 `gradle-wrapper.jar`。若提示缺少 wrapper，可先执行 `gradle wrapper` 生成，
> 或改用本机已安装的 Gradle 8.14 直接构建。

构建产物：`app/build/outputs/apk/debug/app-debug.apk`

> 若首次构建遇到 `desugar_graph` 下 `graph.bin` 拒绝访问，请先执行 `gradle clean` 再 `assembleDebug`。

## 项目结构

```
app/src/main/java/com/pokebox/himawari8/
├── MainActivity.kt              # 设置主界面
├── LogActivity.kt               # 运行日志页
├── HimawariClient.kt            # 卫星影像下载与瓦片拼接
├── WallpaperUpdater.kt          # 壁纸更新流程
├── AlarmScheduler.kt            # AlarmManager 定时调度
├── AlarmReceiver.kt             # 闹钟到点接收器
├── WallpaperForegroundService.kt # 激进 ROM 下的前台保活服务
├── Scheduler.kt                 # 自动更新排定与自愈逻辑
├── BootReceiver.kt              # 开机/应用更新后恢复调度
├── Prefs.kt                     # SharedPreferences 配置
└── Logger.kt                    # 日志记录（logcat + 文件）
```

## 已知限制

- **后台更新受 ROM 限制**：在一加 12 / ColorOS 实测，即使已加电池优化白名单、`USE_EXACT_ALARM` 权限已授予、应用位于豁免桶，系统仍然不派发闹钟广播。最终需要在系统设置里手动放行本应用。
- **最短间隔 15 分钟**：这是兼顾耗电与卫星更新频率的默认值。
- **国际网络**：NICT 数据源位于日本，部分网络环境可能需要代理；App 内提供手动 HTTP 代理设置。

## Git 提交规范

遵循本仓库统一风格：

- `subject`：英文或中英混排，长度 < 70 字符；
- `body`：中文，说明改动原因与要点；
- 类型前缀：`feat`、`fix`、`refactor`、`docs` 等。

示例：

```text
fix(android): 修复后台自动更新被 ROM 拦截后的计时重置

- 旧实现每次进入界面都无条件用 UPDATE 策略重排 WorkManager 任务，
  导致周期计时被清零。现仅在未排定/间隔变更/闹钟逾期时重排，并
  在闹钟逾期时自动补更一次。
```

## 数据来源

- 卫星影像：国立研究開発法人 情報通信研究機構（NICT） himawari8-dl.nict.go.jp
- 公开数据仅供个人非商业用途，请遵守 NICT 使用条款。
