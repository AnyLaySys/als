# ALS 界面与有效参数对照

基线为 qemu-gzvm cb48f51a3、ALS 9ccffc6、PLC110 product42。原始枚举见 [als-mapping.tsv](als-mapping.tsv)，设备生效证据见 [ALS-FOUNDATION.md](ALS-FOUNDATION.md)。清单覆盖 105 个顶层拼写、84 个设备、2386 个设备属性、4459 个追踪事件。编译进二进制、允许传入、设备实例化、客户机使用分别核验。

| 编辑入口 | 参数或配置 | 实际条件 |
|---|---|---|
| 基本设置 | -smp、-m | 正整数，MiB，受手机实际资源限制。配置名与 -name 分开 |
| 存储 | -drive、-device、-object | 文件扩展名决定格式，RAW 用 io_uring，其余线程。独立 I/O 给磁盘和光驱分配 io0、io1。首盘与首安装介质使用 bootindex |
| 磁盘工具 | qemu-img | 创建和转换目标支持 raw、qcow、qcow2、qed、parallels、vdi、vhdx、vmdk、vpc。bochs、cloop、dmg 按只读挂载。差分目标固定 qcow2 |
| 启动 | -bios、-L、-boot、-kernel、-append、-initrd、-dtb、-no-reboot | ROM 路径取父目录，后三个内核配套参数依赖 -kernel。UEFI 菜单需要固件支持，直启需要匹配内核和设备树 |
| 网络 | -netdev、-device、-nic none、tcpForwards | TAP 和 MAC 由实例管理。nat、host、isolated 各至多一个。仅首卡 NAT 可配 127.0.0.1 TCP 转发，宿主 1024–65535，客户机 1–65535 |
| 显示与输入 | -device、-display、-usb、-serial | 分辨率仅传给 virtio-gpu-gl-pci。ramfb 由固件设置。off 无图形。-usb 配 xHCI 和已启用的键盘、指针，关闭时走 VirtIO。串口需客户机输出 |
| 音频 | -audiodev、virtio-snd-pci | 需要客户机驱动，录音还需 Android 麦克风授权。实际播放与采集按要求暂缓 |
| 高级 | -mem-prealloc、-nodefaults、-numa | 预分配占用真实内存，默认设备由 QEMU 控制。只支持覆盖全部 vCPU 的单节点 |
| 高级 | -watchdog-action | 创建 sbsa-gwdt，客户机需加载并启用驱动。Ubuntu 已配置未使能，Alpine 本轮内核缺此模块。六个动作经 QTest 验证 |
| 高级 | -name、-uuid、-rtc、-seed、-msg、-global | 设备属性须匹配已创建的设备与属性类型。不能覆盖 ALS 管理的属性。具体字符串最终由 QEMU 校验 |

固定项 -M virt、-cpu host、-accel gzvm、QMP 地址由运行时控制。-k 在 AGL 不改变输入，-no-user-config 是兼容空操作，-overcommit 仅允许 mem-lock=off，均只保留导入兼容。帮助、版本、调试追踪和未开放设备不生成设置控件。实际参数以对应实例 als args ID 与运行记录为准，编辑预览使用槽位 0。

配置管理、日志、任务、模块和诊断复用 ALS 服务或内置命令。命令语法见 [als-cli.md](als-cli.md)。界面未覆盖的 CLI 路径仍需逐项验收，不把二进制枚举当作 UI 测试结果。

## 首轮 UI 实机验收

- product43 从安装镜像创建草稿，浏览 /data/local/als/tmp/batch43 选 ISO，返回确认保存，CLI 回读路径和启动顺序。ADB 快速输入 UI43Create 后立即返回，只保存 UI43，原因未定。Alpine 编辑增加 host，保存并启动后 CLI、tap0/tap2 和客户机 eth0/eth1 一致。Ubuntu 使用临时差分盘，从列表启动，筛选、接回、菜单关机正常。依赖详情读出正确父盘。
- product44 原签名覆盖安装，SHA256 7bb69c061598f06851a6c49f5578840bb12348c85b0f4ac6db768bdd073e15de。两实例从界面启动，Ubuntu 到 GDM，Alpine 到 root，PID 10223 和 9948。监控显示实例内存、累计 CPU 时间及双网卡，日志按实例标记。两路 ICMP 各 250/250，约 5 秒，仅为冒烟测试。两者正常关机。als44-proof.tar 保存启动参数和网络结果。
- 清理三份临时配置、四份运行日志及 batch43。原厂模块 refs=0，ip_forward=0，日常配置摘要与 Ubuntu 原盘 inode、块数、长度、修改时间保持不变。
- 待补齐的界面包括图形化磁盘依赖、一次性启动覆盖、恢复及任务细节、宽屏双栏、运行画面改版。浅色、大字体、全部高级字段逐控件回归、模块切换和日志操作完整回归待验。日志与诊断部分仍输出原始数据。

