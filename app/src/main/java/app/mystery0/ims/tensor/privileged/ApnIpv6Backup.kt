package app.mystery0.ims.tensor.privileged

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** 按单张 SIM 保存默认上网 APN 的原始协议，不参加系统云备份，避免 subId 复用后误恢复到其他 SIM。 */
internal class ApnIpv6Backup(context: Context, subId: Int) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "apn_ipv6_$subId.json"))

    data class Entry(
        val identity: String,
        val rowId: Long,
        val apn: String,
        val name: String,
        val protocol: String,
        val roamingProtocol: String,
    )

    fun read(): Entry? {
        val text = try {
            file.openRead().bufferedReader().use { it.readText() }
        } catch (_: FileNotFoundException) {
            check(!file.baseFile.exists()) { "Cannot read APN IPv6 backup record" }
            return null
        }
        val json = JSONObject(text)
        check(json.getInt("version") == 1) { "Unsupported APN IPv6 backup record" }
        return Entry(
            identity = json.getString("identity"),
            rowId = json.getLong("rowId"),
            apn = json.getString("apn"),
            name = json.optString("name", ""),
            protocol = json.getString("protocol"),
            roamingProtocol = json.getString("roamingProtocol"),
        )
    }

    fun save(entry: Entry) {
        val bytes = JSONObject()
            .put("version", 1)
            .put("identity", entry.identity)
            .put("rowId", entry.rowId)
            .put("apn", entry.apn)
            .put("name", entry.name)
            .put("protocol", entry.protocol)
            .put("roamingProtocol", entry.roamingProtocol)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (t: Throwable) {
            file.failWrite(stream)
            throw t
        }
        check(read() == entry) { "APN IPv6 backup record verification failed" }
    }

    fun clear() {
        file.delete()
        check(read() == null) { "Cannot remove APN IPv6 backup record" }
    }
}
