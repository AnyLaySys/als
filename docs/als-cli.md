# ALS CLI

Open ALS once after installing the signed release. In an Android root shell define the following function. No password is used by ALS. The Android UID of each peer is verified before sending configuration data.

```sh
als() { sh /data/user/0/sui.k.als/no_backup/gzvm/als "$@"; }
als help
als list
als status
als show config
als export config > /data/local/als/backups/ubuntu.json
```

Supply a local JSON file for create or import. Both return a new UUID. The update operation replaces a complete configuration. Copying a configuration does not copy the disk.

```sh
id=$(als create /data/local/als/tmp/example.json)
als export "$id" > /data/local/als/tmp/edit.json
# Edit the exported file before applying it.
als update "$id" /data/local/als/tmp/edit.json
als args "$id"
als start "$id"
als status
als attach "$id"
als restart "$id"
als shutdown "$id"
# Wait for Stopped before removing the profile.
als delete "$id"
```

Start is asynchronous. Check status and the guest console for boot progress. The args preview describes the configured QEMU devices. Runtime QMP paths, JNI display surfaces and audio descriptors depend on the running process. The CLI requests power down via QMP, waits up to 45 seconds for Stopped and only then starts a fresh process for restart. A guest must handle the power button. On a live ISO without a power handler, issue poweroff in the guest. The explicit restart ID --hard and force-stop commands can lose unsaved data. Delete removes only the profile. The default config profile cannot be deleted.

### Boot order

For a GZVM installation profile, enable both disk and cdrom, supply diskPaths and isoPaths, and set cdromFirst to true. The first nonempty ISO receives bootindex 1 and the first disk receives bootindex 2. After installation set cdromFirst to false or disable cdrom. Existing profiles default to disk priority. Use als args ID to inspect the actual device arguments before launch.

The manager writes application diagnostics to files/als.log. Worker logs live under files/runs/<run>.log in private app storage. Match the run value in als status. A guest-initiated reboot appends to the existing run.

### Concurrent GZVM guests

Two Android workers are available. Start one profile, then start a second one. Use `als status ID` for an individual worker. The top-level fields in `als status` follow the selected display, and its `instances` array lists all active workers. A background CLI start leaves a running display selected. Switch the display and input together with `als attach ID`. Shutdown, restart and force-stop target the supplied ID even when a different guest is displayed.

Workers have independent QMP sockets, serial consoles, logs, TAP interfaces and routing tables. The manager rejects a third concurrent launch. A second writer or a reader competing with a writer fails during preflight, including when a hard link names the same disk. A read-only ISO can be shared. Check the individual status after starting to catch preflight errors.

### Offline disk operations

Use absolute paths. A destination must be new. The CLI extracts the installed APK's verified disk tools into a temporary directory under /data/local/als/tmp. All formats below are local images.

```sh
d=/data/local/als/images
als disk create "$d/data.qcow2" qcow2 4G
als disk info "$d/data.qcow2"
als disk check "$d/data.qcow2"
als disk map "$d/data.qcow2"
als disk branch "$d/data.qcow2" "$d/test.qcow2"
als disk clone "$d/test.qcow2" "$d/copy.qcow2"
als disk convert "$d/test.qcow2" "$d/copy.img" raw
als disk flatten "$d/test.qcow2" "$d/independent.qcow2"
```

Use the matching extension for the output format. Clone preserves the detected format. Flatten merges the chain into an independent QCOW2 and compares guest-visible bytes before publishing it. In-place merge is disabled to preserve sibling branches. The diskPaths array in an exported configuration specifies attachment order. Edit it offline and apply with `als update ID FILE`. Use `als args ID` to inspect dr0 and subsequent devices.

### Backup and restore

```sh
als backup "$id" /data/local/als/backups/demo
newid=$(als restore /data/local/als/backups/demo /data/local/als/images/restored-demo)
als show "$newid"
```

Back up powered-off profiles only. The manifest records the source configuration, chain information, firmware and ROM references and SHA-256 checksums. Disk contents are flattened. Referenced ISO files are copied. Version 2 includes firmware, the virtio ROM and explicit Linux kernel, initrd and DTB files with SHA-256 checksums. Version 1 still needs its original external dependencies. Restore places the ROM under efi-virtio.rom for QEMU’s -L lookup. There is no separate writable UEFI variable store in this launch mode. CPU state, RAM and snapshot history are excluded. Restore only trusted local backups, using a fresh directory. Check available space before copying.