## 资源引用与监控

- 磁盘库列出 images/、iso/ 下的一级文件及配置中的外部路径。虚拟机直接引用绝对路径，无需复制。占用按 stat 的块数计算，虚拟容量和上级链由 qemu-img info 读取。引用列表也保留暂时禁用的设备。删除配置不会删除磁盘。
- 网络保存在应用私有 connections 偏好中。配置 networks 仍决定网卡顺序，links 按模式保存所选网络的 ID、名称、模式和 MTU 快照。启动时用同 ID、同模式的最新定义解析，导入到没有该定义的设备时采用快照。内置网络无需 links。配置示例见下文。
- 每种模式每台虚拟机最多一张网卡。引用同一网络表示采用相同设置，每个实例仍分配独立的 TAP，并非二层互通。NAT 跟随上行，首卡为 NAT 时允许绑定 127.0.0.1 的 TCP 转发，目标固定为对应网段的 .10。仅宿主模式无默认路由，隔离模式不分配 IPv4。MTU 设置作用于宿主 TAP，并通过 VirtIO host_mtu 和 DHCP 选项 26 通告。客户机需有支持相应功能的驱动或 DHCP 客户端。
- 性能页只在前台采样。宿主 CPU 取 /proc/stat 前八项的差值，扣除 idle 和 iowait，内存取 MemTotal 减 MemAvailable。实例取 /proc/PID/stat 用户与内核 CPU 时间和常驻页数，每满核为 100%。网络取所选实例 TAP 的字节增量，方向按客户机视角显示。不是客户机内部 CPU 或内存统计。曲线最多保留 30 点，不落盘。
- 任务读取后台任务记录。事件按每次运行末尾 64 KiB 中最近四条 VM 阶段、警告或错误展示。日志查看器按运行读取末尾 512 KiB，可暂停跟随、筛选、定位首个错误，复制上限 20 万字符。保存原文包含滚动文件且可能包含私人路径。脱敏导出只保留预定义事件。正在写入或置顶时禁止删除。
- 运行画面右侧控制柄可上下拖动或换边。键盘显隐只影响当前画面。切换实例、串口、查看日志和后台运行与电源操作分开，关机和重启要求二次确认。

以下为配置片段，使用已有网络时沿用其 ID。

```json
{
  "network": true,
  "networks": ["nat"],
  "links": {
    "nat": {"id": "0eab9ac4-b148-40cc-9cec-d3db49d10fc6", "name": "开发环境", "mode": "nat", "mtu": 1400}
  },
  "tcpForwards": {"2222": 22}
}
```

### PLC110 正式版验收记录

两轮通过 ADB root 同签名覆盖安装。最终 APK SHA-256 为 55028b61dbcb784c12227471f3a095a6f43936d374a5a890b6e0fef8274cb294。

- 从网络页创建 NAT，Alpine 引用后保存，首轮 TAP 为 1400 而客户机仍为 1500。加入 host_mtu 后复测，Alpine eth0 与 tap0 均为 1400，Ubuntu tap1 仍为 1500。Alpine 获取 100.99.99.10，至网关两轮分别为 120/120、5/5。
- 从磁盘页创建 1 GiB QCOW2，存储设置引用后在 Alpine 读到 vda 共 1048576 KiB。Ubuntu 使用临时差分盘，磁盘详情识别当前 QCOW2 和上级 RAW，离线检查任务完成，检查错误为零。
- 同时运行、切换画面、后台运行、从网络行进入对应性能页、实例退出后自动返回、正常关机通过。Ubuntu PID 21754、tap1、RSS 532729 页与界面 2.0 GiB 一致。历史错误过滤保留 EFI 异常详情。原配置哈希和底盘 inode、占用块数、长度、修改时间保持一致，临时网络、任务、运行记录、配置与介质已清理。
- 未覆盖浅色模式、横屏和全部日志操作回归。任务展开仍展示命令和原始结果。系统组件也会写入错误级别日志，红色记录不等于虚拟机退出失败。

## 正式版 49–50 · 按次日志与介质回归

