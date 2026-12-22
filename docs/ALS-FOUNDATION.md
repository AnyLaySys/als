# ALS 底层验收记录

按 ALS-UI-TASKS 第 09 节执行，先验证底层，再做界面。每个功能单独记录可复现的输入、操作、结果和清理。多实例串键测试依赖第二个可运行实例，单机键盘验收不能覆盖它。

## 构建识别与能力枚举 · 已验证

PLC110，原厂 gzvm，QEMU 42fa1ae88 / 11.2.50。已安装 product11 的 SHA-256 为 94aea2041227abed6055fdab47197b80d42457b876bd3749f48edd0251874641。stage-gzvm.py 对照构建包验证了正式 APK 的 11 个 JNI 库。命令行探测运行在同包独立程序上，不能据此推断 JNI 支持所有终端功能。

- [机器可读清单](gzvm-capabilities.json) 包含原始帮助、编译开关、文件摘要、设备和对象属性、工具命令及磁盘测试。105 个顶层选项拼写按大小写区分，展开组合写法，保留别名，同名多种语法只计一次。
- 19 个机型名称含 none 和别名，4 个 CPU 名称。实际加速器列表只有 gzvm。通用帮助提到的 KVM、Xen 不可直接启用。
- virt 44 项，SMP 10 项。84 个设备共 2386 个按设备计数的属性，36 个对象共 180 个属性。不同设备的同名属性分别计数。4459 行跟踪事件。默认值和范围只取帮助明确披露的部分。
- 网络后端 socket、stream、dgram、hubport、tap、passt、bridge、vhost-user。8 个网卡型号。枚举成功不保证 Android 提供 passt、桥接助手或 vhost 设备。显示 none、agl、egl-headless。声音 none、aaudio、wav。17 个字符后端。
- qemu-img 15 个命令，qemu-io 33 个交互命令。31 个块驱动含协议、过滤器和格式。76 个创建属性按驱动计数。
- RAW、QCOW、QCOW2、QED、Parallels、VDI、VHDX、VMDK、VPC 逐个创建 16 MiB 临时文件，在偏移 1 MiB 写入 64 KiB 的 0xa5 并 flush，转换为 RAW 后校验模式，整盘 compare 一致。Bochs、Cloop、DMG 创建明确失败。未验证这三种的读取、加密盘或每种格式的客户机启动。
- 重建清单逐字节一致。替换 tap 后差异列出删除和新增项。删去 QCOW2 比较证据、篡改运行库摘要均被拒绝。现场归档为 outputs/als-probe.tgz。手机 audit12 已清理，模块引用归零。

### 后续构建复验

在 ALS 前台且没有运行中虚拟机时，将构建包解入手机 ALS 下独立空目录，进入其中的 qemu-gzvm 子目录，用 sh 运行 scripts/probe-gzvm.sh。拉回上一级 probe.tgz，解压获得 raw。保留原始包和探测结果后清理本次目录。仓库根目录运行以下命令。

```sh
python3 scripts/gzvm-capabilities.py "$bundle" --raw raw --output candidate.json
diff -u docs/gzvm-capabilities.json candidate.json
```

build-gzvm.sh 自动比对包内文件摘要。变更时提示复测，未自动更新基线。手工核实差异后再替换清单。SYS-05 中配置键、CLI、运行依赖和界面位置随各功能验收补充。

## 后续验收顺序

1. 配置读写兼容、实体输入、模块来源和回退、并发前提。
2. 常驻管理服务、本地 CLI、导入导出与实例隔离。
3. 启停、重启、异常恢复、每次启动独立记录。
4. 磁盘链和备份恢复、网络隔离、监控和日志生命周期、设备参数映射。
5. 完成跨实例与多系统回归后才进入上层 UI。

## 配置兼容 · 真机验证

product12 正式版 SHA-256 为 020650bcea4ee3a279039842d6fd32d552efd030d3976b04c6f4227d3b08c141，同签名覆盖安装。设备、模块、QEMU 与上述一致。文件导入和内部读取共用 1 至 7 版解析器，写出第 7 版。此前导入入口把所有旧版本拦截，解析器还会将缺失版本当成默认配置。

- 导入第 8 版，出现无法读写配置提示，私有目录仍只有 config.json。
- 导入第 2 版，isoPath 迁移为 isoPaths，audio=false 迁移为 audioOutput=false，默认固件路径迁移到私有目录。保存后核对 CPU 4、内存 2048、636×1400、独立 I/O 开启、磁盘关闭。启动后核对 QEMU 的 ISO 文件描述符为只读，见 outputs/als12-uefi.png。
- 原第 7 版 Ubuntu 配置保持 92147b1790ae8f04341610271e4effe022b5571e6cb7101e2a45bfc76e4e2221。第 1 至 7 版构造样本均已通过正式版文件导入并回读。第 1 版使用设备默认分辨率，第 3 至 7 版保留 800×600，自定义固件路径保留。第 4 至 7 版双磁盘顺序不变，第 6、7 版 audioOutput 优先于旧 audio 字段。证据见 outputs/als12-config.tgz。仅第 2 版样本用于启动。

## 输入专项 · 单机核心路径已验证

