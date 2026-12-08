package dev.count.ledger.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Tasks
import top.yukonga.miuix.kmp.symbol.toImageVector

internal data class BadgeIconPath(
    val data: String,
    val evenOdd: Boolean = false,
    val strokeWidth: Float? = null,
)

internal data class BadgeIconSpec(
    val key: String,
    val label: String,
    val group: String,
    val keywords: String,
    val viewport: Float,
    val tx: Float,
    val ty: Float,
    val lightArgb: Int?,
    val darkArgb: Int?,
    val paths: List<BadgeIconPath>,
)

internal object BadgeIcons {
    private const val PACK_RESOURCE = "/icons/count_icon_pack.tsv"

    private val groupPriority: List<String> = listOf(
        "推荐",
        "银行与支付",
        "餐饮",
        "购物",
        "娱乐",
        "学习",
        "运动",
        "出行",
        "居家",
        "人情",
        "医疗",
        "金融",
        "工具",
        "通信",
        "自然",
        "生活",
        "符号",
        "全部",
    )

    val legacyAliases: Map<String, String> = linkedMapOf(
        "cash" to "ph:money",
        "bank" to "ph:bank",
        "wallet" to "ph:wallet",
        "platform" to "ph:storefront",
        "food" to "ph:fork-knife",
        "shopping" to "ph:shopping-bag",
        "digital" to "ph:laptop",
        "clothes" to "ph:t-shirt",
        "pet" to "ph:paw-print",
        "entertainment" to "ph:game-controller",
        "media" to "ph:film-slate",
        "study" to "ph:graduation-cap",
        "book" to "ph:books",
        "print" to "ph:printer",
        "software" to "ph:code",
        "sports" to "ph:barbell",
        "cycling" to "ph:bicycle",
        "travel" to "ph:train",
        "trip" to "ph:airplane-tilt",
        "home" to "ph:house-line",
        "service" to "ph:wrench",
        "telecom" to "ph:wifi-high",
        "delivery" to "ph:package",
        "social" to "ph:users-three",
        "gift" to "ph:gift",
        "charity" to "ph:hand-heart",
        "medical" to "ph:stethoscope",
        "investment" to "ph:chart-line-up",
        "salary" to "ph:briefcase",
        "cashback" to "ph:seal-percent",
        "other" to "ph:dots-three-circle",
        "__transfer__" to "ph:arrows-left-right",
        "__adjustment__" to "ph:sliders-horizontal",
        "__receipt__" to "ph:arrow-u-down-left",
    )

    private val legacyDisplayLabels: Map<String, String> = mapOf(
        "cash" to "现金",
        "bank" to "银行卡",
        "wallet" to "钱包",
        "platform" to "平台",
        "other" to "其他",
        "food" to "餐饮",
        "shopping" to "购物",
        "digital" to "数码家电",
        "clothes" to "服饰鞋包",
        "pet" to "宠物",
        "entertainment" to "娱乐",
        "media" to "影音会员",
        "study" to "学习科研",
        "book" to "书籍资料",
        "print" to "打印耗材",
        "software" to "软件工具",
        "sports" to "运动健身",
        "cycling" to "骑行户外",
        "travel" to "出行",
        "trip" to "长途差旅",
        "home" to "居家生活",
        "service" to "生活服务",
        "telecom" to "话费网络",
        "delivery" to "快递寄送",
        "social" to "人情往来",
        "gift" to "礼金礼物",
        "charity" to "公益关爱",
        "medical" to "医疗健康",
        "investment" to "投资理财",
        "salary" to "工资",
        "cashback" to "返现优惠",
        "__transfer__" to "转账",
        "__adjustment__" to "余额调整",
        "__receipt__" to "返还到账",
    )

    private val genericAccountKeys: List<String> = listOf("cash", "bank", "wallet", "platform", "other")

