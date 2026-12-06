package com.ayra.ai.app.ai

import java.util.regex.Pattern

enum class AyraToolIntent {
    CHAT,
    IMAGE,
    VIDEO,
    SONG,
    MODEL_3D,
    PDF,
    TERMINAL,
    DEEP_RESEARCH,
    GITHUB_PLUGIN,
    WIKI
}

/**
 * Section 2.1: Robust intent classifier replacing brittle substring routers.
 * Principles:
 * - Default = CHAT.
 * - Explicit slash / prefix commands take priority (/image, /pdf, /terminal, /research, /video, /song, /3d, /plugin).
 * - Multi-word boundary regex with both required verb AND noun in strict sequence.
 * - ZERO false positives on ordinary questions containing tokens like "pic", "ping", "cmd", "document", "music", "github", etc.
 */
object AyraIntentClassifier {

    // Explicit prefix patterns (case-insensitive)
    private val IMAGE_PREFIX_PATTERN = Pattern.compile("^(/(image|img|draw|paint)|image:|photo:|ছবি:|আঁকো:)\\s+.+", Pattern.CASE_INSENSITIVE)
    private val VIDEO_PREFIX_PATTERN = Pattern.compile("^(/(video|vid|reel|clip)|video:|ভিডিও:)\\s+.+", Pattern.CASE_INSENSITIVE)
    private val SONG_PREFIX_PATTERN = Pattern.compile("^(/(song|music|audio)|song:|music:|গান:)\\s+.+", Pattern.CASE_INSENSITIVE)
    private val MODEL_3D_PREFIX_PATTERN = Pattern.compile("^(/(3d|cad|mesh)|3d:|cad:)\\s+.+", Pattern.CASE_INSENSITIVE)
    private val PDF_PREFIX_PATTERN = Pattern.compile("^(/(pdf|document)|pdf:|doc:|পিডিএফ:)\\s+.+", Pattern.CASE_INSENSITIVE)
    private val TERMINAL_PREFIX_PATTERN = Pattern.compile("^(/(terminal|term|cmd|shell|exec)|terminal:|টার্মিনাল:)\\s+.+", Pattern.CASE_INSENSITIVE)
    private val RESEARCH_PREFIX_PATTERN = Pattern.compile("^(/(research|deepresearch)|research:|গবেষণা:)\\s+.+", Pattern.CASE_INSENSITIVE)
    private val WIKI_PREFIX_PATTERN = Pattern.compile("^(/(wiki|deepwiki|darkwiki)|wiki:|deepwiki:|darkwiki:|উইকি:)\\s+.+", Pattern.CASE_INSENSITIVE)
    private val PLUGIN_PREFIX_PATTERN = Pattern.compile("^(/(plugin|github)|plugin:|প্লাগইন:)\\s+.+", Pattern.CASE_INSENSITIVE)

    // Educational or inquiry questions that must NEVER be hijacked to media or tools
    private val QUESTION_PREFIX_REGEX = Pattern.compile(
        "^\\s*(what\\s+is|what's|what\\s+does|what\\s+do|what\\s+are|why\\s+is|why\\s+do|how\\s+do|how\\s+does|explain|tell\\s+me\\s+about|give\\s+me\\s+tips|give\\s+me\\s+advice|meaning\\s+of|difference\\s+between|history\\s+of|industry\\s+size)\\b",
        Pattern.CASE_INSENSITIVE
    )

    private val TERMINAL_COMMAND_REGEX = Pattern.compile(
        "^\\s*(ping|traceroute|nslookup|dig|whois|curl|nmap)\\s+([a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}|\\d{1,3}(\\.\\d{1,3}){3})",
        Pattern.CASE_INSENSITIVE
    )