- product12 + Alpine 3.25.1 ISO。屏幕 F2 进入 UEFI，M96BT2 蓝牙键盘（Bus 0005）用方向键和 Enter 选择介质，进入 GRUB 和 Linux。登录后 echo alsbt 有回显，Ctrl+C 中断 sleep 60。用户确认重连，随后实体键盘输入 poweroff 正常返回列表，QEMU 返回 0，原厂模块引用归零。见 outputs/als12-bluetooth.png、outputs/als12-ctrl.png。
- 按用户决定，USB 实体键盘未测且免验，Android 输入法提交不处理。蓝牙 Esc、F2、GRUB 手动操作和桌面未单独验证。单机专项到此结束，切换实例时按键释放和隔离随并发场景验收。
- 七个临时配置和 cfg12 已清理。未替换模块，未修改日常镜像。

## 底层交付顺序

按表逐项实现、实测、记录和清理，通过后再进入下一项。沿用现有界面和命令行做验收，先不重做界面。

| 顺序 | 范围 | 真机通过条件 |
|---|---|---|
| 1 | 模块管理和回退 G | 区分加载策略和实际来源。系统模块与匹配内置模块分别启动 Alpine，拒绝不匹配导入和占用中切换，受控加载失败后恢复系统模块并再次启动。核对设备、引用和来源，最终恢复原厂。 |
| 2 | 文件布局和配置 | 配置、日志、固件归应用私有目录。先验证 /data/local/als 的创建、读写、启动和清理，再迁移托管文件。核对稀疏占用、差分链、配置引用和回滚。保留手填路径及独立调试目录。 |
| 3 | 常驻管理服务与 CLI | 统一配置 ID、运行 ID 和状态。终端完成创建、查询、修改、导入导出、启动、接管、重启、关机和删除。退出界面后继续运行，重新连接状态一致，删除配置保留磁盘。 |
| 4 | 单实例生命周期 A、B、F | Ubuntu 临时差分盘与 Alpine ISO 冷启动、重启、关机。验证无画面启动后接入显示，异常退出释放磁盘和网络，可查当次日志并重新启动。 |
| 5 | 并发 C、D | 两台分别启动，逐台核对进程、显示、输入、可写盘锁、MAC、TAP、路由和日志。拒绝重复写盘，切换不串键，一台退出后另一台持续联网。 |
| 6 | 存储和备份 E | 建盘、挂载、调整顺序、转换、克隆、差分分支、合并保护和备份恢复。恢复副本须独立启动，原盘保持不变。 |
| 7 | 网络、监控和日志 F | 实测端口冲突与回收、分实例统计、日志保存、脱敏导出、轮转及删除，核对重启后归属。 |
| 8 | 能力映射和正式版回归 | 逐项关联配置键、CLI、运行依赖、预定 UI 位置及限制。区分独立程序与 JNI。用同签名正式版完成 A 至 G 回归，恢复日常配置并清理。 |

历史基线 a2beec6 的 VMRuntime 只有一个 launch，QemuService 只接受一份 request，清单只有一个 :qemu 进程。VMNetwork 固定 tap0，GZVM Cmd 固定 MAC，Log.kt 共用 als.log。第 5 项已拆分这些资源。手工加载模块成功只证明候选模块可运行，应用自动回退仍需单独验收。

## 1 · 模块管理 G · 已验证

PLC110，Android 6.6.89-android15-8-g7e1f3c083cc6-abogki467167594-4k 内核，正式版 product14 SHA-256 为 132bf21f0f75b1cd0cd90fbe7e9f59d917b300978f2742eefbd5dff10010ae88。安装包实机回读一致。构建输入和操作命令见 gzvm-module.md。此轮只开放已核验的 lifecycle 模块，其他摘要拒绝。应用通过 APK 私有脚本管理，导入和主动切换使用 root 终端。

| 场景 | 结果 |
|---|---|
| 自动 | 原厂 f2631913 切到内置 d85e3454，Alpine 3.25.1 Live 登录成功。引用为 1 时切回系统被拒绝，关机返回 0。 |
| 导入 | 同大小文件改两个字节被拒绝，已导入的正确文件保持原摘要。按导入策略重载后 Alpine 登录、关机返回 0。 |
| 受控故障 | 在单独 shell 进程中仅令候选 insmod 返回 1，实际卸载与原厂加载照常执行。blocked=builtin 保留，随后由 ALS 自动启动时保持原厂，Alpine 登录、关机返回 0。未诱发内核崩溃。 |
| 收尾 | 显式选择 system，原厂 g7e1f3c083cc6 引用 0，清理测试导入和阻止标记。 |

三次 QEMU returned 0 的设备日志时间戳分别为 1797837708137、1797837747950、1797837793888。首次验证发现 Android mksh 默认关闭子进程的锁描述符，已显式传递并验证互斥。未改系统分区。

## 2 · 目录及配置迁移 · 已验证

product15 正式版 SHA-256 为 71e504a10391a2451ebf485d720b09388554089df3ca92a9769080589985e436。原厂模块。应用私有 files 下为 qemu/gzvm 配置、firmware 固件与 als.log。APK 含 efi-virtio.rom，默认路径自动迁移。外部托管根目录 /data/local/als 下为 images、iso、shared、backups、tmp。旧调试程序和脚本保留。