### TCP forwarding, samples and run logs

For a GZVM guest with network enabled add `"tcpForwards":{"23801":8080}` to its profile. Host ports are decimal strings from 1024 to 65535. Values are guest TCP ports. ALS binds IPv4 loopback only. Other local applications can also connect. Start the guest DHCP client to obtain 100.99.99.10 or 100.99.100.10 depending on the worker. A port already in use fails preflight. Stop the guest before changing a mapping. No UDP or LAN listener is created.

```sh
als stats "$id"
als logs list "$id"
als logs pin "$run"
als logs save "$run" /data/local/als/backups/raw.log
als logs export "$run" /data/local/als/backups/events.txt
als logs unpin "$run"
als logs delete "$run"
als logs prune
```

Stats are snapshots. CPU ticks and RSS pages come from the worker process. Multiply pages by pageBytes for resident bytes. Divide a difference in cpuTicks by ticksPerSecond for CPU seconds. TAP and userspace switch counters are port-side, so rx_bytes are guest transmissions. For userspace NAT the tap field names the switch port (vm0 or vm1). Its byte and frame counters refresh every second and can be zero until the first sample. Sample across a single PID only. No guest CPU activity or EOI is inferred.

Worker logs rotate before a record crosses 16 MiB. Each run retains its current file and one previous segment (.log.1). List and prune count both segments together. Save and export read the previous segment first. Pin protects history from pruning, but does not disable rotation during capture. Save is a private raw copy. Export only includes predefined lifecycle events. Both require new destinations. Active or pinned logs cannot be deleted. Prune manually removes completed, unpinned records with ownership metadata beyond seven days, twenty records per profile or 256 MiB total. Old records without ownership metadata are left alone.

Disk output names must match the requested format. Use .qcow2 for branches and flattened images, .vhd or .vpc for VPC and .img or .raw for RAW. For imported media check disk info first. Launch rejects QCOW v1–3 headers under RAW names. Other formats still depend on the filename.

### Temporary launch configuration

Use `als args ID --once /absolute/patch.json` to preview and `als start ID --once /absolute/patch.json` to run. The patch replaces top-level settings for this launch. Arrays and objects replace the complete saved field. Omitted fields keep the profile value. Unknown keys, null values, schemaVersion and name are refused. A fresh CLI restart uses saved settings. Example patch for Alpine:

```json
{"memMiB":1536,"cpuCores":3,"network":true}
```

For a disposable disk use disk branch first, then pass diskPaths with the branch path in the patch. The file survives shutdown for inspection or removal.

### Network ports

Use als networks to show port assignments. Set network to false to omit all NICs. With network enabled, networks defaults to ["nat"]. Use ["nat","host","isolated"] to attach three independent adapters. Each mode has one dedicated port per worker. Only NAT has an uplink and supports tcpForwards. Put NAT first for forwarding. Host provides DHCP without a default route. Isolated has no host IP, DHCP or switch. These ports do not form a shared LAN.

Use als disk grow SOURCE NEW.qcow2 BYTES to flatten and enlarge an offline image into a fresh copy. Size must be larger and divisible by 512. Grow guest partitions and filesystems separately.

Use als disk graph PATH... with files or directories. The result covers scanned roots and ancestors, grouping hard links by device and inode. Inspect errors for missing or locked media. Directly attached ALS disks use exclusive write locks. Local QCOW backing files take shared locks in the worker. External programs and non-QCOW backing formats are outside this lock protocol.

Prefix disk, backup or restore with als tasks submit instead of als to obtain a job UUID. Use als tasks list, als tasks show UUID and als tasks delete UUID. A separate root worker owns the job. Percent is per phase for conversion and comparison. Null means the command does not publish progress. Deletion removes a terminal record only. Jobs do not resume after a reboot.

### Advanced launch settings

als capabilities [TEXT ...] searches the packaged build inventory. In a profile or a one-time patch, extraArgs is a JSON array of individual arguments, without shell quoting. Example:

