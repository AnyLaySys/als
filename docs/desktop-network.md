# 桌面文本和网络对照

GZVM 每次启动通过独立的 virtio-serial 端口 com.redhat.spice.0 与客户机 spice-vdagentd 通信。登录图形桌面后还需要会话中的 spice-vdagent 以及支持剪贴板的桌面会话。协议只协商 UTF-8 文本，手机剪贴板由用户主动发送，客户机复制时只通知可用格式。选择「复制到手机」才请求内容。普通键盘事件仍适用于固件。桌面粘贴使用 Ctrl+V，终端程序的快捷键可能不同。

DroidVM（本地参考提交 f387fdc）的 NativeKeyboardEditText 与 VMNativeDisplayActivity.forwardText 将输入法提交内容转成按键。其 VNC 路径 BaseVncActivity.createTextCommitListener 则逐个发送按下与释放事件。两条路径都不能直接证明客户机剪贴板已同步。ALS 对无法映射的字符使用上面的通道。

每次启动的套接字位于应用 files 目录下，名称为运行编号加 .clip。QEMU 以 root 身份创建套接字，ALS 通过手机自带的 nc -U 连接，不开放 TCP 端口。安卓端的文本发送上限为 4096 个 UTF-16 单元，接收的代理消息体上限为 256 KiB。当前不传图片或文件。

## GZVM 网络

虚拟机按 ID 引用网络。网络页集中设置独立 IPv4 /24、DHCP 池、DNS、出口、MTU 和 TCP 转发。每次开机读取配置，运行中修改配置后，应先关掉使用同一网络的所有实例，再启动。旧版单网卡 NAT 如果有独立 MTU 或端口规则，会在网络页出现一条单独的网络，使用未占用的 /24。使用静态地址的来宾需核对新网段。

| 功能 | 用户态 NAT（默认） | 宿主 TAP |
|---|---|---|
| 连接 | QEMU stream 连接应用私有 Unix 套接字，UID 0 运行 Droid-VM/gvisor-vswitch | 每个工作进程独占 TAP，需 root 配置主机 |
| 多机 | 两个工作进程可共享同一交换机和 DHCP 池；不同网络使用不同进程 | 相同网段不能同时启动 |
| DNS | 自动模式通过 .1 代理到 Android 解析器。手动模式由 DHCP 直接下发指定的 IPv4 地址 | NAT 使用 .1 代理，上游自动或自定义 |
| 出口 | 每个交换机单独选择出口，无宿主 TAP、iptables、ip rule 或 ip_forward 修改 | 每个 NAT 按源子网和 TAP 入口选择出口。仅主机模式无默认路由和 DNS，隔离模式无三层服务 |
| 手机访问来宾 | 绑定 127.0.0.1 的 TCP 转发。指定转发的网络将 DHCP 首地址保留给目标 VM，一次仅允许一个运行实例 | 可直连客户机 IP，支持本地 TCP 转发 |

在「网络」中点开目标网络，选择「出口」并保存。仅主机和隔离网络没有外网出口。

- 自动沿用原有行为。用户态遵循 Android 对 UID 0 的默认网络策略，TAP 优先使用可用 VPN。
- 仅 VPN 选择手机 VPN。没有可用 VPN 时保留本地网络，停止外网连接。VPN 内部的代理、分流和直连规则仍由 VPN 应用决定。
- 直连选择非 VPN 网络，可能使用移动数据。没有可用的物理网络时离线。系统的强制 VPN 策略可能禁止直连。
- 用户态交换机监听手机网络变化，新建连接和网关 DNS 使用当前选中的 Android Network。切换时已有连接可能需要重连。修改保存的出口在本网络所有实例关机再启动后生效。

用户态仅接入 IPv4 单网卡 NAT。未启用 DHCPv6、VLAN 管理或宿主物理桥接。切换 Wi-Fi、移动数据或 VPN 可能使已有连接中断。手机 VPN 可能接管 DNS，即使来宾选择了自定义解析器。用户态交换机启动失败时报告错误，不自动改写宿主路由。虚拟化和设备访问本身仍需要原有权限。

TAP 启动前检查 Android 主路由表中覆盖目标网段或落在目标网段内的路由。NAT 的优先级 100 规则同时匹配 TAP 入接口和源子网，出口表为 71000 或 71001。优先级 101 规则在出口路由缺失时返回不可达。第三方防火墙或后来出现的地址重叠仍可能中断连接。

### 用户态交换机的权限

root 守护进程通过 `UserSwitch.kt` 启动 APK 中的 `libalswitch.so`，启动前核对实际和有效 UID 为 0。守护进程持有交换机的输入管道，关闭界面不会断开网络。网段、DNS 和转发规则只通过标准输入传递。交换机仍使用应用私有 Unix 套接字。来宾报文解析代码也获得了 root 权限，应仅接入可信来宾。