PLC110，ALS Release 50，安装包 SHA-256 为 162549b500317fbf600fd74ef89775250905d147ab06ce6ef1a2ed3228a03b2b。

- 两台并发的 TAP、日志目录、磁盘路径和进程独立。Alpine reboot 后旧记录为 restart，新记录为 running。旧版 9 份单文件仍能列出。
- 测试 ISO 暂时移走后出现独立失败记录，storage.log 指向 ENOENT。错误筛选保存了 1072 字节。正常及失败记录通过 scripts/check-als-logs.sh。
- 填充测试 display.log 至 16 MiB 后重新附着，原段 16777274 字节，新段 73 字节。保存含两段。运行中、置顶记录拒删，解锁后支持跨实例批量删除。
- 任务页显示差分盘检查损坏、泄漏和检查错误均为零。Ubuntu 临时差分盘附加 64 MiB QCOW2 和只读 Alpine ISO 后到达 GDM。QMP 可见 dr0、dr1、cd0 实际读请求。ISO 选择器仅列 ISO，可退回草稿。测试配置、差分盘、任务和导出已清理。
- 仍待完成：按日期清理、导出文件管理、收藏容量与预算提示、按需串口落盘和正式版 trace 预设。当前手工 prune，查看器按每段最近 512 KiB 读取，时间筛选限同日。原文导出可读完整轮换段。介质按现有路径列表引用，尚无跨类型任意启动顺序及在线换盘。

### 正式版 51–52 · 日志与介质

- 参考 DroidVM LogsActivity、daemon runtime/log.cpp、DiskRef 和 DiskConfig。采用 ALS 原有按次目录、路径和 CLI，不引入第二套管理进程。
- 真机已验启动、网络、显示、I/O、多核 trace 与串口输出。内核预设完成读回，但未发现新增 GZVM 消息。未验证 EL2 内部事件。管理页可查看应用日志、收藏占用，按日期清理仅在测试配置上执行，收藏保留。导出勾选启动、QEMU、磁盘，确认生成脱敏文件并单独删除。自动清理默认关闭，未实测跨 7 天自然到期。
- 资源库可添加与移除外部硬盘和 ISO 引用。解除引用保留配置与文件。创建、转换、差分共用 disk CLI，实测两块 qcow2、转换 raw、Ubuntu 差分盘。schema 8 兼容旧配置，按实际挂载位置生成设备编号。UI 交换两盘后，优先级跟随原文件，移出排序仍可使用。--once 参数预览不写回，拒绝失效编号。
- 双实例同时到达 Ubuntu 登录页及 Alpine 控制台。Alpine 读到 32、64 MiB 盘及 ISO。Ubuntu 先关，Alpine 保持运行，poweroff 返回首页。清理临时配置、介质、日志和导出，两份日常配置哈希一致。
- 后续保留快照与依赖树完整操作、备份恢复入口、一次性启动编辑界面、更多磁盘高级设置。网络方案后议。

### PLC110 · 正式版 53–58 · 磁盘与一次性启动

- 53 在同一底盘两条分支上验证依赖树、QCOW2 内部快照创建、重名拒绝、后台提取与 UI 删除。提取盘 check-errors=0。底盘和同级分支 SHA-256 不变。树只覆盖资源库和已知引用，恢复创建新盘，不含内存。
- 54–55 验证 v2 备份固件校验失败清理。修正 -L 目录中 ROM 的标准文件名后，经新建菜单恢复 Alpine 副本并启动到登录，正常关机。当前 -bios 无单独 VARS。直接 Linux 启动资源与旧版清单未逐一回归。
- 56 仅本次启动选 ISO、后台、关闭串口、创建临时差分盘。客户机写入 4096 字节，原盘 SHA-256 和配置导出不变。界面保留盘有一个数据簇，CLI 丢弃另一测试分支。
- 57–58 走查两块盘的设置，验证 QCOW2 16 KiB 簇、RAW falloc、VMDK monolithicSparse、空间映射、检查、克隆、扩容和独立化。混合控制器测试修正 SCSI 的 num_queues 属性。QMP 实测只读 SCSI 12 MiB/s 与可写 Block 16 MiB/s、缓存及 2/4 队列，双 vCPU Alpine 识别 sda 48 MiB 和 vda 64 MiB，Block 实启两个队列。未穷举格式、缓存和宿主文件系统组合。无原位合并。
- 已清理测试机、日志、任务、备份和介质。原 Ubuntu 配置校验不变。