```json
{"extraArgs":["-name","ALS test","-rtc","base=utc","-global","virtio-blk-pci.disable-legacy=on"]}
```

Use als capabilities options extraArgs to list accepted switches. The parser accepts 20 switches, including direct kernel boot arguments. A global property must target a virtio device, ramfb or qemu-xhci and use a scalar value. QEMU validates device-specific combinations. Keep media, network and monitor management in the dedicated fields.

### Read-only diagnostics

als diagnose ID [all|boot|cpu|network|io|display] reads worker counters, log evidence and the selected QMP query group. Use als diagnose history RUN for retained vCPU and resource failures. Running indicates process state. Check fault, resourceError, qmpError and query results separately. These reports contain local paths and addresses. Use logs export for a reduced event list before sharing.

### Advanced argument limits on ARM64 GZVM

Pass each argument as a JSON string. Repeat only -global. Use absolute paths for kernel, initrd and dtb. The last two and -append require -kernel. For direct Linux boot set uefiPath to the empty string and supply an ARM64 Image, not an EFI zboot wrapper. Supply a matching DTB only when necessary. The default generated tree follows the current devices. Large padded v17 trees with a final strings block are compacted in a per-worker cache copy.

-numa node creates one RAM backend sized from memMiB. Multiple nodes and user supplied memory objects are not exposed. -usb selects qemu-xhci with usb-kbd and usb-tablet for enabled inputs. It does not pass through physical devices. -watchdog-action adds an SBSA watchdog. Guest driver support and arming are separate. -no-reboot maps the GZVM worker's reset exit to a normal stop. -k is forwarded to QEMU and does not remap Android physical keys in the AGL frontend. -boot menu=on does not supersede per-device bootindex. Use cdromFirst for media priority. -no-user-config is a compatibility option on this build.

### Android worker constraints (product39)

Use -mem-prealloc for early guest RAM allocation. Only -overcommit mem-lock=off is accepted. Locking the Android worker includes the Java runtime and shared mappings. The GZVM backend does not expose KVM CPU power controls. ARM virt lacks NMI injection. Supported watchdog actions are reset, shutdown (requests guest cooperation), poweroff, pause, debug and none.

Use a distinct -global target per property, e.g. virtio-blk-pci.serial=ALS39a for one disk. It applies to every matching device. ALS rejects overrides of its managed media, network, display and queue properties. GZVM forces event_idx off. Remaining globals are QEMU expert options and require the matching device and property. A successfully parsed global alone does not prove that the device exists. A fixed -seed makes device tree entropy repeatable. Avoid fixed seeds outside reproducibility tests.

### Run files

New launches live in private files/logs/<profile>/<run>/. A guest reboot starts a new run.
run.json contains the boot name, version, backend, dimensions, argument vector, start and exit information.
This metadata is private and may contain host paths and guest command lines.
startup.log records process and preflight milestones. qemu.log receives native Android log messages.
storage.log covers media checks and locks, network.log covers TAP setup and egress,
display.log records surface changes and audio.log records backend selection and capture.
crash.log is reserved for uncaught Java exceptions. Empty channels are hidden.
The QEMU terminal remains interactive. It is not a persistent transcript.
Legacy files/runs/<run>.log is read in place. Use the same CLI on both layouts.

    als logs list PROFILE
    als logs save RUN /data/local/als/backups/diagnostics/storage.txt storage.log
    als logs export RUN /data/local/als/backups/diagnostics/summary.txt
    als logs note RUN "after reboot"
    als logs delete RUN1 RUN2

Raw saves contain channel markers and may include sensitive paths. Export uses fixed lifecycle phrases only.

### One-shot diagnostics and retention

    als logs capture PROFILE boot
    als logs capture PROFILE
    als logs capture PROFILE off
    als logs export RUN /data/local/als/backups/diagnostics/RUN-export-123.log startup.log qemu.log
    als logs exports
    als logs remove-export RUN-export-123.log
    als logs before 2026-01-01 PROFILE
    als logs prune