本机仅一块托管 RAW。离线建立同文件系统硬链接，撤销并重建。Ubuntu 使用新路径为只读底盘，临时 QCOW2 可写，进入 GDM，关机返回 0，qemu-img check 无错。原盘 inode 1674403、块数 36516512、长度 512174850048、mtime 1797711980 均未变。配置改写后恢复并逐字节比对，再次迁移成功。Alpine ISO 只读启动、关机返回 0。清理临时配置、差分盘、测试 ISO 和旧盘入口后链接数为 1。未对任意用户差分链做批量自动搬迁。

证据见 outputs/module14.log、als15-gdm.png、als15-layout.log、als15-before.json、als15-after.json。

## 3 · 常驻服务与 CLI 单实例 · 已验证

PLC110 原厂 gzvm，QEMU 42fa1ae88，product19 正式版 SHA-256 为 95b5cabbc68217e39e77f4fd31108f604dec1769c75a39ed7a43b3b056e5c267。通过 [CLI](als-cli.md) 和 scripts/check-als-cli.sh 核对旧版导入、导出一致性、更新、参数预览、拒绝版本 8 和删除。界面与命令行共享配置。首次安装后需打开 ALS 启动管理服务。

- Alpine Live 退到桌面后 attach 保持 PID 9725，显式硬重启切换到 10490。未处理电源键时 45 秒超时后继续运行，客户机内 poweroff 成功。
- Ubuntu 差分盘两次 restart，PID 18248 → 18960 → 20438，三次进入 GDM。三次退出均为 0，最后 shutdown 返回 Stopped，tap0 释放，模块引用归零，差分盘检查无错。见 outputs/als19-cycles.log。
- CLI restart 等待原进程退出再创建新进程。未启用原地 QMP system_reset。多实例隔离另验。

## 4 · 单实例退出与恢复 · 已验证

PLC110 原厂 gzvm，QEMU 42fa1ae88。product19 Alpine 通过客户机 reboot 重建进程并回到登录，poweroff 正常。强杀后发现残留 QMP 文件，product20 已修复。正式版 SHA-256 为 6f489df4ea4b68321dae8461a52f17a83a7145d9c46c5446fa040da24b0dcde3。

product20 的 files/runs/<run>.log 分别记录 2bad09f2 缺失 ISO 返回 ENOENT、01ccddb5 只读 Live 强杀后 Failed、8e1c10dc 重开到登录并 poweroff 返回 0。强杀后三秒检查 QMP、tap0 均消失，原厂模块引用 0。见 outputs/als20-runs.tar。客户机内重启沿用同一启动编号。管理进程本身被杀、多实例、日志管理和端口冲突另验。

### B · 光盘与磁盘混合启动 · 已验证

PLC110 原厂 gzvm，QEMU 42fa1ae88。product21 正式版 SHA-256 为 99f08e3bca32d7bf2fc1ccb8761c00e03b0644da7ee10d7f444980b98449b688。scripts/check-als-cli.sh 回归通过。第 7 版可选 cdromFirst 默认 false。临时 1 GiB QCOW2 和 Alpine Live 启动两次均到登录，poweroff 后 Stopped。query-block 证实 dr0 可写、cd0 只读各一个。重新编辑为硬盘优先后 args 显示 dr0 为 1，恢复光盘优先后 qom-get 实测 dr0 与其后端均为 2、cd0 与其后端均为 1。ISO 摘要未变，QCOW2 检查无错。见 outputs/als21-qmp.jsonl 和 als21-order.log。未执行系统安装。

## 5 · 两台 GZVM 并发 · 已完成并真机验证

### 独立程序对照

PLC110 原厂模块，独立 qemu-system-aarch64 42fa1ae88，product21 私有固件。两进程共享只读 Alpine 3.25.1 ISO，分别使用独立串口与 QMP，无网络。每台 2 核 1024 MiB 时首次退出 2459041799，QMP internal-error。仅改为每台 2048 MiB 后两台均登录，先后正常关机。4 核 2048 MiB 也通过。两台写入各自 Live 内存盘的 /tmp/owner，第一台关机后第二台仍读出 pair2。最终模块引用 0。见 outputs/als21-pair.tar。该对照未确定最低可用内存，不设硬编码下限。应用层结果见下表。

### ALS 双实例 C、D · 已验证

PLC110 原厂模块，QEMU 42fa1ae88，正式版 product23 SHA-256 77a897ab4f5716ca9dc5345e24dacdec5785885af738c71b046331cbda6a8bc8。product22 首轮发现旧 Surface 销毁使新窗口停帧。product23 按 Surface 身份解绑，前台切换复用窗口。CLI 启动 Ubuntu 差分盘，界面启动 Alpine Live。Ubuntu 登录选择、Enter、Esc、触控与 Alpine 命令行切换四次，画面更新且输入未串台。此次用 Android 注入键和触控，蓝牙单机证据沿用，USB 免验。

| 实例 | 进程 | 运行编号前缀 | TAP / 表 | 客户机地址 | MAC | 手机往返 |
|---|---|---|---|---|---|---|
| Ubuntu 4 核 2048 MiB | 13206 | 989f6b5c | tap0 / 1000 | 100.99.99.34 | 02:b8:93:7a:d8:6a | 512/512 |
| Alpine 2 核 2048 MiB | 13735 | fcfe1daa | tap1 / 1001 | 100.99.100.18 | 02:cc:9d:9b:73:f1 | 512/512 |

