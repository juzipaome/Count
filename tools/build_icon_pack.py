"""Offline build script generating Count's bundled Phosphor Fill + Chinese Bank/Payment icon pack.

Outputs:
- android-app/app/src/main/resources/icons/count_icon_pack.tsv
- android-app/app/src/main/resources/icons/ICON_LICENSES.txt

Uses only Python stdlib + HTTPS downloads at author time (never runs during Gradle offline builds).
"""

from __future__ import annotations

import hashlib
import io
import json
from pathlib import Path
import re
import tarfile
import urllib.request
import xml.etree.ElementTree as ET

ANDROID_ROOT = Path(__file__).resolve().parents[1]
RESOURCES_DIR = ANDROID_ROOT / "app" / "src" / "main" / "resources" / "icons"
TSV_PATH = RESOURCES_DIR / "count_icon_pack.tsv"
LICENSE_PATH = RESOURCES_DIR / "ICON_LICENSES.txt"

PHOSPHOR_VERSION = "2.1.1"
PHOSPHOR_TARBALL_URL = f"https://registry.npmjs.org/@phosphor-icons/core/-/core-{PHOSPHOR_VERSION}.tgz"
PHOSPHOR_SHA256 = "313332be6190b724da24107addd781799b48bf76b13963f24501112ffe1baadd"

SIMPLE_ICONS_VERSION = "16.40.0"
SIMPLE_ICONS_TARBALL_URL = f"https://registry.npmjs.org/simple-icons/-/simple-icons-{SIMPLE_ICONS_VERSION}.tgz"
SIMPLE_ICONS_SHA256 = "c7293ec016844f821821714be22baf8e081a70f90fb39dab03913dd7850ee2b6"

REMIX_VERSION = "4.6.0"
REMIX_TARBALL_URL = f"https://registry.npmjs.org/remixicon/-/remixicon-{REMIX_VERSION}.tgz"
REMIX_SHA256 = "dfbfcaadee403404d541d96d5e041f99197dce462e563a48c110e0877d9c3a53"

ICONGO_COMMIT = "ce3e27ba4cd5619c8b4491a2c95b7a6f9886e9e2"
ICONGO_TARBALL_URL = f"https://codeload.github.com/icongo/bank-logos/tar.gz/{ICONGO_COMMIT}"
ICONGO_SHA256 = "5ccdd41952f0b744742b0417f4e19ca66fbe121b811c4e04da95cdfbd2504bae"

LAWNICONS_COMMIT = "cab0268330f5d6dfb8b91906cdf71a36cbd37da5"
LAWNICONS_TARBALL_URL = f"https://codeload.github.com/LawnchairLauncher/lawnicons/tar.gz/{LAWNICONS_COMMIT}"
LAWNICONS_SHA256 = "1a3053c9e6fbf9e946d14ba967b3b2af746b3c15373f4c6bdbab0b3a373aa2e4"

USER_AGENT = "CountIconPackBuilder/1.0"

# Phosphor `e.*` category enum in package/dist/index.mjs -> Chinese picker groups.
PHOSPHOR_CATEGORY_TO_GROUP: dict[str, str] = {
    "FINANCE": "金融",
    "COMMERCE": "购物",
    "MAP": "出行",
    "HEALTH": "医疗",
    "GAMES": "娱乐",
    "MEDIA": "娱乐",
    "OFFICE": "学习",
    "EDUCATION": "学习",
    "COMMUNICATION": "通信",
    "DEVELOPMENT": "工具",
    "DESIGN": "工具",
    "EDITOR": "工具",
    "SYSTEM": "工具",
    "NATURE": "自然",
    "WEATHER": "自然",
    "PEOPLE": "生活",
    "OBJECTS": "生活",
    "BRAND": "符号",
    "ARROWS": "符号",
}

