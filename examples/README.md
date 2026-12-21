# ALS 配置和磁盘

在电脑上复制 alpine.json，修改 name、cpuCores、memMiB、isoPaths 或 diskPaths。使用手机上的绝对路径，启用对应的 cdrom 或 disk。可省略固件路径，使用 ALS 默认值。只使用可信的配置、固件和镜像，后端以 root 运行。

```sh
adb push alpine.json /data/local/tmp/als/
```

在 GZVM 手机的虚拟机库选择「导入 JSON」，点选文件。每次导入 schemaVersion 7 的 JSON 会创建独立配置并进入编辑页，不覆盖原配置。源文件可删除。多个配置可以指向同一块磁盘，写入会共享。要隔离测试，请先通过磁盘工具创建覆盖盘，在测试配置里只挂载覆盖盘。使用期间保持底盘不变。

磁盘工具把结果放入 /data/local/tmp/als/images。名称无需扩展名。RAW 和 QCOW2 支持新建、转换和同格式克隆。覆盖盘始终为 QCOW2。转换只复制当前磁盘内容，不保留内部快照树。文件重名时操作会失败。不要在其他程序使用磁盘时操作。

浏览文件支持上一级、/data、手机存储和镜像库。固件、光盘和磁盘也可以手动填写绝对路径。
