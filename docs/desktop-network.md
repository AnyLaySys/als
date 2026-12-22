# 桌面文本和网络对照

GZVM 每次启动通过独立的 virtio-serial 端口 com.redhat.spice.0 与客户机 spice-vdagentd 通信。登录图形桌面后还需要会话中的 spice-vdagent 以及支持剪贴板的桌面会话。协议只协商 UTF-8 文本，手机剪贴板由用户主动发送，客户机复制时只通知可用格式。选择「复制到手机」才请求内容。普通键盘事件仍适用于固件。桌面粘贴使用 Ctrl+V，终端程序的快捷键可能不同。

DroidVM（本地参考提交 f387fdc）的 NativeKeyboardEditText 与 VMNativeDisplayActivity.forwardText 将输入法提交内容转成按键。其 VNC 路径 BaseVncActivity.createTextCommitListener 则逐个发送按下与释放事件。两条路径都不能直接证明客户机剪贴板已同步。ALS 对无法映射的字符使用上面的通道。

每次启动的套接字位于应用 files 目录下，名称为运行编号加 .clip。QEMU 以 root 身份创建套接字，ALS 通过手机自带的 nc -U 连接，不开放 TCP 端口。安卓端的文本发送上限为 4096 个 UTF-16 单元，接收的代理消息体上限为 256 KiB。当前不传图片或文件。

## 网络范围

对照 DroidVM 的 lib/store/network 下 NetworkConfig、VlanConfig、NetworkConfigValidator 与 ALS 的 qemu/vm/VMNetwork。

|项目|ALS 当前实现|差距|
|---|---|---|
|网络连接|按实例创建 TAP，NAT、仅主机、隔离模式，可接多张网卡|引用相同配置不会创建共享二层交换机。缺桥接上联和 VLAN|
|地址分配|按槽位确定 IPv4 /24，dnsmasq 分配固定的 .10|缺自选子网、地址池范围、附加地址和跨网络重叠检查|
|出口|NAT 跟随手机上联网卡，可设 MTU 和 TCP 转发|缺二层上联选择和分 VLAN 的 DNS 设置|
|IPv6|没有完整的客户机 IPv6 地址分配流程|缺静态前缀、DHCPv6 地址池和前缀委派|

网络后续优先考虑可配置的 IPv4 网段、DHCP 和 DNS。共享网桥需要单独处理实例间隔离与网络生命周期。

## 正式版真机验收

Ubuntu 26.10 GNOME 使用临时 QCOW2 覆盖盘。编辑器中已有「中文测试」，从手机端点击「粘贴到桌面」后变成「中文测试中文测试」。在编辑器全选复制，再点 ALS 的「复制到手机」，重新打开「粘贴文本」确认读到了完整的八个汉字。测试仅覆盖文本编辑器，未验证终端和其他桌面环境。