# Curated Chinese labels, primary groups, and rich bilingual keywords for accounting & everyday life.
# First tuple item -> (zh_label, group, extra_keywords). Order here also defines quick-pick ordering!
CURATED_ZH: dict[str, tuple[str, str, str]] = {
    # 餐饮
    "fork-knife": ("餐饮三餐", "餐饮", "餐饮 美食 餐厅 吃饭 堂食 正餐"),
    "bowl-food": ("正餐碗饭", "餐饮", "三餐 早午晚餐 米饭 盖饭 面条 食堂 外卖"),
    "bowl-steam": ("热食汤面", "餐饮", "汤面 拉面 火锅 麻辣烫 米粉 冒菜"),
    "coffee": ("咖啡茶饮", "餐饮", "咖啡 奶茶 拿铁 美式 茶饮 饮品 星巴克 瑞幸"),
    "brandy": ("饮品杯装", "餐饮", "饮料 果汁 茶饮 冷饮 啤酒 酒吧"),
    "wine": ("聚餐宴请", "餐饮", "聚餐 宴请 酒水 聚会 干杯 请客 应酬"),
    "cookie": ("零食甜点", "餐饮", "零食 饼干 甜点 下午茶 糕点"),
    "cake": ("生日蛋糕", "餐饮", "蛋糕 甜品 庆生 烘焙"),
    "ice-cream": ("冰淇淋", "餐饮", "雪糕 冰激凌 甜筒 冷饮"),
    "pizza": ("快餐披萨", "餐饮", "披萨 西餐 外卖 宵夜"),
    "hamburger": ("汉堡炸鸡", "餐饮", "汉堡 快餐 麦当劳 肯德基"),
    "bread": ("面包烘焙", "餐饮", "面包 蛋糕 烘焙 早餐 面包店储蓄卡"),
    "egg": ("生鲜蛋奶", "餐饮", "鸡蛋 牛奶 早餐 食材"),
    "cheese": ("奶制品", "餐饮", "奶酪 芝士 零食"),
    "orange-slice": ("水果生鲜", "餐饮", "水果 零食水果 鲜果 橙子"),
    "carrot": ("蔬菜买菜", "餐饮", "买菜 蔬菜 原料 生鲜"),
    "drop": ("饮用水", "餐饮", "水费 矿泉水 桶装水 囤水 饮用水"),
    "basket": ("买菜囤水", "餐饮", "菜篮 买菜 超市 采购 日用"),
    "beer-stein": ("夜宵酒局", "餐饮", "啤酒 烧烤 夜宵"),
    "cooking-pot": ("做饭厨具", "餐饮", "下厨 调味品 做饭 火锅"),
    "pepper": ("调味调料", "餐饮", "调料 辣椒 火锅"),
    # 购物
    "shopping-bag": ("购物消费", "购物", "购物 逛街 百货 买买买"),
    "shopping-cart": ("日用百货", "购物", "超市 日用百货 网购 淘宝 京东 拼多多"),
    "bag": ("箱包手袋", "购物", "包包 购物 手袋"),
    "t-shirt": ("服饰鞋包", "购物", "衣服 服饰 T恤 穿搭 上衣"),
    "coat-hanger": ("外套大衣", "购物", "服装 衣柜 换季"),
    "sneaker": ("鞋靴运动鞋", "购物", "鞋子 运动鞋 球鞋"),
    "eyeglasses": ("眼镜配镜", "购物", "眼镜 隐形眼镜 护眼"),
    "watch": ("手表配饰", "购物", "手表 手环 首饰"),
    "laptop": ("数码电脑", "购物", "数码 家电 笔记本 电脑 外设"),
    "device-mobile": ("手机数码", "购物", "手机 配件 贴膜 手机壳"),
    "headphones": ("耳机音频", "购物", "耳机 蓝牙耳机 音响"),
    "camera": ("摄影器材", "购物", "相机 镜头 拍照"),
    "desktop": ("台式显示器", "购物", "电脑 显示器 办公桌"),
    "keyboard": ("外设键鼠", "购物", "键盘 鼠标 外设 机械键盘"),
    "sparkle": ("个护美妆", "购物", "护肤 美妆 化妆品 防晒 面膜 理发"),
    "scissors": ("理发护理", "购物", "理发 剪发 美容 美甲"),
    "couch": ("家居家纺", "购物", "家具 沙发 家居 家纺 床上用品"),
    "bed": ("床品住宿", "购物", "床品 被褥 睡眠 住宿"),
    "armchair": ("家居软装", "购物", "椅子 座椅 宿舍 装修"),
    "paw-print": ("宠物用品", "购物", "宠物 猫粮 狗粮 猫砂 体检"),
    "cat": ("猫咪支出", "购物", "猫 宠物"),
    "dog": ("狗狗支出", "购物", "狗 宠物"),
    "gift": ("礼物礼品", "人情", "礼物 送礼 礼品 纪念日 礼盒"),
    # 娱乐
    "game-controller": ("娱乐游戏", "娱乐", "娱乐 手柄 主机 Steam 任天堂 Switch"),
    "joystick": ("游戏充值", "娱乐", "游戏 充值 点券 氪金 手游 皮肤 月卡"),
    "puzzle-piece": ("潮玩兴趣", "娱乐", "潮玩 盲盒 乐高 手办 模型 桌游"),
    "film-slate": ("影音会员", "娱乐", "电影 会员 视频 VIP 影院 B站 腾讯 爱奇艺"),
    "television": ("追剧屏幕", "娱乐", "电视 投影仪 会员"),
    "music-notes": ("音乐演出", "娱乐", "音乐 演唱会 网易云 QQ音乐 Livehouse"),
    "ticket": ("门票演出", "娱乐", "门票 展览 漫展 景区 电影票 话剧"),
    "confetti": ("聚会玩乐", "娱乐", "聚会 KTV 剧本杀 密室 团建 庆贺 活动"),
    "dice-five": ("桌游棋牌", "娱乐", "桌游 狼人杀 棋牌 麻将"),
    "campfire": ("露营户外", "娱乐", "露营 烧烤 野餐 团建"),
    # 学习
    "graduation-cap": ("学习科研", "学习", "学习 教育 学费 学校 科研 进修 实验室"),
    "printer": ("打印耗材", "学习", "打印 文印 耗材 纸张 胶装 文具 实验"),
    "books": ("书籍资料", "学习", "买书 图书 教材 文献 电子书 期刊"),
    "book-open": ("阅读资料", "学习", "阅读 资料 讲义"),
    "chalkboard-teacher": ("课程进修", "学习", "网课 课程 培训 考试 报名 考证 驾校"),
    "code": ("软件工具", "学习", "软件 订阅 会员 AI API 服务器 域名 云盘 工具"),
    "terminal-window": ("开发算力", "学习", "开发 云服务器 GPU VPS 终端"),
    "cloud": ("云服务网盘", "学习", "iCloud 网盘 百度云 阿里云"),
    "pen-nib": ("文具办公", "学习", "文具 笔 笔记 纸张"),
    "pencil-simple": ("学习笔记", "学习", "记录 考试 作业"),
    "student": ("校园学业", "学习", "学生 研究生 学校"),
    "microscope": ("科研实验", "学习", "实验 科研 课题 试剂"),
    # 运动
    "barbell": ("运动健身", "运动", "健身 健身房 哑铃 蛋白粉 运动"),
    "person-simple-run": ("健身跑步", "运动", "跑步 锻炼 有氧 运动"),
    "bicycle": ("骑行装备", "运动", "骑行 公路车 山地车 单车 头盔 装备"),
    "basketball": ("球类场馆", "运动", "篮球 羽毛球 乒乓球 网球 订场 场馆 球馆"),
    "soccer-ball": ("足球运动", "运动", "足球 场地 球赛"),
    "tennis-ball": ("拍类球类", "运动", "网球 羽毛球 球拍 穿线"),
    "person-simple-swim": ("游泳水上", "运动", "游泳 泳馆 水上运动"),
    "person-simple-hike": ("徒步爬山", "运动", "徒步 登山 户外"),
    # 出行
    "compass": ("交通出行", "出行", "出行 交通 通勤 导航"),
    "train": ("公共交通", "出行", "地铁 公交 城铁 高铁 铁路 通勤"),
    "bus": ("公交大巴", "出行", "公交 巴士 大巴"),
    "taxi": ("打车网约", "出行", "打车 滴滴 高德 出租车 网约车"),
    "car": ("汽车用车", "出行", "私家车 洗车 保养 停车 过路费"),
    "gas-pump": ("加油充电", "出行", "加油 油费 充电桩"),
    "airplane-tilt": ("长途差旅", "出行", "飞机 机票 差旅 火车 旅行 出差"),
    "suitcase-rolling": ("行李住宿", "出行", "旅行 酒店 行李 旅游"),
    "map-pin": ("地点位置", "出行", "定位 地址 出门"),
    "navigation-arrow": ("导航出行", "出行", "打车 导航"),
    "moped": ("电动车外卖", "出行", "电动自行车 摩托车"),
    # 居家
    "house-line": ("居家生活", "居家", "居家 住房 物业 家庭"),
    "house-simple": ("家庭生活", "居家", "家庭 父母 家人 家用"),
    "lightning": ("水电燃气", "居家", "电费 水费 燃气 房租 能源 充电"),
    "flame": ("燃气暖气", "居家", "燃气费 煤气 暖气"),
    "wrench": ("生活服务", "居家", "维修 安装 家政 保洁 洗衣 物业 生活服务"),
    "broom": ("家政保洁", "居家", "打扫 保洁 清洁用品"),
    "wifi-high": ("话费网络", "通信", "话费 宽带 流量 手机费 电信 移动 联通"),
    "phone": ("手机通信", "通信", "电话 通信 套餐 手机卡"),
    "package": ("快递寄送", "居家", "快递 邮费 运费 顺丰 寄件 驿站"),
    "truck": ("物流搬家", "居家", "物流 搬家 货运"),
    "building-apartment": ("房租宿舍", "居家", "房租 住宿 宿舍 公寓"),
    # 人情 & 社会
    "users-three": ("人情往来", "人情", "人情 社交 同事 朋友 请客"),
    "envelope-open": ("礼金红包", "人情", "红包 份子钱 礼金 转账 压岁钱 贺礼"),
    "envelope-simple-open": ("人情红包", "人情", "红包 收入 礼金 压岁钱 贺礼 信封"),
    "heart": ("孝敬长辈", "人情", "父母 长辈 孝敬 关爱 家人 爱心"),
    "hand-heart": ("公益捐款", "人情", "公益 捐款 慈善 救助 水滴筹"),
    "handshake": ("合伙AA往来", "人情", "往来 合作 人情"),
    "baby": ("母婴亲子", "人情", "母婴 孩子 礼物 尿不湿 奶粉"),
    # 医疗
    "first-aid-kit": ("医疗健康", "医疗", "医疗 急救 健康 医药箱"),
    "stethoscope": ("看病挂号", "医疗", "医院 挂号 门诊 急诊 检查 诊费"),
    "pill": ("买药保健", "医疗", "买药 药品 药店 保健品 维生素 口罩"),
    "tooth": ("体检牙科", "医疗", "牙科 口腔 洗牙 补牙 洁牙 体检"),
    "hospital": ("住院体检", "医疗", "医院 体检 住院"),
    "syringe": ("疫苗体检", "医疗", "打针 疫苗 体检 化验"),
    "heartbeat": ("健康体检", "医疗", "健康 体检 医疗"),
    # 金融 & 收入 & 工具
    "money": ("工资现金", "金融", "工资 现金 薪水 月薪 现钞 补助"),
    "briefcase": ("工资职场", "金融", "工资 职业 补贴 上班 公司 劳务"),
    "hand-coins": ("劳务补贴", "金融", "劳务 补贴 补助 兼职 发放 报销款"),
    "coins": ("零钱返款", "金融", "硬币 零钱 零花钱 零钱通 其他收入"),
    "wallet": ("钱包账户", "金融", "钱包 零钱 余额 账户"),
    "bank": ("银行卡户", "金融", "银行 储蓄卡 银行卡 存款"),
    "credit-card": ("卡类账户", "金融", "银行卡 储蓄卡 卡片 云闪付"),
    "identification-card": ("餐卡证件", "金融", "餐卡 饭卡 校园卡 一卡通 门禁卡"),
    "piggy-bank": ("储蓄生活费", "金融", "储蓄 存钱 余额宝 小猪 存钱罐 生活费"),
    "chart-line-up": ("投资理财", "金融", "投资 理财 收益 收益上涨 基金 股票 余利宝"),
    "trend-up": ("理财投资", "金融", "基金 定投 股票 理财产品"),
    "percent": ("理财利息", "金融", "利息 结息 年化 利率 分红 税费"),
    "seal-percent": ("平台返现", "金融", "返现 返利 折扣 优惠 满减 优惠券 赏金"),
    "tag": ("闲置二手", "金融", "闲置 二手 闲鱼 转转 出售 回血 标签"),
    "currency-cny": ("人民币", "金融", "人民币 元 CNY 货币"),
    "storefront": ("平台商户", "购物", "平台 商户 小店 美团 淘宝 多多"),
    "receipt": ("票据报销", "金融", "发票 账单 小票 报销"),
    "calculator": ("税费核算", "金融", "税费 计算 手续费"),
    "arrows-left-right": ("转账互转", "金融", "转账 互转 划转"),
    "sliders-horizontal": ("余额调账", "金融", "调整 调账 校准"),
    "arrow-u-down-left": ("退款返还", "金融", "退款 返还 退回"),
    "flower-lotus": ("小荷包攒钱", "金融", "小荷包 攒钱 心愿"),
    "shopping-bag-open": ("多多平台", "购物", "多多 拼多多 购物"),
    "dots-three-circle": ("其他默认", "符号", "其他 未分类 杂项 默认"),
    "shield-check": ("保险保障", "金融", "保险 医保 车险 意外险 保障"),
    "certificate": ("证件考证", "学习", "证书 考证 执照"),
}

