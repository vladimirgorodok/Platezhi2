package ru.platezhi2.app.data.icons

import ru.platezhi2.app.R

/**
 * Локальный набор логотипов брендов.
 *
 * Знаки взяты из simple-icons (векторные, монохромные) и лежат в res/drawable.
 * Основной источник логотипа: он всегда под рукой, не требует интернета и всегда чёткий.
 * Сеть — только запасной путь для брендов, которых здесь нет.
 */
object BrandLogos {

    /** Логотип бренда: название, домены и ресурс векторного знака. */
    class Logo(val name: String, val domains: List<String>, val resId: Int)

    private val all: List<Logo> = listOf(
        Logo("GitHub", listOf("github.com"), R.drawable.brand_github),
        Logo("GitLab", listOf("gitlab.com"), R.drawable.brand_gitlab),
        Logo("Google", listOf("google.com", "google.ru", "googleapis.com", "googleusercontent.com"), R.drawable.brand_google),
        Logo("Apple", listOf("apple.com", "icloud.com", "itunes.com"), R.drawable.brand_apple),
        Logo("OpenAI", listOf("openai.com"), R.drawable.brand_openai),
        Logo("Telegram", listOf("telegram.org", "t.me"), R.drawable.brand_telegram),
        Logo("VK", listOf("vk.com", "vk.ru"), R.drawable.brand_vk),
        Logo("Amazon", listOf("amazon.com"), R.drawable.brand_amazon),
        Logo("Discord", listOf("discord.com", "discord.gg"), R.drawable.brand_discord),
        Logo("Notion", listOf("notion.so", "notion.com"), R.drawable.brand_notion),
        Logo("Figma", listOf("figma.com"), R.drawable.brand_figma),
        Logo("Docker", listOf("docker.com", "hub.docker.com"), R.drawable.brand_docker),
        Logo("Stripe", listOf("stripe.com"), R.drawable.brand_stripe),
        Logo("PayPal", listOf("paypal.com"), R.drawable.brand_paypal),
        Logo("Spotify", listOf("spotify.com"), R.drawable.brand_spotify),
        Logo("Netflix", listOf("netflix.com"), R.drawable.brand_netflix),
        Logo("YouTube", listOf("youtube.com", "youtu.be"), R.drawable.brand_youtube),
        Logo("Cloudflare", listOf("cloudflare.com"), R.drawable.brand_cloudflare),
        Logo("PostgreSQL", listOf("postgresql.org"), R.drawable.brand_postgresql),
        Logo("MongoDB", listOf("mongodb.com"), R.drawable.brand_mongodb),
        Logo("Steam", listOf("steampowered.com", "store.steampowered.com"), R.drawable.brand_steam),
        Logo("PlayStation", listOf("playstation.com"), R.drawable.brand_playstation),
        Logo("Nintendo", listOf("nintendo.com", "nintendo.ru"), R.drawable.brand_nintendo),
        Logo("Wise", listOf("wise.com"), R.drawable.brand_wise),
    )

    private val byDomain: Map<String, Logo> = buildMap {
        all.forEach { logo -> logo.domains.forEach { put(it, logo) } }
    }

    private val byName: List<Pair<String, Logo>> =
        all.map { it.name.lowercase() to it }

    /** Все логотипы. */
    val logos: List<Logo> get() = all

    /**
     * Логотип по домену.
     *
     * Поддомены тоже находятся: api.github.com → github.com.
     */
    fun forDomain(domain: String?): Logo? {
        if (domain.isNullOrBlank()) return null
        val clean = domain.substringAfter("://").substringBefore('/').lowercase()
        byDomain[clean]?.let { return it }
        return byDomain.entries
            .firstOrNull { (host, _) -> clean == host || clean.endsWith(".$host") }
            ?.value
    }

    /** Логотип по началу названия: «Гитхаб» → GitHub, «Яндекс Плюс» → Яндекс. */
    fun search(query: String): List<Logo> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return byName.filter { (name, _) -> name.startsWith(q) || q.startsWith(name) }
            .map { it.second }
    }

    /** Ближайший логотип по названию, если оно совпадает с брендом. */
    fun detect(query: String): Logo? = search(query).firstOrNull()
}
