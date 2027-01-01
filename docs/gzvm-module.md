# GZVM module control

Build with ALS_GZVM_KO pointing at the ABI-verified lifecycle .ko and ALS_GZVM_FD pointing at the matching firmware. scripts/build-gzvm.sh validates the pinned SHA-256 and compares both APK assets with the inputs. The kernel module is an external build artifact. A new build must pass the symbol CRC and device checks before its digest and GNU build ID enter the catalog.

Open ALS once after installation. From an Android root shell use the following commands with all guests stopped.

```sh
M=/data/user/0/sui.k.als/no_backup/gzvm/module.sh
sh "$M" status
sh "$M" import /absolute/path/gzvm.ko
sh "$M" imported
sh "$M" system
sh "$M" builtin
sh "$M" auto
```

Import stages the verified bytes without changing the active module. Only the approved PLC110 build is accepted in this release. The last four commands switch immediately and persist the policy. ALS calls apply on GZVM launch. With no policy file it defaults to auto. On the first VM launch after an APK update, auto compares the running GNU build ID with the bundled one. A matching module stays loaded. A different module is replaced when idle, regardless of its previous build ID. If it is in use, ALS keeps it running and checks again at the next launch. The current kernel release and system module digest must match before switching. An unsupported host keeps its working driver. Source is derived from the loaded GNU build ID and recorded loading path when imported and built-in bytes are identical.

A failed load blocks that build ID. Automatic launches use the system driver until a new build arrives or the operator explicitly selects a policy. A failed recovery stops launch. Never force unloading or edit system partitions.