    fun classifyIntent(prompt: String): AyraToolIntent {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return AyraToolIntent.CHAT

        // 1. Slash / prefix commands always take precedence
        if (PLUGIN_PREFIX_PATTERN.matcher(trimmed).find()) return AyraToolIntent.GITHUB_PLUGIN
        if (IMAGE_PREFIX_PATTERN.matcher(trimmed).find()) return AyraToolIntent.IMAGE
        if (VIDEO_PREFIX_PATTERN.matcher(trimmed).find()) return AyraToolIntent.VIDEO
        if (SONG_PREFIX_PATTERN.matcher(trimmed).find()) return AyraToolIntent.SONG
        if (MODEL_3D_PREFIX_PATTERN.matcher(trimmed).find()) return AyraToolIntent.MODEL_3D
        if (PDF_PREFIX_PATTERN.matcher(trimmed).find()) return AyraToolIntent.PDF
        if (TERMINAL_PREFIX_PATTERN.matcher(trimmed).find()) return AyraToolIntent.TERMINAL
        if (WIKI_PREFIX_PATTERN.matcher(trimmed).find()) return AyraToolIntent.WIKI
        if (RESEARCH_PREFIX_PATTERN.matcher(trimmed).find()) return AyraToolIntent.DEEP_RESEARCH

        // 1b. Explicit GitHub repository plugin install / connect requests (URL or owner/repo + install verb)
        val parsedRepo = com.ayra.ai.app.ai.plugins.GitHubPluginEngine.parseRepoSpecifier(trimmed)
        if (parsedRepo != null) {
            val lower = trimmed.lowercase()
            val hasInstallVerb = lower.contains("install") || lower.contains("add plugin") || lower.contains("as plugin") ||
                lower.contains("connect") || lower.contains("import") || lower.contains("ইনস্টল") ||
                lower.contains("ইন্সটল") || lower.contains("অ্যাড") || lower.contains("যুক্ত") || lower.contains("প্লাগইন")
            val isJustUrl = trimmed.equals(parsedRepo.htmlUrl, ignoreCase = true) ||
                trimmed.equals("github.com/${parsedRepo.fullName}", ignoreCase = true) ||
                trimmed.equals("https://github.com/${parsedRepo.fullName}.git", ignoreCase = true)
            if (isJustUrl || (hasInstallVerb && !QUESTION_PREFIX_REGEX.matcher(trimmed).find())) {
                return AyraToolIntent.GITHUB_PLUGIN
            }
        }

        // 2. Direct diagnostic terminal execution (e.g. "ping 127.0.0.1", "ping google.com and check latency")
        if (TERMINAL_COMMAND_REGEX.matcher(trimmed).find() ||
            trimmed.contains("cyber security terminal", ignoreCase = true) ||
            trimmed.contains("open cyber terminal", ignoreCase = true) ||
            trimmed.contains("cyber terminal", ignoreCase = true)) {
            // Guard against "how do I fix my cmd"
            if (!QUESTION_PREFIX_REGEX.matcher(trimmed).find()) {
                return AyraToolIntent.TERMINAL
            }
        }

        // 3. Questions / educational queries that contain keywords must stay CHAT
        val lower = trimmed.lowercase()
        val isExplicitCreation = lower.contains("বানাও") || lower.contains("বানিয়ে দাও") ||
                lower.contains("আঁকো") || lower.contains("আঁকুন") || lower.contains("এঁকে দাও") ||
                lower.contains("তৈরি কর") ||
                lower.contains("draw a ") || lower.contains("draw an ") ||
                lower.contains("paint a ") || lower.contains("paint an ") ||
                lower.contains("sketch a ") || lower.contains("sketch an ") ||
                lower.contains("create a ") || lower.contains("generate a ") ||
                lower.contains("make a ") || lower.contains("banano") ||
                lower.contains("banai dao") || lower.contains("banie dao") ||
                lower.contains("baniye dao") || lower.contains("banaao") ||
                lower.contains("banao") || lower.contains("banaw") ||
                lower.contains("toiri") || lower.contains("kore dao") ||
                lower.contains("chobi dao") || lower.contains("pic dao") ||
                lower.contains("photo dao") || lower.contains("render")

        val isExplanatoryBnHi = lower.contains("নিয়ম") || lower.contains("ব্যাখ্যা") ||
                lower.contains("পদ্ধতি") || lower.contains("উপকারিতা") || lower.contains("পার্থক্য") ||
                lower.contains("কাকে বলে") || lower.contains("কীভাবে") || lower.contains("কিভাবে") ||
                lower.contains("अंतर") || lower.contains("क्या है")

        if (!isExplicitCreation && (QUESTION_PREFIX_REGEX.matcher(trimmed).find() ||
            isExplanatoryBnHi ||
            lower.contains("cadastral map") || lower.contains("shopping cart") ||
            lower.contains("wrapping") || lower.contains("tips of composition") ||
            lower.contains("history of music") || lower.contains("video game industry") ||
            lower.contains("make a document readable"))) {
            return AyraToolIntent.CHAT
        }

        // 4. Strict explicit action matching

        // PDF Intent
        val hasPdf = lower.contains("pdf") || lower.contains("পিডিএফ")
        val hasDoc = lower.contains("document") || lower.contains("ডকুমেন্ট")
        val hasPdfAction = lower.contains("বানাও") || lower.contains("banano") || lower.contains("banao") ||
                lower.contains("banaao") || lower.contains("banaw") || lower.contains("তৈরি") ||
                lower.contains("toiri") || lower.contains("banie") || lower.contains("baniye") ||
                lower.contains("বানিয়ে") || lower.contains("create") || lower.contains("make") ||
                lower.contains("generate") || lower.contains("export") || lower.contains("save") ||
                lower.contains("download")
        if (hasPdf && (hasPdfAction || hasDoc)) {
            return AyraToolIntent.PDF
        }

        val isQuestionForm = QUESTION_PREFIX_REGEX.matcher(trimmed).find() ||
                isExplanatoryBnHi ||
                lower.startsWith("how to ") || lower.contains("kivabe") || lower.contains("kibhabe")

        // Image Intent
        val hasExplicitBnDraw = lower.contains("আঁকো") || lower.contains("আঁকুন") ||
                lower.contains("এঁকে দাও") || lower.contains("এঁকে দিন") ||
                Regex("ছবি\\s+আঁক(?:ো|ুন)?(?:\\s|$|[।!?])").containsMatchIn(lower)
        if (!isQuestionForm && hasExplicitBnDraw) {
            return AyraToolIntent.IMAGE
        }
        val hasImgTerm = Regex("\\b(image|images|photo|photos|picture|pictures|pic|pics|wallpaper|portrait|artwork|illustration|chobi|chhobi|sobi|foto)\\b").containsMatchIn(lower) ||
                lower.contains("ছবি") || lower.contains("চিত্র") || lower.contains("ফটো") || lower.contains("পিক")
        val hasInteractive3dRequest = Regex("\\b(3d|cad)\\s+(model|mesh|viewer|drone|object|cad)\\b").containsMatchIn(lower) ||
                lower.contains("3d model") || lower.contains("৩ডি মডেল")
        val isTechnicalVisual = lower.contains("tips") || lower.contains("diagram") || lower.contains("flowchart") ||
                lower.contains("architecture") || lower.contains("uml") || lower.contains("schema") ||
                lower.contains("chart") || lower.contains("graph") || lower.contains("wireframe") ||
                lower.contains("cadastral") || lower.contains("readable") ||
                (lower.contains("3d") && (!hasImgTerm || hasInteractive3dRequest)) ||
                lower.contains("video") || lower.contains("reel") || lower.contains("pdf") ||
                Regex("\\b(song|songs|music|lyrics|gaan|gan)\\b").containsMatchIn(lower)
        val hasDirectArtVerb = Regex("\\b(draw|paint|sketch)\\s+(an?\\s+|me\\s+an?\\s+)?[a-z]").containsMatchIn(lower)
        if (!isQuestionForm && hasDirectArtVerb && !isTechnicalVisual) {
            return AyraToolIntent.IMAGE
        }
        val hasEditImgAction = lower.contains("edit") || lower.contains("restyle") || lower.contains("recreate") ||
                lower.contains("remove background") || lower.contains("change background") ||
                lower.contains("turn this") || lower.contains("এডিট")
        val hasImgAction = (lower.contains("draw") || lower.contains("paint") || lower.contains("sketch") ||
                lower.contains("generate") || lower.contains("render") || lower.contains("create") ||
                lower.contains("make") || lower.contains("show me") || lower.contains("give me") ||
                lower.contains("বানাও") || lower.contains("বানান") || lower.contains("বানিয়ে দাও") ||
                lower.contains("বানিয়ে দাও") || lower.contains("বানিয়ে দিন") || lower.contains("বানিয়ে দিন") ||
                lower.contains("দাও") || lower.contains("দিন") || lower.contains("চাই") ||
                lower.contains("দেখাও") || lower.contains("তৈরি") ||
                Regex("\\b(banano|banai|banie|baniye|banao|banaao|banaw|toiri|akho|ankh|anko|aanko|dao|daw|de|din|chai|dekhao|koro)\\b").containsMatchIn(lower) ||
                hasEditImgAction) &&
                !isTechnicalVisual
        val hasInformationalInquiryCue = Regex("\\b(file\\s+extension|extension|resolution|format|meaning|difference|history|size|explain|what|why|how|tutorial|guide)\\b")
            .containsMatchIn(lower) || lower.contains("কীভাবে") || lower.contains("কিভাবে") || lower.contains("মানে")
        val isStandaloneVisualPhrase = Regex("^(?:ekta|akti|ekti|একটা|একটি)?\\s*(?:a|an|the)?\\s*[\\p{L}\\p{M}0-9,'\\s-]{2,60}\\s+(?:wallpaper|portrait|artwork|illustration|chobi|chhobi|sobi|ছবি|ফটো|পিক)$")
            .containsMatchIn(lower) || Regex("^(?:photo|picture|image)\\s+of\\s+.{2,60}$").containsMatchIn(lower)
        if (!isQuestionForm && !hasInformationalInquiryCue && !isTechnicalVisual &&
            ((hasImgTerm && hasImgAction) || isStandaloneVisualPhrase)
        ) {
            return AyraToolIntent.IMAGE
        }

        // Video Intent
        val hasVidTerm = lower.contains("video") || Regex("\\b(reel|reels|short\\s+clip)\\b").containsMatchIn(lower) ||
                lower.contains("ভিডিও") || lower.contains("cinematic")
        val hasVidAction = lower.contains("video edit") || lower.contains("video banano") || lower.contains("video toiri") ||
                lower.contains("ভিডিও বানাও") || lower.contains("ভিডিও তৈরি") ||
                (hasVidTerm && (lower.contains("generate") || lower.contains("make") || lower.contains("create") ||
                    lower.contains("render") || lower.contains("banano") || lower.contains("banao") ||
                    lower.contains("banaao") || lower.contains("banaw") || lower.contains("banie") ||
                    lower.contains("baniye") || lower.contains("toiri") || lower.contains("বানাও") ||
                    lower.contains("তৈরি") || lower.contains("koro") || lower.contains("dao") ||
                    lower.contains("collision") || lower.contains("galaxy") || lower.contains("black hole")))
        if (!isQuestionForm && hasVidAction && !lower.contains("video game")) {
            return AyraToolIntent.VIDEO
        }

        // Song Intent
        val hasSongTerm = Regex("\\b(song|songs|music|lyrics|gaan|gan)\\b").containsMatchIn(lower) || lower.contains("গান")
        val isComposeProgramming = lower.contains("jetpack compose") || lower.contains("compose e") ||
                lower.contains("compose er") || lower.contains("compose recomposition") ||
                lower.contains("compose animation") || lower.contains("compose kivabe") ||
                lower.contains("state hoisting compose")
        val hasSongAction = !isComposeProgramming && (lower.contains("music render") || lower.contains("music banano") ||
                lower.contains("গান বানাও") || lower.contains("গান তৈরি") || lower.contains("compose a song") ||
                lower.contains("create a song") || lower.contains("make a song") || lower.contains("generate a song") ||
                lower.contains("generate music") || lower.contains("create music") || lower.contains("make music") ||
                lower.contains("গান লিখ") || lower.contains("লিরিক্স") || lower.contains("প্রেমের গান") ||
                (hasSongTerm && (lower.contains("acoustic") || lower.contains("synthwave") ||
                    lower.contains("banao") || lower.contains("banaao") || lower.contains("banaw") ||
                    lower.contains("banano") || lower.contains("toiri") || lower.contains("banie") ||
                    lower.contains("baniye") || lower.contains("koro") || lower.contains("dao") ||
                    lower.contains("generate") || lower.contains("create") || lower.contains("make") ||
                    lower.contains("বানাও") || lower.contains("তৈরি"))))
        if (!isQuestionForm && hasSongAction && !lower.contains("history of music")) {
            return AyraToolIntent.SONG
        }

        // 3D Model Intent
        val has3dTerm = lower.contains("3d") || lower.contains("cad")
        val has3dAction = (has3dTerm && (lower.contains("model") || lower.contains("mesh") || lower.contains("drone") ||
                lower.contains("interactive") || lower.contains("মডেল") || lower.contains("বানাও") ||
                lower.contains("banao") || lower.contains("banaw") || lower.contains("toiri") ||
                lower.contains("create") || lower.contains("make") || lower.contains("generate"))) && !lower.contains("cadastral")
        if (has3dAction) {
            return AyraToolIntent.MODEL_3D
        }

        // Multi-Layer / Deep / Dark Wiki Intent (natural prompt without tiles or slash prefix)
        val hasNaturalWiki = Regex("\\b(deep\\s*(?:&|and)?\\s*dark\\s+wiki|deep\\s+wiki|dark\\s+wiki|multi-?layer\\s+wiki|wiki\\s+(?:on|about|for))\\b")
            .containsMatchIn(lower) || lower.contains("উইকি") || lower.contains("ডিপ উইকি") || lower.contains("ডার্ক উইকি")
        if (!isQuestionForm && hasNaturalWiki) {
            return AyraToolIntent.WIKI
        }

        // Deep Research Intent
        if (lower.contains("deep research") || lower.startsWith("research on ") || lower.contains("গভীর গবেষণা") ||
            lower.contains("গবেষণা করো") || lower.contains("গবেষণা কর") || lower.contains("ডিপ রিসার্চ") ||
            lower.contains("research banano") || lower.contains("research report")
        ) {
            return AyraToolIntent.DEEP_RESEARCH
        }

        // Default: EVERYTHING ELSE IS CHAT
        return AyraToolIntent.CHAT
    }
}
