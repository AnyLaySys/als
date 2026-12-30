"""Generate the product inventory from the probed, bundle-specific help."""
import csv
import json
from pathlib import Path
from collections import Counter

docs = Path(__file__).resolve().parents[1] / 'docs'
data = json.loads((docs / 'gzvm-capabilities.json').read_text())
keys = {
    '-M': ('系统','固定 virt'), '-cpu': ('系统','固定 host'), '-accel': ('系统','固定 gzvm'),
    '-smp': ('系统','cpuCores'), '-m': ('系统','memMiB'),
    '-bios': ('启动','uefiPath'), '-L': ('启动','efiVirtioRomPath'),
    '-object': ('磁盘','iothread'), '-drive': ('磁盘','disk,diskPaths,cdrom,isoPaths'),
    '-device': ('硬件','displayDevice,keyboard,tablet,network,disk,cdrom,cdromFirst,audioOutput'),
    '-netdev': ('网络','network,networks'), '-display': ('显示','displayDevice,width,height'),
    '-serial': ('串口','serial'), '-audiodev': ('声音','audioInput,audioOutput'),
    '-qmp': ('管理','内部运行编号')
}
advanced = set('-no-reboot -mem-prealloc -usb -no-user-config -nodefaults -name -uuid -boot -rtc -kernel -append -initrd -dtb -k -seed -msg -global -numa -overcommit -watchdog-action'.split())
advanced_limits = {
    '-k': 'AGL 不按此参数映射实体键盘',
    '-no-user-config': '仅兼容，不切换 ALS 配置',
    '-global': '仅标量属性，禁用受管属性和 event_idx=on，需匹配设备',
    '-usb': '启用 xHCI，按 keyboard、tablet 提供虚拟 USB 输入',
    '-watchdog-action': 'SBSA，需客户机驱动启用，不支持 NMI',
    '-overcommit': '仅 mem-lock=off，预分配用 -mem-prealloc',
    '-numa': '单节点，覆盖全部 vCPU 和内存',
    '-boot': '菜单取决于固件，介质优先级用 cdromFirst',
    '-seed': '重复 DTB 熵，仅用于复现实验',
    '-dtb': '需 -kernel，必须匹配设备地址布局',
    '-append': '需 -kernel', '-initrd': '需 -kernel',
}
devices = {
    'usb-kbd': ('输入','keyboard + -usb'), 'usb-tablet': ('输入','tablet + -usb'),
    'qemu-xhci': ('硬件','extraArgs -usb'), 'sbsa-gwdt': ('硬件','extraArgs -watchdog-action'),
    'virtio-blk-pci': ('磁盘','disk,cdrom,cdromFirst,iothread'),
    'virtio-net-pci': ('网络','network,networks'), 'virtio-tablet-pci': ('输入','tablet'),
    'virtio-keyboard-pci': ('输入','keyboard'), 'virtio-gpu-gl-pci': ('显示','displayDevice,width,height'),
    'virtio-gpu-kbase-pci': ('显示','displayDevice,width,height,kbaseHostMemMiB,kbaseVramMiB'),
    'ramfb': ('显示','displayDevice'), 'virtio-snd-pci': ('声音','audioOutput,audioInput')
}
props = {
    'virtio-blk-pci': {'drive':'diskPaths,isoPaths','iothread':'iothread','bootindex':'cdromFirst',
        'num-queues':'自动','disable-legacy':'固定 on','disable-modern':'固定 off'},
    'virtio-net-pci': {'mac':'配置 ID','netdev':'network'},
    'virtio-gpu-gl-pci': {'xres':'width','yres':'height'},
    'virtio-gpu-kbase-pci': {'xres':'width','yres':'height','hostmem':'kbaseHostMemMiB',
        'vram':'kbaseVramMiB','vectors':'Windows ARM64 固定为 1'},
    'virtio-snd-pci': {'audiodev':'audioOutput','streams':'audioInput'}
}
selected = {
    ('object','iothread'):keys['-object'], ('accel','gzvm'):keys['-accel'],
    ('cpu','host'):keys['-cpu'], ('machine','virt'):keys['-M'], ('smp','cpus'):keys['-smp'],
    ('netdev','tap'):keys['-netdev'], ('nic','virtio-net-pci'):keys['-netdev'],
    ('audio','aaudio'):keys['-audiodev'], ('display','agl'):keys['-display'],
    ('display','none'):keys['-display']
}
img = {'create':'create / branch','convert':'convert / clone / flatten','info':'info',
       'map':'map','check':'check','compare':'convert 内部校验'}