Use a profile with at least one run. Capture applies only to the next launch, including a failed one.
Modes boot, io, network, display and cpu write QEMU trace output. Serial requires an enabled serial console.
Kernel compares host GZVM messages at launch and exit, so messages from other workers can appear.
A killed process may have no final kernel sample. No preset observes EL2 EOI directly.
Trace and serial output stop being saved at about 16 MiB. High-volume tracing changes timing.
The regular policy is 7 days, 20 completed runs per profile and 256 MiB overall, excluding pinned and busy runs.
Automatic pruning is opt-in. The before command uses local midnight and defaults to all profiles if PROFILE is omitted.
Export management targets generated RUN-{filter,save,export}-TIMESTAMP.log files only.

### Media library and UEFI order (schema 8)

    als media add iso /data/local/als/iso/alpine.iso
    als media list iso
    als media add disk /data/local/als/images/data.qcow2
    als media remove disk /data/local/als/images/data.qcow2

The private library stores external absolute paths. Removing an entry preserves both the file and VM paths.
ALS also discovers its own images and iso directories. diskPaths and isoPaths remain the portable configuration.
An optional bootOrder array names enabled devices by their position among nonempty paths, starting at dr0 or cd0.
For example ["cd0","dr1","dr0"] requests ISO first, then disk 2 and disk 1. Omitted devices remain attached
without an explicit firmware priority. An empty array leaves the ordering to firmware. With bootOrder omitted,
cdromFirst and the original first-device defaults apply. A --once patch can override bootOrder without saving it.

### Offline QCOW2 snapshots

    als disk snapshot PATH NAME
    als disk info PATH
    als tasks submit disk extract PATH NAME NEW.qcow2
    als disk drop-snapshot PATH NAME
    als disk graph PATH...

Snapshots contain disk data only. Extraction flattens the selected state into a new disk and leaves the source intact. The UI graph starts from registered paths, attached disks and library files. Unregistered children elsewhere cannot be discovered by reading a parent.

### Deleting a managed image or ISO

Prefer the confirmation dialog in the disk library. The command below permanently deletes the file and any internal snapshots. For an external file, use `als media remove` to remove its library entry and keep the original.

    stat -c '%d:%i:%s:%Z' PATH
    als disk delete PATH DEV:INO:SIZE:CTIME

Inspect the absolute path, ownership and backing chains first. Pass the previously reviewed stat value as one argument. Only non-hidden regular files directly under `/data/local/als/images` or `/data/local/als/iso` qualify. A symlink, extra hard link, changed identity, busy VM, active or queued task, registered path, attached disk or known dependent image blocks deletion.

ALS checks configured paths and scans managed images, ISOs and temporary QCOW2 files. Unregistered external overlays can still depend on the file. Stop external writers before checking and keep them stopped until deletion completes. The stat comparison cannot exclude a simultaneous replacement by another privileged process.

### Schema 9 — per-disk settings

diskOptions is parallel to diskPaths, including empty slots. Missing entries use the existing VirtIO Block defaults. Reorder both arrays together in CLI updates. The editor moves options with the disk. Example for a read-only SCSI disk and a writable VirtIO Block disk

    "diskOptions": [
      {"scsi":true,"readOnly":true,"cache":"none","queues":2,"aio":"threads","discard":"ignore","limitMiB":12},
      {"cache":"writethrough","queues":4,"aio":"io_uring","discard":"unmap","limitMiB":16}
    ]

SCSI needs a virtio_scsi guest driver. Cache supports writeback, writethrough, none and directsync. Direct I/O needs compatible backing storage. Auto AIO uses io_uring for raw, threads for other formats. Auto discard uses unmap for raw and ignore otherwise. Queues 0 selects the previous default. limitMiB is the total read and write rate in MiB/s, 0 disables throttling. The VM-wide iothread switch applies to both controllers.

    als disk create /data/local/als/images/a.qcow2 qcow2 4G cluster_size=16384
    als disk create /data/local/als/images/b.raw raw 1G preallocation=falloc
    als disk create /data/local/als/images/c.vmdk vmdk 2G subformat=monolithicSparse

QCOW2 cluster sizes are 16384, 65536 or 262144 bytes. Raw falloc reserves storage immediately.

The one-shot launch panel can override device priority, serial, extraArgs and foreground/background placement. Temporary overlays remain under /data/local/als/tmp/once-UUID.qcow2 until explicitly kept in images or discarded. Keep their parent disks intact. After shutdown, handle these files in the disk tab before referencing them in other profiles or creating more branches.
