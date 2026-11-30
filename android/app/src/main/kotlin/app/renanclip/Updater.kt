package app.renanclip

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.json.JSONObject

/**
 * Atualização do APK pelo GitHub Releases (repositório público).
 * O Android confere a assinatura do APK (só instala por cima se for a mesma chave);
 * aqui conferimos o SHA256 do release para não instalar download corrompido.
 */
object Updater {
    private const val API = "https://api.github.com/repos/renanrmsantos14/RenanClip/releases/latest"
    private const val APK = "renanclip-android.apk"
    private const val EVERY_MS = 2 * 60_000L
    private const val MAX_BYTES = 150L * 1024 * 1024

    data class Release(val version: String, val apkUrl: String, val sumsUrl: String)

    @Volatile private var lastCheck = 0L
    @Volatile var found: Release? = null
        private set

    /** "v0.0.8" é mais novo que "0.0.7"? Compara os três números; texto inválido nunca é mais novo. */
    fun newer(current: String, tag: String): Boolean {
        fun parts(s: String) = s.trim().removePrefix("v").split('.').takeIf { it.size == 3 }?.map { it.toIntOrNull() ?: return null }
        val a = parts(current) ?: return false
        val b = parts(tag) ?: return false
        for (i in 0..2) if (a[i] != b[i]) return b[i] > a[i]
        return false
    }

    /** Hash do arquivo `name` num SHA256SUMS (`<hash>  <nome>` ou `<hash> *<nome>`). */
    fun sumFor(sums: String, name: String): String? = sums.lineSequence()
        .map { it.trim().split(Regex("\\s+"), limit = 2) }
        .firstOrNull { it.size == 2 && it[1].removePrefix("*") == name }
        ?.get(0)?.lowercase()?.takeIf { it.length == 64 }

    /** Consulta o último release, no máximo a cada 2 min (ou sempre, com force). Responde na main. */
    fun check(ctx: Context, force: Boolean = false, cb: (Release?) -> Unit) {
        val now = System.currentTimeMillis()
        if (!force && now - lastCheck < EVERY_MS) { cb(found); return }
        lastCheck = now
        val current = BuildConfig.VERSION_NAME
        Thread {
            val r = runCatching {
                val j = JSONObject(get(API).toString(Charsets.UTF_8))
                val tag = j.getString("tag_name")
                if (!newer(current, tag)) return@runCatching null
                val assets = j.getJSONArray("assets")
                var apk = ""; var sums = ""
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    when (a.getString("name")) {
                        APK -> apk = a.getString("browser_download_url")
                        "SHA256SUMS" -> sums = a.getString("browser_download_url")
                    }
                }
                if (apk.isEmpty() || sums.isEmpty()) null else Release(tag.removePrefix("v"), apk, sums)
            }.getOrElse { found } // sem rede: mantém o que já sabia
            found = r
            Rc.main.post { cb(r) }
        }.start()
    }

    /** Baixa o APK, confere o SHA256 e devolve o URI para o instalador (ou o erro), na main. */
    fun download(ctx: Context, r: Release, progress: (Int) -> Unit, done: (Uri?, String?) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val res = runCatching {
                val expected = sumFor(get(r.sumsUrl).toString(Charsets.UTF_8), APK) ?: error("release sem SHA256 do APK")
                val dir = File(File(app.cacheDir, "clip"), "update").apply { deleteRecursively(); mkdirs() }
                val f = File(dir, APK)
                val md = MessageDigest.getInstance("SHA-256")
                open(r.apkUrl).run {
                    val total = contentLengthLong
                    if (total > MAX_BYTES) error("APK grande demais")
                    inputStream.use { inp -> f.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024); var n: Int; var got = 0L; var last = -1
                        while (inp.read(buf).also { n = it } >= 0) {
                            out.write(buf, 0, n); md.update(buf, 0, n); got += n
                            if (got > MAX_BYTES) error("APK grande demais")
                            val pct = if (total > 0) (got * 100 / total).toInt() else -1
                            if (pct != last) { last = pct; Rc.main.post { progress(pct) } }
                        }
                    } }
                    disconnect()
                }
                val hex = md.digest().joinToString("") { "%02x".format(it) }
                if (hex != expected) { f.delete(); error("download corrompido, tente de novo") }
                Uri.Builder().scheme("content").authority("${app.packageName}.files").appendPath("update").appendPath(APK).build()
            }
            Rc.main.post { done(res.getOrNull(), res.exceptionOrNull()?.let { it.message ?: "sem conexão" }) }
        }.start()
    }

    /** Android 8+: o usuário precisa liberar "instalar apps desta fonte" uma vez. */
    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun askInstallPermission(a: Activity) {
        a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
    }

    fun install(a: Activity, apk: Uri) {
        a.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apk, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000; readTimeout = 20_000
        setRequestProperty("User-Agent", "RenanClip-Android")
        setRequestProperty("Accept", if (url == API) "application/vnd.github+json" else "*/*")
        if (responseCode !in 200..299) error("GitHub respondeu $responseCode")
    }

    private fun get(url: String): ByteArray = open(url).run { try { inputStream.use { it.readBytes() } } finally { disconnect() } }
}