排查时可使用 `getenforce` 和 `ps -AZ` 核对进程域，并查看复现时段与 ALS 相关的 `avc: denied`。区分普通应用进程和由 KernelSU 启动的辅助进程。当前实现不需要安装策略模块。参考 [KernelSU 应用配置](https://kernelsu.org/zh_CN/guide/app-profile.html) 和 [Android SELinux 验证指南](https://source.android.com/docs/security/features/selinux/validate?hl=zh-cn)。

### 验证

1. 在两个 Linux 来宾中选择同一个无转发规则的用户态网络。用 `ip -4 addr` 和 `ip route` 检查地址互异、在池内且默认网关为 .1。双向请求对方的测试 HTTP 服务。
2. 用 `nslookup example.com` 检查自动和自定义模式下的服务器地址。执行 `curl -4 -fsS https://example.com/` 核对证书和正文。
3. 对比开机前、运行时和关机后的 `ip -4 rule`、`ip link` 与 `cat /proc/sys/net/ipv4/ip_forward`。用户态模式不应增加 TAP、修改转发开关或添加路由规则。
4. 单独配置 TCP 转发，开机后从手机请求本地映射端口。最后一个实例退出后，交换机、套接字和本地监听应一并释放。

### HTTPS 超时定位

在来宾和宿主 Linux 环境中同时执行 `python3 scripts/checks/https.py www.baidu.com`。脚本只在手动运行时发送一次 GET，使用系统 IPv4 路由和证书校验，不读取 HTTP 代理环境变量。默认总限时 5 秒，使用 `--timeout 12` 可另做对照。输出依次为 Unix 毫秒时间、最后阶段、HTTP 状态或错误、DNS 完成、TCP 建连、TLS 握手完成和总耗时。耗时均为从发起请求起算的毫秒数，未完成的阶段显示 `-`。收到状态行后即结束，未测正文下载。

每次运行的 `network.log` 包含用户态交换机接入、DNS 代理告警、端口丢帧变化和退出前最近一次采样。共享网络的告警按交换机记录，端口计数按槽位记录。交换机转发 TCP 字节流，无法观察 HTTPS 内部状态。比对时间戳时应考虑来宾时钟偏差。端口丢帧为零仅代表该端口计数器未记录丢帧，外部线路仍可能超时。

## 正式版真机验收

Ubuntu 26.10 GNOME 使用临时 QCOW2 覆盖盘。编辑器中已有「中文测试」，从手机端点击「粘贴到桌面」后变成「中文测试中文测试」。在编辑器全选复制，再点 ALS 的「复制到手机」，重新打开「粘贴文本」确认读到了完整的八个汉字。测试仅覆盖文本编辑器，未验证终端和其他桌面环境。

### 用户态交换机的源码和数据路径

- [AnyLaySys/gvisor-vswitch 固定版本](https://github.com/AnyLaySys/gvisor-vswitch/tree/329fab1a5c36e85900c5648d9970b252a38cca67) 的 `internal/switchcore` 负责二层交换，`internal/gateway/dhcp4.go` 分配 IPv4 地址，`third_party/slirpnetstack/pkg/slirpnetstack/dnsproxy.go` 处理网关的 DNS 请求。ALS 通过 [NDK 适配器](../scripts/network_android.go) 对 TCP、UDP 和 ICMP 套接字调用 `android_setsocknetwork`，用 `android_res_nsend` 查询对应网络的 DNS。
- [构建脚本](../scripts/build-switch.sh) 导出固定提交，在临时目录应用 [出口补丁](../scripts/switch-network.patch) 并补入 DHCP 选项 26，复制 [Go 入口](../scripts/als-switch.go)。在项目根目录运行 `./scripts/build-switch.sh`，然后运行 `./gradlew :app:assembleDebug`。重新修改 Go 入口后应重跑第一步。Gradle 打包的是 arm64 可执行文件，文件名为 `libalswitch.so`。
- [用户态进程管理](../app/src/main/java/sui/k/als/qemu/vm/UserSwitch.kt) 在守护进程校验 UID 0 后启动程序，向标准输入写入一行 JSON。收到 `ALS_READY` 后，[QEMU 参数](../app/src/main/java/sui/k/als/qemu/gzvm/Cmd.kt) 通过 Unix 套接字连接对应端口。每秒的 `ALS_STATS` 提供 DHCP 租约和端口计数。最后一个来宾退出后关闭标准输入，交换机随之退出。
- [网络库](../app/src/main/java/sui/k/als/qemu/gzvm/NetworkProfiles.kt) 把网络保存在应用私有的 `files/config/networks.json`，加载虚拟机时按 ID 关联。当前限制为单网卡 IPv4 NAT。外部连接由 Android 上的 root 交换机进程创建。虚拟机分配了不同网段，外部连接仍可共用同一出口。
- 交换机出口归属 UID 0。针对 ALS 应用 UID 的 VPN 分流和防火墙规则可能不再适用。系统路由、强制 VPN、SELinux 仍可能限制网络。