- 两个独立 QMP、日志和 DHCP 进程。硬链接再次打开 Ubuntu 可写盘被拒，1061479b 单独记录 Disk in use。Alpine 到 Ubuntu 的两包均命中 DROP。Ubuntu 关机期间 Alpine 360/360，PID 未变，关机后经 NAT 到上行网关 3/3。Alpine poweroff 后无 TAP、QMP、DHCP、转发规则残留，ip_forward 恢复 0，模块引用 0。QCOW2 检查无错，原盘 inode、块数、大小、mtime 未变。
- 证据 outputs/als23-pair.tar、als23-{dhcp,ubuntu,isolation,back,touch,remain}.png。product22 对照见 als22-pair.tar。上限两个 GZVM 实例，未验跨后端并发。DHCP 依赖系统 dnsmasq。此处锁覆盖直接引用的介质，差分链管理归第 6 项。

## 6 · 离线磁盘与恢复 E · 核心路径已验证

PLC110 原厂模块，QEMU 42fa1ae88，product24 正式版 SHA-256 9df409bdbb5a2c2e549369d6e07a0110d92c022f87fc6c81d1253239adc601ce。scripts/check-als-storage.sh 在手机自带 root app_process 执行安装包内的磁盘工具。Alpine 3.25.1 混合 ISO 转 QCOW2，另建 64 MiB 数据盘。建立同级 left/right 分支，查询链和 map，克隆与独立化逐字节 compare。拒绝覆盖父盘和原地合并。先后调整 dr0/dr1 顺序，备份 left 与数据盘后移走原底盘，从新目录恢复为新配置。无光盘启动 d8cea613，Alpine 登录后看到 vda 和 vdb，运行中备份及克隆分别被 VM active 与 Disk in use 拦截。poweroff 返回 Stopped，恢复盘 check-errors 为 0，原盘和右分支摘要均未变。见 outputs/als24-storage.tar、als24-restored.png。

只提供输出到新盘的合并。备份保留链清单和当前内容，固件及 ROM 为外部依赖。未验超大 Ubuntu 全量副本、原地修改与快照历史恢复。现有手机可用约 11 GiB，小于 Ubuntu 原盘实际占用。

## 7 · 转发、统计与日志 F · 核心路径已验证

PLC110 原厂模块，QEMU 42fa1ae88，正式版 product26 SHA-256 b17711f137077a284267cc159a0aca1b2bf050beaa242bf2c80507a8f57ad52b。product25 确认 127.0.0.1:23801 冲突返回 EADDRINUSE，第一台退出后第二台接管。修复回程优先级和异步 Binder PID 读取后 product26 再验，Alpine DHCP 分配 100.99.99.10，转发至 8080 回显 ALS26。进程 29049 与系统一致，TAP RX/TX 从 0 到 1932/1666 字节，CLI 硬重启只读 Live 后 PID 29765，运行编号 c7fdae0a → ddabac95，日志同属一个配置。关机后无转发进程及路由残留。

原文保存、事件白名单导出、按配置查询、运行中拒删、收藏拒删、取消收藏再删、调整两条测试记录时间后只清掉未收藏的过期记录均通过。见 outputs/als26-network.tar。product26 仅 IPv4 本机 TCP、手工 prune 历史记录；未实现活动文件自动分卷，20 条及 256 MiB 的边界未压测。

## 8 · 能力映射与正式回归

用 python3 scripts/map-als.py 从同版探测清单生成 [ALS 映射](als-mapping.tsv)。7647 行记录含分类、属性、行为、命令、依赖、运行范围及帮助原文，不是 7647 个开关。已对照 105 项参数拼写、84 个设备与 2386 项属性、36 个对象与 180 项属性、4459 个事件等逐键检查。未公开的范围与默认值留作未披露。仅列出或编译通过的能力不视为客户机可用。UI 位置是规划。音频参数生成与独立设备清单仍有差异，待单独确认。

PLC110，product26，包摘要与第 7 项一致，签名 a0e707a7…，11 个 JNI 库核对通过。证据 outputs/als26-final.tar、als26-network.tar 与 als26-*.png。

| 场景 | 本轮结果 |
|---|---|
| A | 内置模块，Ubuntu 临时差分盘到 GDM，正常 restart 后 PID 31577 → 1219，再到 GDM，shutdown 返回 Stopped。 |
| B | Alpine ISO 只读与新建 128 MiB 可写 QCOW2 各一个，光盘优先启动至登录。关机改硬盘优先后 dr0 引导序号 2 → 1。未安装系统。 |
| C | CLI 启动 Ubuntu，界面启动 Alpine。内置模块 refs=2。两台稳态各 600/600。另一次 Ubuntu 在第 550 包后主动重启，旧 TAP 消失，计 550/600。Alpine 从 DHCP 获取地址前开始测试，首个回包序号 7，共 1194/1200。Ubuntu 重启期间 Alpine PID 保持 31798，Ubuntu 关机后 Alpine 12/12。 |
| D | Ubuntu 屏幕 Enter 进入登录输入，切回 Alpine 输出 PAIR26。此前蓝牙单机通过，本轮未重复实体键盘并发，USB 免验。 |
| E | 原厂模块，重新执行独立恢复。移走源底盘，31f0f115 通过新盘进入 Alpine，确认 vda、vdb 并正常关机。 |
| F | 缺失 ISO 报 ENOENT，端口冲突 EADDRINUSE，日志归属、转发与导出见第 7 项。 |
| G | 拒绝无效导入，受控拒载后自动恢复系统，成功切入内置模块，使用中拒绝切换，停机后恢复系统 f2631913、引用 0、无阻塞标记。 |

