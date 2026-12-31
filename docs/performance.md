# ALS 性能调研与验证方法

ALS 的手机界面、守护进程、用户态交换机和 QEMU 各有独立的开销。测试时先确认哪个进程在消耗资源。手机界面的切页帧耗时只覆盖管理操作，不能代表来宾的桌面帧率。

## 优先顺序

| 方向 | 适合 ALS 的处理 | 看什么指标 |
| --- | --- | --- |
| 启动与可操作时间 | 合并启动时的两次 root 调用，逐字节核对打包文件，跳过相同文件的写入。只在需要时读取 Gunyah 键盘默认值。真正加载驱动前仍强制重新部署。 | 分别记录首次出图 TTID 和首台 VM 可操作时间。只有启动屏出现时不能算列表已就绪。[Android 启动分析](https://developer.android.com/topic/performance/appstartup/analysis-optimization) |
| 切页、滚动与交互 | 去掉一级页交叉淡化造成的双页重叠，保留导航项和局部展开动画。网络列表每个网络一个独立条目，使用稳定 ID 与内容类型，引用数量一次汇总。 | 以真实交互比较帧时限、P95、P99。多个网络、长名称和大字号单测。[Compose 列表](https://developer.android.com/develop/ui/compose/lists) · [Compose 性能实战](https://developer.android.com/codelabs/jetpack-compose-performance) |
| 主线程与磁盘 | 配置、引用和元数据移出界面线程。配置和网络共用同一批解析结果。批量读取文件状态，最多 64 个路径，另有命令长度保护。路径缺失时按完整路径匹配。 | 统计 su 启动次数、媒体列表就绪耗时和 [StrictMode](https://developer.android.com/reference/android/os/StrictMode) 读写告警。删除仍由后端再次检查文件身份、占用和依赖。 |
| 内存、分配、GC | 日志跟随按文件名、inode、长度和纳秒级修改时间判断是否需要重读。变化时重读相关视图并排序。后台筛选一次得出结果、首次错误位置和是否超长，复制文本最多构造 20 万个 UTF-16 代码单元。 | 同时采集 Java、Native、图形以及各进程 PSS，关注长时间来回切页后的趋势。单次 PSS 不足以判定泄漏。[内存管理](https://developer.android.com/topic/performance/memory/manage-app-memory) |
| 网络、后台与耗电 | 宿主网络用默认网络回调，合并连接事件。来宾统计在列表对应条目组合期间按 2 秒采集，页面离开 RESUMED 后停止。日志跟随、任务和文件信息也按生命周期停止、恢复。虚拟机及交换机运行不依赖页面。 | 分别测前台静止、后台无来宾、后台有来宾的 CPU 和能耗。宿主变化另测 Wi-Fi、移动网络和 VPN 切换。[网络回调](https://developer.android.com/develop/connectivity/network-ops/reading-network-state) · [生命周期](https://developer.android.com/topic/libraries/architecture/coroutines) · [功耗分析](https://developer.android.com/studio/profile/power-profiler) |
| 包体与编译 | 延用发布版 R8、资源裁剪与 ARM64。终端教程移入文档。保留虚拟机运行所需的本地库和固件。 | 比较签名 APK 的字节数、安装体积与首次运行解压量。后续针对 ALS 操作采集专属 Baseline Profile，验证侧载安装的编译状态。[体积优化](https://developer.android.com/topic/performance/reduce-apk-size) · [Baseline Profiles](https://developer.android.com/topic/performance/baselineprofiles/overview) |
| 来宾负载与温控 | 以相同临时镜像、分辨率、vCPU、内存和加速后端分别测启动、块设备、桌面与网络。保持宿主策略一致。 | 记录开机到可交互、来宾帧间隔、I/O 尾延迟、DNS 与吞吐、温控降频。先确认瓶颈再改变 vCPU 或队列。[温控](https://developer.android.com/games/optimize/adpf/thermal) · [Perfetto FrameTimeline](https://perfetto.dev/docs/data-sources/frametimeline) |

## 结果判断

- [Now in Android](https://github.com/android/nowinandroid) 和 [Android 性能样例](https://github.com/android/performance-samples/blob/main/MacrobenchmarkSample/README.md) 将性能采集和生产逻辑分离。[Meta 的 Android 案例](https://engineering.fb.com/2025/10/01/android/accelerating-our-android-apps-with-baseline-profiles/) 也按具体操作区分启动与启动后的热点。ALS 适合分别覆盖冷启、列表滚动、切页、打开配置、日志搜索和返回前台。
- 本轮采用同签名独立 Instrumentation，在同一台手机上对两个 Release 使用同一套操作。依次预热五页，再执行三轮「磁盘 → 网络 → 监控 → 管理 → 虚拟机 → 网络 → 监控 → 虚拟机」。测试包在采样结束后才开启 StrictMode。截图通过 PixelCopy 获取。测试过程中不启动现有虚拟机。
- [FrameMetrics](https://developer.android.com/reference/android/view/FrameMetrics) 的 TOTAL_DURATION 超过 DEADLINE 算一次应用帧超时。回调丢失单列。渲染帧数还受动画和动态刷新率影响，不能直接换算为 FPS。进程 CPU 毫秒包含线程并行开销，不包括 root 子进程。PSS 是各轮末的快照。
- 这些数据是快速对比。长期回归建议使用 [Macrobenchmark](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-metrics) 和 Perfetto，交替运行新旧版本，记录编译模式、温度及刷新率。用至少一台符合 ALS 最低系统和后端要求的较慢设备复测，按中位数和尾延迟判断。只在得到稳定收益后合入应用专属预编译配置。

## 本地回归

先执行 `./gradlew :app:assembleDebug`。在 Linux 主机使用 JDK 25 执行 `scripts/checks/PerformanceMatrix.java`。类路径需要 Debug Kotlin 编译输出、Kotlin 标准库、Android 平台和 Compose 运行库。用 `scripts/checks/performance.sh` 可在使用 Gradle 9.7 默认缓存结构的本地环境复测。脚本仅在独立临时目录中建立测试文件，测试结束自动移除。

- 磁盘测试包含 130 个绝对路径，其中一个不存在，另含特殊字符、非法路径和读取失败情形。验证批次数、路径与文件长度一一对应。
- 日志测试包含 5 万条记录，验证级别、时间范围、搜索、清屏、错误索引、复制边界和尾部不完整行。测试关注正确性，不用主机运行耗时推断手机速度。

## 刷新率与实际呈现

ALS 在窗口恢复前台或配置变化时，按当前屏幕物理分辨率选择可用的最高刷新率，用 Android 的 `preferredRefreshRate` 请求。虚拟机画面与管理窗口共用同一套选档逻辑。应用不会改全局显示设置，也不通过无效重绘维持计数。静止页面可以没有新帧。

排查时分别看四项。

1. 在 ALS 前台执行 `adb shell dumpsys display`，检查 `mActiveRenderFrameRate` 和 `mDesiredDisplayModeSpecs` 的允许范围。ColorOS 还可使用 `adb shell dumpsys oplusscreenmode` 核对当前窗口、单应用偏好和实际选档。
2. 执行 `adb shell dumpsys SurfaceFlinger`，区分窗口的 `requestedFrameRate`、面板的 `vsyncRate` 和系统的 `renderRate`。只看屏幕规格无法判断应用得到了多少呈现机会。
3. 连续滑动列表，记录 `adb shell dumpsys gfxinfo sui.k.als framestats`。在支持的设备上用 `adb shell dumpsys SurfaceFlinger --list` 找到活动的 MainActivity 内容层，再对该层执行 `--latency`，检查实际呈现时间戳的差值。报告时注明空闲间隔如何处理，同时保留慢帧统计。用 FrameMetrics 的 DEADLINE 判断超时，TOTAL_DURATION 单独报告。
4. 虚拟机另查 QEMU 的 display.log、客户机 DRM 的 EDID、当前选中模式和桌面实际渲染。EDID 的频率范围应容纳首选模式。驱动错误需结合来宾日志和同一工作负载单独复现。

Android 参考文档见 [窗口刷新率偏好](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#preferredRefreshRate) 和 [帧率接口与系统策略](https://developer.android.com/media/optimize/performance/frame-rate)。

## 串口和图形会话的切换验证

- 启动临时写入快照，启用串口。打开 ALS 的串口页，检查启动输出、登录提示、光标和停靠快捷键的相对位置。点终端调出系统输入法，验证提示仍在可视区内。登录后执行 `tty`、`whoami` 和 `uname -m`，再从图形页返回串口，检查会话没有丢失。Ubuntu ARM64 的首个 PL011 串口为 `/dev/ttyAMA0`。其他来宾需要提供对应的串口登录服务。
- 构建 GZVM 后端时保留 QEMU 的 JNI 终端修复。若标准输出已绑定 PTY，JNI 必须保留这个通道。把输出改接到 Android 日志会使终端只能看到部分启动信息。排查时避免导出含登录信息的完整终端记录。
- 记录 Android 主进程、QEMU PID 和来宾桌面 PID。在来宾图形会话中运行 `vkmark`，中途回桌面再返回。分别记录系统小窗是否实际出现、QEMU 的 CPU 时间是否持续增加、GNOME 是否重启以及全部场景是否完成。记录日志时区。
- ColorOS 的 Hans 策略可能同时冻结两个进程。前台服务和 Android 电池优化豁免都不能保证来宾持续运行。对照 Hans 冻结时间和来宾日志中首次出现的 GPU 错误。若桌面先退出，后续应用报告的交换链失效可能是连带症状。勿通过忽略设备丢失错误或永久延长等待来掩盖故障。

## 进程身份与重新接管

- Android 应用持有界面、前台通知和串口视图。启动时先连接本机管理套接字。若没有守护进程，应用通过 su 和 setsid 启动独立的 root 管理进程。管理进程持有运行清单、两个 QEMU 槽位和各网络的交换机。来宾内部登录用户不变。
- 管理进程和 QEMU 入口核对实际和有效 UID，应用通过同步 Binder 回调核对 UID 0 和 PID。管理页和 `als status` 显示已连接的实例。应用断开时，管理进程仍可响应状态查询和停机请求。
- 界面断开时，QEMU 释放旧 Surface 和串口客户端，保留虚拟机内部的 PTY。串口中继在内存中最多保留 32 KiB 尚未交给客户端的输出，重连不恢复旧界面的完整滚动历史。
- 重新打开应用后，按槽位和运行编号接管现有实例，沿用该次启动时的参数。界面建立新终端，打开图形页时再交付新 Surface。只有虚拟机退出后才清理该次运行的 QMP、剪贴板套接字和网络引用。没有客户端和活跃实例时，守护进程在空闲检查时退出。
- 接管依赖原守护进程和 QEMU 仍在运行。守护进程本身被杀、设备重启或系统强制回收 QEMU 后，不能靠运行日志恢复内存。此路径不写入 cgroup、系统唤醒锁文件或 SELinux 策略。

## 后台运行与锁屏

- QEMU 运行期间每个工作进程各持有一个名为 `ALS:VirtualMachine` 的部分唤醒锁。它允许熄屏时继续使用 CPU，运行期间会增加耗电。关机、重启或运行出错时释放。只打开管理器时不持有该锁。
- OPPO、OnePlus 和 realme 设备可在系统的「显示在其他应用上层」中允许 ALS。离开 ALS 后，管理服务在屏幕右侧显示运行中实例的总数。轻触返回应用，回到前台或最后一台实例停止后状态窗消失。窗口不显示来宾内容，不请求键盘焦点。撤销权限后下次离开图形页时，支持画中画的 Kbase 实例会沿用系统画中画策略。
- 系统可能分别限制 CPU、后台进程和窗口。记录厂商系统版本、电源连接及省电状态。对每个电源条件分别测至少十分钟亮屏后台和十分钟真实锁屏。用 `dumpsys window policy` 确认已锁定，用 `dumpsys power` 检查唤醒锁。检查 Hans 的冻结和解冻事件，同时比对来宾每三秒发出的串口心跳、宿主时间及 QEMU CPU 计数。发生人工解冻或提前回前台应单独记录。应用仍有 PID 不能证明来宾在执行。
- 测试前后核对桌面 PID，在两个阶段及恢复后分别执行 `vkmark --winsys wayland -b cube`。检查退出码、Vulkan 错误和串口交互。关机后检查小窗和唤醒锁均已移除。若系统仍限制运行，保留系统日志并记录失败条件，不要为单台虚拟机关闭全局冻结。

## Windows 冷启动和 CPU 频率

在能读取手机进程与 CPUFreq 文件的环境中，使用 ALS 返回的 QEMU 进程号运行
`python3 scripts/checks/vcpu-clock.py PID --seconds 180 > placement.csv`。
脚本每秒记录各 GZVM 线程上次运行的物理 CPU、允许的 CPU 列表及对应策略的
`scaling_cur_freq` 和 `cpuinfo_max_freq`，单位为 kHz。权限不足或数值无效时留空。
前 15 秒寻找启动中的线程，此后只跟踪发现的线程。启动绑核解除后线程可以迁移。
采样和迁移不同步，策略读数也可能只代表最近请求的频率，不能据此改写 Windows
的基准频率。可对照 [Linux CPUFreq 文档](https://docs.kernel.org/admin-guide/pm/cpufreq.html)。

Windows 使用 Kbase 冷启动时，显示页每半秒检查一次客机画面。连续三次有效的全黑
采样后才提示等待。画面出现内容时隐藏提示，出现大面积图像、用户点击或按键、
达到 90 秒时停止检测。重连已有实例不会重新开始。排查黑屏请采样客机 Surface，
不要用包含等待提示的整窗截图判断客机是否已出图。
