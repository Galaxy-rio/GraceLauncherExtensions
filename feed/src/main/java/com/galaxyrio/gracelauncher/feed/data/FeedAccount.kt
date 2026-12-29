package com.galaxyrio.gracelauncher.feed.data

data class FeedAccount(
    val id: Long,
    val name: String,
    val url: String?,
    val username: String?,
    val isFreshRss: Boolean,
    val intervalMinutes: Int,
    val wifiOnly: Boolean,
    val chargingOnly: Boolean,
    val archiveDays: Int,
    val subscriptionCount: Int,
    val articleCount: Int,
    val lastSynced: Long?,
    val lastError: String?,
) {
    val isLocal: Boolean get() = url == null
}

data class FeedSubscription(val id: Long, val title: String, val url: String)

data class FeedArticle(
    val id: Long,
    val title: String,
    val source: String,
    val author: String,
    val link: String,
    val published: Long,
    val body: String,
    val links: String,
)

class FeedException(val code: String) : Exception(code)

internal data class Source(
    val title: String, val url: String, val iconUrl: String? = null, val siteUrl: String? = null,
)
internal data class InlineImage(val position: Int, val url: String)
internal data class ArticleContent(
    val text: String, val cover: String?, val images: List<InlineImage>, val links: String = "[]",
)
internal data class Article(
    val externalId: String,
    val title: String,
    val body: String,
    val published: Long?,
    val link: String,
    val imageUrl: String?,
    val images: List<InlineImage> = emptyList(),
    val author: String = "",
    val links: String = "[]",
)
internal data class FeedSnapshot(val source: Source, val articles: List<Article>)