手机仅余日常 config，摘要 09a9ae02…，Ubuntu 原盘仍为 1674403:36516512:512174850048:1797711980。IP 转发恢复 0，临时目录已清空。未重做 UI。当前上限两个 GZVM 工作者，未验跨后端、全部高级属性、长时电量与蓝牙双机切换。product26 调试包的可选 trace 仍用共享缓存文件，正式版运行日志按运行编号隔离。

## product27 · 第 5 项完成，第 7 项轮换补验，第 8 项映射修订

PLC110 原厂模块 f2631913，QEMU 42fa1ae88，签名 a0e707a7…，11 个 JNI 库核验通过。root 覆盖安装后 APK SHA-256 为 3a2823c95b25c1b42657ca50446af43e89b8bece5eb897960d1dfdfd66bf56a8。验收范围为同时运行两台 GZVM。见 outputs/als27-proof.tar 和 als27-{alpine,ubuntu,back}.png。

- Ubuntu 临时差分盘 PID 19913，Alpine 只读 ISO PID 20031。两台各 160/160。Ubuntu 登录输入框和 Alpine PAIR27 切换通过。硬链接检查被 Disk in use 拒绝。Ubuntu 正常关机时 Alpine 150/150，PID 未变。Alpine 正常 poweroff，差分盘检查零错误。
- Alpine 运行中补齐日志至 16777216 字节，下一条原生记录进入新卷。CLI 列表计入两卷。停机后保存与两卷顺序拼接逐字节相同，导出仅 6 个生命周期事件。Ubuntu 没有测试标记，删除 Alpine 后 Ubuntu 日志仍在。调试 trace 文件名按槽分开，调试版仅编译。
- 用独立测试记录执行 logs prune。21 条只移除最旧 1 条。16 个 16 MiB 稀疏文件全部保留，再加 2 字节旧卷移除 1 条。活动日志自动轮换，保留一卷历史。跨运行清理由 CLI 手动执行。
- system/qdev-monitor.c 将 virtio-snd-pci 映射到 virtio-sound-pci。开启输出、关闭输入，JNI 创建设备，Alpine 枚举 1af4:1059。实际播放和录音待验。
- 测试配置、运行日志和 batch27 已清理。原厂模块引用 0，IP 转发 0，日常配置摘要和原盘元数据与 product26 一致。未动 UI。

## 本轮底层验收结论

按两台 GZVM 的目标收尾。第 1 至 8 项核心路径通过。下列项目不阻塞后续交互原型，保留实际验证范围。

- 蓝牙键盘单机已实测。复核 Hub 按 runId 创建画面，VMView 绑定对应 worker，独立记录按键，失焦、销毁和移除视图时向原实例释放按键。双机已测屏幕按键切换，实体蓝牙双机切换本轮免验。
- DiskCli 关机备份使用介质读锁、qemu-img convert 和 compare，恢复检查 SHA-256 及独立 QCOW2 链。WSL 用 512174850048 字节稀疏底盘跨 4 GiB 写 8 KiB，差分盘末端写 4 KiB。合并比较一致，复制校验一致，移除源链后 check 及两处模式回读通过。仅验证大偏移。手机实际全量复制免验，仍需预留目标空间，固件和 ROM 保持外部依赖。
- Gunyah 留给对应开发者适配。音频播放、录音和长期功耗对照本轮跳过。上述项目不计为真机通过。

## product28 · 界面开发前的底层复核

按第 1 至 8 项核对历次证据。A 至 G 全流程基线为 product26，双机、日志和音频枚举补验见 product27。重新生成 7647 条映射无差异。本次增量验收覆盖存储，未重跑全部场景。

PLC110，原厂 f2631913，QEMU 42fa1ae88，11 个 JNI 库通过核验，签名 a0e707a7…。root 覆盖安装正式 APK，SHA-256 a3206185e25e13e9b162938a766084d7b7ec08236ec08236ae46e929b70bdb0d。

- product27 在临时目录创建 wrong.img，探测为 QCOW2，启动参数却为 raw。product28 拦截该文件，报告正确后缀，SHA-256 未变。创建、差分、克隆、转换、独立化均拒绝目标格式冲突，无残留输出。
- scripts/check-als-storage.sh 通过。移走底盘后恢复副本独立进入 Alpine 登录，运行中拒绝备份及克隆，正常 poweroff。见 outputs/als28.tar 和 outputs/als28-login.png。
- 已删除三个临时配置、两条运行记录及 batch28。仅余 Ubuntu，日常配置摘要 09a9ae02…，原盘元数据不变，模块引用 0。
- 其余外部镜像仍依赖正确扩展名，启动前额外识别范围限于误作 RAW 的 QCOW 系列。导入页面应展示 disk info 的探测值。运行锁直接覆盖挂载介质，离线操作另查底盘链，不能将底盘同时作为另一台的写盘。
- 八项验收范围允许开始交互原型。产品任务书中的一次性启动参数、多网卡及独立网络对象、扩容、长任务进度和扩展诊断等仍需接口及独立验收。原型不得作为这些功能已实现的证据。