counts = Counter()
with (docs / 'als-mapping.tsv').open('w',encoding='utf-8-sig',newline='') as out:
    writer = csv.writer(out,delimiter='\t',lineterminator='\n')
    writer.writerow(['类别','名称','属性','预定位置','配置键或来源','命令入口','依赖与限制','实测范围','帮助或类型范围默认值原文'])
    def row(group,name,detail='',prop=''):
        counts[group]+=1
        target = selected.get((group,name))
        place = {'trace':'诊断','compiled':'构建信息','img':'磁盘工具','io':'磁盘诊断','format':'磁盘',
            'blockdev':'块后端','netdev':'网络','nic':'网络','audio':'声音','chardev':'串口','display':'显示',
            'cpu':'系统','machine':'系统','smp':'系统','virt':'系统'}.get(group,'高级属性')
        key,cli,limit,test = '无','无','仅清单，ALS 未开放','待验'
        if group=='device':
            # system/qdev-monitor.c accepts this ALS spelling as a PCI alias.
            device = 'virtio-snd-pci' if name == 'virtio-sound-pci' else name
            place = devices.get(device,(place,None))[0]
            target = devices.get(device) if not prop else None
            if prop in props.get(device,{}): target = (place,props[device][prop])
        if group=='object' and prop: target = None
        if group=='options': target = keys.get(name)
        if target:
            place,key=target
            cli='als args ID / start ID' if name!='-qmp' else 'als shutdown / restart'
            limit='JNI GZVM，按配置启用'
            test='主线启动组合，非全部取值'
            if place=='声音' or name in ('ramfb','none'): test='代码接入，本轮待验'
            if name == 'virtio-gpu-kbase-pci':
                limit='需要 Mali kbase 与客户机驱动。Windows ARM64 需显式选择此设备'
                test='MT6991，Windows ARM64，1280×720，hostmem 256 MiB，单向量' if prop!='vram' else '支持配置，未验证非零值'
            if name == 'virtio-sound-pci':
                test = 'product27 Alpine 已枚举，单流，未验收发音频'
        if group=='options' and name in ('-trace','-D'):
            place,key,limit='诊断','BuildConfig.DEBUG','仅调试构建'
        if group=='options' and name in ('-h','-help','-version'):
            place,cli,limit='构建信息',name,'独立程序只读帮助'
        if group=='options' and name in ('-enable-kvm','-xen-attach','-xen-domid','-xen-domid-restrict'):
            limit='当前加速器清单仅 gzvm'
        if group=='options' and name in advanced:
            key,cli,limit,test='extraArgs','als args / start ID --once FILE',advanced_limits.get(name,'独立 argv'),'固定取值组合，详见 ALS-FOUNDATION'
            if name in ('-k','-no-user-config'): test='兼容传参，无独立产品效果'
        if group=='compiled': limit,test='编译开关，不能推断运行支持','构建探测'
        if group=='trace': limit='独立程序事件名，正式版未按项开放'
        if group=='io': limit='独立 qemu-io，APK 未分发'
        if group=='img' and name in img:
            cli,limit,test='als disk '+img[name],'APK 内 qemu-img，离线','第六阶段'
        if group=='img' and name in ('commit','rebase','amend'):
            limit='修改链或原盘，当前禁用'
        if group=='img' and name=='resize': cli,limit,test='als disk grow','仅扩容至新 QCOW2，不调整分区','product31'
        if group in ('blockdev','format','diskTests') and name in data['diskTests'] and not prop:
            place,key,limit,test='磁盘','diskPaths','按文件扩展名，驱动能力见原文',data['diskTests'][name]
            if test.startswith('create/'): cli='als disk create / convert'
            else: limit='只读路径，读取待验'
        if isinstance(detail,list):detail=' | '.join(detail)
        writer.writerow([group,name,prop,place,key,cli,limit,test,str(detail).replace('\n',' ').strip() or '未披露'])
    for group,items in data.items():
        if group in ('hashes','help','version'):continue
        for name in items:
            value = items[name] if isinstance(items,dict) else ''
            if isinstance(value,dict):
                row(group,name)
                for prop,detail in value.items():row(group,name,detail,prop)
            else:row(group,name,value)
    for name,(place,key) in devices.items():
        if name == 'virtio-snd-pci' and 'virtio-sound-pci' in data['device']:
            writer.writerow(['ALS',name,'',place,key,'als args ID','virtio-sound-pci 别名','product27 Alpine 已枚举，未验收发音频','见主设备'])
        elif name not in data['device']:
            writer.writerow(['ALS',name,'',place,key,'als args ID','生成命令，独立设备帮助未列出','待验','未披露'])
    for name,place,cli,limit in [('tcpForwards','网络','als update ID FILE','本机 TCP，DHCP .10'),
        ('name','虚拟机库','als list','配置名称'),('hideKeyboard','输入','als update ID FILE','屏幕键盘'),
        ('softKeyboard','输入','als update ID FILE','安卓输入法，文字提交免验'),
        ('schemaVersion','配置','als import FILE','1–7 版')]:
        writer.writerow(['ALS',name,'',place,name,cli,limit,'配置接入','未披露'])
print(dict(counts))