    private val curatedCategoryKeys: List<String> = listOf(
        "ph:fork-knife", "ph:bowl-food", "ph:coffee", "ph:cookie", "ph:wine", "ph:basket", "ph:bread",
        "ph:shopping-bag", "ph:shopping-cart", "ph:laptop", "ph:t-shirt", "ph:sparkle", "ph:couch", "ph:paw-print",
        "ph:game-controller", "ph:joystick", "ph:puzzle-piece", "ph:film-slate", "ph:confetti",
        "ph:graduation-cap", "ph:printer", "ph:books", "ph:chalkboard-teacher", "ph:code",
        "ph:barbell", "ph:person-simple-run", "ph:bicycle", "ph:basketball",
        "ph:compass", "ph:train", "ph:taxi", "ph:airplane-tilt", "ph:car",
        "ph:house-line", "ph:lightning", "ph:wrench", "ph:wifi-high", "ph:package",
        "ph:users-three", "ph:envelope-open", "ph:envelope-simple-open", "ph:gift", "ph:heart", "ph:hand-heart",
        "ph:first-aid-kit", "ph:stethoscope", "ph:pill", "ph:tooth",
        "ph:chart-line-up", "ph:trend-up", "ph:briefcase", "ph:money", "ph:hand-coins",
        "ph:house-simple", "ph:piggy-bank", "ph:coins", "ph:seal-percent", "ph:tag",
        "ph:percent", "ph:identification-card", "ph:dots-three-circle",
    )

    private data class LoadedPack(
        val allEntries: List<BadgeIconSpec>,
        val byKey: Map<String, BadgeIconSpec>,
        val genericAccountSpecs: List<BadgeIconSpec>,
        val recommendedSpecs: List<BadgeIconSpec>,
        val curatedEntries: List<BadgeIconSpec>,
        val groups: List<String>,
    )

    private val pack: LoadedPack by lazy { loadPack() }
    private val vectorCache = ConcurrentHashMap<String, ImageVector>()

    val allEntries: List<BadgeIconSpec>
        get() = pack.allEntries

    val entries: List<BadgeIconSpec>
        get() = pack.curatedEntries

    val choices: List<Pair<String, String>>
        get() = pack.curatedEntries.map { it.key to it.label }

    val groups: List<String>
        get() = pack.groups

    fun canonicalKey(key: String?): String {
        val raw = key?.trim().orEmpty()
        if (raw.isEmpty()) return "ph:dots-three-circle"
        return legacyAliases[raw] ?: raw
    }

    fun isIconSelected(specKey: String, selectedValue: String, displayedKeys: Set<String>): Boolean {
        val raw = selectedValue.trim()
        if (raw.isEmpty()) return specKey == "ph:dots-three-circle"
        if (raw in displayedKeys) return specKey == raw
        val targetCanonical = canonicalKey(raw)
        if (canonicalKey(specKey) != targetCanonical) return false
        return specKey == targetCanonical || displayedKeys.none { it == targetCanonical }
    }

    fun labelFor(key: String?): String {
        val raw = key?.trim().orEmpty()
        if (raw.isEmpty()) return "其他默认"
        pack.byKey[raw]?.let { return it.label }
        legacyDisplayLabels[raw]?.let { return it }
        val resolved = canonicalKey(raw)
        return pack.byKey[resolved]?.label ?: raw
    }

    fun brandColorArgb(key: String?, darkTheme: Boolean): Int? {
        val spec = findSpec(key) ?: return null
        return if (darkTheme) spec.darkArgb else spec.lightArgb
    }

    fun resolve(key: String?): ImageVector {
        val spec = findSpec(key) ?: pack.byKey["ph:dots-three-circle"]
            ?: return MiuixIcons.Symbol.Tasks.toImageVector()
        return vectorCache.computeIfAbsent(spec.key) { buildVector(spec) }
    }

    fun filterIcons(query: String, group: String): List<BadgeIconSpec> {
        val q = query.trim()
        if (q.isNotEmpty()) {
            return pack.allEntries.filter { spec ->
                spec.label.contains(q, ignoreCase = true) ||
                    spec.keywords.contains(q, ignoreCase = true) ||
                    spec.key.contains(q, ignoreCase = true)
            }
        }
        return when (group) {
            "推荐" -> pack.recommendedSpecs
            "银行与支付" -> (pack.genericAccountSpecs + pack.allEntries.filter { it.group == "银行与支付" })
                .distinctBy { it.key }
            "全部" -> pack.allEntries
            else -> pack.allEntries.filter { it.group == group }
        }
    }

    private fun findSpec(key: String?): BadgeIconSpec? {
        val raw = key?.trim().orEmpty()
        if (raw.isEmpty()) return pack.byKey["ph:dots-three-circle"]
        pack.byKey[raw]?.let { return it }
        val canonical = legacyAliases[raw]
        return if (canonical != null) pack.byKey[canonical] else null
    }