## 扩展接口顺序验收 · PLC110 原厂模块

- product29 3546331d…，临时参数启动 Alpine，3 核，free -m 报告 1465 MiB，eth0 可见。启动前后导出逐字节相同。未知参数拒绝。1024 MiB 对照有一次 CPU0 INTERNAL_ERROR，进程仍在。2048 MiB 对照识别为 2 核。发现关闭网络仍枚举默认网卡，下一项修复。
- product30 504f201a…，同一配置临时接入 NAT、仅主机、隔离。eth0/1/2 地址前缀 02/06/0a。前两张获得 100.99.99.10 和 100.99.101.10，访问各自网关均 2/2，手机访问仅主机网卡 3/3。隔离口 DHCP 失败符合预期。仅主机口经指定路由访问 TEST-NET 超时，FORWARD 丢弃计数为零，未证实具体丢包位置。关机无 TAP，IP 转发恢复 0，系统表 1002 保持 dummy0。无覆盖重启后只有 lo 和两核。参考 DroidVM-Daemon c9db120 的 vm/boot_plan.cpp、vm/nic.cpp 和 network/ports.h。ALS 保留独立 TAP 设计，不接管宿主上行端口。
- product31 6ffb98a7…，Alpine 差分盘扩至 536870912 字节新盘，compare 通过，check-errors 为 0，底盘和叶盘摘要不变。拒绝缩小和覆盖。仅用新盘启动，客户机 vda 为 1048576 个扇区。
- product32 4689f589…，两叶共用一底盘，图查询返回 3 节点及双向关系。启动左叶进入 Alpine 后，经硬链接启动底盘写入被拒，首机 PID 18655 不变，运行盘查询报告占用。关机后底盘摘要不变。参考 vm/qemu_disk_graph.cpp 的父节点只读约束。
- product33 8dd75956…，独立终端提交 855883776 字节转换，另一终端读到 compare 74.96%，随后 succeeded，check-errors 0。重名失败保留错误，删除两个记录后列表空。参考 services/tasks.h 的阶段和结果分离。
- product34 dcff636f…，APK 可检索 7647 条清单。拒绝覆盖 -qmp，临时传入 -uuid、-name、-rtc 和 -global，QMP 读回名称 ALS test 与 UUID 12345678-1234-4567-89ab-123456789abc，Alpine 到登录。未逐个验证高级取值或直接内核引导。
- product35 13ad947fb4f64d344f4569d8365b330c9751424dfcb5578556f4e15abac7e040，发布签名 a0e707a7…，11 个 JNI 库核对通过。Ubuntu 临时差分盘进入 GDM，Alpine ISO 登录。并发 PID 27986、28153，分别返回 10 项 QMP 查询。单独执行 boot、cpu、network、io、display 返回 5、1、1、2、1 项。tap1/3 有独立 DHCP 流量，tap5 字节数为零。先关 Ubuntu，Alpine 5/5。正常 poweroff，Ubuntu 差分盘检查零错误，IP 转发恢复 0。历史查询定位 f89836c0 的 VCPU0 错误及 ddbeacbb 的磁盘冲突。见 outputs/als35-proof.tar 和 als35-{ubuntu,alpine}.png。

七项扩展接口完成以上范围的验收。网络使用固定独立端口，未提供自定义交换机。磁盘扩容为离线新盘。任务不支持断电续传。高级参数保留服务托管资源，20 项可配置，清单其余条目按各自限制处理。诊断为只读快照，运行状态反映进程，不能证明客户机已启动或 EL2 已处理 EOI。一次 1024 MiB 启动错误仅识别，根因未确定。

## product38 高级参数复核

正式版 SHA256 b387c20aece68c4e27e086368fde3b67c1bde001a185ecad20a20c60997279ff，PLC110 原厂 f2631913，adb root 覆盖安装后摘要相同。证据 outputs/als38-proof.tar 和 als38-{guest,efi,reboot}.png。

