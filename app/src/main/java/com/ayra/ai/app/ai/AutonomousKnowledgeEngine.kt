package com.ayra.ai.app.ai

import androidx.compose.runtime.Immutable
import android.content.Context
import com.ayra.ai.app.ai.plugins.GitHubPluginEngine
import com.ayra.ai.app.ai.providers.ExternalAiProviders
import com.ayra.ai.app.data.AyraPreferences
import com.ayra.ai.app.data.ChatDatabase
import com.ayra.ai.app.security.NetworkSecurityHelper
import com.ayra.ai.app.security.NetworkSecurityHelper.readBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.LinkedHashMap
import java.util.Locale

/**
 * Real-time Multi-Layer Wiki & Encyclopedic Grounding Engine:
 * 1. Surface Wiki: Live Wikipedia (bn/en) + DuckDuckGo Instant Answer API.
 * 2. Deep Web Open Academic Wiki: OpenAlex scholarly works + arXiv open research index.
 * 3. Dark Web & Overlay Network Technical Wiki: Educational protocol index via GlobalWebKnowledgeGateway.
 * Plus deterministic arithmetic evaluation.
 */
object AutonomousKnowledgeEngine {

    @Immutable
    data class WikiCitation(
        val title: String,
        val url: String,
        val layer: String
    )

    @Immutable
    data class WikiLayerResult(
        val topic: String,
        val liveNews: String = "",
        val surfaceWiki: String = "",
        val wikidataEntities: String = "",
        val ddgInstant: String = "",
        val deepAcademic: String = "",
        val pubmedArticles: String = "",
        val cveIntel: String = "",
        val liveTorNetwork: String = "",
        val darkWebTech: String = "",
        val citations: List<WikiCitation> = emptyList(),
        val isFromLiveNetwork: Boolean = false
    ) {
        fun hasAnyContent(): Boolean = listOf(
            liveNews,
            surfaceWiki,
            wikidataEntities,
            ddgInstant,
            deepAcademic,
            pubmedArticles,
            cveIntel,
            liveTorNetwork,
            darkWebTech
        ).any { it.isNotBlank() }

        fun toFormattedMarkdown(): String = buildString {
            if (liveNews.isNotBlank()) {
                append("### [LIVE NEWS & CURRENT EVENTS]\n").append(liveNews).append("\n\n")
            }
            val surface = listOf(surfaceWiki, wikidataEntities, ddgInstant).filter { it.isNotBlank() }.joinToString("\n\n")
            if (surface.isNotBlank()) {
                append("### [SURFACE WIKI — WIKIPEDIA / WIKIDATA / DDG]\n").append(surface).append("\n\n")
            }
            val deep = listOf(deepAcademic, pubmedArticles, cveIntel).filter { it.isNotBlank() }.joinToString("\n\n")
            if (deep.isNotBlank()) {
                append("### [DEEP WEB WIKI — OPENALEX / ARXIV / PUBMED / CVE]\n").append(deep).append("\n\n")
            }
            val dark = listOf(liveTorNetwork, darkWebTech).filter { it.isNotBlank() }.joinToString("\n\n")
            if (dark.isNotBlank()) {
                append("### [DARK WEB & OVERLAY NETWORK TECHNICAL WIKI]\n").append(dark).append("\n\n")
            }
            if (citations.isNotEmpty()) {
                append("### [VERIFIED LIVE SOURCES]\n")
                citations.distinctBy { it.url }.forEach { cit ->
                    append("• [${cit.title}](${cit.url}) (${cit.layer})\n")
                }
                append("\n")
            }
        }.trim()
    }

    data class CachedWikiLookupResult(
        val wikiResult: WikiLayerResult,
        val vectorHits: List<com.ayra.ai.app.ai.rag.VectorSearchHit> = emptyList(),
        val usedOfflineVectorCache: Boolean = false,
        val cachedNewSourcesCount: Int = 0
    )

    private data class TimedWikiEntry(val value: String, val timestampMs: Long)
    private const val MAX_CACHE_ENTRIES = 250
    private const val WIKI_CACHE_TTL_MS = 10 * 60 * 1000L
    private val cacheLock = Any()
    private val knowledgeCache = object : LinkedHashMap<String, TimedWikiEntry>(MAX_CACHE_ENTRIES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TimedWikiEntry>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }
    private val CVE_ID_REGEX = Regex("CVE-\\d{4}-\\d{4,7}", RegexOption.IGNORE_CASE)

    private val STOP_WORDS_EN_REGEX = Regex("(?i)^(why does|why is|why do|what is|what are|what was|how does|how to|who is|who are|who was|where is|when did|explain|tell me about|tell me|meaning of|definition of)\\s+")
    private val TEMPORAL_NOISE_EN_REGEX = Regex("(?i)\\b(at present|right now|currently|nowadays|please|currently holding)\\b")
    private val EN_FILLER_WORDS = setOf("the", "a", "an", "is", "are", "was", "were", "of", "in", "on", "at", "for", "to", "about", "present")
    private val STOP_WORDS_BN_REGEX = Regex("\\b(কেন|কীভাবে|কিভাবে|কোথায়|কখন|কেমন|কার|কোনটি|কী|কি|বলুন|বলো তো|বলো|সম্পর্কে|জানাও|ব্যাখ্যা করো|দেখা যায়|দেখায়|হয়|হলো|কাকে বলে|অর্থ কি|নাম কি|কারণে|বর্তমানে|এখন)\\b")
    private val PUNCTUATION_REGEX = Regex("[?।!.,:;]")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val MATH_REGEX = Regex("^(\\d+(?:\\.\\d+)?)\\s*([+\\-*/xX×÷^%]|যোগ|বিয়োগ|গুণ|ভাগ)\\s*(\\d+(?:\\.\\d+)?)$")
    private val USER_AGENT = "AyraAiAssistant/3.2 (Linux; Android 14; Mobile; https://ayra-ai.app/assistant)"

    private fun executeGet(
        httpClient: OkHttpClient,
        req: Request,
        isTestOverride: Boolean
    ): Response {
        val url = req.url.toString()
        return if (!isTestOverride && url.startsWith("https://", ignoreCase = true)) {
            NetworkSecurityHelper.executePublicHttpsWithValidatedRedirects(
                client = httpClient,
                initialRequest = req
            )
        } else {
            httpClient.newCall(req).execute()
        }
    }

    internal fun getCache(key: String): String? = synchronized(cacheLock) {
        val entry = knowledgeCache[key] ?: return@synchronized null
        if (System.currentTimeMillis() - entry.timestampMs > WIKI_CACHE_TTL_MS) {
            knowledgeCache.remove(key)
            return@synchronized null
        }
        entry.value
    }

    internal fun putCache(key: String, value: String) {
        if (value.isBlank()) return
        synchronized(cacheLock) {
            knowledgeCache[key] = TimedWikiEntry(value, System.currentTimeMillis())
        }
    }

    internal fun cacheSizeForTests(): Int = synchronized(cacheLock) {
        knowledgeCache.size
    }

    internal fun clearCacheForTests() {
        synchronized(cacheLock) {
            knowledgeCache.clear()
        }
    }

    /**
     * Multi-Layer Parallel Wiki Lookup (Surface Wiki + Deep Web Academic Wiki + Dark Web / Overlay Network Technical Wiki).
     * Never blocks chat: runs in parallel under [supervisorScope] with tight per-source timeouts.
     */
    suspend fun queryMultiLayerWiki(
        prompt: String,
        isBengali: Boolean,
        httpClient: OkHttpClient = ExternalAiProviders.sharedFastWebClient,
        wikipediaBaseUrl: String? = null,
        ddgBaseUrl: String? = null,
        openAlexBaseUrl: String? = null,
        arxivBaseUrl: String? = null
    ): String = supervisorScope {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.length < 3) return@supervisorScope ""

        val topic = extractTopicKeyword(cleanPrompt).ifBlank { cleanPrompt }
        val isTimeSensitive = com.ayra.ai.app.ai.providers.ProviderPool.isTimeSensitiveQuery(cleanPrompt)
        val cacheKey = "multi:${if (isBengali) "bn" else "en"}:${topic.lowercase(Locale.ROOT)}"
        if (!isTimeSensitive) {
            getCache(cacheKey)?.let { return@supervisorScope it }
        }

        val isDarkOrDeep = GlobalWebKnowledgeGateway.isDarkWebOrNetworkSecurityQuery(cleanPrompt)
        val wantsDeepAcademic = isDarkOrDeep || isAcademicOrTechnicalQuery(cleanPrompt)
        val wantsLiveNews = isTimeSensitive || isNewsOrEventQuery(cleanPrompt)

        val newsDeferred = async(Dispatchers.IO) {
            if (!wantsLiveNews) return@async ""
            withTimeoutOrNull(7200L) {
                val (combinedNews, _) = fetchLiveNewsAndCurrentEvents(
                    query = cleanPrompt,
                    isBengali = isBengali,
                    httpClient = httpClient
                )
                combinedNews
            } ?: ""
        }

        val lowerPrompt = cleanPrompt.lowercase(Locale.ROOT)
        val explicitWikiRequest = lowerPrompt.contains("wiki") || lowerPrompt.contains("উইকি")
        val includeEncyclopediaFallback = !wantsLiveNews || explicitWikiRequest

        val wikiDeferred = async(Dispatchers.IO) {
            if (!includeEncyclopediaFallback) return@async ""
            withTimeoutOrNull(4500L) {
                queryLiveWebKnowledge(cleanPrompt, isBengali, httpClient, wikipediaBaseUrl)
            } ?: ""
        }

        val ddgDeferred = async(Dispatchers.IO) {
            if (!includeEncyclopediaFallback) return@async ""
            withTimeoutOrNull(3800L) {
                fetchDuckDuckGoInstantAnswer(topic, httpClient, ddgBaseUrl)
            } ?: ""
        }

        val deepAcademicDeferred = async(Dispatchers.IO) {
            if (!wantsDeepAcademic) return@async ""
            withTimeoutOrNull(2400L) {
                val oa = fetchOpenAlexResearch(topic, httpClient, openAlexBaseUrl)
                val ax = if (oa.isBlank() || cleanPrompt.lowercase().contains("arxiv") || cleanPrompt.lowercase().contains("paper")) {
                    fetchArxivPreprints(topic, httpClient, arxivBaseUrl)
                } else ""
                val cr = if (oa.isBlank() || cleanPrompt.lowercase().contains("doi") || cleanPrompt.lowercase().contains("journal") || cleanPrompt.lowercase().contains("citation")) {
                    fetchCrossRefResearch(topic, httpClient)
                } else ""
                listOf(oa, ax, cr).filter { it.isNotBlank() }.joinToString("\n\n")
            } ?: ""
        }

        val darkTechDeferred = async(Dispatchers.IO) {
            if (isDarkOrDeep) {
                GlobalWebKnowledgeGateway.synthesizeGlobalNetworkKnowledge(
                    prompt = cleanPrompt,
                    isBengali = isBengali,
                    isGfMode = false
                )
            } else ""
        }

        val newsText = newsDeferred.await()
        val wikiText = wikiDeferred.await()
        val ddgText = ddgDeferred.await()
        val academicText = deepAcademicDeferred.await()
        val darkTechText = darkTechDeferred.await()

        val assembled = buildString {
            if (newsText.isNotBlank()) {
                val guardedNews = com.ayra.ai.app.security.AiToolSecurityGuard.inspectAndWrapUntrustedData(
                    context = null,
                    sourceLabel = "live_news_multi",
                    rawContent = newsText.take(4800)
                ).wrappedUntrustedContent
                append("### [LIVE NEWS, WEATHER, MARKETS & CURRENT EVENTS — GOOGLE / BING / GDELT / OPEN-METEO]\n")
                append(guardedNews).append("\n\n")
            }
            if (wikiText.isNotBlank()) {
                append("### [SURFACE WIKI — WIKIPEDIA]\n")
                append(wikiText.take(1200)).append("\n\n")
            }
            if (ddgText.isNotBlank()) {
                append("### [LIVE INSTANT KNOWLEDGE — DUCKDUCKGO]\n")
                append(ddgText.take(700)).append("\n\n")
            }
            if (academicText.isNotBlank()) {
                append("### [DEEP WEB ACADEMIC WIKI — OPENALEX / ARXIV]\n")
                append(academicText.take(1000)).append("\n\n")
            }
            if (darkTechText.isNotBlank()) {
                append("### [DARK WEB & OVERLAY NETWORK TECHNICAL WIKI]\n")
                append(darkTechText.take(1400)).append("\n\n")
            }
        }.trim()

