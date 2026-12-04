package com.ayra.ai.app.ai.studios

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Deterministic Seekable HTML5/CSS/JS Animated Composition Engine inspired by Hyperframes (heygen-com/hyperframes).
 *
 * Compiles an [OpenMontagePlan] (shot breakdown + camera physics + color palettes + optional AI keyframe bitmaps)
 * into a self-contained, offline-capable, CSP-locked 60fps HTML5 Canvas video player with:
 * - Deterministic timeline clock & seek API (`window.hyperframesSeek(sec)`, `window.hyperframesSetPlaying(bool)`)
 * - Multi-scene transitions, Ken Burns optical transforms, particle/aurora volumetric shaders, and kinetic captions
 * - Strict zero-network CSP (`default-src 'none'; img-src data:; script-src 'unsafe-inline'; style-src 'unsafe-inline';`)
 */
object HyperframesEngine {

    private const val MAX_EMBEDDED_KEYFRAME_DIM = 720

    fun compileHtmlComposition(
        plan: OpenMontagePlan,
        keyframeFiles: List<File> = emptyList()
    ): String {
        val dataUris = keyframeFiles.take(3).mapNotNull { encodeFileToSafeDataUri(it) }
        val shotsJson = JSONArray().apply {
            plan.shots.forEachIndexed { idx, s ->
                put(
                    JSONObject().apply {
                        put("index", s.index)
                        put("title", s.title)
                        put("subtitle", s.subtitle)
                        put("duration", s.durationSec.toDouble())
                        put("cameraMove", s.cameraMove)
                        put("motif", s.visualMotif)
                        put("primary", s.primaryHex)
                        put("accent", s.accentHex)
                        put("transition", s.transition)
                        put("imgIndex", if (dataUris.isNotEmpty()) idx % dataUris.size else -1)
                    }
                )
            }
        }.toString()

        val imagesJson = JSONArray(dataUris).toString()
        val safeTitle = escapeHtmlText(plan.title.take(64))
        val safeCamera = escapeHtmlText(plan.cameraMotion.take(48))
        val safeLens = escapeHtmlText(plan.lensType.take(48))

        return """
<!doctype html>
<html>
<head>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; script-src 'unsafe-inline'; style-src 'unsafe-inline';">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<style>
*{box-sizing:border-box}
html,body{margin:0;padding:0;width:100%;height:100%;background:#040711;overflow:hidden;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;color:#f8fafc}
#stage{position:relative;width:100%;height:100%;overflow:hidden}
canvas{display:block;width:100%;height:100%}
#hudTop{position:absolute;top:8px;left:10px;right:10px;display:flex;justify-content:space-between;align-items:center;pointer-events:none;font-size:10px}
.pill{background:rgba(4,9,20,0.72);border:1px solid rgba(0,229,255,0.45);color:#00e5ff;padding:2px 7px;border-radius:999px;font-weight:700;letter-spacing:0.4px}
#hudBottom{position:absolute;left:10px;right:10px;bottom:8px;pointer-events:none}
#captionBox{background:linear-gradient(180deg,rgba(4,7,17,0.12),rgba(4,7,17,0.88));padding:8px 10px 6px;border-radius:10px;border-left:3px solid #00e5ff}
#shotTitle{font-size:11px;font-weight:700;color:#00e5ff;letter-spacing:0.4px;text-transform:uppercase}
#shotSub{font-size:12px;font-weight:500;color:#f8fafc;margin-top:2px;line-height:1.3}
#timeMeta{font-size:9.5px;color:#94a3b8;margin-top:4px;font-family:monospace}
</style>
</head>
<body>
<div id="stage">
  <canvas id="hf"></canvas>
  <div id="hudTop">
    <span class="pill">HYPERFRAMES • $safeTitle</span>
    <span class="pill">$safeCamera</span>
  </div>
  <div id="hudBottom">
    <div id="captionBox">
      <div id="shotTitle">Loading Composition...</div>
      <div id="shotSub">$safeLens</div>
      <div id="timeMeta">00:00 / 00:00</div>
    </div>
  </div>
</div>
<script>
const SHOTS = $shotsJson;
const IMG_SRCS = $imagesJson;
const imgs = IMG_SRCS.map(src => {
  const im = new Image();
  im.src = src;
  return im;
});
const canvas = document.getElementById('hf');
const ctx = canvas.getContext('2d');
const shotTitleEl = document.getElementById('shotTitle');
const shotSubEl = document.getElementById('shotSub');
const timeMetaEl = document.getElementById('timeMeta');

let playing = true;
let simTime = 0;
let lastRaf = performance.now();
const totalDuration = Math.max(1, SHOTS.reduce((acc, s) => acc + (s.duration || 3.5), 0));

const particles = Array.from({length: 56}, (_, i) => ({
  x: (i * 0.6180339887) % 1,
  y: (i * 0.3819660113) % 1,
  r: 1 + (i % 4) * 0.9,
  spd: 0.015 + (i % 5) * 0.008,
  alpha: 0.25 + (i % 3) * 0.2
}));

window.hyperframesSetPlaying = function(p) {
  playing = !!p;
  lastRaf = performance.now();
};
window.hyperframesSeek = function(sec) {
  simTime = ((Number(sec) || 0) % totalDuration + totalDuration) % totalDuration;
};
window.hyperframesNextShot = function() {
  let acc = 0;
  for (let i = 0; i < SHOTS.length; i++) {
    acc += SHOTS[i].duration;
    if (acc > simTime + 0.05) {
      simTime = acc % totalDuration;
      return;
    }
  }
  simTime = 0;
};

function currentShotAt(t) {
  let acc = 0;
  for (let i = 0; i < SHOTS.length; i++) {
    const d = SHOTS[i].duration || 3.5;
    if (t < acc + d || i === SHOTS.length - 1) {
      return { shot: SHOTS[i], index: i, localT: Math.max(0, t - acc), norm: Math.min(1, Math.max(0, (t - acc) / d)) };
    }
    acc += d;
  }
  return { shot: SHOTS[0], index: 0, localT: 0, norm: 0 };
}

function drawGenerativeScene(w, h, shot, t, norm) {
  const grad = ctx.createLinearGradient(0, 0, w, h);
  grad.addColorStop(0, '#050814');
  grad.addColorStop(0.55, shot.primary + '38');
  grad.addColorStop(1, shot.accent + '48');
  ctx.fillStyle = grad;
  ctx.fillRect(0, 0, w, h);

  const im = (shot.imgIndex >= 0 && imgs[shot.imgIndex] && imgs[shot.imgIndex].complete && imgs[shot.imgIndex].naturalWidth > 0)
    ? imgs[shot.imgIndex] : null;

  if (im) {
    const scale = 1.0 + 0.14 * norm;
    const panX = Math.sin(t * 0.55) * w * 0.03;
    const panY = Math.cos(t * 0.45) * h * 0.02;
    const iw = im.naturalWidth, ih = im.naturalHeight;
    const fit = Math.max((w * scale) / iw, (h * scale) / ih);
    const dw = iw * fit, dh = ih * fit;
    ctx.save();
    ctx.globalAlpha = Math.min(1, Math.min(norm / 0.18, (1 - norm) / 0.14 + 0.2));
    ctx.drawImage(im, (w - dw) / 2 + panX, (h - dh) / 2 + panY, dw, dh);
    ctx.restore();
  } else {
    // Volumetric Hyperframes Canvas Synth Layers tailored to scene motif
    ctx.save();
    for (let wave = 0; wave < 4; wave++) {
      ctx.beginPath();
      const baseY = h * (0.36 + wave * 0.12);
      ctx.moveTo(0, h);
      for (let x = 0; x <= w; x += Math.max(12, w / 28)) {
        const y = baseY + Math.sin(x * 0.012 + t * (1.1 + wave * 0.35) + wave) * (24 + wave * 8)
                  + Math.cos(x * 0.005 - t * 0.7) * 14;
        ctx.lineTo(x, y);
      }
      ctx.lineTo(w, h);
      ctx.closePath();
      ctx.fillStyle = wave % 2 === 0 ? shot.primary + '26' : shot.accent + '22';
      ctx.fill();
    }
    // Kinetic focal light orb / optical flare
    const ox = w * (0.5 + 0.24 * Math.sin(t * 0.7 + shot.index));
    const oy = h * (0.42 + 0.12 * Math.cos(t * 0.9));
    const rg = ctx.createRadialGradient(ox, oy, 4, ox, oy, Math.min(w, h) * 0.48);
    rg.addColorStop(0, '#ffffffcc');
    rg.addColorStop(0.22, shot.primary + 'aa');
    rg.addColorStop(0.6, shot.accent + '33');
    rg.addColorStop(1, 'transparent');
    ctx.fillStyle = rg;
    ctx.fillRect(0, 0, w, h);
    ctx.restore();
  }

  // Atmospheric particle bokeh motion
  ctx.save();
  for (let i = 0; i < particles.length; i++) {
    const pt = particles[i];
    const px = ((pt.x + t * pt.spd) % 1) * w;
    const py = ((pt.y + Math.sin(t * 0.6 + i) * 0.04 + 1) % 1) * h;
    ctx.beginPath();
    ctx.arc(px, py, pt.r, 0, Math.PI * 2);
    ctx.fillStyle = (i % 2 === 0 ? shot.primary : '#ffffff');
    ctx.globalAlpha = pt.alpha;
    ctx.fill();
  }
  ctx.restore();

  // Anamorphic cinema vignette
  const vig = ctx.createRadialGradient(w / 2, h / 2, Math.min(w, h) * 0.25, w / 2, h / 2, Math.max(w, h) * 0.78);
  vig.addColorStop(0, 'transparent');
  vig.addColorStop(1, 'rgba(3,6,15,0.62)');
  ctx.fillStyle = vig;
  ctx.fillRect(0, 0, w, h);
}

function fmtSec(s) {
  const sec = Math.floor(s);
  return String(Math.floor(sec / 60)).padStart(2, '0') + ':' + String(sec % 60).padStart(2, '0');
}

function frame(now) {
  const dt = Math.min(0.1, Math.max(0, (now - lastRaf) / 1000));
  lastRaf = now;
  if (playing) {
    simTime = (simTime + dt) % totalDuration;
  }

  const dpr = Math.min(2, window.devicePixelRatio || 1);
  const w = Math.max(240, Math.floor(canvas.clientWidth * dpr));
  const h = Math.max(160, Math.floor(canvas.clientHeight * dpr));
  if (canvas.width !== w || canvas.height !== h) {
    canvas.width = w; canvas.height = h;
  }

  const state = currentShotAt(simTime);
  drawGenerativeScene(w, h, state.shot, simTime, state.norm);

  shotTitleEl.textContent = 'Shot ' + (state.index + 1) + '/' + SHOTS.length + ' • ' + state.shot.title + ' (' + state.shot.cameraMove + ')';
  shotSubEl.textContent = state.shot.subtitle;
  timeMetaEl.textContent = fmtSec(simTime) + ' / ' + fmtSec(totalDuration) + '  •  60fps Deterministic Hyperframes';

  requestAnimationFrame(frame);
}
requestAnimationFrame(frame);
</script>
</body>
</html>
        """.trimIndent()
    }

    private fun encodeFileToSafeDataUri(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while ((bounds.outWidth / sample) > MAX_EMBEDDED_KEYFRAME_DIM ||
                (bounds.outHeight / sample) > MAX_EMBEDDED_KEYFRAME_DIM
            ) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos)
            bmp.recycle()
            val bytes = baos.toByteArray()
            if (bytes.size > 480_000) return null
            "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        } catch (e: Exception) {
            null
        }
    }

    private fun escapeHtmlText(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
}
