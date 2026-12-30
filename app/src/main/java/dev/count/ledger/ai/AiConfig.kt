package dev.count.ledger.ai

import java.net.URI
import org.json.JSONObject

data class AiConfig(
    val baseUrl: String = "https://api.deepseek.com",
    val model: String = "deepseek-flash",
    val analysisModel: String = "",
    val categories: Boolean = true,
    val accounts: Boolean = true,
    val notes: Boolean = true,
    val wifiOnly: Boolean = false,
    val dailyLimit: Int = 30,
    val economy: Boolean = false,
    val amounts: Boolean = true,
) {
    fun checked(): AiConfig {
        val base = baseUrl.trim().trimEnd('/').removeSuffix("/chat/completions")
        val uri = runCatching { URI(base) }.getOrNull()
        require(uri != null && uri.scheme == "https" && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.query == null && uri.fragment == null &&
            (uri.port == -1 || uri.port in 1..65535) && uri.normalize() == uri &&
            uri.rawPath.matches(Regex("""[/A-Za-z0-9._~-]*""")) && base.length <= 512
        ) { "请输入有效的 HTTPS 服务地址，不能包含密钥、参数或片段" }
        require(model.isNotBlank() && listOf(model, analysisModel).all { name ->
            name.length <= 160 && name.all { it.code in 33..126 }
        }) { "请检查模型名称" }
        require(dailyLimit in 1..1000) { "每日上限应为 1 到 1000 次" }
        return copy(baseUrl = base)
    }

    internal fun asJson() = JSONObject().put("url", baseUrl).put("model", model)
        .put("analysis", analysisModel).put("categories", categories).put("accounts", accounts)
        .put("notes", notes).put("wifi", wifiOnly).put("limit", dailyLimit).put("economy", economy)
        .apply { if (!amounts) put("amounts", false) }

    companion object {
        fun read(json: JSONObject?): AiConfig {
            if (json == null) return AiConfig()
            return runCatching {
                AiConfig(json.getString("url"), json.getString("model"), json.optString("analysis"),
                    json.getBoolean("categories"), json.getBoolean("accounts"), json.getBoolean("notes"),
                    json.getBoolean("wifi"), json.getInt("limit"), json.getBoolean("economy"),
                    json.optBoolean("amounts", true)).checked()
            }.getOrDefault(AiConfig())
        }
    }
}
