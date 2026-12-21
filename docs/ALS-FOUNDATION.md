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

## 输入专项 · 部分通过

- product12 + Alpine 3.25.1 ISO。屏幕 F2 进入 UEFI，M96BT2 蓝牙键盘（Bus 0005）用方向键和 Enter 选择介质，进入 GRUB 和 Linux。登录后 echo alsbt 有回显，Ctrl+C 中断 sleep 60。用户确认重连，随后实体键盘输入 poweroff 正常返回列表，QEMU 返回 0，原厂模块引用归零。见 outputs/als12-bluetooth.png、outputs/als12-ctrl.png。
- USB 实物缺失，未验证。蓝牙 Esc、F2、GRUB 手动操作、桌面和跨实例切换仍待验。蓝牙连接时 ADB input text 进入输入法候选框，未送达客户机，需单独检查软键盘提交路径。
- 七个临时配置和 cfg12 已清理。未替换模块，未修改日常镜像。