- scripts/checks/AdvancedMatrix.java 使用 release Kotlin 类、Kotlin 2.4.10 stdlib 与 org.json 20240303。20 项按固定值和顺序枚举 2^20 个子集。589824 接受且保序，458752 缺少内核被拒。手机正式版另测 13 组非法参数，全部拒绝。
- 同构建独立 QEMU 实机挂只读 Alpine ISO，-S 监控器确认 prelaunch。20 单项和 190 对组合分别跑两轮，依赖项补内核，第二轮显式加入 xHCI 和 SBSA watchdog。无失败。该测试不执行客户机代码。
- 旧版 -numa 缺 memdev 导致板级初始化失败，现为单节点生成匹配内存。单独 -usb 不枚举控制器，现显式创建设备，query-pci 返回 alsusb。旧网络残留清理的 stderr 曾干扰 READY，已隔离，未刻意复现崩溃竞态。
- 20 项同开，ARM64 Image + initramfs + Alpine 3.25.1 ISO。外部 DTB 原长 1048576，QEMU 扩成 2117152 时黑屏，仅裁尾到 7297 即可登录。正式版用原文件启动，按实例生成紧凑副本并在退出清理，原文件摘要不变。EFI zboot 误用直启被拦截。QMP 11 项，名称 UUID 与 PCI 已查，客体 /proc/cmdline 为 console=tty0，nproc 为 2。旧版 reboot 后主进程重拉，修复后 -no-reboot 停机。另测 UEFI 15 项组合，正常 reboot 后 PID 11724 换成 12109，再次登录，poweroff 停机。refs 和 ip_forward 归零，测试配置和临时目录已清，日常配置摘要 09a9ae02… 未变。
- 语义边界见 als-cli.md。未穷举值、顺序和任意重复属性。未实测看门狗到期动作、随机种子重复性、RTC 漂移、锁页及预分配实际驻留、全局属性逐设备生效。-k 不接管 AGL 键位，-no-user-config 是兼容开关。本轮没有重跑 Ubuntu 或双实例压力测试。

## product39–40 高级参数实效与双实例

PLC110 原厂模块，GZVM，挂载 Alpine 3.25.1 ISO。以下设备实验使用同一份 qemu-42fa1ae88 构建的独立可执行文件，QTest 只读写虚拟设备寄存器，QMP 采集状态。没有修改手机硬件寄存器。APK 双实例另测。

|参数|实测与适用范围|
|---|---|
|-seed|123、123、456 三次 dumpdtb SHA256 前缀 c21f155f、c21f155f、2e6afc1f，仅证明 DTB 种子可重复|
|-rtc|PL031 设 2024-01-01T12:00:00，clock=host，读数 0x6592a941 至 0x6592a95f，宿主与设备均过 30 秒。未测长期漂移|
|-boot|menu=on/off 对应 fw_cfg 0x0e 读取 1/0，固件自行决定是否显示菜单|
|-nodefaults|query-chardev 中自动创建的 serial0 和 parallel0 消失，显式指定的设备保留|
|-msg|同一无效设备错误按 timestamp=on/off 出现或去掉 ISO 时间戳|
|-global|serial 与 indirect_desc 同时设值，qtree 读回 ALS39、false。event_idx=on 仍为 false，见 qemu-gzvm hw/virtio/virtio-bus.c。拒绝强开、重复目标和 ALS 管理的属性。其他专家属性随目标设备而定|
|-mem-prealloc、-overcommit|2 GiB，-S，VmRSS 70496 至 2166780 KiB。root 独立进程锁页 VmLck 5344404 KiB。旧 APK 工作进程锁页时 VmRSS 超过 5 GiB，随后异常退出，不据此断言 OOM。现仅允许 mem-lock=off|
|-watchdog-action|写 SBSA WOR 与 WCS 启动，两级超时 WCS 1 至 7。QMP 实测 reset → RESET、shutdown → POWERDOWN、poweroff → 退出、pause → STOP 和 watchdog、debug → timer fired、none → 继续运行。nmi 返回 machine does not provide NMIs，已拒绝。由测试端启动计时，不能证明每个系统都装有驱动并主动喂狗|
|-usb|product39 Ubuntu 到 GDM，但 virtio-keyboard 的 vring-desc 和 used-idx 均为 0，电源键重启超时。热接 usb-kbd 后回车进入密码页，电源键正常关机。product40 在 -usb 下用 xHCI 对应的 USB 键盘、数位板，未启用时保留 VirtIO|
|-name、-uuid、-numa|双实例 query-name、query-uuid 与 info numa 分别核对，节点 0 均为 2048 MiB，CPU 0–3 和 0–1|
|-kernel、-initrd、-dtb、-append、-no-reboot|product38 直启及重启行为见上节|
|-k、-no-user-config|AGL 无键位映射作用和构建兼容空操作，不列为可用键位或配置切换功能|

product39 在 release 类重跑固定取值子集，589824 接受，458752 拒绝。APK 拒绝两种锁页、NMI、强开 event_idx、改 MAC 与队列数。Ubuntu 与 Alpine 同开各 1500/1500，Ubuntu 关机超时期间 Alpine 1200/1200。不能将该轮记作重启通过。

## product40–41 实机问题复现和修复

