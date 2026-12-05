package com.ayra.ai.app.ai.studios

import android.content.Context
import com.ayra.ai.app.ai.plugins.GitHubPluginRegistry
import com.ayra.ai.app.data.InstalledGitHubPlugin
import org.json.JSONArray
import org.json.JSONObject

/**
 * Built-in Architecture Connectors linking:
 * - heygen-com/hyperframes (Deterministic HTML/CSS/JS Animated Composition Studio)
 * - OpenMontageInc/OpenMontage (Multi-Stage Agentic Video Production Pipeline)
 * - higgsfield-ai/higgsfield (Cinematic Camera Optics & GPU Diffusion Orchestration)
 *
 * All three engines execute natively inside Ayra AI's Photo, Video, Song & 3D Studios
 * AND can be registered/inspected cleanly in the GitHub Plugin Hub.
 */
object AiStudioRepoPresets {

    data class StudioRepoSpec(
        val repoFullName: String,
        val name: String,
        val owner: String,
        val primaryLanguage: String,
        val pluginType: String,
        val description: String,
        val capabilitiesSummary: String,
        val skillPromptContext: String,
        val topics: List<String>,
        val commands: List<Pair<String, String>>
    )

    val connectedRepositories: List<StudioRepoSpec> = listOf(
        StudioRepoSpec(
            repoFullName = "heygen-com/hyperframes",
            name = "hyperframes",
            owner = "heygen-com",
            primaryLanguage = "TypeScript / HTML5 Canvas",
            pluginType = "STUDIO_ENGINE",
            description = "Agent-native deterministic HTML/CSS/JS seekable video composition engine.",
            capabilitiesSummary = "heygen-com/hyperframes (STUDIO_ENGINE) — Renders frame-accurate multi-scene HTML5/Canvas kinetic video compositions natively in Ayra AI.",
            skillPromptContext = "=== CONNECTED STUDIO ENGINE: heygen-com/hyperframes ===\nDeterministic HTML/CSS/JS video timeline, seekable scenes, kinetic typography & layered shaders built into HyperframesEngine.kt.",
            topics = listOf("hyperframes", "video-generation", "html5-canvas", "motion-graphics"),
            commands = listOf(
                "Create Hyperframes Video 🎬" to "/video cinematic neon cyberpunk city reveal with hyperframes motion",
                "Create 9:16 Reels Video 📱" to "/video 9:16 reels golden hour ocean waves smooth tracking"
            )
        ),
        StudioRepoSpec(
            repoFullName = "OpenMontageInc/OpenMontage",
            name = "OpenMontage",
            owner = "OpenMontageInc",
            primaryLanguage = "TypeScript / YAML Pipeline",
            pluginType = "STUDIO_ENGINE",
            description = "Agentic end-to-end video production pipeline: Script -> Shots -> Visual Binding -> Transition Sequencing.",
            capabilitiesSummary = "OpenMontageInc/OpenMontage (STUDIO_ENGINE) — Multi-stage shot planning, mood palette extraction, and asset orchestration via OpenMontagePipelineEngine.kt.",
            skillPromptContext = "=== CONNECTED STUDIO ENGINE: OpenMontageInc/OpenMontage ===\nAgentic multi-stage video production system orchestrating AI scripts, shot timings, color palettes, and quality validation.",
            topics = listOf("openmontage", "agentic-video", "storyboard", "production-pipeline"),
            commands = listOf(
                "Plan 4-Shot Montage 🎥" to "/video futuristic space station orbital montage with glowing earthrise",
                "Compose Track + Visual 🎵" to "/song synthwave cyberpunk night drive"
            )
        ),
        StudioRepoSpec(
            repoFullName = "higgsfield-ai/higgsfield",
            name = "higgsfield",
            owner = "higgsfield-ai",
            primaryLanguage = "Python / PyTorch Optics",
            pluginType = "STUDIO_ENGINE",
            description = "Cinematic optical physics & distributed GPU orchestration architecture connected via OpenHiggsfieldEngine.",
            capabilitiesSummary = "higgsfield-ai/higgsfield (STUDIO_ENGINE) — Synthesizes FPV drone sweeps, 360 orbit dollies, Anamorphic T1.9 optics & volumetric lighting.",
            skillPromptContext = "=== CONNECTED STUDIO ENGINE: higgsfield-ai/higgsfield ===\nPhotometric optics, lens physics, camera trajectories, and remote GPU workflow compatibility (ComfyUI / AI Horde).",
            topics = listOf("higgsfield", "cinematography", "video-diffusion", "camera-motion"),
            commands = listOf(
                "FPV Drone Shot 🚁" to "/video aerial fpv drone orbit twilight alpine peaks 4k",
                "Generate HD Photo 🖼️" to "/image royal bengal tiger misty emerald jungle anamorphic light"
            )
        ),
        StudioRepoSpec(
            repoFullName = "Anil-matcha/Open-Generative-AI",
            name = "Open-Generative-AI",
            owner = "Anil-matcha",
            primaryLanguage = "TypeScript / Next.js + Muapi",
            pluginType = "STUDIO_ENGINE",
            description = "Unified open-source AI studio for GPT Image 2, Flux Dev, Wan 2.1 Video, and MMAudio v2 via Muapi & compatible servers.",
            capabilitiesSummary = "Anil-matcha/Open-Generative-AI (STUDIO_ENGINE) — Executes T2I/Img2Img photorealistic raster, real MP4 video, and AI soundtrack generation via OpenGenerativeAiClient.kt.",
            skillPromptContext = "=== CONNECTED STUDIO ENGINE: Anil-matcha/Open-Generative-AI ===\nUnified generation API for Image, Image Editing, Video (Wan 2.1), and Audio (MMAudio v2) connected directly inside Ayra Media Studios.",
            topics = listOf("open-generative-ai", "muapi", "flux", "wan-video", "mmaudio"),
            commands = listOf(
                "Open-Gen Photo Studio 🖼️" to "/image futuristic cyberpunk neon skyline glowing rain photorealistic 8k",
                "Open-Gen Wan 2.1 Video 🎬" to "/video cinematic drone orbit over glowing golden mountains twilight 4k",
                "Open-Gen AI Song + Audio 🎵" to "/song uplifting cinematic synthwave anthem atmospheric drums"
            )
        )
    )

