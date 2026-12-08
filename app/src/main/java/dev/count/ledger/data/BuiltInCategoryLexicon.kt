package dev.count.ledger.data

import dev.count.ledger.automation.AutomationDraftPayload
import dev.count.ledger.automation.AutomationPlatform

/**
 * Read-only built-in keyword fallback lexicon (Layer 2 of the classification funnel).
 *
 * Priority order:
 * 1. User personal rules ([MemoryRuleMatcher.matchRule], MANUAL > AUTO)
 * 2. [BuiltInCategoryLexicon.match] (read-only, aligns dynamically by unarchived category name aliases)
 * 3. Reserved for future optional AI classification
 */
object BuiltInCategoryLexicon {
    private data class LexiconBucket(
        val direction: String,
        val keywords: List<String>,
        val childAliases: List<String>,
        val parentAliases: List<String>,
    )

    private val buckets: List<LexiconBucket> = listOf(
        // 1. 咖啡 / 茶饮 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "瑞幸咖啡", "瑞幸", "luckin",
                "星巴克", "starbucks",
                "库迪咖啡", "库迪",
                "霸王茶姬", "喜茶", "奈雪的茶", "奈雪", "蜜雪冰城", "茶百道", "古茗", "一点点", "沪上阿姨", "书亦烧仙草",
                "manner", "costa", "tims",
                "咖啡", "奶茶", "果茶", "饮品",
            ),
            childAliases = listOf("咖啡", "奶茶", "饮品", "饮料", "下午茶", "三餐", "正餐"),
            parentAliases = listOf("餐饮", "餐饮美食", "饮食", "美食"),
        ),
        // 2. 餐饮正餐 / 快餐 / 外卖 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "麦当劳", "肯德基", "汉堡王", "必胜客", "德克士", "塔斯汀", "华莱士",
                "海底捞", "西贝", "太二", "外婆家", "绿茶餐厅", "小菜园", "老乡鸡", "乡村基", "大米先生",
                "杨国福", "张亮麻辣烫", "麻辣烫", "黄焖鸡", "兰州拉面", "沙县小吃", "沙县",
                "绝味鸭脖", "周黑鸭", "紫燕百味鸡", "正新鸡排",
                "美团外卖", "饿了么", "外卖", "食堂",
                "汉堡", "快餐", "饭店", "餐馆", "餐厅", "面馆", "拉面", "牛肉面",
                "米线", "螺蛳粉", "酸辣粉", "烧烤", "火锅", "烤肉", "串串", "饺子", "水饺", "包子",
                "煎饼", "早餐", "午餐", "晚餐", "夜宵", "小吃", "面包", "烘焙", "蛋糕",
            ),
            childAliases = listOf("三餐", "正餐", "外卖", "快餐", "早餐", "午餐", "晚餐", "夜宵", "小吃", "零食"),
            parentAliases = listOf("餐饮", "餐饮美食", "饮食", "美食"),
        ),
        // 3. 水果 / 生鲜 / 买菜 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "百果园", "鲜丰水果", "叮咚买菜", "美团买菜", "小象超市", "朴朴超市", "菜市场",
                "水果", "生鲜", "买菜",
            ),
            childAliases = listOf("水果", "生鲜", "买菜", "零食", "三餐"),
            parentAliases = listOf("餐饮", "餐饮美食", "生鲜果蔬", "买菜", "购物"),
        ),
        // 4. 打车 / 网约车 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "滴滴出行", "滴滴快车", "滴滴打车", "滴滴",
                "高德打车", "花小猪", "曹操出行", "t3出行", "享道出行", "首汽约车", "如祺出行",
                "网约车", "出租车", "打车",
            ),
            childAliases = listOf("打车", "网约车", "出租车", "出行"),
            parentAliases = listOf("交通", "交通出行", "出行"),
        ),
        // 5a. 地铁 / 公交 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "地铁", "公交", "京津冀互联互通卡", "互联互通卡", "交通卡", "一卡通", "乘车码",
            ),
            childAliases = listOf("地铁", "公交", "公共交通"),
            parentAliases = listOf("交通", "交通出行", "出行"),
        ),
        // 5b. 火车 / 高铁 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "12306", "铁路12306", "中国铁路", "高铁", "动车", "火车票",
            ),
            childAliases = listOf("高铁", "火车", "公共交通", "长途"),
            parentAliases = listOf("交通", "交通出行", "出行"),
        ),
        // 5c. 机票 / 航空 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "航空", "机票", "南航", "国航", "东航", "海航", "春秋航空", "吉祥航空",
            ),
            childAliases = listOf("机票", "航空", "长途"),
            parentAliases = listOf("交通", "交通出行", "出行"),
        ),
        // 6. 共享单车 / 车主出行 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "美团单车", "美团骑行", "哈啰单车", "哈啰出行", "青桔单车", "青桔", "骑行费", "单车",
                "中国石化", "中石化", "中国石油", "中石油", "加油站", "加油",
                "充电桩", "特来电", "星星充电", "国家电网充电",
                "停车场", "停车费", "高速收费", "高速费", "etc",
            ),
            childAliases = listOf("骑行", "单车", "加油", "充电", "停车", "过路费", "养车"),
            parentAliases = listOf("交通", "交通出行", "出行", "汽车"),
        ),
        // 7. 医疗健康 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "海王星辰", "老百姓大药房", "一心堂", "益丰大药房", "大参林", "高济",
                "大药房", "药房", "药店", "买药", "药品",
                "医院", "诊所", "门诊", "口腔", "牙科", "眼科", "体检", "挂号", "医药",
            ),
            childAliases = listOf("买药", "看病", "挂号", "体检", "医疗"),
            parentAliases = listOf("医疗", "医疗健康", "健康"),
        ),
        // 8. 通讯 / 话费 / 宽带 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "中国移动", "中国联通", "中国电信", "广电",
                "话费", "手机充值", "流量包", "宽带", "网费",
            ),
            childAliases = listOf("话费", "通讯", "宽带", "网费", "手机"),
            parentAliases = listOf("通讯", "居家", "生活缴费", "日常"),
        ),
        // 9. 水电燃气物业 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "国家电网", "南方电网", "自来水", "燃气公司", "天然气", "暖气费", "供暖费", "物业费",
                "电费", "水费", "燃气费", "水电费",
            ),
            childAliases = listOf("水电", "电费", "水费", "燃气", "物业", "水电煤"),
            parentAliases = listOf("居家", "生活缴费", "住房", "日常"),
        ),
        // 10. 电影 / 演出 / 影音会员 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "猫眼电影", "猫眼", "淘票票", "万达影城", "cgv", "电影票", "影城", "影院",
                "网易云音乐", "qq音乐", "酷狗", "爱奇艺", "腾讯视频", "优酷", "芒果tv", "哔哩哔哩", "bilibili",
            ),
            childAliases = listOf("电影", "演出", "会员", "视频会员", "音乐", "娱乐"),
            parentAliases = listOf("娱乐", "休闲娱乐", "文娱"),
        ),
        // 11. 快递物流 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf(
                "顺丰速运", "顺丰", "中通快递", "圆通速递", "申通快递", "韵达快递", "极兔速递", "京东快递", "菜鸟裹裹", "菜鸟驿站",
                "快递费", "寄件",
            ),
            childAliases = listOf("快递", "邮寄", "物流"),
            parentAliases = listOf("日用", "生活服务", "购物", "其他"),
        ),
        // 12. 宠物 (EXPENSE)
        LexiconBucket(
            direction = "EXPENSE",
            keywords = listOf("宠物医院", "宠物医保", "宠物店", "猫粮", "狗粮", "猫砂", "宠物"),
            childAliases = listOf("宠物"),
            parentAliases = listOf("宠物", "生活", "日常"),
        ),
        // 13. 工资 / 奖金 (INCOME)
        LexiconBucket(
            direction = "INCOME",
            keywords = listOf("工资", "薪资", "薪酬", "发薪", "奖金", "年终奖", "绩效"),
            childAliases = listOf("工资", "薪资", "奖金"),
            parentAliases = listOf("工资", "职业收入", "收入"),
        ),
        // 14. 兼职 / 返现 / 提现 (INCOME)
        LexiconBucket(
            direction = "INCOME",
            keywords = listOf("兼职", "劳务", "稿费", "返现", "奖励金"),
            childAliases = listOf("兼职", "副业", "外快", "返现"),
            parentAliases = listOf("兼职", "其他收入", "收入"),
        ),
        // 15. 理财 / 利息 (INCOME)
        LexiconBucket(
            direction = "INCOME",
            keywords = listOf("利息", "分红", "理财收益", "收益"),
            childAliases = listOf("利息", "理财", "收益"),
            parentAliases = listOf("理财", "其他收入", "收入"),
        ),
    )

    private val normalizedBuckets: List<Pair<LexiconBucket, List<String>>> = buckets.map { bucket ->
        val keys = bucket.keywords
            .mapNotNull(MemoryRuleMatcher::normalizeMerchantKey)
            .distinct()
            .sortedByDescending { it.length }
        bucket to keys
    }

    fun match(
        direction: String,
        platform: AutomationPlatform?,
        merchant: String?,
        parsedNote: String?,
        itemNames: List<String>,
        categories: List<Category>,
        selectableCategoryIds: Set<Long>,
    ): Long? {
        if (direction != "EXPENSE" && direction != "INCOME") return null
        if (selectableCategoryIds.isEmpty()) return null

        val targets = buildList {
            MemoryRuleMatcher.normalizeMerchantKey(merchant)?.let(::add)
            MemoryRuleMatcher.normalizeMerchantKey(parsedNote)?.let(::add)
            itemNames.mapNotNull(MemoryRuleMatcher::normalizeMerchantKey).forEach(::add)
        }.distinct()
        if (targets.isEmpty()) return null

        // Never blindly guess generic platform names when no specific item/note clue is present.
        val nonGenericTargets = if (platform != null && targets.size == 1 &&
            AutomationDraftPayload.isGenericPlatformMerchant(merchant)
        ) {
            emptyList()
        } else {
            targets
        }
        if (nonGenericTargets.isEmpty()) return null

        var bestBucket: LexiconBucket? = null
        var bestKeywordLen = 0
        for ((bucket, keys) in normalizedBuckets) {
            if (bucket.direction != direction) continue
            for (key in keys) {
                if (key.length <= bestKeywordLen) break
                if (nonGenericTargets.any { target -> target.contains(key) }) {
                    bestBucket = bucket
                    bestKeywordLen = key.length
                    break
                }
            }
        }
        val matchedBucket = bestBucket ?: return null

        val selectable = categories.filter { it.id in selectableCategoryIds && it.direction == direction && !it.archived }
        if (selectable.isEmpty()) return null

        return resolveCategoryIdByAliases(
            selectable = selectable,
            childAliases = matchedBucket.childAliases,
            parentAliases = matchedBucket.parentAliases,
        )
    }

    private fun resolveCategoryIdByAliases(
        selectable: List<Category>,
        childAliases: List<String>,
        parentAliases: List<String>,
    ): Long? {
        val children = selectable.filter { it.parentId != null }
        val roots = selectable.filter { it.parentId == null }

        fun findExact(pool: List<Category>, aliases: List<String>): Long? {
            for (alias in aliases) {
                val normAlias = MemoryRuleMatcher.normalizeMerchantKey(alias) ?: continue
                pool.firstOrNull { MemoryRuleMatcher.normalizeMerchantKey(it.name) == normAlias }?.let { return it.id }
            }
            return null
        }

        fun findContains(pool: List<Category>, aliases: List<String>): Long? {
            for (alias in aliases) {
                val normAlias = MemoryRuleMatcher.normalizeMerchantKey(alias) ?: continue
                pool.firstOrNull { cat ->
                    val normName = MemoryRuleMatcher.normalizeMerchantKey(cat.name) ?: return@firstOrNull false
                    normName.contains(normAlias) || normAlias.contains(normName)
                }?.let { return it.id }
            }
            return null
        }

        // 1. Child categories exact match -> 2. Parent categories exact match -> 3. Child contains -> 4. Parent contains
        return findExact(children, childAliases)
            ?: findExact(roots, parentAliases)
            ?: findExact(roots, childAliases)
            ?: findContains(children, childAliases)
            ?: findContains(roots, parentAliases)
    }
}
