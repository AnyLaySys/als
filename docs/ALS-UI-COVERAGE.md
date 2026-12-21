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