    fun toPluginEntity(spec: StudioRepoSpec): InstalledGitHubPlugin {
        val now = System.currentTimeMillis()
        val commandsArr = JSONArray().apply {
            spec.commands.forEach { (title, prompt) ->
                put(JSONObject().put("title", title).put("prompt", prompt))
            }
        }
        return InstalledGitHubPlugin(
            repoFullName = spec.repoFullName,
            repoUrl = "https://github.com/${spec.repoFullName}",
            name = spec.name,
            owner = spec.owner,
            description = spec.description,
            defaultBranch = "main",
            stars = 0,
            primaryLanguage = spec.primaryLanguage,
            pluginType = spec.pluginType,
            topicsJson = JSONArray(spec.topics).toString(),
            capabilitiesSummary = spec.capabilitiesSummary,
            skillPromptContext = spec.skillPromptContext,
            openApiSpecJson = "[]",
            commandsJson = commandsArr.toString(),
            fileTreeJson = "[]",
            isEnabled = true,
            installedAt = now,
            lastSyncedAt = now
        )
    }

    suspend fun ensureStudioConnectorsRegistered(context: Context?): List<InstalledGitHubPlugin> {
        val existing = GitHubPluginRegistry.getAllPlugins(context)
        val existingNames = existing.map { it.repoFullName.lowercase() }.toSet()
        val installed = mutableListOf<InstalledGitHubPlugin>()
        connectedRepositories.forEach { spec ->
            if (spec.repoFullName.lowercase() !in existingNames) {
                val entity = toPluginEntity(spec)
                GitHubPluginRegistry.savePlugin(context, entity)
                installed.add(entity)
            }
        }
        return installed
    }
}