- product40，-usb 下用 USB HID。Ubuntu GDM 回车进入密码页，触控返回，切回 Alpine 后 Ubuntu 可以正常后台重启。双机各 1500/1500，重启期间 Alpine 1200/1200。ADB input text 快速连发遇到漏键、重复键。QEMU hw/input/hid.c 的键盘队列容量为 16 个扫描码。product41 按工作进程错开 USB 扫描码发送，保留 VirtIO 路径，原长命令可正常获取 DHCP 地址。
- Ubuntu 重启画面显示 sbsa-gwdt 驱动因 0x0f001000 的资源冲突报 EBUSY。Alpine /proc/iomem 证实 PCI ECAM 占用 0x0f000000–0x0fffffff。qemu-gzvm 382e99936 只调整 GZVM 板级映射，保留 ECAM，将 SBSA 刷新与控制页移至 0x090d0000 与 0x090d1000。使用外部 DTB 时需匹配这一映射。
- product41 正式版使用 Actions 50870918228 普通构建，两台 QMP info mtree 均读到新地址。Ubuntu 重启后读回 WOR=195000000，WCS=0，表示驱动已配置计数但未启用。Alpine virt 3.25.1 的 modprobe sbsa_gwdt 返回模块不存在，WOR=0。Ubuntu、Alpine 网络各 1800/1800，Ubuntu 后台重启时 Alpine 1500/1500。二者正常关机。见 als41-proof.tar。
- 单独检查时长发现看门狗默认按 1 GHz 运行，手机实际 CNTFRQ_EL0 为 13000000 Hz。写 WOR=6500000 预期两级共 1 秒，product41 仅 14 毫秒就触发。此前六种动作测试仅证明动作分发，不证明到期时间正确。qemu-gzvm cb48f51a3 在未指定 cntfrq 时读取宿主寄存器。scripts/checks/gzvm-watchdog.sh 在含同构建 qemu-gzvm/、alpine.iso、firmware.fd 的临时目录运行，参数为实测频率和首轮秒数，例如 sh check.sh 13000000 30。该脚本写客户机虚拟寄存器，使用只读 ISO。

## product42 最终正式版验收

PLC110，原厂 gzvm f2631913，qemu-gzvm cb48f51a3，Actions 50873169102 的 normal 与 diagnostic 均成功。APK 使用 normal，原签名覆盖安装，SHA256 cf028589ce0fda9ddff64163e43fe5e251a0cffadb3e76effedf132682a0c99a。11 个 JNI 库通过包内核对。重新探测仅 3 项文件摘要变化，已更新清单和 CLI 设备映射。9 种虚拟磁盘重新通过创建、写入、转换和比对，3 种无创建支持。见 als42-probe.tgz。

- 手机读取 CNTFRQ_EL0 为 13 MHz。两实例 QMP 时钟均为 13000000，Ubuntu WOR 为 195000000，Alpine 为 0。独立程序 QTest 写入 195000000，QMP pause 30013 ms；其余五种动作写入 6500000，各 1003 ms。时间从测试端发出使能前开始算，包含调度开销。这里验证了两级 WOR 到期路径，无客户机主动喂狗测试。
- ALS UEFI 两台同开 15 项。Ubuntu 4 核 2048 MiB 临时 QCOW2，Alpine 2 核 2048 MiB 只读 ISO。两路不同 UUID、名称、序列号、io0/io1、TAP、MAC、QMP 和运行编号。回车、触控、快速 DHCP 命令正常。宿主到两客户机 ICMP 各 3000/3000，时长约 42 和 44 秒。Ubuntu 后台重启 PID 21123 → 22940，回到 GDM，Alpine 1500/1500。Alpine reboot PID 21284 → 23685，重新到登录提示。两者正常关机。
- 20 项同开，Alpine 直启使用对应新 DTB，登录可见 console=tty0 与 nproc 2，reboot 因 -no-reboot 正常停机。证据 als42-proof.tar、als42-alpine.png、als42-ubuntu.png、als42-reboot.png、als42-a-back.png、als42-direct.png。
- 仅删除本轮两台测试机和对应 15 份运行日志，batch39 已删除。日常 config 摘要 09a9ae02…、Ubuntu 原盘 inode、分配块数、长度和 mtime 未变。保留非本轮脚本创建的「新建虚拟机 4」。原厂模块 refs=0，ip_forward=0。
- 结论限于上述硬件、值与组合。未穷举所有属性、取值和排列，未做长期 RTC 漂移和持续网络浸泡测试。-k 和 -no-user-config 不作为 AGL 的可操作功能。用户暂缓的 Gunyah、真实音频、实体 USB 键盘、超大盘整盘备份、长时功耗和断电续传未计入此次通过项。

## 内置模块核对 · PLC110 · 版本 63

- 模块补丁维护在 qemu-gzvm 的 scripts/gzvm-module，ALS 打包 app/src/main/assets/gzvm.ko。对应改动包括 1fc1091a1、59b6b2793、0f4ec84e5。APK 资源 SHA-256 为 7a20b3ceff3df596a347ea0f593353861b8172ebf34978483f57c3f19ec40f51。手机 sysfs 中的 GNU Build ID 和资源均为 d85e3454fc493b663dbbbf7ae4e9bc33477251cc。保留的两份早期 CI 产物标识不同，不能用它们证明当前文件逐字节可复现。
- llvm-objdump 对照库存构建，内置模块有 gzvm_release_ioeventfds 调用，IRQFD 增加 eventfd_ctx_do_read 路径。idle-irq.patch 调整注入成功后的唤醒及私有计时器唤醒，lifecycle.patch 调整匹配冲突与回收。
- 在未启动客户机时运行 test-ioeventfd.c，八轮均通过。同地址不同队列数据可注册，重复值和通配冲突返回 EEXIST，重复撤销返回 ENOENT，零长度内存槽返回 EOPNOTSUPP，关闭后引用数为零。该测试不证明实际中断投递、EOI 时序或功耗。
