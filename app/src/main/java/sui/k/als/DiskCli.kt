package sui.k.als

import android.system.Os
import android.system.OsConstants
import sui.k.als.qemu.gzvm.gzvmDiskFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipFile

// Runs in the same root app_process as Cli. Long copies never block the manager.
internal class DiskCli(private val rpc: (JSONObject) -> Any, private val progress: ((String, Double?) -> Unit)? = null) {
    private val locks = mutableMapOf<String, java.nio.channels.FileLock>()
    private val tmp = File("/data/local/als/tmp/disk-${java.util.UUID.randomUUID()}")
    private val bundle = File(tmp, "qemu-gzvm")

    private fun command(vararg args: String): String {
        val image = args[0].endsWith("/qemu-img")
        val phase = if (image) args[1] else File(args[0]).name
        progress?.invoke(phase, null)
        val report = image && progress != null && phase in listOf("compare", "convert")
        val actual = args.toMutableList()
        if (report) actual.add(2, "-p")
        val proc = ProcessBuilder(actual).redirectErrorStream(true).apply {
            if (args[0].endsWith("/qemu-img")) environment()["LD_LIBRARY_PATH"] = "$bundle/lib"
        }.start()
        val output = proc.inputStream.bufferedReader().use { reader ->
            if (!report) reader.readText().trim() else buildString {
                var last = -1
                reader.forEachLine { line ->
                    val value = line.substringAfter('(').substringBefore('/').trim().toDoubleOrNull()
                    if (value == null) appendLine(line)
                    else if (value.toInt() != last) {
                        last = value.toInt()
                        progress.invoke(phase, value)
                    }
                }
            }
        }
        check(proc.waitFor() == 0) { output.ifBlank { "Disk operation failed" } }
        return output
    }

    private fun img(vararg args: String) = command("$bundle/qemu-img", *args)
    private fun checksum(file: File) = command("/system/bin/sha256sum", file.path).substringBefore(' ')

    private fun readLock(file: File, shared: Boolean = true) {
        val st = Os.stat(file.path)
        val key = "${st.st_dev}-${st.st_ino}"
        locks.getOrPut(key) {
            val dir = AppPaths.mediaLocksDir()
            dir.mkdirs()
            val channel = RandomAccessFile(File(dir, key), "rw").channel
            checkNotNull(channel.tryLock(0L, Long.MAX_VALUE, shared)) { "Disk in use: $file" }
        }
    }

    private fun chain(file: File): JSONArray {
        readLock(file)
        val info = JSONArray(img("info", "--output=json", "--backing-chain", file.path))
        for (i in 1 until info.length()) readLock(File(info.getJSONObject(i).getString("filename")))
        return info
    }

    // Only direct, unaliased files in the two managed shelves are eligible.
    // The UI supplies the identity it showed before the confirmation dialog.
    private fun deleteMedia(target: File, expected: String): String {
        val home = File("/data/local/als")
        val images = File(home, "images")
        val iso = File(home, "iso")
        require((target.parentFile == images || target.parentFile == iso) && !target.name.startsWith(".") &&
            target.canonicalPath == target.path && target.path == target.absolutePath) { "Not a managed file" }
        fun validate() {
            val st = Os.lstat(target.path)
            require(OsConstants.S_ISREG(st.st_mode) && st.st_nlink == 1L &&
                "${st.st_dev}:${st.st_ino}:${st.st_size}:${st.st_ctime}" == expected) { "File changed or linked" }
        }
        fun guards(): JSONObject {
            val tasks = TaskCli(rpc).execute(arrayOf("tasks", "list")) as JSONArray
            check((0 until tasks.length()).none {
                tasks.getJSONObject(it).getString("state") in setOf("running", "queued")
            }) { "Task active" }
            return rpc(JSONObject().put("op", "media-guards")) as JSONObject
        }
        validate()
        readLock(target, false)
        val refs = guards()
        fun files(key: String) = refs.getJSONArray(key).let { list ->
            (0 until list.length()).map { File(list.getString(it)).canonicalFile }
        }
        check(target !in files("paths")) { "File referenced by a VM or library" }
        val candidates = files("disks").toMutableSet()
        for (dir in listOf(images, iso, File(home, "tmp"))) {
            if (!dir.exists()) continue
            dir.walkTopDown().onEnter { !OsConstants.S_ISLNK(Os.lstat(it.path).st_mode) }
                .onFail { _, ex -> throw ex }.forEach {
                    if (it.isFile && (dir != File(home, "tmp") || it.extension.lowercase() == "qcow2"))
                        candidates += it.canonicalFile
                }
        }
        for (file in candidates) {
            if (file == target) continue
            val list = chain(file)
            for (i in 1 until list.length()) {
                check(File(list.getJSONObject(i).getString("filename")).canonicalFile != target) {
                    "Backing file for ${file.name}"
                }
            }
        }
        check(guards().toString() == refs.toString()) { "Media references changed" }
        validate()
        check(target.delete()) { "Cannot delete $target" }
        return "deleted"
    }

