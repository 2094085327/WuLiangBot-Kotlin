package bot.wuliang.image

/** ID 对应前端 icons/ 下不带扩展名的文件。仅允许清单中的图片回源。 */
internal object FixedWarframeImages {
    private val parts = buildMap {
        put("parts/warframe/prime/neuroptics", "sub_icons/warframe/prime_helmet_128x128.png")
        put("parts/warframe/prime/chassis", "sub_icons/warframe/prime_chassis_128x128.png")
        put("parts/warframe/prime/systems", "sub_icons/warframe/prime_systems_128x128.png")
        for (group in listOf("prime", "generic")) {
            for (part in listOf("barrel", "receiver", "stock", "link", "blade", "handle")) {
                put("parts/weapon/$group/$part", "sub_icons/weapon/${group}_${part}_128x128.png")
            }
        }
    }
    private val partIds = parts.entries.associate { (id, path) -> path to id }

    // 与前端打包的 DE 原图保持一致
    private val currencies = mapOf(
        "currency/credits" to "Currency/GenericCreditIcon.png!00_+fae3sQWPNIsGWg9kC1hmw",
        "currency/ducats" to "Currency/Ducat.png!00_-49OhiZUiif4NhKrOS8EpA",
        "currency/steel-essence" to "Currency/SteelEssence.png!00_ehXlFLKC2gnxQ7P70Mzb6w",
        "currency/vitus-essence" to "Resources/CraftingComponents/Elitium.png!00_-zKoez2niHV4X+rYe+ZDNQ",
    )
    private const val PLATINUM = "currency/platinum"

    // 新增固定图以物品路径回源，跟随当前 DE 图片清单。
    private val deItems = mapOf(
        "resources/mutalist-alad-v-nav-coordinate" to "/Lotus/Types/Items/MiscItems/InfestedAladCoordinate",
        "resources/mutagen-mass" to "/Lotus/Types/Items/Research/BioComponent",
        "resources/detonite-injector" to "/Lotus/Types/Items/Research/ChemComponent",
        "resources/fieldron" to "/Lotus/Types/Items/Research/EnergyComponent",
        "components/forma" to "/Lotus/Types/Recipes/Components/FormaBlueprint",
        "components/orokin-catalyst" to "/Lotus/Types/Recipes/Components/OrokinCatalystBlueprint",
        "components/orokin-reactor" to "/Lotus/Types/Recipes/Components/OrokinReactorBlueprint",
        "components/exilus-warframe-adapter" to "/Lotus/Types/Recipes/Components/UtilityUnlockerBlueprint",
        "weapons/dera-vandal" to "/Lotus/Types/Recipes/Weapons/DeraVandalBlueprint",
        "weapons/sheev" to "/Lotus/Types/Recipes/Weapons/GrineerCombatKnifeSortieBlueprint",
        "weapons/karak-wraith" to "/Lotus/Types/Recipes/Weapons/KarakWraithBlueprint",
        "weapons/latron-wraith" to "/Lotus/Types/Recipes/Weapons/LatronWraithBlueprint",
        "weapons/snipetron-vandal" to "/Lotus/Types/Recipes/Weapons/SnipetronVandalBlueprint",
        "weapons/strun-wraith" to "/Lotus/Types/Recipes/Weapons/StrunWraithBlueprint",
        "weapons/twin-vipers-wraith" to "/Lotus/Types/Recipes/Weapons/TwinVipersWraithBlueprint",
    )

    // 只给已核对的入侵部件复用通用图。希芙散热片和双子蝰蛇亡魂连接器共用同一张图。
    private val invasionIds = buildMap {
        deItems.forEach { (id, item) -> put(item, id) }
        val base = "/Lotus/Types/Recipes/Weapons/WeaponParts/"
        for (gun in listOf("DeraVandal", "KarakWraith", "LatronWraith", "SnipetronVandal", "StrunWraith", "TwinVipersWraith")) {
            put("$base${gun}Barrel", "parts/weapon/generic/barrel")
            put("$base${gun}Receiver", "parts/weapon/generic/receiver")
            if (gun != "TwinVipersWraith") put("$base${gun}Stock", "parts/weapon/generic/stock")
        }
        put("${base}TwinVipersWraithLink", "parts/weapon/generic/link")
        put("${base}GrineerCombatKnifeHeatsink", "parts/weapon/generic/link")
        put("${base}GrineerCombatKnifeBlade", "parts/weapon/generic/blade")
        put("${base}GrineerCombatKnifeHilt", "parts/weapon/generic/handle")
    }

    fun invasionReward(path: String): WarframeImageRef? {
        val item = path.replaceFirst("/Lotus/StoreItems/", "/Lotus/")
        val id = invasionIds[item]
        return if (id != null) WarframeImageRef("fixed", id)
        else WarframeImageRef("de", item).takeIf { it.valid() }
    }

    fun deItem(id: String): String? = deItems[id]

    fun contains(id: String) = id == PLATINUM || id in currencies || id in parts || id in deItems

    fun partId(subIcon: String?): String? = partIds[subIcon]

    // 只有这四种 DE 纹理与 WM 部件一一对应。刀刃、枪托等纹理会被其他部件借用。
    private const val COMPONENTS = "/Lotus/Interface/Icons/StoreIcons/Resources/CraftingComponents/"

    fun partIdByTexture(location: String?): String? = when (location?.substringBefore('!')) {
        "${COMPONENTS}GenericGunPrimeBarrel.png" -> "parts/weapon/prime/barrel"
        "${COMPONENTS}GenericGunBarrel.png" -> "parts/weapon/generic/barrel"
        "${COMPONENTS}GenericGunPrimeReceiver.png" -> "parts/weapon/prime/receiver"
        "${COMPONENTS}GenericGunReceiver.png" -> "parts/weapon/generic/receiver"
        else -> null
    }

    fun read(id: String, cache: ImageFileCache): CachedImage? {
        if (id == PLATINUM) return cache.readPlatinum()
        currencies[id]?.let { return cache.read(true, "/Lotus/Interface/Icons/StoreIcons/$it") }
        return parts[id]?.let { cache.read(false, it) }
    }
}