# Ordered group tabs shown in IconPicker UI (before fallback "全部").
GROUP_ORDER: tuple[str, ...] = (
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


def _fetch_verified_archive(url: str, expected_sha256: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=45) as resp:
        data = resp.read()
    actual = hashlib.sha256(data).hexdigest()
    if actual != expected_sha256:
        raise RuntimeError(f"SHA-256 mismatch for {url}: expected {expected_sha256}, got {actual}")
    return data


def _parse_phosphor_metadata(mjs_text: str) -> dict[str, tuple[list[str], list[str]]]:
    """Parse icon `name -> (categories, tags)` from Phosphor's bundled ES module."""
    out: dict[str, tuple[list[str], list[str]]] = {}
    for m in re.finditer(
        r'\{\s*name:\s*"([^"]+)",.*?categories:\s*\[([^\]]*)\],.*?tags:\s*\[([^\]]*)\]',
        mjs_text,
        re.S,
    ):
        name = m.group(1)
        cats = re.findall(r'e\.([A-Z_]+)', m.group(2))
        tags = re.findall(r'"([^"]+)"', m.group(3))
        out[name] = (cats, tags)
    return out


def _clean_field(text: str) -> str:
    return re.sub(r"\s+", " ", text).replace("\t", " ").replace("|", " ").strip()


def _primitive_to_path(tag: str, attrib: dict[str, str]) -> str:
    if tag == "path":
        return _clean_field(attrib.get("d") or "")
    if tag == "circle":
        cx = float(attrib.get("cx") or 0)
        cy = float(attrib.get("cy") or 0)
        r = float(attrib.get("r") or 0)
        if r <= 0:
            return ""
        return (
            f"M {_format_num(cx - r)} {_format_num(cy)} "
            f"a {_format_num(r)} {_format_num(r)} 0 1 0 {_format_num(2 * r)} 0 "
            f"a {_format_num(r)} {_format_num(r)} 0 1 0 {_format_num(-2 * r)} 0 Z"
        )
    if tag == "ellipse":
        cx = float(attrib.get("cx") or 0)
        cy = float(attrib.get("cy") or 0)
        rx = float(attrib.get("rx") or 0)
        ry = float(attrib.get("ry") or 0)
        if rx <= 0 or ry <= 0:
            return ""
        return (
            f"M {_format_num(cx - rx)} {_format_num(cy)} "
            f"a {_format_num(rx)} {_format_num(ry)} 0 1 0 {_format_num(2 * rx)} 0 "
            f"a {_format_num(rx)} {_format_num(ry)} 0 1 0 {_format_num(-2 * rx)} 0 Z"
        )
    if tag == "rect":
        x = float(attrib.get("x") or 0)
        y = float(attrib.get("y") or 0)
        w = float(attrib.get("width") or 0)
        h = float(attrib.get("height") or 0)
        rx = min(float(attrib.get("rx") or attrib.get("ry") or 0), w / 2)
        ry = min(float(attrib.get("ry") or attrib.get("rx") or 0), h / 2)
        if w <= 0 or h <= 0:
            return ""
        if rx <= 0 and ry <= 0:
            return f"M {_format_num(x)} {_format_num(y)} h {_format_num(w)} v {_format_num(h)} h {_format_num(-w)} Z"
        return (
            f"M {_format_num(x + rx)} {_format_num(y)} "
            f"H {_format_num(x + w - rx)} "
            f"A {_format_num(rx)} {_format_num(ry)} 0 0 1 {_format_num(x + w)} {_format_num(y + ry)} "
            f"V {_format_num(y + h - ry)} "
            f"A {_format_num(rx)} {_format_num(ry)} 0 0 1 {_format_num(x + w - rx)} {_format_num(y + h)} "
            f"H {_format_num(x + rx)} "
            f"A {_format_num(rx)} {_format_num(ry)} 0 0 1 {_format_num(x)} {_format_num(y + h - ry)} "
            f"V {_format_num(y + ry)} "
            f"A {_format_num(rx)} {_format_num(ry)} 0 0 1 {_format_num(x + rx)} {_format_num(y)} Z"
        )
    return ""


def _extract_svg_paths(
    svg_bytes: bytes,
    *,
    drop_white: bool = True,
    stroke_mode: bool = False,
) -> tuple[float, float, float, list[str]]:
    """Extract (viewport, tx, ty, ['E:<d>' | 'S:<w>:<d>' | '<d>', ...]) from a monochrome SVG."""
    root = ET.fromstring(svg_bytes)
    raw_vb = root.attrib.get("viewBox")
    if raw_vb:
        vb = raw_vb.split()
    elif root.attrib.get("width") and root.attrib.get("height"):
        vb = ["0", "0", root.attrib["width"].removesuffix("px"), root.attrib["height"].removesuffix("px")]
    else:
        vb = ["0", "0", "24", "24"]
    if len(vb) != 4:
        raise ValueError(f"Unsupported viewBox: {root.attrib.get('viewBox')!r}")
    vw = float(vb[2])
    vh = float(vb[3])
    if abs(vw - vh) > 0.01:
        raise ValueError(f"Non-square viewBox unsupported: {vb}")

    extracted: list[tuple[bool, float | None, str, tuple[float, float]]] = []

    def walk(el: ET.Element, fill_rule: str, fill_color: str, stroke_width: str, tx: float, ty: float) -> None:
        tag = el.tag.split("}")[-1]
        cur_fr = (el.attrib.get("fill-rule") or fill_rule).lower()
        cur_fill = (el.attrib.get("fill") or fill_color).strip()
        cur_sw = (el.attrib.get("stroke-width") or stroke_width).strip()
        tf = el.attrib.get("transform") or ""
        ntx, nty = tx, ty
        if tf:
            mt = re.fullmatch(r"\s*translate\(\s*([0-9.\-]+)\s*[,\s]\s*([0-9.\-]+)\s*\)\s*", tf)
            if not mt:
                raise ValueError(f"Unsupported SVG transform: {tf!r}")
            ntx += float(mt.group(1))
            nty += float(mt.group(2))
        if tag in ("path", "circle", "ellipse", "rect"):
            d = _primitive_to_path(tag, el.attrib)
            if d:
                if stroke_mode:
                    sw_val = float(cur_sw) if cur_sw else 12.0
                    extracted.append((False, sw_val, d, (ntx, nty)))
                else:
                    is_white = drop_white and cur_fill.lower() in ("#fff", "#ffffff", "white")
                    is_none_only = cur_fill.lower() == "none" and not (el.attrib.get("stroke") or "")
                    if not is_white and not is_none_only:
                        extracted.append((cur_fr == "evenodd", None, d, (ntx, nty)))
        for ch in el:
            walk(ch, cur_fr, cur_fill, cur_sw, ntx, nty)

    walk(root, "", "", "", 0.0, 0.0)
    if not extracted:
        raise ValueError("SVG contained 0 usable paths")

    offsets = {pos for _, _, _, pos in extracted}
    if len(offsets) != 1:
        raise ValueError(f"Mixed child translate offsets in single icon: {offsets}")
    tx, ty = next(iter(offsets))
    path_tokens = list(dict.fromkeys(
        f"S:{_format_num(sw)}:{d}" if sw is not None else (f"E:{d}" if eo else d)
        for eo, sw, d, _ in extracted
    ))
    return vw, tx, ty, path_tokens


def _extract_bank_svg_paths(filename: str, svg_bytes: bytes) -> tuple[float, float, float, list[str]]:
    """Extract monochrome paths for a bank logo, preserving inner white cutouts or dropping solid backdrops."""
    if filename == "bosc-rect.svg":
        # Path 0 is the outer white tile; Path 1 is the blue frame; Path 2 is the inner white "上" cutout.
        raw_vw, tx, ty, all_paths = _extract_svg_paths(svg_bytes, drop_white=False)
        if len(all_paths) == 3:
            return raw_vw, tx, ty, [f"E:{all_paths[1]} {all_paths[2]}"]
    if filename == "nbcb-rect.svg":
        # Path 0 is the solid orange backdrop circle; Paths 1-2 are the twin petals (Path 3 is overlap highlight).
        raw_vw, tx, ty, paths = _extract_svg_paths(svg_bytes, drop_white=True)
        if len(paths) >= 3:
            return raw_vw, tx, ty, paths[1:3]
    return _extract_svg_paths(svg_bytes, drop_white=True)


def _normalize_hex_argb(rgb_hex: str) -> str:
    h = rgb_hex.strip().lstrip("#")
    if len(h) == 6:
        h = "FF" + h
    if not re.fullmatch(r"[0-9A-Fa-f]{8}", h):
        raise ValueError(f"Invalid ARGB hex: {rgb_hex!r}")
    return f"#{h.upper()}"


def _format_num(v: float) -> str:
    if abs(v - round(v)) < 1e-6:
        return str(int(round(v)))
    return f"{v:.4f}".rstrip("0").rstrip(".")


def build_pack() -> tuple[int, int]:
    print(f"Downloading Phosphor Icons v{PHOSPHOR_VERSION}...")
    tar_bytes = _fetch_verified_archive(PHOSPHOR_TARBALL_URL, PHOSPHOR_SHA256)
    tf = tarfile.open(fileobj=io.BytesIO(tar_bytes), mode="r:gz")
    phosphor_license = tf.extractfile("package/LICENSE").read().decode("utf-8").strip()

    mjs_bytes = tf.extractfile("package/dist/index.mjs").read().decode("utf-8")
    phosphor_meta = _parse_phosphor_metadata(mjs_bytes)

    phosphor_svgs: dict[str, tuple[float, float, float, list[str]]] = {}
    for member in tf.getmembers():
        if member.name.startswith("package/assets/fill/") and member.name.endswith("-fill.svg"):
            slug = member.name.rsplit("/", 1)[-1][:-len("-fill.svg")]
            raw = tf.extractfile(member).read()
            phosphor_svgs[slug] = _extract_svg_paths(raw, drop_white=False)

    print(f"Parsed {len(phosphor_svgs)} Phosphor Fill icons and {len(phosphor_meta)} metadata records.")
    if len(phosphor_svgs) < 1500:
        raise RuntimeError(f"Expected >= 1500 Phosphor Fill icons, got {len(phosphor_svgs)}")

    print(f"Downloading icongo/bank-logos@{ICONGO_COMMIT[:12]} (MIT)...")
    bank_tar_bytes = _fetch_verified_archive(ICONGO_TARBALL_URL, ICONGO_SHA256)
    tf_bank = tarfile.open(fileobj=io.BytesIO(bank_tar_bytes), mode="r:gz")
    bank_prefix = f"bank-logos-{ICONGO_COMMIT}"
    icongo_license = tf_bank.extractfile(f"{bank_prefix}/LICENSE").read().decode("utf-8").strip()

    print(f"Downloading Simple Icons v{SIMPLE_ICONS_VERSION} (CC0-1.0)...")
    si_tar_bytes = _fetch_verified_archive(SIMPLE_ICONS_TARBALL_URL, SIMPLE_ICONS_SHA256)
    tf_si = tarfile.open(fileobj=io.BytesIO(si_tar_bytes), mode="r:gz")
    si_license = tf_si.extractfile("package/LICENSE.md").read().decode("utf-8").strip()

    print(f"Downloading Remix Icon v{REMIX_VERSION} (Apache-2.0)...")
    ri_tar_bytes = _fetch_verified_archive(REMIX_TARBALL_URL, REMIX_SHA256)
    tf_ri = tarfile.open(fileobj=io.BytesIO(ri_tar_bytes), mode="r:gz")
    ri_license = tf_ri.extractfile("package/License").read().decode("utf-8").strip()

    print(f"Downloading Lawnicons@{LAWNICONS_COMMIT[:12]} (Apache-2.0)...")
    lawn_tar_bytes = _fetch_verified_archive(LAWNICONS_TARBALL_URL, LAWNICONS_SHA256)
    tf_lawn = tarfile.open(fileobj=io.BytesIO(lawn_tar_bytes), mode="r:gz")
    lawn_prefix = f"lawnicons-{LAWNICONS_COMMIT}"
    lawn_license = tf_lawn.extractfile(f"{lawn_prefix}/LICENSE").read().decode("utf-8").strip()

    rows: list[str] = []

    # 1. Chinese & Common Bank Brand icons (`brand:*`).
    bank_specs = [
        ("brand:icbc", "工商银行", "icbc-rect.svg", "#D9222A", "#FF6B6B", "icbc 工商 工行 储蓄卡 银行卡"),
        ("brand:ccb", "建设银行", "ccb-rect.svg", "#1565C0", "#5CA4FF", "ccb 建设 建行 储蓄卡 银行卡"),
        ("brand:abc", "农业银行", "abchina-rect.svg", "#008B6B", "#39D98A", "abc 农业 农行 储蓄卡 银行卡"),
        ("brand:boc", "中国银行", "boc-rect.svg", "#B71C1C", "#FF6B6B", "boc 中国银行 中行 储蓄卡 银行卡"),
        ("brand:cmb", "招商银行", "cmbchina-rect.svg", "#C8102E", "#FF6B7B", "cmb 招商 招行 储蓄卡 银行卡"),
        ("brand:bocom", "交通银行", "bcm-rect.svg", "#1D398F", "#6FA8FF", "bocom bcm 交通 交行 储蓄卡 银行卡"),
        ("brand:psbc", "邮政储蓄", "psbc-rect.svg", "#007E3E", "#39D98A", "psbc 邮政 邮储 储蓄卡 银行卡"),
        ("brand:cib", "兴业银行", "cib-rect.svg", "#174489", "#5CA4FF", "cib 兴业 储蓄卡 银行卡"),
        ("brand:ceb", "光大银行", "cebbank-rect.svg", "#6A1B9A", "#C084FC", "ceb 光大 储蓄卡 银行卡"),
        ("brand:pab", "平安银行", "pingan-rect.svg", "#E85D04", "#FF8C42", "pab 平安 储蓄卡 银行卡"),
        ("brand:spdb", "浦发银行", "spdb-rect.svg", "#1D398F", "#6FA8FF", "spdb 浦发 浦东发展 储蓄卡 银行卡"),
        ("brand:citic", "中信银行", "citicbank-rect.svg", "#C5222A", "#FF6B6B", "citic 中信 储蓄卡 银行卡"),
        ("brand:cmbc", "民生银行", "cmbc-rect.svg", "#00897B", "#38D9A9", "cmbc 民生 储蓄卡 银行卡"),
        ("brand:gdb", "广发银行", "cgbchina-rect.svg", "#C62828", "#FF6B6B", "gdb cgb 广发 储蓄卡 银行卡"),
        ("brand:hxb", "华夏银行", "hxb-rect.svg", "#D9222A", "#FF6B6B", "hxb 华夏 储蓄卡 银行卡"),
        ("brand:czb", "浙商银行", "czbank-rect.svg", "#B91C1C", "#F87171", "czb 浙商 储蓄卡 银行卡"),
        ("brand:cbhb", "渤海银行", "cbhb-rect.svg", "#1D4ED8", "#60A5FA", "cbhb 渤海 储蓄卡 银行卡"),
        ("brand:hfb", "恒丰银行", "hfbank-rect.svg", "#B45309", "#FBBF24", "hfb 恒丰 储蓄卡 银行卡"),
        ("brand:bob", "北京银行", "bankofbeijing-rect.svg", "#C8102E", "#FF6B7B", "bob 北京 北京银行 储蓄卡 银行卡"),
        ("brand:bos", "上海银行", "bosc-rect.svg", "#1D4ED8", "#60A5FA", "bos 上海 上海银行 储蓄卡 银行卡"),
        ("brand:jsb", "江苏银行", "jsbchina-rect.svg", "#0284C7", "#38BDF8", "jsb 江苏 江苏银行 储蓄卡 银行卡"),
        ("brand:nbcb", "宁波银行", "nbcb-rect.svg", "#D97706", "#FBBF24", "nbcb 宁波 宁波银行 储蓄卡 银行卡"),
        ("brand:njcb", "南京银行", "njcb-rect.svg", "#C8102E", "#FF6B7B", "njcb 南京 南京银行 储蓄卡 银行卡"),
        ("brand:hzb", "杭州银行", "hzbank-rect.svg", "#0284C7", "#38BDF8", "hzb 杭州 杭州银行 储蓄卡 银行卡"),
        ("brand:bocd", "成都银行", "bocd-rect.svg", "#B45309", "#FBBF24", "bocd 成都 成都银行 储蓄卡 银行卡"),
        ("brand:gzcb", "广州银行", "gzcb-rect.svg", "#C8102E", "#FF6B7B", "gzcb 广州 广州银行 储蓄卡 银行卡"),
        ("brand:cscb", "长沙银行", "cscb-rect.svg", "#DC2626", "#F87171", "cscb 长沙 长沙银行 储蓄卡 银行卡"),
        ("brand:hsbank", "徽商银行", "hsbank-rect.svg", "#C8102E", "#FF6B7B", "hsbank 徽商 徽商银行 储蓄卡 银行卡"),
        ("brand:bjrcb", "北京农商银行", "bjrcb-rect.svg", "#C8102E", "#FF6B7B", "bjrcb 北京农商 农商行 储蓄卡 银行卡"),
        ("brand:srcb", "上海农商银行", "srcb-rect.svg", "#1D4ED8", "#60A5FA", "srcb 上海农商 农商行 储蓄卡 银行卡"),
        ("brand:cqrcb", "重庆农商银行", "cqrcb-rect.svg", "#15803D", "#4ADE80", "cqrcb 重庆农商 农商行 储蓄卡 银行卡"),
        ("brand:hsbc", "汇丰银行", "hsbc-rect.svg", "#DB0011", "#FF6B6B", "hsbc 汇丰 储蓄卡 银行卡"),
        ("brand:sc", "渣打银行", "sc-rect.svg", "#0473EA", "#60A5FA", "sc 渣打 储蓄卡 银行卡"),
        ("brand:hangseng", "恒生银行", "hangseng-rect.svg", "#006341", "#34D399", "hangseng 恒生 储蓄卡 银行卡"),
        ("brand:citibank", "花旗银行", "citibank-rect.svg", "#003B70", "#60A5FA", "citibank 花旗 储蓄卡 银行卡"),
        ("brand:dbs", "星展银行", "dbs-rect.svg", "#DC2626", "#F87171", "dbs 星展 储蓄卡 银行卡"),
    ]
    for key, label, filename, light_hex, dark_hex, kws in bank_specs:
        svg_bytes = tf_bank.extractfile(f"{bank_prefix}/logos/{filename}").read()
        vw, tx, ty, paths = _extract_bank_svg_paths(filename, svg_bytes)
        rows.append("\t".join([
            key, label, "银行与支付", _clean_field(kws),
            _format_num(vw), _format_num(tx), _format_num(ty),
            _normalize_hex_argb(light_hex), _normalize_hex_argb(dark_hex),
            "|".join(paths),
        ]))

    external_payment_brands = [
        ("brand:wechat", "微信钱包", tf_si, "package/icons/wechat.svg", "#07C160", "#39D98A", "wechat weixin wechatpay 微信 微信钱包 微信支付", False),
        ("brand:alipay", "支付宝", tf_si, "package/icons/alipay.svg", "#1677FF", "#5CA4FF", "alipay zhifubao 支付宝", False),
        ("brand:meituan", "美团", tf_si, "package/icons/meituan.svg", "#D98200", "#FFC940", "meituan 美团 美团钱包", False),
        ("brand:douyin", "抖音", tf_si, "package/icons/tiktok.svg", "#18181B", "#E4E4E7", "douyin tiktok 抖音 抖音钱包", False),
        ("brand:qq", "QQ钱包", tf_ri, "package/icons/Logos/qq-fill.svg", "#12B7F5", "#4CC9F0", "qq tencent qq钱包", False),
        ("brand:taobao", "淘宝", tf_ri, "package/icons/Logos/taobao-fill.svg", "#FF5000", "#FF8547", "taobao tmall 淘宝 天猫 淘金币", False),
        ("brand:xiaohongshu", "小红书", tf_si, "package/icons/xiaohongshu.svg", "#FF2442", "#FF6B7B", "xiaohongshu redbook 小红书", False),
        ("brand:duoduo", "拼多多", tf_lawn, f"{lawn_prefix}/svgs/pinduoduo.svg", "#E02E24", "#FF6B66", "duoduo pdd pinduoduo 多多钱包 拼多多", True),
        ("brand:jd", "京东", tf_lawn, f"{lawn_prefix}/svgs/jd.svg", "#E1251B", "#FF6B66", "jd jingdong 京东 京东金融 京东钱包", True),
        ("brand:unionpay", "云闪付", tf_lawn, f"{lawn_prefix}/svgs/unionpay.svg", "#007B84", "#38BDF8", "unionpay ys 云闪付 银联", True),
        ("brand:kuaishou", "快手", tf_si, "package/icons/kuaishou.svg", "#FF4906", "#FF7847", "kuaishou kwai 快手 快手小店", False),
        ("brand:bilibili", "哔哩哔哩", tf_si, "package/icons/bilibili.svg", "#FB7299", "#FF85A7", "bilibili b站 哔哩哔哩", False),
        ("brand:dianping", "大众点评", tf_si, "package/icons/dazhongdianping.svg", "#FF6633", "#FF8C66", "dianping dazhongdianping 大众点评", False),
        ("brand:didi", "滴滴出行", tf_lawn, f"{lawn_prefix}/svgs/didi.svg", "#FF7A00", "#FF9E44", "didi 滴滴 滴滴出行 滴滴钱包", True),
        ("brand:ctrip", "携程", tf_lawn, f"{lawn_prefix}/svgs/ctrip.svg", "#0066CC", "#5CA4FF", "ctrip trip 携程 携程旅行", True),
        ("brand:xiaomi", "小米钱包", tf_si, "package/icons/xiaomi.svg", "#FF6900", "#FF8C33", "xiaomi mi 小米 小米钱包 天星金融", False),
        ("brand:huawei", "华为钱包", tf_si, "package/icons/huawei.svg", "#CF0A2C", "#FF5C77", "huawei 华为 华为钱包", False),
        ("brand:applepay", "Apple Pay", tf_si, "package/icons/applepay.svg", "#18181B", "#E4E4E7", "applepay apple Apple Pay 苹果支付", False),
        ("brand:apple", "Apple 账户", tf_si, "package/icons/apple.svg", "#18181B", "#E4E4E7", "apple ios appstore 苹果 Apple 账户", False),
        ("brand:steam", "Steam", tf_si, "package/icons/steam.svg", "#1B2838", "#66C0F4", "steam valve 游戏 蒸汽平台", False),
        ("brand:playstation", "PlayStation", tf_si, "package/icons/playstation.svg", "#003791", "#4D88FF", "playstation psn ps5 索尼 游戏", False),
        ("brand:netease", "网易云音乐", tf_si, "package/icons/neteasecloudmusic.svg", "#D43C33", "#FF6B66", "netease 网易云 网易云音乐", False),
        ("brand:baidu", "度小满", tf_si, "package/icons/baidu.svg", "#2932E1", "#6675FF", "baidu duxiaoman 百度 度小满 百度钱包", False),
        ("brand:weibo", "微博钱包", tf_si, "package/icons/sinaweibo.svg", "#E6162D", "#FF5C6C", "weibo 微博 微博钱包", False),
        ("brand:paypal", "PayPal", tf_si, "package/icons/paypal.svg", "#003087", "#4D88FF", "paypal 贝宝 外币 钱包", False),
        ("brand:visa", "Visa", tf_si, "package/icons/visa.svg", "#1A1F71", "#6F86FF", "visa 维萨 银行卡", False),
        ("brand:mastercard", "Mastercard", tf_si, "package/icons/mastercard.svg", "#EB001B", "#FF6B6B", "mastercard 万事达 银行卡", False),
    ]
    for key, label, arc_tf, member_path, light_hex, dark_hex, kws, stroke_mode in external_payment_brands:
        svg_bytes = arc_tf.extractfile(member_path).read()
        vw, tx, ty, paths = _extract_svg_paths(svg_bytes, drop_white=True, stroke_mode=stroke_mode)
        rows.append("\t".join([
            key, label, "银行与支付", _clean_field(kws),
            _format_num(vw), _format_num(tx), _format_num(ty),
            _normalize_hex_argb(light_hex), _normalize_hex_argb(dark_hex),
            "|".join(paths),
        ]))

    # Unified Phosphor-Fill brand-tinted digital wallets & platforms (`brand:*`).
    phosphor_payment_brands = [
        ("brand:lingqiantong", "零钱通", "coins", "#07C160", "#39D98A", "lingqiantong wechat 零钱通 微信"),
        ("brand:yuebao", "余额宝", "piggy-bank", "#F97316", "#FB923C", "yuebao alipay 余额宝 支付宝"),
        ("brand:xiaohebao", "支付宝小荷包", "flower-lotus", "#1677FF", "#5CA4FF", "xiaohebao alipay 小荷包 支付宝小荷包"),
        ("brand:ecny", "数字人民币", "currency-cny", "#D93025", "#FF6B64", "ecny rmb cny 数字人民币"),
        ("brand:bestpay", "翼支付", "lightning", "#EA580C", "#FB923C", "bestpay 翼支付 电信"),
        ("brand:yulibao", "余利宝", "chart-line-up", "#0284C7", "#38BDF8", "yulibao 余利宝 支付宝"),
        ("brand:xianyu", "闲鱼", "tag", "#CA8A04", "#FACC15", "xianyu taobao 闲鱼 二手"),
        ("brand:eleme", "饿了么", "moped", "#0085FF", "#4DA6FF", "eleme ele 饿了么 外卖"),
        ("brand:campus", "校园卡", "identification-card", "#0D9488", "#2DD4BF", "campus 校园卡 饭卡 一卡通"),
        ("brand:transit", "公交地铁卡", "train", "#2563EB", "#60A5FA", "transit 公交卡 地铁卡 交通卡"),
        ("brand:etc", "ETC", "car", "#0369A1", "#38BDF8", "etc 高速 车主 汽车"),
    ]
    for key, label, slug, light_hex, dark_hex, kws in phosphor_payment_brands:
        vw, tx, ty, paths = phosphor_svgs[slug]
        rows.append("\t".join([
            key, label, "银行与支付", _clean_field(kws),
            _format_num(vw), _format_num(tx), _format_num(ty),
            _normalize_hex_argb(light_hex), _normalize_hex_argb(dark_hex),
            "|".join(paths),
        ]))

    brand_count = len(rows)

    # 2. All 1,512 Phosphor Fill icons (`ph:*`), curated Chinese entries emitted first.
    ordered_slugs = [s for s in CURATED_ZH if s in phosphor_svgs] + sorted(
        s for s in phosphor_svgs if s not in CURATED_ZH
    )
    missing_curated = [s for s in CURATED_ZH if s not in phosphor_svgs]
    if missing_curated:
        raise RuntimeError(f"Curated Phosphor slugs missing in {PHOSPHOR_VERSION}: {missing_curated}")

    for slug in ordered_slugs:
        vw, tx, ty, paths = phosphor_svgs[slug]
        cats, tags = phosphor_meta.get(slug, ([], []))
        en_label = " ".join(part.capitalize() for part in slug.split("-"))
        if slug in CURATED_ZH:
            label, group, extra_kw = CURATED_ZH[slug]
        else:
            label = en_label
            group = next(
                (PHOSPHOR_CATEGORY_TO_GROUP[c] for c in cats if c in PHOSPHOR_CATEGORY_TO_GROUP),
                "符号",
            )
            extra_kw = ""
        kw_tokens = " ".join(
            dict.fromkeys(
                t for t in [
                    extra_kw,
                    en_label.lower(),
                    slug.replace("-", " "),
                    " ".join(tags),
                ] if t
            )
        )
        rows.append("\t".join([
            f"ph:{slug}",
            _clean_field(label),
            group,
            _clean_field(kw_tokens),
            _format_num(vw),
            _format_num(tx),
            _format_num(ty),
            "",
            "",
            "|".join(paths),
        ]))

    RESOURCES_DIR.mkdir(parents=True, exist_ok=True)
    header = "# key\tlabel\tgroup\tkeywords\tviewport\ttx\tty\tlightHex\tdarkHex\tpaths"
    with TSV_PATH.open("w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join([header] + rows) + "\n")

    licenses_text = "\n".join([
        "Count Bundled Icon Pack Third-Party Licenses & Notices",
        "======================================================",
        "",
        "This distribution bundles SVG path definitions in count_icon_pack.tsv from",
        "the following pinned, SHA-256 verified upstream open-source archives.",
        "",
        "----------------------------------------------------------------------",
        f"1. Phosphor Icons (ph:* — {len(ordered_slugs):,} Fill icons + {len(phosphor_payment_brands)} Phosphor-based brand:* entries)",
        f"   Package: @phosphor-icons/core@{PHOSPHOR_VERSION}",
        f"   Archive: {PHOSPHOR_TARBALL_URL}",
        f"   SHA-256: {PHOSPHOR_SHA256}",
        "   Modifications: Converted Fill SVGs into normalized Compose PathData rows;",
        "   wallet/platform entries (" + ", ".join(item[0] for item in phosphor_payment_brands) + ")",
        "   reuse Phosphor glyphs with theme-adaptive brand tinting.",
        "",
        phosphor_license,
        "",
        "----------------------------------------------------------------------",
        f"2. IconGo Bank Logos ({len(bank_specs)} bank brand:* emblems)",
        f"   Repository: https://github.com/icongo/bank-logos (commit {ICONGO_COMMIT})",
        f"   Archive: {ICONGO_TARBALL_URL}",
        f"   SHA-256: {ICONGO_SHA256}",
        "   Entries: " + ", ".join(item[0] for item in bank_specs) + ".",
        "   Modifications: Stripped the solid #FFFFFF rounded-rectangle backing path from",
        "   each *-rect.svg and rendered the monochrome vector path dynamically with",
        "   light/dark theme adaptive brand tinting so dark mode never shows white boxes.",
        "   Trademark notice: Bank emblems/trademarks remain property of their respective",
        "   financial institutions and are used solely as user-account identifiers.",
        "",
        icongo_license,
        "",
        "----------------------------------------------------------------------",
        "3. Simple Icons (20 payment/platform/card brand:* icons)",
        f"   Package: simple-icons@{SIMPLE_ICONS_VERSION}",
        f"   Archive: {SIMPLE_ICONS_TARBALL_URL}",
        f"   SHA-256: {SIMPLE_ICONS_SHA256}",
        "   Entries: brand:wechat, brand:alipay, brand:meituan, brand:douyin, brand:xiaohongshu,",
        "   brand:kuaishou, brand:bilibili, brand:dianping, brand:xiaomi, brand:huawei,",
        "   brand:applepay, brand:apple, brand:steam, brand:playstation, brand:netease,",
        "   brand:baidu, brand:weibo, brand:paypal, brand:visa, brand:mastercard.",
        "   Modifications: Extracted <path> data and applied theme-adaptive brand tinting.",
        "   Trademark notice: Brand trademarks remain property of their respective owners.",
        "",
        si_license,
        "",
        "----------------------------------------------------------------------",
        "4. Remix Icon (2 payment/platform brand:* icons)",
        f"   Package: remixicon@{REMIX_VERSION}",
        f"   Archive: {REMIX_TARBALL_URL}",
        f"   SHA-256: {REMIX_SHA256}",
        "   Entries: brand:qq, brand:taobao (from package/icons/Logos/{qq,taobao}-fill.svg).",
        "   Modifications: Extracted <path> data and applied theme-adaptive brand tinting.",
        "   Trademark notice: Brand trademarks remain property of their respective owners.",
        "",
        ri_license,
        "",
        "----------------------------------------------------------------------",
        "5. Lawnicons (5 payment/platform brand:* icons)",
        f"   Repository: https://github.com/LawnchairLauncher/lawnicons (commit {LAWNICONS_COMMIT})",
        f"   Archive: {LAWNICONS_TARBALL_URL}",
        f"   SHA-256: {LAWNICONS_SHA256}",
        "   Entries: brand:duoduo (pinduoduo.svg), brand:jd (jd.svg), brand:unionpay (unionpay.svg),",
        "   brand:didi (didi.svg), brand:ctrip (ctrip.svg).",
        "   Modifications: Normalized SVG primitives to stroke PathData rows with",
        "   theme-adaptive brand tinting.",
        "   Trademark notice: Brand trademarks remain property of their respective owners.",
        "",
        lawn_license,
        "",
    ]).replace("\r\n", "\n").replace("\r", "\n")
    with LICENSE_PATH.open("w", encoding="utf-8", newline="\n") as f:
        f.write(licenses_text)

    print(
        f"Wrote {TSV_PATH} ({TSV_PATH.stat().st_size:,} bytes): "
        f"{brand_count} brand + {len(ordered_slugs)} Phosphor = {len(rows)} total icons."
    )
    return brand_count, len(ordered_slugs)


if __name__ == "__main__":
    build_pack()