        if (!isTimeSensitive && assembled.isNotBlank() && wikipediaBaseUrl == null && ddgBaseUrl == null && openAlexBaseUrl == null && arxivBaseUrl == null) {
            putCache(cacheKey, assembled)
        }
        assembled
    }

    suspend fun queryMultiLayerWikiWithVectorCache(
        context: Context,
        prompt: String,
        isBengali: Boolean,
        layerFilter: String? = null,
        offlineOnlyOverride: Boolean? = null,
        forceAllLayers: Boolean = false,
        httpClient: OkHttpClient = ExternalAiProviders.sharedFastWebClient,
        vectorRepoOverride: com.ayra.ai.app.ai.rag.VectorKnowledgeRepository? = null,
        wikipediaBaseUrl: String? = null,
        ddgBaseUrl: String? = null,
        openAlexBaseUrl: String? = null,
        arxivBaseUrl: String? = null,
        wikidataBaseUrl: String? = null,
        pubmedBaseUrl: String? = null,
        cveBaseUrl: String? = null,
        onionooBaseUrl: String? = null
    ): CachedWikiLookupResult = withContext(Dispatchers.IO) {
        val cleanPrompt = prompt.trim()
        val topic = extractTopicKeyword(cleanPrompt).ifBlank { cleanPrompt }
        val vectorRepo = vectorRepoOverride ?: com.ayra.ai.app.ai.rag.VectorKnowledgeRepository(
            ChatDatabase.getDatabase(context).vectorKnowledgeDao(),
            context
        )
        vectorRepo.ensureSeeded()

        val localOnly = offlineOnlyOverride ?: AyraPreferences.isLocalOnlyAiModeEnabled(context)
        if (localOnly || cleanPrompt.length < 2) {
            val hits = vectorRepo.search(cleanPrompt.ifBlank { topic }, layerFilter = layerFilter, topK = 6)
            val offlineWiki = vectorRepo.searchAsWikiLayerResult(cleanPrompt.ifBlank { topic }, layerFilter = layerFilter, topK = 6)
            return@withContext CachedWikiLookupResult(
                wikiResult = offlineWiki,
                vectorHits = hits,
                usedOfflineVectorCache = true,
                cachedNewSourcesCount = 0
            )
        }

        val liveResult = queryMultiLayerWikiStructured(
            prompt = cleanPrompt,
            isBengali = isBengali,
            layerFilter = layerFilter,
            forceAllLayers = forceAllLayers,
            httpClient = httpClient,
            wikipediaBaseUrl = wikipediaBaseUrl,
            ddgBaseUrl = ddgBaseUrl,
            openAlexBaseUrl = openAlexBaseUrl,
            arxivBaseUrl = arxivBaseUrl,
            wikidataBaseUrl = wikidataBaseUrl,
            pubmedBaseUrl = pubmedBaseUrl,
            cveBaseUrl = cveBaseUrl,
            onionooBaseUrl = onionooBaseUrl
        )

        if (liveResult.isFromLiveNetwork && liveResult.hasAnyContent()) {
            val cachedCount = try {
                vectorRepo.cacheWikiLayerResult(liveResult, if (isBengali) "bn" else "en")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.d("AutonomousKnowledge", "Vector cache write skipped: ${e.message}")
                0
            }
            val hits = vectorRepo.search(cleanPrompt, layerFilter = layerFilter, topK = 6)
            return@withContext CachedWikiLookupResult(
                wikiResult = liveResult,
                vectorHits = hits,
                usedOfflineVectorCache = false,
                cachedNewSourcesCount = cachedCount
            )
        }

        val hits = vectorRepo.search(cleanPrompt, layerFilter = layerFilter, topK = 6)
        val offlineWiki = vectorRepo.searchAsWikiLayerResult(cleanPrompt, layerFilter = layerFilter, topK = 6)
        CachedWikiLookupResult(
            wikiResult = if (offlineWiki.hasAnyContent()) offlineWiki else liveResult,
            vectorHits = hits,
            usedOfflineVectorCache = true,
            cachedNewSourcesCount = 0
        )
    }

    suspend fun queryMultiLayerWikiStructured(
        prompt: String,
        isBengali: Boolean,
        layerFilter: String? = null,
        forceAllLayers: Boolean = false,
        httpClient: OkHttpClient = ExternalAiProviders.sharedFastWebClient,
        wikipediaBaseUrl: String? = null,
        ddgBaseUrl: String? = null,
        openAlexBaseUrl: String? = null,
        arxivBaseUrl: String? = null,
        wikidataBaseUrl: String? = null,
        pubmedBaseUrl: String? = null,
        cveBaseUrl: String? = null,
        onionooBaseUrl: String? = null
    ): WikiLayerResult = supervisorScope {
        val cleanPrompt = prompt.trim()
        val topic = extractTopicKeyword(cleanPrompt).ifBlank { cleanPrompt }
        val isTimeSensitive = com.ayra.ai.app.ai.providers.ProviderPool.isTimeSensitiveQuery(cleanPrompt)
        val wantsLiveNews = layerFilter == "LIVE_NEWS" || (layerFilter == null && (isTimeSensitive || isNewsOrEventQuery(cleanPrompt) || forceAllLayers))
        val isDarkOrDeep = forceAllLayers || GlobalWebKnowledgeGateway.isDarkWebOrNetworkSecurityQuery(cleanPrompt)
        val wantsDeepAcademic = forceAllLayers || isDarkOrDeep || isAcademicOrTechnicalQuery(cleanPrompt)
        val explicitWikiRequest = cleanPrompt.contains("wiki", ignoreCase = true) ||
            cleanPrompt.contains("উইকি") ||
            layerFilter == "SURFACE_WIKI"
        val wantSurface = (layerFilter == null || layerFilter == "SURFACE_WIKI") &&
            (!isTimeSensitive || forceAllLayers || explicitWikiRequest)
        val wantDeep = layerFilter == null || layerFilter == "DEEP_WEB"
        val wantDark = layerFilter == null || layerFilter == "DARK_WEB"
        val cveMatch = CVE_ID_REGEX.find(cleanPrompt)?.value?.uppercase(Locale.ROOT)

        val newsDef = async(Dispatchers.IO) {
            if (!wantsLiveNews) return@async Pair("", emptyList<WikiCitation>())
            withTimeoutOrNull(7200L) {
                fetchLiveNewsAndCurrentEvents(cleanPrompt, isBengali, httpClient)
            } ?: Pair("", emptyList())
        }
        val wikiDef = async(Dispatchers.IO) {
            if (!wantSurface) return@async ""
            withTimeoutOrNull(4500L) { queryLiveWebKnowledge(cleanPrompt, isBengali, httpClient, wikipediaBaseUrl) } ?: ""
        }
        val wikidataDef = async(Dispatchers.IO) {
            if (!wantSurface) return@async Pair("", emptyList<WikiCitation>())
            withTimeoutOrNull(3200L) { fetchWikidataEntities(topic, isBengali, httpClient, wikidataBaseUrl) }
                ?: Pair("", emptyList())
        }
        val ddgDef = async(Dispatchers.IO) {
            if (!wantSurface) return@async ""
            withTimeoutOrNull(3800L) { fetchDuckDuckGoInstantAnswer(topic, httpClient, ddgBaseUrl) } ?: ""
        }
        val deepAcademicDef = async(Dispatchers.IO) {
            if (!wantDeep || !wantsDeepAcademic) return@async ""
            withTimeoutOrNull(2200L) {
                val oa = fetchOpenAlexResearch(topic, httpClient, openAlexBaseUrl)
                val ax = fetchArxivPreprints(topic, httpClient, arxivBaseUrl)
                val cr = if (oa.isBlank() && openAlexBaseUrl == null) fetchCrossRefResearch(topic, httpClient) else ""
                listOf(oa, ax, cr).filter { it.isNotBlank() }.joinToString("\n\n")
            } ?: ""
        }
        val pubmedDef = async(Dispatchers.IO) {
            if (!wantDeep || !wantsDeepAcademic) return@async Pair("", emptyList<WikiCitation>())
            withTimeoutOrNull(1800L) { fetchPubMedResearch(topic, httpClient, pubmedBaseUrl) }
                ?: Pair("", emptyList())
        }
        val cveDef = async(Dispatchers.IO) {
            if (!wantDeep || (cveMatch == null && !forceAllLayers && !cleanPrompt.contains("cve", true))) {
                return@async Pair("", emptyList<WikiCitation>())
            }
            withTimeoutOrNull(2000L) { fetchCveIntelligence(cveMatch, topic, httpClient, cveBaseUrl) }
                ?: Pair("", emptyList())
        }
        val onionooDef = async(Dispatchers.IO) {
            if (!wantDark || (!isDarkOrDeep && !forceAllLayers)) return@async Pair("", null)
            withTimeoutOrNull(2000L) { fetchTorOnionooTelemetry(topic, httpClient, onionooBaseUrl) }
                ?: Pair("", null)
        }
        val darkTechDef = async(Dispatchers.IO) {
            if (!wantDark || !isDarkOrDeep) return@async ""
            GlobalWebKnowledgeGateway.synthesizeGlobalNetworkKnowledge(cleanPrompt, isBengali, isGfMode = false)
        }

        val (liveNews, liveNewsCits) = newsDef.await()
        val surfaceWiki = wikiDef.await()
        val (wikidataEntities, wikidataCits) = wikidataDef.await()
        val ddgInstant = ddgDef.await()
        val deepAcademic = deepAcademicDef.await()
        val (pubmedArticles, pubmedCits) = pubmedDef.await()
        val (cveIntel, cveCits) = cveDef.await()
        val (liveTorNetwork, onionCit) = onionooDef.await()
        val darkWebTech = darkTechDef.await()

        val citations = buildList {
            addAll(liveNewsCits)
            if (surfaceWiki.isNotBlank()) {
                val lang = if (isBengali) "bn" else "en"
                add(WikiCitation("Wikipedia: $topic", "https://$lang.wikipedia.org/wiki/${URLEncoder.encode(topic.replace(" ", "_"), "UTF-8")}", "Surface Wiki"))
            }
            addAll(wikidataCits)
            if (deepAcademic.isNotBlank()) {
                add(WikiCitation("OpenAlex / arXiv: $topic", "https://openalex.org/works?search=${URLEncoder.encode(topic, "UTF-8")}", "Deep Web Academic"))
            }
            addAll(pubmedCits)
            addAll(cveCits)
            if (onionCit != null) add(onionCit)
        }

        val liveHit = listOf(liveNews, surfaceWiki, wikidataEntities, ddgInstant, deepAcademic, pubmedArticles, cveIntel, liveTorNetwork)
            .any { it.isNotBlank() }

        WikiLayerResult(
            topic = topic,
            liveNews = liveNews,
            surfaceWiki = surfaceWiki,
            wikidataEntities = wikidataEntities,
            ddgInstant = ddgInstant,
            deepAcademic = deepAcademic,
            pubmedArticles = pubmedArticles,
            cveIntel = cveIntel,
            liveTorNetwork = liveTorNetwork,
            darkWebTech = darkWebTech,
            citations = citations,
            isFromLiveNetwork = liveHit
        )
    }

    internal fun isNewsOrEventQuery(prompt: String): Boolean {
        val lower = prompt.lowercase(Locale.ROOT)
        val cues = listOf(
            "news", "headline", "headlines", "breaking", "live", "today", "today's", "latest", "recent",
            "report", "reports", "current affairs", "trending", "viral", "what happened",
            "just now", "moments ago", "minute ago", "minutes ago", "min age", "minute age",
            "update", "release", "election", "score", "match", "price", "crypto", "stock", "share market",
            "nifty", "sensex", "gold rate", "petrol", "diesel", "war", "budget",
            "hacker news", "tech news", "world news", "weather", "forecast", "temperature", "rain", "aqi",
            "cricket", "football", "ipl", "points table",
            "bitcoin", "ethereum", "solana", "exchange rate", "forex", "dollar", "taka", "rupee",
            "gold price", "khobor", "khabar", "ajke", "ajker", "aaj", "aajker", "ei matro", "ektu age",
            "samprotik", "bortoman", "bortomane", "taza", "desh bidesher", "abohawa", "ki holo", "sonar dam",
            "খবর", "সংবাদ", "সর্বশেষ", "সাম্প্রতিক", "আজকের", "আজকে", "আজ", "এইমাত্র", "এখনই", "একটু আগে",
            "মিনিট আগে", "খেলা", "স্কোর", "আপডেট", "দাম", "দর", "রেট", "বিটকয়েন", "ডলার", "টাকা",
            "রিপোর্ট", "ঘটনা", "তাজা", "সদ্য", "আবহাওয়া", "আবহাওয়া", "তাপমাত্রা", "বৃষ্টি", "যুদ্ধ", "বাজেট"
        )
        return cues.any { lower.contains(it) } || isWeatherQuery(prompt) || isMarketOrRateQuery(prompt)
    }

    internal fun isWeatherQuery(prompt: String): Boolean {
        val lower = prompt.lowercase(Locale.ROOT)
        val cues = listOf(
            "weather", "forecast", "temperature", "rain", "humidity", "wind speed", "cyclone", "storm",
            "aqi", "air quality", "abohawa", "brishti", "tapmatra",
            "আবহাওয়া", "আবহাওয়া", "তাপমাত্রা", "বৃষ্টি", "ঝড়", "ঘূর্ণিঝড়", "বাতাস"
        )
        return cues.any { lower.contains(it) }
    }

    internal fun isMarketOrRateQuery(prompt: String): Boolean {
        val lower = prompt.lowercase(Locale.ROOT)
        val cryptoOrFxCues = listOf(
            "bitcoin", "btc", "ethereum", "eth", "solana", "sol", "dogecoin", "doge", "xrp",
            "crypto", "exchange rate", "forex", "dollar rate", "usd to", "eur to", "gbp to",
            "inr to", "bdt", "taka rate", "rupee rate", "currency rate", "gold rate", "gold price",
            "sonar dam", "সোনার দাম", "সোনা দাম", "বিটকয়েন", "ইথেরিয়াম", "ক্রিপ্টো", "ডলার রেট", "ডলারের দাম", "টাকার রেট"
        )
        if (cryptoOrFxCues.any { lower.contains(it) }) return true
        val hasCurrencyWord = listOf("usd", "dollar", "eur", "euro", "gbp", "inr", "rupee", "taka", "bdt", "gold", "xau", "সোনা", "ডলার", "টাকা", "রুপি")
            .any { lower.contains(it) }
        val hasPriceWord = listOf("price", "rate", "value", "today", "now", "dam", "koto", "দাম", "দর", "রেট", "কত")
            .any { lower.contains(it) }
        return hasCurrencyWord && hasPriceWord
    }

    internal fun extractNewsSearchQuery(prompt: String, isBengali: Boolean): String {
        var cleaned = " " + prompt.trim()
            .replace(Regex("[?!।.,:;\"'()\\[\\]]"), " ") + " "
        val subHourNoiseRegex = Regex("(?i)\\b\\d+\\s*(sec|secs|second|seconds|min|mins|minute|minutes|hr|hrs|hour|hours)\\s*(ago|back|before|age)\\b")
        val bnSubHourNoiseRegex = Regex("\\d+\\s*(সেকেন্ড|মিনিট|ঘণ্টা|ঘন্টা)\\s*(আগে|পূর্বে)")
        val fillerRegex = Regex(
            "(?i)\\b(please|tell|me|what|are|is|was|happened|the|today|todays|today's|latest|breaking|news|headlines|headline|current|affairs|recent|developments|live|updates|update|report|reports|trending|give|show|about|in|on|for|of|just|now|moments|ago|right|real|time|realtime|ajke|ajker|aaj|aajker|khobor|khabar|ki|holo|bolo|bolun|janao|dao|daw|din|ekhon|ekhoni|desh|bidesher|samprotik|taza|bortoman|bortomane|ei|matro|ektu|age|min|minute|sec|muhurte|aajka|taaza|abhi)\\b"
        )
        val bnFillerRegex = Regex("(?<=\\s)(আজ|আজকে|আজকের|খবর|সংবাদ|সর্বশেষ|সাম্প্রতিক|রিপোর্ট|ঘটনা|তাজা|সদ্য|এইমাত্র|এখনই|একটু|আগে|কিছুক্ষণ|মিনিট|সেকেন্ড|বিস্তারিত|দেশ|বিদেশের|দাও|দিন|বলো|বলুন|দেখি|কি|কী|জানান|জানাও|বর্তমান|এখন)(?=\\s)")
        cleaned = subHourNoiseRegex.replace(cleaned, " ")
        cleaned = bnSubHourNoiseRegex.replace(cleaned, " ")
        cleaned = fillerRegex.replace(cleaned, " ")
        cleaned = bnFillerRegex.replace(cleaned, " ")
        val mapped = cleaned.split(WHITESPACE_REGEX)
            .map { it.trim() }
            .filter { it.length > 1 }
            .map { tok ->
                when (tok.lowercase(Locale.ROOT)) {
                    "bharat", "varot", "bharot", "ভারতের", "ভারত" -> if (isBengali) "ভারত" else "India"
                    "bangladesh", "বাংলাদেশের", "বাংলাদেশ" -> if (isBengali) "বাংলাদেশ" else "Bangladesh"
                    "poschimbongo", "paschimbanga", "পশ্চিমবঙ্গের", "পশ্চিমবঙ্গ" -> if (isBengali) "পশ্চিমবঙ্গ" else "West Bengal"
                    "kolkata", "কলকাতার", "কলকাতা" -> if (isBengali) "কলকাতা" else "Kolkata"
                    "dhaka", "ঢাকার", "ঢাকা" -> if (isBengali) "ঢাকা" else "Dhaka"
                    "delhi", "দিল্লির", "দিল্লি" -> if (isBengali) "দিল্লি" else "Delhi"
                    "মুম্বাই", "mumbai" -> if (isBengali) "মুম্বাই" else "Mumbai"
                    "আমেরিকা", "যুক্তরাষ্ট্র" -> if (isBengali) tok else "USA"
                    "ইরান" -> if (isBengali) "ইরান" else "Iran"
                    "ইসরায়েল", "ইজরায়েল", "ইসরায়েল" -> if (isBengali) tok else "Israel"
                    "গাজা" -> if (isBengali) "গাজা" else "Gaza"
                    "ইউক্রেন" -> if (isBengali) "ইউক্রেন" else "Ukraine"
                    "রাশিয়া", "রাশিয়া" -> if (isBengali) tok else "Russia"
                    "ট্রাম্প" -> if (isBengali) "ট্রাম্প" else "Trump"
                    "মোদী", "মোদি" -> if (isBengali) tok else "Modi"
                    "মমতা" -> if (isBengali) "মমতা" else "Mamata Banerjee"
                    "ইউনূস" -> if (isBengali) "ইউনূস" else "Yunus"
                    "নির্বাচন" -> if (isBengali) "নির্বাচন" else "election"
                    "ক্রিকেট" -> if (isBengali) "ক্রিকেট" else "cricket"
                    "ফুটবল" -> if (isBengali) "ফুটবল" else "football"
                    "আইপিএল" -> if (isBengali) "আইপিএল" else "IPL"
                    "বিশ্বকাপ" -> if (isBengali) "বিশ্বকাপ" else "World Cup"
                    "বিটকয়েন" -> if (isBengali) "বিটকয়েন" else "Bitcoin"
                    "সোনা", "sonar" -> if (isBengali) "সোনা" else "gold price"
                    "তেল" -> if (isBengali) "তেল" else "oil price"
                    "khela" -> if (isBengali) "খেলা ক্রিকেট" else "sports cricket"
                    "rajniti" -> if (isBengali) "রাজনীতি" else "politics"
                    "biggan", "projukti" -> if (isBengali) "বিজ্ঞান প্রযুক্তি" else "science technology"
                    "abohawa", "আবহাওয়া", "আবহাওয়া" -> if (isBengali) "আবহাওয়া" else "weather forecast"
                    "bajar", "dam" -> "market price"
                    else -> tok
                }
            }
            .distinct()
            .take(5)
        return mapped.joinToString(" ").trim()
    }

    internal suspend fun fetchLiveNewsAndCurrentEvents(
        query: String,
        isBengali: Boolean,
        httpClient: OkHttpClient = ExternalAiProviders.sharedFastWebClient,
        googleNewsBaseUrlOverride: String? = null,
        bingNewsBaseUrlOverride: String? = null,
        hnBaseUrlOverride: String? = null,
        gdeltBaseUrlOverride: String? = null,
        wikimediaBaseUrlOverride: String? = null,
        geoBaseUrlOverride: String? = null,
        forecastBaseUrlOverride: String? = null,
        coingeckoBaseUrlOverride: String? = null,
        frankfurterBaseUrlOverride: String? = null,
        erApiBaseUrlOverride: String? = null,
        allowArticleBodyFetch: Boolean = true,
        articleTestOverride: Boolean = false
    ): Pair<String, List<WikiCitation>> = supervisorScope {
        val normalizedLatinQuery = extractNewsSearchQuery(query, isBengali = false)
            .ifBlank { extractTopicKeyword(query) }
            .ifBlank { "world headlines" }

        val gnJob = async(Dispatchers.IO) {
            runCatching { fetchGoogleNewsRss(query, isBengali, httpClient, googleNewsBaseUrlOverride) }
                .getOrDefault(Pair("", emptyList()))
        }
        val bingJob = async(Dispatchers.IO) {
            runCatching { fetchBingNewsRss(query, isBengali, httpClient, bingNewsBaseUrlOverride) }
                .getOrDefault(Pair("", emptyList()))
        }
        val weatherJob = async(Dispatchers.IO) {
            if (!isWeatherQuery(query)) return@async Pair("", emptyList<WikiCitation>())
            runCatching { fetchLiveWeatherOpenMeteo(query, isBengali, httpClient, geoBaseUrlOverride, forecastBaseUrlOverride) }
                .getOrDefault(Pair("", emptyList()))
        }
        val marketJob = async(Dispatchers.IO) {
            if (!isMarketOrRateQuery(query)) return@async Pair("", emptyList<WikiCitation>())
            runCatching { fetchLiveMarketRates(query, httpClient, coingeckoBaseUrlOverride, frankfurterBaseUrlOverride, erApiBaseUrlOverride) }
                .getOrDefault(Pair("", emptyList()))
        }
        val gdeltJob = async(Dispatchers.IO) {
            runCatching { fetchGdeltLiveNews(normalizedLatinQuery, httpClient, gdeltBaseUrlOverride) }
                .getOrDefault(Pair("", emptyList()))
        }
        val wmJob = async(Dispatchers.IO) {
            runCatching { fetchWikimediaCurrentEvents(normalizedLatinQuery, httpClient, wikimediaBaseUrlOverride) }
                .getOrDefault(Pair("", emptyList()))
        }
        val hnQuery = extractNewsSearchQuery(query, isBengali).ifBlank { extractTopicKeyword(query) }.ifBlank { "AI technology" }
        val hnJob = async(Dispatchers.IO) {
            runCatching { fetchHackerNewsAlgolia(hnQuery, httpClient, hnBaseUrlOverride) }
                .getOrDefault(Pair("", emptyList()))
        }

        val (weatherText, weatherCits) = weatherJob.await()
        val (marketText, marketCits) = marketJob.await()
        val (bingText, bingCits) = bingJob.await()
        val (gnText, gnCits) = gnJob.await()
        val (gdeltText, gdeltCits) = gdeltJob.await()
        val (wmText, wmCits) = wmJob.await()
        val (hnText, hnCits) = hnJob.await()

        val allCits = (weatherCits + marketCits + bingCits + gnCits + gdeltCits + wmCits + hnCits)
        val directArticleUrls = (bingCits + gdeltCits + hnCits)
            .map { it.url.trim() }
            .filter { url ->
                (url.startsWith("https://", ignoreCase = true) || (articleTestOverride && url.startsWith("http://", ignoreCase = true))) &&
                    !url.contains("news.google.com/rss/articles", ignoreCase = true) &&
                    !url.contains("bing.com/news/apiclick", ignoreCase = true)
            }
            .distinctBy { raw -> runCatching { java.net.URI(raw).host.orEmpty() + java.net.URI(raw).path.orEmpty() }.getOrDefault(raw) }
            .take(2)

        val articleBodyText = if (allowArticleBodyFetch && directArticleUrls.isNotEmpty() && weatherText.isBlank() && marketText.isBlank()) {
            withTimeoutOrNull(2000L) {
                fetchTopLiveArticleSnippets(
                    urls = directArticleUrls,
                    httpClient = httpClient,
                    isTestOverride = articleTestOverride
                )
            }.orEmpty()
        } else {
            ""
        }

        val combinedText = listOf(weatherText, marketText, bingText, gnText, gdeltText, wmText, hnText, articleBodyText)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        Pair(combinedText, allCits)
    }

    private data class RssItemRecord(
        val title: String,
        val link: String,
        val meta: String,
        val pubMillis: Long
    )

    internal fun parseRssPubDateMillis(rawDate: String): Long {
        val clean = rawDate.trim()
        if (clean.isBlank()) return 0L
        return runCatching { ZonedDateTime.parse(clean, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(clean).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.parse(clean).toEpochMilli() }.getOrNull()
            ?: 0L
    }

    internal fun formatRelativeAgeBadge(pubMillis: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (pubMillis <= 0L) return ""
        val deltaSec = ((nowMs - pubMillis) / 1000L).coerceAtLeast(0L)
        return when {
            deltaSec < 60L -> "JUST NOW"
            deltaSec < 3600L -> "${deltaSec / 60L}m ago"
            deltaSec < 86_400L -> "${deltaSec / 3600L}h ago"
            else -> "${deltaSec / 86_400L}d ago"
        }
    }

    internal fun unwrapBingNewsUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (!trimmed.contains("bing.com/news/apiclick", ignoreCase = true)) return trimmed
        val match = Regex("[?&]url=([^&]+)").find(trimmed) ?: return trimmed
        val decoded = runCatching { URLDecoder.decode(match.groupValues[1], "UTF-8") }.getOrDefault(trimmed).trim()
        return if (decoded.startsWith("https://", ignoreCase = true) || decoded.startsWith("http://", ignoreCase = true)) {
            decoded
        } else {
            trimmed
        }
    }

    private fun parseRssItemsXml(xmlBody: String, unwrapBingUrl: Boolean): List<RssItemRecord> {
        fun buildRecord(title: String, link: String, dateStr: String, descHtml: String, sourceTag: String): RssItemRecord? {
            val safeTitle = com.ayra.ai.app.security.AiToolSecurityGuard.normalizeForInspection(
                decodeHtmlEntities(title)
            ).replace(WHITESPACE_REGEX, " ").trim()
            val cleanLinkRaw = decodeHtmlEntities(link).trim()
            val safeLink = if (unwrapBingUrl) unwrapBingNewsUrl(cleanLinkRaw) else cleanLinkRaw
            if (safeTitle.isBlank() || (!safeLink.startsWith("https://") && !safeLink.startsWith("http://"))) {
                return null
            }
            val safeDate = com.ayra.ai.app.security.AiToolSecurityGuard.normalizeForInspection(dateStr)
                .replace(WHITESPACE_REGEX, " ").trim()
            val pubMillis = parseRssPubDateMillis(safeDate)
            val ageBadge = formatRelativeAgeBadge(pubMillis)
            val safeSource = com.ayra.ai.app.security.AiToolSecurityGuard.normalizeForInspection(sourceTag)
                .replace(WHITESPACE_REGEX, " ").trim()
            val plainDesc = com.ayra.ai.app.security.AiToolSecurityGuard.normalizeForInspection(
                decodeHtmlEntities(descHtml).replace(Regex("<[^>]+>"), " ")
            ).replace(WHITESPACE_REGEX, " ").trim().take(200)
            val meta = buildString {
                val timeParts = listOf(ageBadge, safeSource, safeDate).filter { it.isNotBlank() }
                if (timeParts.isNotEmpty()) append("(").append(timeParts.joinToString(" • ")).append(")")
                if (plainDesc.isNotBlank() && !plainDesc.equals(safeTitle, ignoreCase = true)) {
                    if (isNotEmpty()) append(" ")
                    append("— ").append(plainDesc)
                }
            }
            return RssItemRecord(safeTitle, safeLink, meta, pubMillis)
        }

        fun parseRssRegexFallback(): List<RssItemRecord> {
            val out = mutableListOf<RssItemRecord>()
            val itemRegex = Regex("(?is)<item[^>]*>(.*?)</item>")
            fun extractTag(block: String, tag: String): String {
                val m = Regex("(?is)<$tag[^>]*>(.*?)</$tag>").find(block) ?: return ""
                return m.groupValues[1]
                    .replace(Regex("^\\s*<!\\[CDATA\\["), "")
                    .replace(Regex("]]>\\s*$"), "")
                    .trim()
            }
            for (m in itemRegex.findAll(xmlBody)) {
                if (out.size >= 24) break
                val block = m.groupValues[1]
                buildRecord(
                    title = extractTag(block, "title"),
                    link = extractTag(block, "link"),
                    dateStr = extractTag(block, "pubDate"),
                    descHtml = extractTag(block, "description"),
                    sourceTag = extractTag(block, "(?:News:Source|source)")
                )?.let { out.add(it) }
            }
            return out
        }

        val parsedItems = mutableListOf<RssItemRecord>()
        var parserFailedMidstream = false
        try {
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xmlBody))

            var inItem = false
            var curTag = ""
            var itemTitle = ""
            var itemLink = ""
            var itemDate = ""
            var itemDesc = ""
            var itemSource = ""

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT && parsedItems.size < 24) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        curTag = parser.name.orEmpty().lowercase(Locale.ROOT)
                        if (curTag == "item") {
                            inItem = true
                            itemTitle = ""
                            itemLink = ""
                            itemDate = ""
                            itemDesc = ""
                            itemSource = ""
                        }
                    }
                    XmlPullParser.TEXT -> if (inItem) {
                        val txt = parser.text.orEmpty()
                        when (curTag) {
                            "title" -> itemTitle += txt
                            "link" -> itemLink += txt
                            "pubdate" -> itemDate += txt
                            "description" -> itemDesc += txt
                            "source", "news:source" -> itemSource += txt
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name.orEmpty().lowercase(Locale.ROOT)
                        if (tag == "item" && inItem) {
                            inItem = false
                            buildRecord(itemTitle, itemLink, itemDate, itemDesc, itemSource)?.let {
                                parsedItems.add(it)
                            }
                        }
                        curTag = ""
                    }
                }
                eventType = parser.next()
            }
        } catch (parseErr: Exception) {
            parserFailedMidstream = true
            android.util.Log.d("AutonomousKnowledge", "XML pull fallback triggered after ${parsedItems.size} items: ${parseErr.message}")
        }

        val chosen = if (parsedItems.isEmpty() || parserFailedMidstream) {
            val regexItems = parseRssRegexFallback()
            if (regexItems.size > parsedItems.size) regexItems else parsedItems
        } else {
            parsedItems
        }
        return chosen.sortedByDescending { it.pubMillis }.take(6)
    }

    internal fun fetchGoogleNewsRss(
        query: String,
        isBengali: Boolean,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        return try {
            val rawLower = query.lowercase(Locale.ROOT)
            val searchQuery = extractNewsSearchQuery(query, isBengali)
            val combinedLower = "$rawLower ${searchQuery.lowercase(Locale.ROOT)}"
            val isIndiaContext = listOf(
                "india", "west bengal", "kolkata", "delhi", "mumbai", "chennai", "bengaluru",
                "hyderabad", "mamata", "modi", "tmc", "bjp", "rbi", "rupee", "inr", "ipl", "bcci",
                "bharat", "varot", "poschimbongo", "পশ্চিমবঙ্গ", "কলকাতা", "ভারত"
            ).any { combinedLower.contains(it) }
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://news.google.com/"
            val localeParams = when {
                isBengali && isIndiaContext -> "hl=bn&gl=IN&ceid=IN:bn"
                isBengali -> "hl=bn&gl=BD&ceid=BD:bn"
                isIndiaContext -> "hl=en-IN&gl=IN&ceid=IN:en"
                else -> "hl=en-US&gl=US&ceid=US:en"
            }

            fun parseRssFromUrl(targetUrl: String): Pair<String, List<WikiCitation>> {
                val req = Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/rss+xml, application/xml, text/xml")
                    .get()
                    .build()

                return executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                    if (!resp.isSuccessful) return@use Pair("", emptyList())
                    val xmlBody = resp.readBounded().trim()
                    if (xmlBody.isBlank() || (!xmlBody.contains("<rss", ignoreCase = true) && !xmlBody.contains("<feed", ignoreCase = true))) {
                        return@use Pair("", emptyList())
                    }
                    val items = parseRssItemsXml(xmlBody, unwrapBingUrl = false)
                    if (items.isEmpty()) return@use Pair("", emptyList())
                    val sb = StringBuilder()
                    val citations = mutableListOf<WikiCitation>()
                    items.forEach { rec ->
                        sb.append("• **").append(rec.title).append("**")
                        if (rec.meta.isNotBlank()) sb.append(" ").append(rec.meta)
                        sb.append("\n")
                        citations.add(WikiCitation(rec.title.take(90), rec.link, "Google News Live"))
                    }
                    val text = sb.toString().trim()
                    if (text.isBlank()) Pair("", emptyList()) else Pair("**Google News Headlines:**\n$text", citations)
                }
            }

            if (searchQuery.isNotBlank()) {
                val encoded = URLEncoder.encode(searchQuery, "UTF-8")
                val searchRes = parseRssFromUrl("${base}rss/search?q=$encoded&$localeParams")
                if (searchRes.second.isNotEmpty()) return searchRes
            }

            parseRssFromUrl("${base}rss?$localeParams")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AutonomousKnowledge", "Google News RSS fetch unavailable: ${e.message}")
            Pair("", emptyList())
        }
    }

    internal fun fetchBingNewsRss(
        query: String,
        isBengali: Boolean,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        return try {
            val latinQuery = extractNewsSearchQuery(query, isBengali = false)
                .ifBlank { extractTopicKeyword(query) }
                .ifBlank { "latest news" }
            val rawLower = "$query $latinQuery".lowercase(Locale.ROOT)
            val isIndiaContext = listOf(
                "india", "west bengal", "kolkata", "delhi", "mumbai", "modi", "mamata", "rupee", "inr", "ipl", "কলকাতা", "ভারত"
            ).any { rawLower.contains(it) }
            val mkt = when {
                isBengali && !isIndiaContext -> "bn-BD"
                isIndiaContext -> "en-IN"
                else -> "en-US"
            }
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://www.bing.com/"
            val encoded = URLEncoder.encode(latinQuery, "UTF-8")
            val req = Request.Builder()
                .url("${base}news/search?q=$encoded&format=rss&mkt=$mkt")
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/rss+xml, application/xml, text/xml")
                .get()
                .build()

            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return Pair("", emptyList())
                val xmlBody = resp.readBounded().trim()
                if (xmlBody.isBlank() || !xmlBody.contains("<rss", ignoreCase = true)) {
                    return Pair("", emptyList())
                }
                val items = parseRssItemsXml(xmlBody, unwrapBingUrl = true)
                if (items.isEmpty()) return Pair("", emptyList())
                val sb = StringBuilder()
                val citations = mutableListOf<WikiCitation>()
                items.forEach { rec ->
                    sb.append("• **").append(rec.title).append("**")
                    if (rec.meta.isNotBlank()) sb.append(" ").append(rec.meta)
                    sb.append("\n")
                    citations.add(WikiCitation(rec.title.take(90), rec.link, "Bing News Live"))
                }
                val text = sb.toString().trim()
                if (text.isBlank()) Pair("", emptyList()) else Pair("**Bing News Live Headlines:**\n$text", citations)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "Bing News RSS fetch unavailable: ${e.message}")
            Pair("", emptyList())
        }
    }

    internal suspend fun fetchTopLiveArticleSnippets(
        urls: List<String>,
        httpClient: OkHttpClient,
        isTestOverride: Boolean = false
    ): String = supervisorScope {
        if (urls.isEmpty()) return@supervisorScope ""
        val jobs = urls.take(2).map { articleUrl ->
            async(Dispatchers.IO) {
                runCatching {
                    val req = Request.Builder()
                        .url(articleUrl)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", "text/html,application/xhtml+xml,text/plain")
                        .get()
                        .build()
                    executeGet(httpClient, req, isTestOverride = isTestOverride).use { resp ->
                        if (!resp.isSuccessful) return@use ""
                        val html = resp.readBounded(truncateOnOverflow = true)
                        if (html.isBlank()) return@use ""
                        val host = runCatching { java.net.URI(articleUrl).host.orEmpty().removePrefix("www.") }.getOrDefault(articleUrl)
                        val title = decodeHtmlEntities(
                            Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1).orEmpty()
                        ).replace(WHITESPACE_REGEX, " ").trim().take(120)
                        val focusedHtml = Regex("(?is)<article[^>]*>(.*?)</article>").find(html)?.groupValues?.get(1) ?: html
                        val paragraphChunks = Regex("(?is)<p[^>]*>(.*?)</p>").findAll(focusedHtml)
                            .map { m ->
                                decodeHtmlEntities(m.groupValues[1].replace(Regex("<[^>]+>"), " "))
                                    .replace(WHITESPACE_REGEX, " ").trim()
                            }
                            .filter { it.length >= 45 && !it.contains("cookie", ignoreCase = true) && !it.contains("subscribe", ignoreCase = true) }
                            .take(4)
                            .toList()
                        val bodySnippet = if (paragraphChunks.isNotEmpty()) {
                            paragraphChunks.joinToString(" ")
                        } else {
                            focusedHtml
                                .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
                                .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
                                .replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
                                .replace(Regex("<[^>]+>"), " ")
                                .let { decodeHtmlEntities(it) }
                                .replace(WHITESPACE_REGEX, " ").trim()
                        }
                        val safeBody = com.ayra.ai.app.security.AiToolSecurityGuard.normalizeForInspection(bodySnippet)
                            .take(750)
                        if (safeBody.length < 40) "" else "• **$host${if (title.isNotBlank()) " — $title" else ""}**: $safeBody"
                    }
                }.getOrDefault("")
            }
        }
        val snippets = jobs.map { it.await() }.filter { it.isNotBlank() }
        if (snippets.isEmpty()) "" else "**Live Article Excerpts (Verified Publisher Bodies):**\n${snippets.joinToString("\n")}"
    }

    internal fun fetchLiveWeatherOpenMeteo(
        query: String,
        isBengali: Boolean,
        httpClient: OkHttpClient,
        geoBaseUrlOverride: String? = null,
        forecastBaseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        return try {
            var cleanLoc = " ${query.trim()} "
                .replace(Regex("[?!।.,:;\"'()]"), " ")
                .replace(Regex("(?i)\\b(what|is|the|current|today|todays|today's|now|right|live|weather|forecast|temperature|temp|rain|humidity|wind|aqi|air|quality|climate|report|in|at|of|for|abohawa|tapmatra|brishti|ajke|ajker|ekhon)\\b"), " ")
                .replace(Regex("(?<=\\s)(আজ|আজকে|আজকের|এখন|এখনকার|আবহাওয়া|আবহাওয়া|তাপমাত্রা|বৃষ্টি|কেমন|কত|আছে|হবে)(?=\\s)"), " ")
                .replace(WHITESPACE_REGEX, " ").trim()
            var usedDefaultCityFallback = false
            val mappedCity = when (cleanLoc.lowercase(Locale.ROOT)) {
                "কলকাতা", "কলকাতার", "kolkata" -> "Kolkata"
                "ঢাকা", "ঢাকার", "dhaka" -> "Dhaka"
                "দিল্লি", "দিল্লির", "delhi", "new delhi" -> "New Delhi"
                "মুম্বাই", "mumbai" -> "Mumbai"
                "বেঙ্গালুরু", "bengaluru", "bangalore" -> "Bengaluru"
                "চট্টগ্রাম", "chattogram", "chittagong" -> "Chittagong"
                "সিলেট", "sylhet" -> "Sylhet"
                "লন্ডন", "london" -> "London"
                "নিউ ইয়র্ক", "নিউইয়র্ক", "new york" -> "New York"
                else -> {
                    val stripped = cleanLoc.replace(Regex("ের$|র$"), "").trim()
                    if (stripped.isBlank()) {
                        usedDefaultCityFallback = true
                        if (isBengali) "Kolkata" else "London"
                    } else {
                        stripped
                    }
                }
            }
            val geoBase = geoBaseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://geocoding-api.open-meteo.com/"
            val geoReq = Request.Builder()
                .url("${geoBase}v1/search?name=${URLEncoder.encode(mappedCity, "UTF-8")}&count=1&language=en&format=json")
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            val place = executeGet(httpClient, geoReq, isTestOverride = geoBaseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return Pair("", emptyList())
                val root = JSONObject(resp.readBounded().ifBlank { return Pair("", emptyList()) })
                root.optJSONArray("results")?.optJSONObject(0) ?: return Pair("", emptyList())
            }
            val lat = place.optDouble("latitude", Double.NaN)
            val lon = place.optDouble("longitude", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) return Pair("", emptyList())
            val resolvedName = listOf(
                place.optString("name", mappedCity),
                place.optString("admin1", ""),
                place.optString("country", "")
            ).filter { it.isNotBlank() }.distinct().joinToString(", ")

            val forecastBase = forecastBaseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://api.open-meteo.com/"
            val forecastUrl = "${forecastBase}v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,rain,weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=1"
            val fReq = Request.Builder()
                .url(forecastUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            executeGet(httpClient, fReq, isTestOverride = forecastBaseUrlOverride != null).use { fResp ->
                if (!fResp.isSuccessful) return Pair("", emptyList())
                val fJson = JSONObject(fResp.readBounded().ifBlank { return Pair("", emptyList()) })
                val current = fJson.optJSONObject("current") ?: return Pair("", emptyList())
                val obsTime = current.optString("time", "").replace("T", " ")
                val tempC = current.optDouble("temperature_2m", Double.NaN)
                val feelsC = current.optDouble("apparent_temperature", Double.NaN)
                val humidity = current.optInt("relative_humidity_2m", -1)
                val windKmh = current.optDouble("wind_speed_10m", Double.NaN)
                val rainMm = current.optDouble("rain", current.optDouble("precipitation", 0.0))
                val wCode = current.optInt("weather_code", -1)
                val conditionDesc = when (wCode) {
                    0 -> "Clear sky"
                    1, 2, 3 -> "Partly cloudy / Overcast"
                    45, 48 -> "Fog / Mist"
                    51, 53, 55 -> "Drizzle"
                    61, 63, 65 -> "Rain"
                    80, 81, 82 -> "Rain showers"
                    95, 96, 99 -> "Thunderstorm"
                    else -> "Weather code $wCode"
                }
                val daily = fJson.optJSONObject("daily")
                val maxC = daily?.optJSONArray("temperature_2m_max")?.optDouble(0, Double.NaN) ?: Double.NaN
                val minC = daily?.optJSONArray("temperature_2m_min")?.optDouble(0, Double.NaN) ?: Double.NaN
                val precipProb = daily?.optJSONArray("precipitation_probability_max")?.optInt(0, -1) ?: -1

                val text = buildString {
                    append("**Live Weather (Open-Meteo Real-Time Observation — $resolvedName):**\n")
                    if (!tempC.isNaN()) append("• Temperature: **$tempC °C**")
                    if (!feelsC.isNaN()) append(" (Feels like $feelsC °C)")
                    append(" — $conditionDesc\n")
                    if (humidity >= 0) append("• Humidity: $humidity%")
                    if (!windKmh.isNaN()) append(" • Wind: $windKmh km/h")
                    append(" • Rain: $rainMm mm\n")
                    if (!minC.isNaN() && !maxC.isNaN()) {
                        append("• Today Range: $minC °C – $maxC °C")
                        if (precipProb >= 0) append(" • Precip Probability: $precipProb%")
                        append("\n")
                    }
                    if (obsTime.isNotBlank()) append("• Station Local Time: $obsTime (${fJson.optString("timezone_abbreviation", "local")})")
                    if (usedDefaultCityFallback) {
                        append("\n• Note: No city was specified in prompt; showing fallback reference weather for $resolvedName.")
                    }
                }.trim()
                val cit = WikiCitation("Open-Meteo Live Weather: $resolvedName", "https://open-meteo.com/", "Live Weather Telemetry")
                Pair(text, listOf(cit))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "Open-Meteo weather unavailable: ${e.message}")
            Pair("", emptyList())
        }
    }

    internal fun fetchLiveMarketRates(
        query: String,
        httpClient: OkHttpClient,
        coingeckoBaseUrlOverride: String? = null,
        frankfurterBaseUrlOverride: String? = null,
        erApiBaseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        val lower = query.lowercase(Locale.ROOT)
        val lines = mutableListOf<String>()
        val cits = mutableListOf<WikiCitation>()
        val wantsCrypto = listOf("bitcoin", "btc", "ethereum", "eth", "solana", "sol", "doge", "xrp", "crypto", "বিটকয়েন", "ইথেরিয়াম", "ক্রিপ্টো")
            .any { lower.contains(it) }
        val wantsGold = listOf("gold", "xau", "sonar dam", "সোনার দাম", "সোনা দাম", "সোনা")
            .any { lower.contains(it) }
        val wantsFx = listOf("usd", "dollar", "eur", "euro", "gbp", "inr", "rupee", "taka", "bdt", "forex", "exchange", "ডলার", "টাকা", "রুপি")
            .any { lower.contains(it) }

        if (wantsCrypto || wantsGold) {
            try {
                val cgBase = coingeckoBaseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                    ?: "https://api.coingecko.com/"
                val ids = buildList {
                    if (lower.contains("bitcoin") || lower.contains("btc") || lower.contains("বিটকয়েন") || lower.contains("crypto") || lower.contains("ক্রিপ্টো")) add("bitcoin")
                    if (lower.contains("ethereum") || lower.contains("eth") || lower.contains("ইথেরিয়াম")) add("ethereum")
                    if (lower.contains("solana") || lower.contains("sol")) add("solana")
                    if (lower.contains("doge")) add("dogecoin")
                    if (lower.contains("xrp") || lower.contains("ripple")) add("ripple")
                    if (wantsGold) add("pax-gold")
                }.ifEmpty { listOf("bitcoin", "ethereum") }.joinToString(",")
                val cgUrl = "${cgBase}api/v3/simple/price?ids=$ids&vs_currencies=usd,inr,bdt,eur&include_24hr_change=true&include_last_updated_at=true"
                val req = Request.Builder().url(cgUrl).header("User-Agent", USER_AGENT).header("Accept", "application/json").get().build()
                executeGet(httpClient, req, isTestOverride = coingeckoBaseUrlOverride != null).use { resp ->
                    if (resp.isSuccessful) {
                        val root = JSONObject(resp.readBounded().ifBlank { "{}" })
                        val keys = root.keys()
                        while (keys.hasNext()) {
                            val coin = keys.next()
                            val obj = root.optJSONObject(coin) ?: continue
                            val usd = obj.optDouble("usd", Double.NaN)
                            val inr = obj.optDouble("inr", Double.NaN)
                            val bdt = obj.optDouble("bdt", Double.NaN)
                            val chg = obj.optDouble("usd_24h_change", Double.NaN)
                            val ts = obj.optLong("last_updated_at", 0L)
                            if (!usd.isNaN()) {
                                val parts = buildList {
                                    add("$$usd USD")
                                    if (!inr.isNaN()) add("₹$inr INR")
                                    if (!bdt.isNaN()) add("৳$bdt BDT")
                                    if (coin == "pax-gold") {
                                        val inrPer10g = if (!inr.isNaN()) String.format(Locale.US, "≈ ₹%.0f/10g spot", (inr / 31.1035) * 10.0) else null
                                        val bdtPerVori = if (!bdt.isNaN()) String.format(Locale.US, "≈ ৳%.0f/bhori spot", (bdt / 31.1035) * 11.664) else null
                                        if (inrPer10g != null) add(inrPer10g)
                                        if (bdtPerVori != null) add(bdtPerVori)
                                    }
                                    if (!chg.isNaN()) add(String.format(Locale.US, "24h: %+.2f%%", chg))
                                    if (ts > 0L) add("Updated: ${formatRelativeAgeBadge(ts * 1000L)}")
                                }
                                val displayCoin = if (coin == "pax-gold") "Gold 24K Spot (PAX-Gold 1 troy oz)" else coin.replaceFirstChar { it.uppercase() }
                                lines.add("• **$displayCoin**: ${parts.joinToString(" | ")}")
                            }
                        }
                        if (lines.isNotEmpty()) {
                            cits.add(WikiCitation("CoinGecko Live Spot Price", "https://www.coingecko.com/", "Live Market Rates"))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.d("AutonomousKnowledge", "CoinGecko crypto fetch unavailable: ${e.message}")
            }
        }

        if (wantsFx) {
            try {
                val erBase = erApiBaseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                    ?: "https://open.er-api.com/"
                val erReq = Request.Builder().url("${erBase}v6/latest/USD").header("User-Agent", USER_AGENT).header("Accept", "application/json").get().build()
                var fxAdded = false
                executeGet(httpClient, erReq, isTestOverride = erApiBaseUrlOverride != null).use { resp ->
                    if (resp.isSuccessful) {
                        val root = JSONObject(resp.readBounded().ifBlank { "{}" })
                        val rates = root.optJSONObject("rates")
                        val updatedUtc = root.optString("time_last_update_utc", "").trim()
                        if (rates != null) {
                            val inr = rates.optDouble("INR", Double.NaN)
                            val bdt = rates.optDouble("BDT", Double.NaN)
                            val eur = rates.optDouble("EUR", Double.NaN)
                            val gbp = rates.optDouble("GBP", Double.NaN)
                            val list = buildList {
                                if (!inr.isNaN()) add("₹$inr INR")
                                if (!bdt.isNaN()) add("৳$bdt BDT")
                                if (!eur.isNaN()) add("€$eur EUR")
                                if (!gbp.isNaN()) add("£$gbp GBP")
                            }
                            if (list.isNotEmpty()) {
                                lines.add("• **1 USD Exchange Rate**: ${list.joinToString(" | ")}${if (updatedUtc.isNotBlank()) " ($updatedUtc)" else ""}")
                                cits.add(WikiCitation("ExchangeRate-API Live FX", "https://open.er-api.com/v6/latest/USD", "Live Market Rates"))
                                fxAdded = true
                            }
                        }
                    }
                }
                if (!fxAdded) {
                    val ffBase = frankfurterBaseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                        ?: "https://api.frankfurter.app/"
                    val ffReq = Request.Builder().url("${ffBase}latest?from=USD&to=INR,EUR,GBP,JPY").header("User-Agent", USER_AGENT).header("Accept", "application/json").get().build()
                    executeGet(httpClient, ffReq, isTestOverride = frankfurterBaseUrlOverride != null).use { resp ->
                        if (resp.isSuccessful) {
                            val root = JSONObject(resp.readBounded().ifBlank { "{}" })
                            val date = root.optString("date", "")
                            val rates = root.optJSONObject("rates")
                            if (rates != null) {
                                val parts = buildList {
                                    if (rates.has("INR")) add("₹${rates.optDouble("INR")} INR")
                                    if (rates.has("EUR")) add("€${rates.optDouble("EUR")} EUR")
                                    if (rates.has("GBP")) add("£${rates.optDouble("GBP")} GBP")
                                    if (rates.has("JPY")) add("¥${rates.optDouble("JPY")} JPY")
                                }
                                if (parts.isNotEmpty()) {
                                    lines.add("• **1 USD FX Rate (ECB $date)**: ${parts.joinToString(" | ")}")
                                    cits.add(WikiCitation("Frankfurter ECB FX ($date)", "https://www.frankfurter.app/", "Live Market Rates"))
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.d("AutonomousKnowledge", "FX rate fetch unavailable: ${e.message}")
            }
        }

        val text = if (lines.isEmpty()) "" else "**Live Market Rates (Real-Time Telemetry):**\n${lines.joinToString("\n")}"
        return Pair(text, cits)
    }

    internal fun fetchHackerNewsAlgolia(
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        return try {
            val cleanQuery = query.trim().ifBlank { return Pair("", emptyList()) }
            val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://hn.algolia.com/"
            val url = "${base}api/v1/search_by_date?query=$encoded&tags=story&hitsPerPage=4"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()

            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return Pair("", emptyList())
                val body = resp.readBounded().trim()
                if (body.isBlank()) return Pair("", emptyList())
                val hits = JSONObject(body).optJSONArray("hits") ?: return Pair("", emptyList())
                val sb = StringBuilder()
                val citations = mutableListOf<WikiCitation>()
                for (i in 0 until hits.length()) {
                    val obj = hits.optJSONObject(i) ?: continue
                    val rawTitle = obj.optString("title", "").trim().ifBlank { obj.optString("story_title", "").trim() }
                    val safeTitle = com.ayra.ai.app.security.AiToolSecurityGuard.normalizeForInspection(rawTitle)
                        .replace(WHITESPACE_REGEX, " ").trim()
                    val objectId = obj.optString("objectID", "").trim()
                    val link = obj.optString("url", "").trim().ifBlank {
                        if (objectId.isNotBlank()) "https://news.ycombinator.com/item?id=$objectId" else ""
                    }
                    val createdIso = obj.optString("created_at", "").trim()
                    val createdMs = parseRssPubDateMillis(createdIso)
                    val ageBadge = formatRelativeAgeBadge(createdMs)
                    val createdShort = createdIso.take(16).replace("T", " ")
                    val points = obj.optInt("points", 0)
                    if (safeTitle.isNotBlank() && (link.startsWith("https://") || link.startsWith("http://"))) {
                        sb.append("• **HN:** ").append(safeTitle)
                        val meta = listOfNotNull(
                            ageBadge.takeIf { it.isNotBlank() },
                            createdShort.takeIf { it.isNotBlank() }?.plus(" UTC"),
                            points.takeIf { it > 0 }?.let { "$it pts" }
                        )
                        if (meta.isNotEmpty()) sb.append(" (").append(meta.joinToString(", ")).append(")")
                        sb.append("\n")
                        citations.add(WikiCitation("HN: ${safeTitle.take(85)}", link, "HackerNews Live"))
                    }
                }
                val text = sb.toString().trim()
                if (text.isBlank()) Pair("", emptyList()) else Pair("**HackerNews Tech Feed:**\n$text", citations)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("AutonomousKnowledge", "HackerNews Algolia fetch unavailable: ${e.message}")
            Pair("", emptyList())
        }
    }

    internal fun fetchGdeltLiveNews(
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        return try {
            val bnTopicMap = listOf(
                "বাংলাদেশ" to "Bangladesh", "ঢাকা" to "Dhaka",
                "ভারত" to "India", "ইন্ডিয়া" to "India", "কলকাতা" to "Kolkata", "দিল্লি" to "Delhi",
                "পশ্চিমবঙ্গ" to "West Bengal", "ক্রিকেট" to "cricket", "ফুটবল" to "football",
                "নির্বাচন" to "election", "রাজনীতি" to "politics", "অর্থনীতি" to "economy",
                "প্রযুক্তি" to "technology", "এআই" to "AI", "কৃত্রিম বুদ্ধিমত্তা" to "artificial intelligence",
                "আবহাওয়া" to "weather", "আবহাওয়া" to "weather", "যুদ্ধ" to "war", "বিশ্ব" to "world"
            )
            val mappedBnTerms = bnTopicMap.mapNotNull { (bn, en) ->
                if (query.contains(bn, ignoreCase = true)) en else null
            }
            val rawAsciiTerms = query.replace(Regex("[^\\p{ASCII}]"), " ")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .split(" ")
                .filter { it.length >= 2 }
            val asciiTerms = (mappedBnTerms + rawAsciiTerms)
                .distinct()
                .take(4)
                .joinToString(" ")
                .ifBlank { "world news" }
            val encoded = URLEncoder.encode(asciiTerms, "UTF-8")
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://api.gdeltproject.org/"
            val url = "${base}api/v2/doc/doc?query=$encoded&mode=ArtList&maxrecords=6&timespan=3d&sort=DateDesc&format=json"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()

            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) {
                    android.util.Log.d("AutonomousKnowledge", "GDELT HTTP ${resp.code}")
                    return Pair("", emptyList())
                }
                val body = resp.readBounded().trim()
                if (body.isBlank() || !body.startsWith("{")) return Pair("", emptyList())
                val articles = JSONObject(body).optJSONArray("articles") ?: return Pair("", emptyList())
                val sb = StringBuilder()
                val citations = mutableListOf<WikiCitation>()
                for (i in 0 until minOf(articles.length(), 6)) {
                    val obj = articles.optJSONObject(i) ?: continue
                    val safeTitle = com.ayra.ai.app.security.AiToolSecurityGuard.normalizeForInspection(
                        obj.optString("title", "")
                    ).replace(WHITESPACE_REGEX, " ").trim()
                    val link = obj.optString("url", "").trim()
                    val domain = obj.optString("domain", "").trim()
                    val seenRaw = obj.optString("seendate", "").trim()
                    val seenDate = if (seenRaw.length >= 15 && seenRaw[8] == 'T') {
                        "${seenRaw.substring(0, 4)}-${seenRaw.substring(4, 6)}-${seenRaw.substring(6, 8)} ${seenRaw.substring(9, 11)}:${seenRaw.substring(11, 13)} UTC"
                    } else if (seenRaw.length >= 8) {
                        "${seenRaw.substring(0, 4)}-${seenRaw.substring(4, 6)}-${seenRaw.substring(6, 8)}"
                    } else seenRaw
                    if (safeTitle.isNotBlank() && (link.startsWith("https://") || link.startsWith("http://"))) {
                        sb.append("• **").append(safeTitle).append("**")
                        if (domain.isNotBlank() || seenDate.isNotBlank()) {
                            sb.append(" (").append(listOf(domain, seenDate).filter { it.isNotBlank() }.joinToString(", ")).append(")")
                        }
                        sb.append("\n")
                        citations.add(WikiCitation(safeTitle.take(90), link, "GDELT Global News"))
                    }
                }
                val text = sb.toString().trim()
                if (text.isBlank()) Pair("", emptyList()) else Pair("**GDELT Live Global Reports:**\n$text", citations)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "GDELT live news fetch unavailable: ${e.message}")
            Pair("", emptyList())
        }
    }

    internal fun fetchWikimediaCurrentEvents(
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        return try {
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://api.wikimedia.org/"
            val today = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
            val queryTokens = query.lowercase(Locale.ROOT)
                .split(WHITESPACE_REGEX)
                .filter { it.length > 2 }
                .toSet()

            fun queryFeedForDate(date: java.time.LocalDate): Pair<String, List<WikiCitation>> {
                val url = "${base}feed/v1/wikipedia/en/featured/%04d/%02d/%02d"
                    .format(Locale.US, date.year, date.monthValue, date.dayOfMonth)
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .get()
                    .build()
                return executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                    if (!resp.isSuccessful) return@use Pair("", emptyList())
                    val body = resp.readBounded().trim()
                    if (body.isBlank() || !body.startsWith("{")) return@use Pair("", emptyList())
                    val newsArr = JSONObject(body).optJSONArray("news") ?: return@use Pair("", emptyList())
                    val parsed = mutableListOf<Triple<String, String, Int>>()
                    for (i in 0 until newsArr.length()) {
                        val obj = newsArr.optJSONObject(i) ?: continue
                        val storyHtml = obj.optString("story", "")
                        val plain = com.ayra.ai.app.security.AiToolSecurityGuard.normalizeForInspection(
                            decodeHtmlEntities(storyHtml.replace(Regex("<[^>]+>"), " "))
                        ).replace(WHITESPACE_REGEX, " ").trim()
                        if (plain.isBlank()) continue
                        val linksArr = obj.optJSONArray("links")
                        val firstUrl = linksArr?.optJSONObject(0)
                            ?.optJSONObject("content_urls")
                            ?.optJSONObject("desktop")
                            ?.optString("page", "")
                            ?.trim()
                            .orEmpty()
                            .ifBlank { "https://en.wikipedia.org/wiki/Portal:Current_events" }
                        val relevance = if (queryTokens.isEmpty()) 0 else queryTokens.count { plain.lowercase(Locale.ROOT).contains(it) }
                        parsed.add(Triple(plain, firstUrl, relevance))
                    }
                    if (parsed.isEmpty()) return@use Pair("", emptyList())
                    val prioritized = parsed.sortedByDescending { it.third }.take(4)
                    val sb = StringBuilder()
                    val cits = mutableListOf<WikiCitation>()
                    prioritized.forEach { (story, link, _) ->
                        sb.append("• ").append(story.take(220)).append(" (${date})\n")
                        cits.add(WikiCitation(story.take(85), link, "Wikimedia Current Events"))
                    }
                    val text = sb.toString().trim()
                    if (text.isBlank()) Pair("", emptyList()) else Pair("**Wikipedia In The News ($date):**\n$text", cits)
                }
            }

            val todayRes = queryFeedForDate(today)
            if (todayRes.second.isNotEmpty()) todayRes else queryFeedForDate(today.minusDays(1))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "Wikimedia current events unavailable: ${e.message}")
            Pair("", emptyList())
        }
    }

    internal fun fetchTorOnionooTelemetry(
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): Pair<String, WikiCitation?> {
        return try {
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://onionoo.torproject.org/"
            val encoded = URLEncoder.encode(query.ifBlank { "tor" }, "UTF-8")
            val url = "${base}summary?limit=6&search=$encoded"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return Pair("", null)
                val body = resp.readBounded().ifBlank { return Pair("", null) }
                val json = JSONObject(body)
                val published = json.optString("relays_published", "").trim()
                val relays = json.optJSONArray("relays") ?: JSONArray()
                if (relays.length() == 0) return Pair("", null)
                val sb = StringBuilder()
                if (published.isNotBlank()) sb.append("Tor Onionoo Consensus Published: ").append(published).append("\n")
                for (i in 0 until relays.length()) {
                    val r = relays.optJSONObject(i) ?: continue
                    val nick = r.optString("n", r.optString("nickname", "")).trim()
                    if (nick.isBlank()) continue
                    val running = r.optBoolean("r", r.optBoolean("running", true))
                    sb.append("• Relay: ").append(nick).append(" (running=").append(running).append(")\n")
                }
                val text = sb.toString().trim()
                if (text.isBlank()) Pair("", null)
                else Pair(text, WikiCitation("Tor Project Onionoo Consensus", "https://metrics.torproject.org/rs.html", "Dark Web Telemetry"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "Onionoo fetch unavailable: ${e.message}")
            Pair("", null)
        }
    }

    internal fun fetchCveIntelligence(
        cveId: String?,
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        return try {
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://cve.circl.lu/api/"
            val url = if (!cveId.isNullOrBlank()) "${base}cve/$cveId" else "${base}last/5"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return Pair("", emptyList())
                val body = resp.readBounded().trim()
                if (body.isBlank()) return Pair("", emptyList())
                val entries = mutableListOf<JSONObject>()
                if (body.startsWith("[")) {
                    val arr = JSONArray(body)
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { entries.add(it) }
                } else if (body.startsWith("{")) {
                    entries.add(JSONObject(body))
                }
                if (entries.isEmpty()) return Pair("", emptyList())
                val sb = StringBuilder()
                val citations = mutableListOf<WikiCitation>()
                entries.take(5).forEach { obj ->
                    val id = obj.optString("id", cveId ?: query).trim()
                    val summary = obj.optString("summary", "").trim()
                    val cvss = if (obj.has("cvss") && !obj.isNull("cvss")) obj.optDouble("cvss", Double.NaN) else Double.NaN
                    if (id.isNotBlank() && summary.isNotBlank()) {
                        sb.append("• **$id**")
                        if (!cvss.isNaN() && cvss.isFinite()) {
                            sb.append(" — **CVSS Score:** $cvss")
                        }
                        sb.append(": ").append(summary).append("\n")
                        citations.add(WikiCitation("CVE Advisory: $id", "https://nvd.nist.gov/vuln/detail/$id", "Deep Web CVE"))
                    }
                }
                Pair(sb.toString().trim(), citations)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "CVE intelligence unavailable: ${e.message}")
            Pair("", emptyList())
        }
    }

    internal fun fetchWikidataEntities(
        query: String,
        isBengali: Boolean,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        return try {
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://www.wikidata.org/"
            val lang = if (isBengali) "bn" else "en"
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "${base}w/api.php?action=wbsearchentities&search=$encoded&language=$lang&format=json&limit=2"
            val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build()
            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return Pair("", emptyList())
                val body = resp.readBounded().ifBlank { return Pair("", emptyList()) }
                val arr = JSONObject(body).optJSONArray("search") ?: return Pair("", emptyList())
                val sb = StringBuilder()
                val citations = mutableListOf<WikiCitation>()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id", "").trim()
                    val label = item.optString("label", "").trim()
                    val desc = item.optString("description", "").trim()
                    if (label.isNotBlank()) {
                        val idSuffix = if (id.isNotBlank()) " ($id)" else ""
                        sb.append("• **Wikidata$idSuffix — $label**: $desc\n")
                        if (id.isNotBlank()) {
                            citations.add(WikiCitation("Wikidata: $label ($id)", "https://www.wikidata.org/wiki/$id", "Surface Wiki"))
                        }
                    }
                }
                Pair(sb.toString().trim(), citations)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "Wikidata fetch unavailable: ${e.message}")
            Pair("", emptyList())
        }
    }

    internal fun fetchPubMedResearch(
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): Pair<String, List<WikiCitation>> {
        return try {
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/"
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "${base}esearch.fcgi?db=pubmed&term=$encoded&retmax=2&retmode=json"
            val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).get().build()
            val pmids = executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return Pair("", emptyList())
                val body = resp.readBounded().ifBlank { return Pair("", emptyList()) }
                val ids = JSONObject(body).optJSONObject("esearchresult")?.optJSONArray("idlist")
                    ?: return Pair("", emptyList())
                (0 until ids.length()).mapNotNull { ids.optString(it).takeIf { id -> id.isNotBlank() } }
            }
            if (pmids.isEmpty()) return Pair("", emptyList())

            val citations = mutableListOf<WikiCitation>()
            val sb = StringBuilder()
            val summaryUrl = "${base}esummary.fcgi?db=pubmed&id=${pmids.joinToString(",")}&retmode=json"
            val summaryReq = Request.Builder().url(summaryUrl).header("User-Agent", USER_AGENT).get().build()
            val summaryResult = try {
                executeGet(httpClient, summaryReq, isTestOverride = baseUrlOverride != null).use { sResp ->
                    if (sResp.isSuccessful) {
                        val sBody = sResp.readBounded()
                        if (sBody.isNotBlank()) JSONObject(sBody).optJSONObject("result") else null
                    } else null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.d("AutonomousKnowledge", "PubMed summary unavailable: ${e.message}")
                null
            }

            pmids.forEach { pmid ->
                val doc = summaryResult?.optJSONObject(pmid)
                val title = doc?.optString("title", "")?.trim().orEmpty()
                val source = doc?.optString("source", "")?.trim().orEmpty()
                val pubdate = doc?.optString("pubdate", "")?.trim().orEmpty()
                val link = "https://pubmed.ncbi.nlm.nih.gov/$pmid/"
                if (title.isNotBlank()) {
                    sb.append("• **PubMed (PMID $pmid):** $title")
                    val meta = listOf(source, pubdate).filter { it.isNotBlank() }.joinToString(" • ")
                    if (meta.isNotBlank()) sb.append(" ($meta)")
                    sb.append(" — $link\n")
                    citations.add(WikiCitation("PubMed: $title", link, "Deep Web PubMed"))
                } else {
                    sb.append("• **PubMed PMID $pmid:** $link\n")
                    citations.add(WikiCitation("PubMed PMID $pmid", link, "Deep Web PubMed"))
                }
            }

            Pair(sb.toString().trim(), citations)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "PubMed search unavailable: ${e.message}")
            Pair("", emptyList())
        }
    }

    private fun isAcademicOrTechnicalQuery(prompt: String): Boolean {
        val lower = prompt.lowercase(Locale.ROOT)
        val cues = listOf(
            "research", "paper", "study", "arxiv", "quantum", "neural",
            "llm", "transformer", "cryptography",
            "cancer", "biology", "physics", "chemistry", "relativity", "black hole",
            "deep web", "dark web", "onion", "গবেষণা", "বিজ্ঞান",
            "কোয়ান্টাম", "এনক্রিপশন", "ডার্ক ওয়েব", "ডিপ ওয়েব"
        )
        return cues.any { lower.contains(it) }
    }

    /**
     * Queries Wikipedia open API for real-time encyclopedic extracts in Bengali or English.
     */
    @JvmOverloads
    fun queryLiveWebKnowledge(
        prompt: String,
        isBengali: Boolean,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): String {
        val topic = extractTopicKeyword(prompt)
        val queryTerm = if (topic.isNotBlank()) topic else prompt.trim()
        if (queryTerm.isBlank()) return ""
        val isTimeSensitive = com.ayra.ai.app.ai.providers.ProviderPool.isTimeSensitiveQuery(prompt)
        val cacheKey = "wiki:${if (isBengali) "bn" else "en"}:$queryTerm"

        if (baseUrlOverride == null && !isTimeSensitive) {
            getCache(cacheKey)?.let { return it }
        }

        fun fetchWikiGeneratorSearch(lang: String, term: String): Pair<String, String>? {
            return try {
                val encoded = URLEncoder.encode(term, "UTF-8")
                val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                    ?: "https://$lang.wikipedia.org/"
                val searchUrl = "${base}w/api.php?action=query&generator=search&gsrsearch=$encoded&gsrlimit=2&prop=extracts&exintro=1&explaintext=1&format=json"
                val req = Request.Builder()
                    .url(searchUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .get()
                    .build()

                executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                    if (!resp.isSuccessful) return null
                    val body = resp.readBounded()
                    val root = JSONObject(body)
                    val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return null
                    val candidates = mutableListOf<Pair<String, String>>()
                    val keys = pages.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k == "-1") continue
                        val pageObj = pages.optJSONObject(k) ?: continue
                        val title = pageObj.optString("title", term)
                        val extract = pageObj.optString("extract", "").trim()
                        if (extract.length >= 25) candidates.add(Pair(title, extract))
                    }
                    if (candidates.isEmpty()) return null
                    val primary = candidates.first()
                    val secondary = candidates.getOrNull(1)
                    if (secondary != null && primary.second.length < 180) {
                        Pair(primary.first, "${primary.second}\n\n${secondary.first}: ${secondary.second}")
                    } else {
                        primary
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.d("AutonomousKnowledge", "Wiki generator search unavailable: ${e.message}")
                null
            }
        }

        fun fetchWikiSummary(lang: String, term: String): Pair<String, String>? {
            return try {
                val encoded = URLEncoder.encode(term.replace(" ", "_"), "UTF-8")
                val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                    ?: "https://$lang.wikipedia.org/"
                val summaryUrl = "${base}api/rest_v1/page/summary/$encoded"
                val req = Request.Builder()
                    .url(summaryUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .get()
                    .build()

                executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                    if (!resp.isSuccessful) return null
                    val body = resp.readBounded()
                    val json = JSONObject(body)
                    val extract = json.optString("extract", "").trim()
                    val title = json.optString("title", term)
                    if (extract.length >= 25) Pair(title, extract) else null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.d("AutonomousKnowledge", "Wiki summary fetch unavailable: ${e.message}")
                null
            }
        }

        if (isBengali) {
            val bnGen = fetchWikiGeneratorSearch("bn", queryTerm) ?: fetchWikiGeneratorSearch("bn", prompt.trim())
            if (bnGen != null) {
                val formatted = formatKnowledgePoints(bnGen.first, bnGen.second, isBengali = true)
                if (baseUrlOverride == null && !isTimeSensitive) putCache(cacheKey, formatted)
                return formatted
            }
            val bnSummary = fetchWikiSummary("bn", queryTerm)
            if (bnSummary != null) {
                val formatted = formatKnowledgePoints(bnSummary.first, bnSummary.second, isBengali = true)
                if (baseUrlOverride == null && !isTimeSensitive) putCache(cacheKey, formatted)
                return formatted
            }
        }

        val enGen = fetchWikiGeneratorSearch("en", queryTerm) ?: fetchWikiGeneratorSearch("en", prompt.trim())
        if (enGen != null) {
            val formatted = formatKnowledgePoints(enGen.first, enGen.second, isBengali = isBengali)
            if (baseUrlOverride == null && !isTimeSensitive) putCache(cacheKey, formatted)
            return formatted
        }

        val enSummary = fetchWikiSummary("en", queryTerm)
        if (enSummary != null) {
            val formatted = formatKnowledgePoints(enSummary.first, enSummary.second, isBengali = isBengali)
            if (baseUrlOverride == null && !isTimeSensitive) putCache(cacheKey, formatted)
            return formatted
        }

        return ""
    }

    internal fun fetchDuckDuckGoInstantAnswer(
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): String {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://api.duckduckgo.com/"
            val url = "$base?q=$encoded&format=json&no_html=1&skip_disambig=1"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()

            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return ""
                val body = resp.readBounded().ifBlank { return "" }
                val json = JSONObject(body)
                val heading = json.optString("Heading", "").trim()
                val abstractText = json.optString("AbstractText", "").trim()
                val definition = json.optString("Definition", "").trim()
                val abstractUrl = json.optString("AbstractURL", "").trim()
                val related = json.optJSONArray("RelatedTopics")

                val sb = StringBuilder()
                val mainSummary = abstractText.ifBlank { definition }
                if (mainSummary.isNotBlank()) {
                    if (heading.isNotBlank()) sb.append("**$heading**: ")
                    sb.append(mainSummary)
                    if (abstractUrl.isNotBlank()) sb.append(" ($abstractUrl)")
                    sb.append("\n")
                }
                if (related != null && sb.length < 400) {
                    var added = 0
                    for (i in 0 until related.length()) {
                        if (added >= 2) break
                        val item = related.optJSONObject(i) ?: continue
                        val txt = item.optString("Text", "").trim()
                        if (txt.length > 20) {
                            sb.append("• ").append(txt).append("\n")
                            added++
                        }
                    }
                }
                sb.toString().trim()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "DDG instant answer unavailable: ${e.message}")
            ""
        }
    }

    internal fun fetchOpenAlexResearch(
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): String {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://api.openalex.org/"
            val url = "${base}works?search=$encoded&per-page=2&select=title,publication_year,doi,abstract_inverted_index"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()

            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return ""
                val body = resp.readBounded().ifBlank { return "" }
                val results = JSONObject(body).optJSONArray("results") ?: JSONArray()
                if (results.length() == 0) return ""
                val sb = StringBuilder()
                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i) ?: continue
                    val title = item.optString("title", "").trim()
                    val year = item.optInt("publication_year", 0)
                    val doi = item.optString("doi", "").trim()
                    if (title.isBlank()) continue
                    sb.append("• **$title**")
                    if (year > 0) sb.append(" ($year)")
                    if (doi.isNotBlank()) sb.append(" — $doi")
                    val inverted = item.optJSONObject("abstract_inverted_index")
                    val snippet = reconstructInvertedAbstract(inverted, maxWords = 45)
                    if (snippet.isNotBlank()) {
                        sb.append("\n  Summary: ").append(snippet)
                    }
                    sb.append("\n")
                }
                sb.toString().trim()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "OpenAlex fetch unavailable: ${e.message}")
            ""
        }
    }

    private fun reconstructInvertedAbstract(inverted: JSONObject?, maxWords: Int = 45): String {
        if (inverted == null || inverted.length() == 0) return ""
        val positioned = sortedMapOf<Int, String>()
        val keys = inverted.keys()
        while (keys.hasNext()) {
            val word = keys.next()
            val arr = inverted.optJSONArray(word) ?: continue
            for (i in 0 until arr.length()) {
                val pos = arr.optInt(i, -1)
                if (pos in 0 until maxWords) {
                    positioned[pos] = word
                }
            }
        }
        return positioned.values.joinToString(" ").trim()
    }

    internal fun fetchArxivPreprints(
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): String {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://export.arxiv.org/"
            val url = "${base}api/query?search_query=all:$encoded&max_results=2"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return ""
                val xml = resp.readBounded().ifBlank { return "" }
                val entryRegex = Regex("<entry>([\\s\\S]*?)</entry>")
                val titleRegex = Regex("<title>([\\s\\S]*?)</title>")
                val summaryRegex = Regex("<summary>([\\s\\S]*?)</summary>")
                val entries = entryRegex.findAll(xml).take(2).toList()
                if (entries.isEmpty()) return ""
                val sb = StringBuilder()
                for (entry in entries) {
                    val block = entry.groupValues[1]
                    val title = titleRegex.find(block)?.groupValues?.get(1)?.replace(WHITESPACE_REGEX, " ")?.trim() ?: continue
                    val summary = summaryRegex.find(block)?.groupValues?.get(1)?.replace(WHITESPACE_REGEX, " ")?.trim()?.take(240) ?: ""
                    sb.append("• **arXiv:** ").append(title)
                    if (summary.isNotBlank()) sb.append("\n  ").append(summary).append("...")
                    sb.append("\n")
                }
                sb.toString().trim()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "arXiv fetch unavailable: ${e.message}")
            ""
        }
    }

    internal fun fetchCrossRefResearch(
        query: String,
        httpClient: OkHttpClient,
        baseUrlOverride: String? = null
    ): String {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val base = baseUrlOverride?.let { if (it.endsWith("/")) it else "$it/" }
                ?: "https://api.crossref.org/"
            val url = "${base}works?query=$encoded&rows=2&select=title,published,DOI,author"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()

            executeGet(httpClient, req, isTestOverride = baseUrlOverride != null).use { resp ->
                if (!resp.isSuccessful) return ""
                val body = resp.readBounded().ifBlank { return "" }
                val items = JSONObject(body).optJSONObject("message")?.optJSONArray("items") ?: JSONArray()
                if (items.length() == 0) return ""
                val sb = StringBuilder()
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val title = item.optJSONArray("title")?.optString(0)?.trim().orEmpty()
                    if (title.isBlank()) continue
                    val doi = item.optString("DOI", "").trim()
                    val year = item.optJSONObject("published")
                        ?.optJSONArray("date-parts")
                        ?.optJSONArray(0)
                        ?.optInt(0, 0) ?: 0
                    val authorObj = item.optJSONArray("author")?.optJSONObject(0)
                    val authorName = listOfNotNull(
                        authorObj?.optString("given")?.takeIf { it.isNotBlank() },
                        authorObj?.optString("family")?.takeIf { it.isNotBlank() }
                    ).joinToString(" ")

                    sb.append("• **CrossRef:** $title")
                    if (year > 0) sb.append(" ($year)")
                    if (authorName.isNotBlank()) sb.append(" — $authorName")
                    if (doi.isNotBlank()) sb.append(" [DOI: $doi]")
                    sb.append("\n")
                }
                sb.toString().trim()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.d("AutonomousKnowledge", "CrossRef fetch unavailable: ${e.message}")
            ""
        }
    }

    /**
     * Fetches and cleans a public HTTPS webpage into readable text (SSRF-protected).
     */
    fun fetchReadableWebpage(
        url: String,
        httpClient: OkHttpClient = ExternalAiProviders.sharedFastWebClient
    ): Result<Pair<String, String>> {
        if (!GitHubPluginEngine.isSafePublicHttpsUrl(url)) {
            return Result.failure(IllegalArgumentException("Blocked unsafe or non-HTTPS URL: $url"))
        }
        return fetchReadableWebpageInternal(url, httpClient)
    }

    internal fun fetchReadableWebpageInternal(
        url: String,
        httpClient: OkHttpClient
    ): Result<Pair<String, String>> {
        return try {
            val req = Request.Builder()
                .url(url.trim())
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html, text/plain, application/xhtml+xml")
                .get()
                .build()

            val isLocalTestUrl = url.trim().startsWith("http://127.0.0.1") || url.trim().startsWith("http://localhost")
            executeGet(httpClient, req, isTestOverride = isLocalTestUrl).use { resp ->
                if (!resp.isSuccessful) {
                    return Result.failure(RuntimeException("HTTP ${resp.code}"))
                }
                val rawHtml = resp.readBounded(truncateOnOverflow = true)
                if (rawHtml.isBlank()) {
                    return Result.failure(RuntimeException("Empty response body"))
                }
                val titleMatch = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE).find(rawHtml)
                val title = decodeHtmlEntities(titleMatch?.groupValues?.get(1)?.replace(WHITESPACE_REGEX, " ")?.trim().orEmpty())
                    .ifBlank { url }
                val stripped = rawHtml
                    .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
                    .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
                    .replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
                    .replace(Regex("(?is)<svg[^>]*>.*?</svg>"), " ")
                    .replace(Regex("(?i)</?(p|div|li|h[1-6]|br|tr|section|article)[^>]*>"), "\n")
                    .replace(Regex("<[^>]+>"), " ")
                val cleanText = decodeHtmlEntities(stripped)
                    .lines()
                    .map { it.replace(Regex("[ \\t]+"), " ").trim() }
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
                    .take(12_000)

                Result.success(title to cleanText)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun decodeHtmlEntities(raw: String): String {
        return raw
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
    }

    fun formatKnowledgePoints(title: String, rawExtract: String, isBengali: Boolean): String {
        val cleanExtract = rawExtract.replace(Regex("\\s+"), " ").trim()
        val sentences = cleanExtract.split(Regex("(?<=[.!?।])\\s+"))
            .map { it.trim() }
            .filter { it.isNotBlank() && it.length > 8 }

        val overview = sentences.take(2).joinToString(" ")
        val bulletPoints = sentences.drop(2).take(6)

        return buildString {
            append(if (isBengali) "**$title** (উইকিপিডিয়া রেফারেন্স)\n\n" else "**$title** (Wikipedia Reference)\n\n")
            append(overview).append("\n\n")
            if (bulletPoints.isNotEmpty()) {
                bulletPoints.forEach { point ->
                    append("• $point\n")
                }
            }
        }.trimEnd()
    }

    /**
     * Extracts salient topic keywords by stripping question affixes.
     */
    fun extractTopicKeyword(prompt: String): String {
        var clean = prompt.trim()
        clean = STOP_WORDS_EN_REGEX.replace(clean, "")
        clean = TEMPORAL_NOISE_EN_REGEX.replace(clean, " ")
        clean = STOP_WORDS_BN_REGEX.replace(clean, " ")
        clean = PUNCTUATION_REGEX.replace(clean, " ").trim()
        val rawTokens = WHITESPACE_REGEX.split(clean).filter { it.isNotBlank() && it.length > 1 }
        val expanded = rawTokens
            .filterNot { it.lowercase(Locale.ROOT) in EN_FILLER_WORDS }
            .flatMap { token ->
                when (token.lowercase(Locale.ROOT)) {
                    "cm" -> listOf("chief", "minister")
                    "pm" -> listOf("prime", "minister")
                    "ceo" -> listOf("chief", "executive", "officer")
                    else -> listOf(token)
                }
            }
        val finalTokens = expanded.ifEmpty { rawTokens }
        return if (finalTokens.isNotEmpty()) finalTokens.take(6).joinToString(" ") else clean
    }

    /**
     * Evaluates arithmetic expressions deterministically.
     */
    fun tryCalculateMath(prompt: String): String? {
        val clean = prompt
            .replace(Regex("(?i)^(what is|calculate|solve|find|কত|মান কত|বলুন|বলো)\\s+"), "")
            .replace("=", "").replace("?", "").replace("।", "").trim()
        val match = MATH_REGEX.find(clean) ?: return null
        val num1 = match.groupValues[1].toDoubleOrNull() ?: return null
        val op = match.groupValues[2]
        val num2 = match.groupValues[3].toDoubleOrNull() ?: return null

        val (opSymbol, result) = when (op) {
            "+", "যোগ" -> Pair("+", num1 + num2)
            "-", "বিয়োগ" -> Pair("-", num1 - num2)
            "*", "x", "X", "×", "গুণ" -> Pair("×", num1 * num2)
            "/", "÷", "ভাগ" -> Pair("÷", if (num2 != 0.0) num1 / num2 else Double.NaN)
            "^" -> Pair("^", Math.pow(num1, num2))
            "%" -> Pair("%", num1 % num2)
            else -> return null
        }
        val formattedResult = if (result.isNaN()) "অসংজ্ঞায়িত (Undefined - Division by Zero)"
        else if (result % 1.0 == 0.0) result.toLong().toString()
        else String.format(Locale.US, "%.4f", result)

        return "$num1 $opSymbol $num2 = $formattedResult"
    }
}

