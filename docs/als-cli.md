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