    private fun output(target: File, format: String, write: (File) -> Unit): String {
        require(target.path.gzvmDiskFormat() == format) {
            "Destination name does not match $format format: $target"
        }
        check(!target.exists()) { "Destination exists: $target" }
        val temp = File(target.parentFile, ".als-${java.util.UUID.randomUUID()}")
        try {
            write(temp)
            Os.link(temp.path, target.path)
        } finally {
            temp.delete()
        }
        return target.path
    }

    private fun convert(source: File, dest: File, format: String) {
        img("convert", "-O", format, source.path, dest.path)
        img("compare", source.path, dest.path)
    }

    private fun dependencies(cfg: JSONObject): Map<String,String> = buildMap {
        for (key in listOf("uefiPath","efiVirtioRomPath")) {
            cfg.optString(key).takeIf { it.isNotBlank() }?.let { put(key,it) }
        }
        val args = cfg.getJSONArray("extraArgs")
        for (i in 0 until args.length()) {
            val key = args.getString(i)
            if (key in listOf("-kernel","-initrd","-dtb")) put(key,args.getString(i+1))
        }
    }

    private fun backup(id: String, dir: File): String {
        fun query(op: String) = rpc(JSONObject().put("op", op).put("id", id)) as JSONObject
        check(query("status").getString("state") in listOf("Stopped", "Idle", "Failed")) { "VM active" }
        val cfg = query("export")
        val media = JSONArray()
        check(dir.mkdir()) { "Cannot create new backup: $dir" }
        try {
            for (key in listOf("diskPaths", "isoPaths")) {
                val paths = cfg.getJSONArray(key)
                for (i in 0 until paths.length()) {
                    val path = paths.getString(i)
                    if (path.isBlank()) continue
                    val source = File(path)
                    val disk = key == "diskPaths"
                    val destination = File(dir, if (disk) "disk$i.qcow2" else "cd$i.iso")
                    val record = JSONObject().put("key", key).put("index", i)
                    if (disk) {
                        record.put("chain", chain(source))
                        convert(source, destination, "qcow2")
                    } else {
                        readLock(source)
                        source.copyTo(destination)
                    }
                    media.put(record.put("sha256", checksum(destination)))
                }
            }
            val files = JSONObject()
            for ((key,path) in dependencies(cfg)) {
                val source = File(path)
                readLock(source)
                val copy = source.copyTo(File(dir,"asset-$key"))
                files.put(key,checksum(copy))
            }
            val manifest = JSONObject().put("version", 2).put("assets",files).put("config", cfg).put("media", media)
                .put("firmware", cfg.getString("uefiPath")).put("rom", cfg.getString("efiVirtioRomPath"))
            File(dir, "manifest.json").writeText(manifest.toString(2))
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
        return dir.path
    }

    private fun restore(source: File, dir: File): String {
        val manifest = JSONObject(File(source, "manifest.json").readText())
        require(manifest.getInt("version") in 1..2)
        val cfg = manifest.getJSONObject("config")
        val media = manifest.getJSONArray("media")
        val restored = mutableSetOf<String>()
        check(dir.mkdir()) { "Cannot create new restore directory: $dir" }
        try {
            for (i in 0 until media.length()) {
                val record = media.getJSONObject(i)
                val key = record.getString("key")
                val index = record.getInt("index")
                require(key == "diskPaths" || key == "isoPaths")
                require(index in 0 until cfg.getJSONArray(key).length())
                val name = if (key == "diskPaths") "disk$index.qcow2" else "cd$index.iso"
                val dest = File(dir, name)
                File(source, name).copyTo(dest)
                check(checksum(dest) == record.getString("sha256")) { "Checksum mismatch: $name" }
                if (key == "diskPaths") {
                    val info = chain(dest)
                    check(info.length() == 1 && info.getJSONObject(0).getString("format") == "qcow2")
                }
                cfg.getJSONArray(key).put(index, dest.path)
                restored.add(dest.path)
            }
            for (key in listOf("diskPaths", "isoPaths")) {
                val paths = cfg.getJSONArray(key)
                for (i in 0 until paths.length()) {
                    val path = paths.getString(i)
                    require(path.isBlank() || path in restored) { "Incomplete backup" }
                }
            }
            if (manifest.getInt("version") == 2) {
                val args = cfg.getJSONArray("extraArgs")
                for (key in dependencies(cfg).keys) {
                    val name = "asset-$key"
                    val target = if (key == "efiVirtioRomPath") "efi-virtio.rom" else name
                    val dest = File(source,name).copyTo(File(dir,target))
                    check(checksum(dest) == manifest.getJSONObject("assets").getString(key)) { "Checksum mismatch: $name" }
                    if (key.startsWith("-")) {
                        val i = (0 until args.length()).first { args.getString(it) == key }
                        args.put(i+1,dest.path)
                    } else cfg.put(key,dest.path)
                }
            }
            cfg.put("name", cfg.getString("name") + " (restored)")
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        }
        return rpc(JSONObject().put("op", "create").put("config", cfg.toString())).toString()
    }

    fun execute(args: Array<String>): String {
        fun path(i: Int) = File(args[i]).absoluteFile
        val formats = setOf("raw", "qcow", "qcow2", "qed", "parallels", "vdi", "vhdx", "vmdk", "vpc")
        fun format(i: Int) = args[i].also { require(it in formats) { "Unsupported format" } }
        check(tmp.mkdirs())
        try {
            ZipFile(System.getenv("CLASSPATH")).use { apk ->
                val archive = File(tmp, "tools.tar")
                apk.getInputStream(apk.getEntry("assets/disk-tools.tgz")).use { input ->
                    java.util.zip.GZIPInputStream(input).use { gzip -> archive.outputStream().use { gzip.copyTo(it) } }
                }
                command("/system/bin/tar", "xf", archive.path, "-C", tmp.path)
            }
            File(bundle, "qemu-img").setExecutable(true)
            return when (args[0]) {
                "backup" -> backup(args[1], path(2))
                "restore" -> restore(path(1), path(2))
                else -> when (args[1]) {
                    "delete" -> deleteMedia(path(2), args[3])
                    "system" -> {
                        val source=path(2)
                        val head=chain(source).getJSONObject(0)
                        require(head.getString("format")=="qcow2")
                        val boot=File(tmp,"boot.raw")
                        probeBoot { sector, length ->
                            // qemu-img dd interprets count as the end block before skip.
                            img("dd", "-f", "qcow2", "-O", "raw", "bs=512", "skip=$sector",
                                "count=${sector + length}", "if="+source.path, "of="+boot.path)
                            boot.readBytes()
                        }.ifEmpty { "unknown" }
                    }
                    "graph" -> {
                        val nodes = JSONObject()
                        val errors = JSONObject()
                        fun node(file: File): JSONObject {
                            val stat = Os.stat(file.path)
                            val key = "${stat.st_dev}-${stat.st_ino}"
                            return nodes.optJSONObject(key) ?: JSONObject().put("path", file.canonicalPath)
                                .put("children", JSONArray()).also { nodes.put(key, it) }
                        }
                        for (arg in args.drop(2)) {
                            val root = File(arg).absoluteFile
                            require(root.exists()) { "Missing: $root" }
                            val files = if (root.isDirectory) root.walkTopDown().onEnter {
                                !OsConstants.S_ISLNK(Os.lstat(it.path).st_mode)
                            }.filter { it.isFile && it.extension.lowercase() in formats + listOf("img", "vhd") }
                            else sequenceOf(root)
                            for (file in files) try {
                                val list = chain(file)
                                var child: JSONObject? = null
                                for (i in 0 until list.length()) {
                                    val entry = list.getJSONObject(i)
                                    val current = node(File(entry.getString("filename"))).put("format", entry.getString("format"))
                                    child?.let {
                                        val children = current.getJSONArray("children")
                                        val path = it.getString("path")
                                        if ((0 until children.length()).none { n -> children.getString(n) == path }) children.put(path)
                                        it.put("parent", current.getString("path"))
                                    }
                                    child = current
                                }
                            } catch (e: Exception) {
                                errors.put(file.path, e.message ?: "Unavailable")
                            }
                        }
                        JSONObject().put("nodes", nodes).put("errors", errors).toString()
                    }
                    "snapshot", "drop-snapshot", "extract" -> {
                        val file = path(2)
                        val name = args[3]
                        require(name.matches(Regex("[\\p{L}0-9._-]{1,64}"))) { "Snapshot name may only contain letters, digits, '.', '-' or '_'" }
                        readLock(file, false)
                        val head = chain(file).getJSONObject(0)
                        require(head.getString("format") == "qcow2")
                        val snapshots = head.optJSONArray("snapshots") ?: JSONArray()
                        val exists = (0 until snapshots.length()).any { snapshots.getJSONObject(it).optString("name") == name }
                        if (args[1] == "snapshot") {
                            require(!exists) { "Snapshot already exists" }
                            img("snapshot", "-c", name, file.path)
                        } else {
                            require(exists) { "Snapshot not found" }
                            if (args[1] == "extract") output(path(4), "qcow2") {
                                img("convert", "-l", "snapshot.name=$name", "-O", "qcow2", file.path, it.path)
                            } else img("snapshot", "-d", name, file.path)
                        }
                    }
                    "info" -> chain(path(2)).toString()
                    "check", "map" -> {
                        chain(path(2))
                        img(args[1], "--output=json", path(2).path)
                    }
                    "create" -> output(path(2), format(3)) {
                        require(args[4].matches(Regex("[1-9][0-9]*[KMGT]?")))
                        val option=args.getOrNull(5)
                        if(option==null)img("create","-f",format(3),it.path,args[4])
                        else {
                            require(when(format(3)){
                                "qcow2" -> option in listOf("cluster_size=16384","cluster_size=65536","cluster_size=262144")
                                "raw" -> option=="preallocation=falloc"
                                "vmdk" -> option=="subformat=monolithicSparse"
                                else -> false
                            })
                            img("create","-f",format(3),"-o",option,it.path,args[4])
                        }
                    }
                    "grow" -> {
                        val source = path(2)
                        val size = args[4].toLong()
                        require(size > chain(source).getJSONObject(0).getLong("virtual-size") && size % 512L == 0L) {
                            "New byte size must be larger and sector aligned"
                        }
                        output(path(3), "qcow2") { dest ->
                            convert(source, dest, "qcow2")
                            img("resize", "-f", "qcow2", dest.path, size.toString())
                            val info = JSONObject(img("info", "--output=json", dest.path))
                            check(info.getLong("virtual-size") == size)
                            img("compare", source.path, dest.path)
                        }
                    }
                    "keep-once","discard-once" -> {
                        val src = path(2)
                        require(src.canonicalPath == src.path && src.path.matches(Regex("/data/local/als/tmp/once-[a-f0-9-]{36}[.]qcow2")))
                        readLock(src,false)
                        require(chain(src).length() > 1)
                        val dest = File("/data/local/als/images",src.name)
                        if (args[1] == "keep-once") Os.link(src.path,dest.path)
                        check(src.delete()) { "Cannot remove $src" }
                        if (args[1] == "keep-once") dest.path else "discarded"
                    }
                    "branch" -> output(path(3), "qcow2") {
                        val fmt = chain(path(2)).getJSONObject(0).getString("format")
                        img("create", "-f", "qcow2", "-F", fmt, "-b", path(2).canonicalPath, it.path)
                    }
                    "clone", "convert", "flatten" -> {
                        val info = chain(path(2))
                        val fmt = when (args[1]) {
                            "clone" -> info.getJSONObject(0).getString("format")
                            "convert" -> format(4)
                            else -> "qcow2"
                        }
                        require(fmt in formats)
                        output(path(3), fmt) { convert(path(2), it, fmt) }
                    }
                    "merge" -> error("In-place merge disabled. Use disk flatten SOURCE NEW.qcow2")
                    else -> error("Unknown disk operation")
                }
            }
        } finally {
            locks.values.forEach { it.channel().close() }
            tmp.deleteRecursively()
        }
    }
}
