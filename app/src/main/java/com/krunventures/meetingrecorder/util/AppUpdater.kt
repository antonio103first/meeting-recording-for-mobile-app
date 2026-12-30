package com.krunventures.meetingrecorder.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.google.gson.JsonParser
import com.krunventures.meetingrecorder.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 자동 업데이트 — Drive 의 고정 파일(latest_mobile*.json)로 새 버전을 확인하고 APK 를 내려받아 설치한다.
 * 채널은 빌드에 박힌다: 본인용(본당 포함)과 직원용(-Pstaff)이 서로 다르다.
 * 실패는 삼키지 않고 예외로 올린다.
 */
object AppUpdater {
    data class Info(
        val versionCode: Int, val versionName: String, val apkId: String,
        val sha256: String, val size: Long, val notes: String
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun request(fileId: String) = Request.Builder()
        // confirm=t : 큰 파일의 '바이러스 검사 불가' 확인 페이지를 건너뜀
        .url("https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t")
        .header("Cache-Control", "no-cache")
        .build()

    /** 새 버전 정보. 최신이면 null. */
    suspend fun check(): Info? = withContext(Dispatchers.IO) {
        val id = BuildConfig.UPDATE_CHANNEL_ID
        if (id.isBlank()) throw IllegalStateException("업데이트 채널이 설정되지 않은 빌드입니다.")
        val body = client.newCall(request(id)).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("업데이트 정보를 받지 못했습니다 (HTTP ${r.code}).")
            r.body?.string().orEmpty()
        }
        val json = JsonParser.parseString(body.trimStart('\uFEFF')).asJsonObject
        if (!json.has("versionCode")) return@withContext null   // 아직 배포한 버전이 없음
        val info = Info(
            json["versionCode"].asInt, json["versionName"].asString, json["apk_id"].asString,
            json["sha256"].asString, json["size"].asLong, json["notes"]?.asString.orEmpty()
        )
        info.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
    }

    /** APK 를 내려받아 sha256 을 확인한다. */
    suspend fun download(context: Context, info: Info, progress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
            val file = File(dir, "Roundtable_${info.versionName}.apk")
            val digest = MessageDigest.getInstance("SHA-256")
            client.newCall(request(info.apkId)).execute().use { r ->
                if (!r.isSuccessful) throw IllegalStateException("다운로드 실패 (HTTP ${r.code})")
                val input = r.body?.byteStream() ?: throw IllegalStateException("빈 응답")
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (info.size > 0) progress((done.toFloat() / info.size).coerceAtMost(1f))
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (!hash.equals(info.sha256, ignoreCase = true)) {
                file.delete()
                throw IllegalStateException("파일 검증 실패(sha256 불일치). 다시 시도해 주세요.")
            }
            file
        }

    /**
     * 시스템 설치 화면을 연다.
     * @return false 면 '이 앱의 설치 허용' 설정 화면을 연 것 — 허용한 뒤 다시 눌러야 한다.
     */
    fun install(context: Context, apk: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }
}