    private fun buildVector(spec: BadgeIconSpec): ImageVector {
        val builder = ImageVector.Builder(
            name = spec.key,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = spec.viewport,
            viewportHeight = spec.viewport,
        )
        val addPaths: androidx.compose.ui.graphics.vector.ImageVector.Builder.() -> Unit = {
            spec.paths.forEach { pathSpec ->
                val nodes = PathParser().parsePathString(pathSpec.data).toNodes()
                if (pathSpec.strokeWidth != null) {
                    builder.addPath(
                        pathData = nodes,
                        fill = null,
                        stroke = SolidColor(Color.Black),
                        strokeAlpha = 1f,
                        strokeLineWidth = pathSpec.strokeWidth,
                        strokeLineCap = StrokeCap.Round,
                        strokeLineJoin = StrokeJoin.Round,
                    )
                } else {
                    builder.addPath(
                        pathData = nodes,
                        pathFillType = if (pathSpec.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
                        fill = SolidColor(Color.Black),
                        fillAlpha = 1f,
                    )
                }
            }
        }
        if (spec.tx != 0f || spec.ty != 0f) {
            builder.group(translationX = spec.tx, translationY = spec.ty) {
                addPaths()
            }
        } else {
            builder.addPaths()
        }
        return builder.build()
    }

    private fun loadPack(): LoadedPack {
        val stream = BadgeIcons::class.java.getResourceAsStream(PACK_RESOURCE)
            ?: error("Missing bundled icon resource: $PACK_RESOURCE")
        val loaded = ArrayList<BadgeIconSpec>(1600)
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).useLines { lines ->
            lines.forEach { rawLine ->
                if (rawLine.isBlank() || rawLine.startsWith("#")) return@forEach
                val cols = rawLine.split('\t')
                require(cols.size == 10) { "Malformed icon row (${cols.size} cols): ${cols.firstOrNull()}" }
                val key = cols[0]
                val label = cols[1]
                val group = cols[2]
                val keywords = cols[3]
                val viewport = cols[4].toFloat()
                val tx = cols[5].toFloat()
                val ty = cols[6].toFloat()
                val lightArgb = parseArgbOrNull(cols[7])
                val darkArgb = parseArgbOrNull(cols[8])
                val paths = cols[9].split('|').mapNotNull { token ->
                    if (token.isBlank()) return@mapNotNull null
                    when {
                        token.startsWith("E:") -> BadgeIconPath(token.substring(2), evenOdd = true)
                        token.startsWith("S:") -> {
                            val rest = token.substring(2)
                            val colonIdx = rest.indexOf(':')
                            require(colonIdx > 0) { "Malformed stroke path token in $key" }
                            val strokeWidth = rest.substring(0, colonIdx).toFloat()
                            BadgeIconPath(rest.substring(colonIdx + 1), strokeWidth = strokeWidth)
                        }
                        else -> BadgeIconPath(token, evenOdd = false)
                    }
                }
                loaded.add(BadgeIconSpec(key, label, group, keywords, viewport, tx, ty, lightArgb, darkArgb, paths))
            }
        }
        val byKey = loaded.associateBy { it.key }
        val genericSpecs = genericAccountKeys.mapNotNull { aliasKey ->
            val targetKey = legacyAliases.getValue(aliasKey)
            val base = byKey[targetKey] ?: return@mapNotNull null
            base.copy(
                key = aliasKey,
                label = legacyDisplayLabels[aliasKey] ?: base.label,
                keywords = listOfNotNull(aliasKey, legacyDisplayLabels[aliasKey], base.keywords).joinToString(" "),
            )
        }
        val brandSpecs = loaded.filter { it.key.startsWith("brand:") }
        val catSpecs = curatedCategoryKeys.mapNotNull { byKey[it] }
        val recommended = (catSpecs + genericSpecs + brandSpecs.take(12)).distinctBy { canonicalKey(it.key) }
        val curated = (genericSpecs + brandSpecs + catSpecs).distinctBy { it.key }
        val populatedGroups = loaded.mapTo(HashSet()) { it.group }
        val orderedGroups = groupPriority.filter { grp ->
            grp == "推荐" || grp == "全部" || grp in populatedGroups
        }
        return LoadedPack(
            allEntries = loaded,
            byKey = byKey,
            genericAccountSpecs = genericSpecs,
            recommendedSpecs = recommended,
            curatedEntries = curated,
            groups = orderedGroups,
        )
    }

    private fun parseArgbOrNull(hex: String): Int? {
        val clean = hex.trim().removePrefix("#")
        if (clean.isEmpty()) return null
        val full = if (clean.length == 6) "FF$clean" else clean
        return full.toLong(16).toInt()
    }
}
