package com.walletfast

import android.annotation.SuppressLint
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.view.animation.OvershootInterpolator
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputFilter
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader


class MainActivity : Activity() {

    // id is stable and never reused: transactions and templates point to the id, not to the list position
    private class Acc(
        val id: Int,
        var name: String,
        var open: Double,
        var color: Int = 0,        // 0 = default card look
        var img: String? = null,   // file name inside filesDir/tpl
        var tplOnly: Boolean = false,  // true = hidden from the Income / Expense lists (still in Transfer)
        var sav: Boolean = false,      // true = savings account: plain amount in its own unit, not part of Total Balance
        var unit: String = "",         // savings only: "gram", "USD", "BTC"...
        var pas: Boolean = false       // true = passive account (₺, excluded from Total Balance, e.g. arcade / meal card)
    ) {
        // normal money account: can be the active account
        val plain: Boolean get() = !sav && !pas && !tplOnly
    }

    private class Tpl(
        var label: String,
        var amt: Double,
        var acc: Int = -1,
        var color: Int = 0,
        var img: String? = null,
        var ask: Int = 0,
        var cat: String = "",      // category id, "" = none
        val id: String = UUID.randomUUID().toString().replace("-", "").substring(0, 10)
    )

    // to >= 0 means a transfer: amt (always positive) leaves account `acc` and arrives in account `to`
    private class Tx(val id: String, val t: Long, val acc: Int, val label: String, val amt: Double, val to: Int = -1, val cat: String = "", val tpl: String = "", val amt2: Double = -1.0)

    // a category the user made himself (built-in ones are in EXP_CATS / INC_CATS). kind: 0 = income, 1 = expense
    private class Cat(val id: String, var name: String, val kind: Int)
    private class Style(var color: Int, var img: String?)
    // the Options of an account while its editor is open (auto = "hide" was auto-enabled by passive switch)
    private class AccOpts(var hide: Boolean, val sav: Boolean, var unit: String, var pas: Boolean = false, var auto: Boolean = false)
    private class Sw(val view: View, val set: (Boolean) -> Unit)
    private class Look(val bmp: Bitmap?, val styled: Boolean, val light: Boolean, val tc: Int, val sub: Int)

    // everything the config JSON holds (also used by backups)
    private class Cfg(
        val accs: List<Acc>, val tpls: List<Tpl>, val active: Int,
        val nid: Int, val autoClose: Boolean, val vibrate: Boolean, val lang: String,
        val cats: List<Cat>, val winterMode: Int = 0, val migrated: Boolean = false,
        val snowHeavy: Boolean = false, val nyMode: Int = 0, val nyBurst: Boolean = false,
        val hwMode: Int = 0, val hwSpooky: Boolean = false,
        val valMode: Int = 0, val valPetals: Boolean = false,
        val sakMode: Int = 0, val sakStorm: Boolean = false,
        val perMode: Int = 0, val perStorm: Boolean = false
    )

    // a parsed backup file, checked and ready to be applied
    private class Backup(val cfg: Cfg, val txs: List<Tx>, val images: Map<String, ByteArray>, val exported: Long)

    // center-crop bitmap drawable (no intrinsic size, so it never changes the card's height)
    private class CropDrawable(private val b: Bitmap) : Drawable() {
        private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val s = Math.max(w / b.width, h / b.height)
            val dx = (w - b.width * s) / 2f
            val dy = (h - b.height * s) / 2f
            c.save()
            c.clipRect(bounds)
            c.translate(bounds.left + dx, bounds.top + dy)
            c.scale(s, s)
            c.drawBitmap(b, 0f, 0f, p)
            c.restore()
        }

        override fun setAlpha(a: Int) { p.alpha = a }
        override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    // dithered gradient: 8-bit renkte oluşan bant çizgilerini noise ile dağıtır, köşeler yuvarlak
    private class SmoothDrawable(private val top: Int, private val bottom: Int, private val radius: Float) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rect = RectF()

        override fun onBoundsChange(b: Rect) {
            val w = b.width()
            val h = b.height()
            if (w <= 0 || h <= 0) { p.shader = null; return }
            p.shader = BitmapShader(make(top, bottom, w, h), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            rect.set(0f, 0f, w.toFloat(), h.toFloat())
            invalidateSelf()
        }

        override fun draw(c: Canvas) {
            if (p.shader == null) return
            c.save()
            c.translate(bounds.left.toFloat(), bounds.top.toFloat())
            c.drawRoundRect(rect, radius, radius, p)
            c.restore()
        }

        override fun setAlpha(a: Int) { p.alpha = a; invalidateSelf() }
        override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf; invalidateSelf() }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        companion object {
            private val cache = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean = size > 48
            }
            // 16.16 fixed-point TPDF dither noise: (-0.5..+1.5) * 65536 (pre-baked +0.5f rounding bias)
            private val noise16 = IntArray(128 * 128).also {
                val r = java.util.Random(7)
                for (i in it.indices) it[i] = ((r.nextFloat() + r.nextFloat() - 0.5f) * 65536f).toInt()
            }
            private var scratch = IntArray(0)

            fun make(top: Int, bottom: Int, w: Int, h: Int): Bitmap {
                val key = "$top|$bottom|$w|$h"
                cache[key]?.let { return it }
                val tr = (top shr 16) and 0xFF
                val tg = (top shr 8) and 0xFF
                val tb = top and 0xFF
                val dr = ((bottom shr 16) and 0xFF) - tr
                val dg = ((bottom shr 8) and 0xFF) - tg
                val db = (bottom and 0xFF) - tb
                val tr16 = tr shl 16
                val tg16 = tg shl 16
                val tb16 = tb shl 16
                // 0.85 * 65536 = 55705.6 (vertical), 0.15 * 65536 = 9830.4 (horizontal)
                val rStepY = Math.round(dr * 55705.6f / h)
                val gStepY = Math.round(dg * 55705.6f / h)
                val bStepY = Math.round(db * 55705.6f / h)
                val rStepX = Math.round(dr * 9830.4f / w)
                val gStepX = Math.round(dg * 9830.4f / w)
                val bStepX = Math.round(db * 9830.4f / w)
                val need = w * h
                val px = if (scratch.size >= need) scratch else IntArray(need).also { scratch = it }
                for (y in 0 until h) {
                    val ny = (y and 127) shl 7
                    var rv = tr16 + y * rStepY
                    var gv = tg16 + y * gStepY
                    var bv = tb16 + y * bStepY
                    val o = y * w
                    for (x in 0 until w) {
                        val n = noise16[ny or (x and 127)]
                        var r = (rv + n) shr 16
                        if (r < 0) r = 0 else if (r > 255) r = 255
                        var g = (gv + n) shr 16
                        if (g < 0) g = 0 else if (g > 255) g = 255
                        var b = (bv + n) shr 16
                        if (b < 0) b = 0 else if (b > 255) b = 255
                        px[o + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        rv += rStepX
                        gv += gStepX
                        bv += bStepX
                    }
                }
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.setPixels(px, 0, w, 0, 0, w, h)
                cache[key] = bmp
                return bmp
            }
        }
    }

    // ---------- Winter / Christmas theme engine (Antigravity-style dark winter frost & snow) ----------

    // Cached crystalline frost texture for card/sheet corners (created once lazily, pre-rounded via DST_IN -> 0 clipPath on draw)
    private object FrostAtlas {
        private var cachedD = 0f
        private var baseBmp: Bitmap? = null
        private val rounded = HashMap<Int, Bitmap>()

        private fun base(d: Float): Bitmap {
            val prev = baseBmp
            if (prev != null && !prev.isRecycled && Math.abs(cachedD - d) < 0.01f) return prev
            rounded.clear()
            val w = Math.max(56, (108f * d).toInt())
            val h = Math.max(34, (52f * d).toInt())
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val wf = w.toFloat()
            val hf = h.toFloat()

            // 1. Multi-lobed organic frosted-glass condensation veil hugging the corner (soft, never harsh)
            val hazeP = Paint(Paint.ANTI_ALIAS_FLAG)
            fun drawLobe(lx: Float, ly: Float, lr: Float, sy: Float, c0: Int, c1: Int) {
                c.save()
                c.scale(1f, sy, lx, ly)
                hazeP.shader = RadialGradient(
                    lx, ly, lr,
                    intArrayOf(c0, c1, 0x008BB8E8),
                    floatArrayOf(0f, 0.46f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(lx, ly, lr, hazeP)
                c.restore()
            }
            drawLobe(wf * 1.00f, 0f, wf * 0.88f, 0.56f, 0x38DDF0FF, 0x18A8CEF5)
            drawLobe(wf * 0.72f, hf * 0.04f, wf * 0.44f, 0.48f, 0x22CCE6FF, 0x0C96C0EC)
            drawLobe(wf * 0.96f, hf * 0.34f, wf * 0.36f, 0.62f, 0x26D8EEFF, 0x0EA0C8F2)

            // 2. Ultra-fine crystalline rime grain concentrated tightly along the corner & top rim
            val rnd = java.util.Random(20261229L)
            val dustP = Paint(Paint.ANTI_ALIAS_FLAG)
            for (i in 0 until 820) {
                val u = rnd.nextFloat()
                val v = rnd.nextFloat()
                val dx = (1f - u) * 1.06f
                val dy = v * 1.12f
                val d2 = dx * dx + dy * dy
                if (d2 > 1.05f) continue
                val ang = Math.atan2(dy.toDouble(), dx.toDouble()).toFloat()
                val edge = 0.80f + 0.16f * Math.sin((ang * 4.5f + 0.7f).toDouble()).toFloat() +
                        0.08f * Math.sin((ang * 9.8f + 2.1f).toDouble()).toFloat()
                val dist = Math.sqrt(d2.toDouble()).toFloat() / edge
                if (dist >= 1f) continue
                val inv = 1f - dist
                val fall = inv * inv * inv // steeper organic falloff: denser at glass edge, clean inside card
                if (rnd.nextFloat() > 0.10f + 0.90f * fall) continue
                val a = ((12f + 165f * fall) * (0.45f + 0.55f * rnd.nextFloat())).toInt().coerceIn(6, 196)
                val cool = rnd.nextFloat()
                dustP.color = if (cool < 0.30f) (a shl 24) or 0xFFFFFF
                else if (cool < 0.76f) (a shl 24) or 0xD8ECFF
                else (a shl 24) or 0xA8CEFA
                val rad = (0.28f + rnd.nextFloat() * 0.56f * (0.35f + 0.65f * fall)) * d
                c.drawCircle(u * wf, v * hf, rad, dustP)
            }

            // 3. Delicate feathered hoarfrost ferns curving gently near the corner (short, refined, never scratchy)
            val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
            }
            for (i in 0 until 12) {
                val deg = 108f + (i / 11f) * 66f + (rnd.nextFloat() - 0.5f) * 6f
                val radA = Math.toRadians(deg.toDouble())
                var cx = wf - rnd.nextFloat() * 6f * d
                var cy = rnd.nextFloat() * 4f * d
                val totalLen = (11f + rnd.nextFloat() * 20f) * d
                val segs = 3
                var curA = radA
                for (s in 0 until segs) {
                    val segLen = totalLen / segs * (0.82f + 0.32f * rnd.nextFloat())
                    val nx = cx + Math.cos(curA).toFloat() * segLen
                    val ny = cy + Math.sin(curA).toFloat() * segLen
                    val t = 1f - s.toFloat() / segs
                    val alpha = (14 + (44 * t * t * (0.6f + 0.4f * rnd.nextFloat())).toInt()).coerceIn(8, 62)
                    lineP.strokeWidth = (0.32f + 0.34f * t) * d
                    lineP.color = (alpha shl 24) or 0xE6F4FF
                    c.drawLine(cx, cy, nx, ny, lineP)
                    for (side in intArrayOf(-1, 1)) {
                        if (rnd.nextFloat() < 0.32f) continue
                        val f = 0.40f + 0.40f * rnd.nextFloat()
                        val bx = cx + (nx - cx) * f
                        val by = cy + (ny - cy) * f
                        val ba = curA + side * Math.toRadians(48.0 + rnd.nextFloat() * 16.0)
                        val bl = segLen * (0.34f + 0.24f * rnd.nextFloat())
                        lineP.strokeWidth = 0.28f * d
                        lineP.color = ((alpha * 0.62f).toInt() shl 24) or 0xCFE8FF
                        c.drawLine(bx, by, bx + Math.cos(ba).toFloat() * bl, by + Math.sin(ba).toFloat() * bl, lineP)
                    }
                    cx = nx; cy = ny
                    curA += (rnd.nextFloat() - 0.5f) * 0.22
                }
            }

            // 4. Soft pinpoint ice reflections (halo + bright core, zero clunky '+' crosses)
            val glowP = Paint(Paint.ANTI_ALIAS_FLAG)
            for (i in 0 until 6) {
                val gx = wf - (4f + rnd.nextFloat() * 30f) * d
                val gy = (3f + rnd.nextFloat() * 15f) * d
                val hr = (1.6f + rnd.nextFloat() * 1.4f) * d
                glowP.shader = RadialGradient(
                    gx, gy, hr,
                    intArrayOf(0xB8FFFFFF.toInt(), 0x40D0EAFF.toInt(), 0x00D0EAFF),
                    floatArrayOf(0f, 0.42f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(gx, gy, hr, glowP)
            }

            cachedD = d
            baseBmp = bmp
            return bmp
        }

        fun corner(d: Float, radiusPx: Float = 0f): Bitmap {
            val src = base(d)
            val rk = Math.round(radiusPx)
            if (rk <= 0) return src
            rounded[rk]?.let { if (!it.isRecycled) return it }
            val w = src.width
            val h = src.height
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val maskP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
            val r = radiusPx
            val maskPath = Path().apply {
                addRoundRect(
                    RectF(-w.toFloat(), 0f, w.toFloat(), h * 2f),
                    floatArrayOf(0f, 0f, r, r, 0f, 0f, 0f, 0f),
                    Path.Direction.CW
                )
            }
            c.drawPath(maskPath, maskP)
            val srcP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            }
            c.drawBitmap(src, 0f, 0f, srcP)
            rounded[rk] = out
            return out
        }
    }

    // Pre-baked tiny GPU-friendly snowflake sprites (<28 KB total RAM, drawn as fast HWUI textured quads)
    private object SnowSpriteAtlas {
        private var cachedD = 0f
        var softDot: Bitmap? = null
        var crispFlake: Bitmap? = null
        var hexDendrite: Bitmap? = null
        var hexStar: Bitmap? = null
        var hexPlate: Bitmap? = null
        var bokehPuff: Bitmap? = null

        fun ensure(d: Float) {
            if (softDot != null && !softDot!!.isRecycled && Math.abs(cachedD - d) < 0.01f) return
            cachedD = d

            fun makeRadial(sz: Int, colors: IntArray, stops: FloatArray): Bitmap {
                val b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                val r = sz * 0.5f
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(r, r, r, colors, stops, Shader.TileMode.CLAMP)
                }
                c.drawCircle(r, r, r, p)
                return b
            }

            fun bakeGlow(cc: Canvas, cr: Float, peakA: Int) {
                val auraP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        cr, cr, cr,
                        intArrayOf((peakA shl 24) or 0xDCF0FF, ((peakA / 3) shl 24) or 0xA8D4FA, 0x00A8D4FA),
                        floatArrayOf(0f, 0.52f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                cc.drawCircle(cr, cr, cr, auraP)
            }

            // 1. Far dreamy soft snow dot (16px)
            softDot = makeRadial(
                16,
                intArrayOf(0xF0EEF7FF.toInt(), 0x70CBE4FF.toInt(), 0x00CBE4FF),
                floatArrayOf(0f, 0.45f, 1f)
            )

            // 2. Mid luminous snow flake with soft icy aura (22px)
            crispFlake = makeRadial(
                22,
                intArrayOf(0xFFFFFFFF.toInt(), 0xDCE8F6FF.toInt(), 0x38B6DAFF.toInt(), 0x00B6DAFF),
                floatArrayOf(0f, 0.34f, 0.65f, 1f)
            )

            // 3A. Classic Stellar Dendrite (36px: 6 main arms + 2-tier 60° crystalline ferns + hexagonal core)
            run {
                val cs = 36
                val cb = Bitmap.createBitmap(cs, cs, Bitmap.Config.ARGB_8888)
                val cc = Canvas(cb)
                val cr = cs * 0.5f
                bakeGlow(cc, cr, 0x48)
                val armP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xF5F6FCFF.toInt()
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = 1.45f
                }
                val twigP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xE6E4F4FF.toInt()
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = 1.05f
                }
                val armR = cr * 0.80f
                val hexPath = Path()
                for (i in 0 until 6) {
                    val a = Math.toRadians(i * 60.0)
                    val cos = Math.cos(a).toFloat()
                    val sin = Math.sin(a).toFloat()
                    cc.drawLine(cr, cr, cr + cos * armR, cr + sin * armR, armP)
                    val hx = cr + cos * (armR * 0.24f)
                    val hy = cr + sin * (armR * 0.24f)
                    if (i == 0) hexPath.moveTo(hx, hy) else hexPath.lineTo(hx, hy)
                    // Inner long pair + outer shorter pair of 60° crystal branches
                    for ((pos, len) in arrayOf(0.46f to 0.34f, 0.72f to 0.22f)) {
                        val bx = cr + cos * armR * pos
                        val by = cr + sin * armR * pos
                        val bl = armR * len
                        for (sign in intArrayOf(-1, 1)) {
                            val ba = a + sign * Math.toRadians(56.0)
                            cc.drawLine(bx, by, bx + Math.cos(ba).toFloat() * bl, by + Math.sin(ba).toFloat() * bl, twigP)
                        }
                    }
                }
                hexPath.close()
                cc.drawPath(hexPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD8FFFFFF.toInt() })
                hexDendrite = cb
            }

            // 3B. Ornate Frost Star (36px: inner hexagonal web + 6 arms with diamond tips + 6 delicate inter-rays)
            run {
                val cs = 36
                val cb = Bitmap.createBitmap(cs, cs, Bitmap.Config.ARGB_8888)
                val cc = Canvas(cb)
                val cr = cs * 0.5f
                bakeGlow(cc, cr, 0x52)
                val mainP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xF5F8FDFF.toInt()
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = 1.35f
                }
                val fineP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xCCDAEFFF.toInt()
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = 0.95f
                }
                val armR = cr * 0.78f
                val webR = armR * 0.44f
                val webPath = Path()
                for (i in 0 until 6) {
                    val a = Math.toRadians(i * 60.0)
                    val cos = Math.cos(a).toFloat()
                    val sin = Math.sin(a).toFloat()
                    cc.drawLine(cr, cr, cr + cos * armR, cr + sin * armR, mainP)
                    val wx = cr + cos * webR
                    val wy = cr + sin * webR
                    if (i == 0) webPath.moveTo(wx, wy) else webPath.lineTo(wx, wy)
                    // Small diamond tip flare near end of each arm
                    val tx = cr + cos * (armR * 0.74f)
                    val ty = cr + sin * (armR * 0.74f)
                    for (sign in intArrayOf(-1, 1)) {
                        val ba = a + sign * Math.toRadians(45.0)
                        cc.drawLine(tx, ty, tx + Math.cos(ba).toFloat() * (armR * 0.22f), ty + Math.sin(ba).toFloat() * (armR * 0.22f), fineP)
                    }
                    // Delicate shorter inter-ray halfway between main arms
                    val ia = a + Math.toRadians(30.0)
                    cc.drawLine(cr, cr, cr + Math.cos(ia).toFloat() * (armR * 0.50f), cr + Math.sin(ia).toFloat() * (armR * 0.50f), fineP)
                }
                webPath.close()
                cc.drawPath(webPath, fineP)
                cc.drawCircle(cr, cr, 2.0f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() })
                hexStar = cb
            }

            // 3C. Faceted Hexagonal Ice Plate (32px: crisp glowing 6-sided crystal ring + corner needles)
            run {
                val cs = 32
                val cb = Bitmap.createBitmap(cs, cs, Bitmap.Config.ARGB_8888)
                val cc = Canvas(cb)
                val cr = cs * 0.5f
                bakeGlow(cc, cr, 0x56)
                val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xECF0F8FF.toInt()
                    style = Paint.Style.STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = 1.45f
                }
                val plateFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x38DCEEFF }
                val outerR = cr * 0.74f
                val plateR = cr * 0.44f
                val hex = Path()
                for (i in 0 until 6) {
                    val a = Math.toRadians(i * 60.0)
                    val cos = Math.cos(a).toFloat()
                    val sin = Math.sin(a).toFloat()
                    val px = cr + cos * plateR
                    val py = cr + sin * plateR
                    if (i == 0) hex.moveTo(px, py) else hex.lineTo(px, py)
                    cc.drawLine(px, py, cr + cos * outerR, cr + sin * outerR, ringP)
                }
                hex.close()
                cc.drawPath(hex, plateFill)
                cc.drawPath(hex, ringP)
                cc.drawCircle(cr, cr, 1.7f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF0FFFFFF.toInt() })
                hexPlate = cb
            }

            // 4. Out-of-focus foreground cinema bokeh puff (32px)
            bokehPuff = makeRadial(
                32,
                intArrayOf(0xC8EAF6FF.toInt(), 0x70C6E2FF.toInt(), 0x1CA8D2FA, 0x00A8D2FA),
                floatArrayOf(0f, 0.42f, 0.76f, 1f)
            )
        }
    }

    // Pre-baked misty aurora vertical-curtain strips deformed smoothly via Canvas.drawBitmapMesh() (2 GPU calls, 0 alloc)
    private object AuroraAtlas {
        var curtainGreen: Bitmap? = null
        var curtainTeal: Bitmap? = null

        fun ensure() {
            if (curtainGreen != null && !curtainGreen!!.isRecycled && curtainTeal != null && !curtainTeal!!.isRecycled) return

            fun bakeCurtain(seed: Long, colBot: Int, colMid: Int, colTop: Int): Bitmap {
                val w = 192
                val h = 96
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                val wf = w.toFloat()
                val hf = h.toFloat()
                val rnd = java.util.Random(seed)
                val p = Paint(Paint.ANTI_ALIAS_FLAG)

                // 1. Soft misty horizontal veil so the curtain glows smoothly between rays
                p.shader = LinearGradient(
                    0f, hf, 0f, 0f,
                    intArrayOf(
                        0x00000000,
                        (0x52 shl 24) or colBot,
                        (0x36 shl 24) or colMid,
                        (0x16 shl 24) or colTop,
                        0x00000000
                    ),
                    floatArrayOf(0f, 0.22f, 0.50f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, wf, hf, p)

                // 2. Fine overlapping vertical glowing aurora rays (brightest green near lower edge, misty upward fade)
                val rays = 44
                val rect = RectF()
                for (i in 0 until rays) {
                    val u = (i + 0.5f) / rays
                    val rx = u * wf + (rnd.nextFloat() - 0.5f) * 4.5f
                    val rw = 5f + rnd.nextFloat() * 10f
                    val botY = hf * (0.94f - rnd.nextFloat() * 0.14f)
                    val topY = hf * (0.04f + rnd.nextFloat() * 0.24f)
                    val aBot = (42 + rnd.nextInt(58)).coerceIn(36, 108)
                    val aMid = (aBot * 0.68f).toInt()
                    val aTop = (aBot * 0.26f).toInt()
                    p.shader = LinearGradient(
                        rx, botY, rx, topY,
                        intArrayOf(
                            0x00000000,
                            (aBot shl 24) or colBot,
                            (aMid shl 24) or colMid,
                            (aTop shl 24) or colTop,
                            0x00000000
                        ),
                        floatArrayOf(0f, 0.18f, 0.48f, 0.78f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    rect.set(rx - rw * 0.5f, topY, rx + rw * 0.5f, botY)
                    c.drawRoundRect(rect, rw * 0.5f, rw * 0.5f, p)
                }
                return bmp
            }

            // Primary curtain: vivid natural aurora emerald-green lower ribbon -> arctic teal-cyan -> cold sapphire mist
            curtainGreen = bakeCurtain(701L, 0x32F596, 0x20D6B8, 0x2E74E8)
            // Secondary curtain: luminous jade-green -> glacial sky-cyan -> whisper twilight violet mist
            curtainTeal = bakeCurtain(919L, 0x3EE8A8, 0x30AEE8, 0x7E68F2)
        }
    }

    // Precomputed wind-sculpted 3D snow drift geometry + volumetric paints (rebuilt only on size change -> 0 alloc onDraw)
    private class SnowDriftCache {
        private val body = Path()
        private val crestLine = Path()
        private val ridgeBody = Path()
        private val shadowWideP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val shadowTightP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ridgeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val glintP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val glintX = FloatArray(3)
        private val glintY = FloatArray(3)
        private val glintR = FloatArray(3)
        private var glintCount = 0
        private var ready = false
        private var shadowDy1 = 0f
        private var shadowDy2 = 0f
        private var drawShadow = true

        fun build(
            left: Float, right: Float, baseY: Float, maxH: Float,
            edgeR: Float, seed: Int, d: Float,
            dip: Float = 1.4f * d, withShadow: Boolean = true, bodyAlpha: Int = 255
        ) {
            val w = right - left
            if (w <= 4f || maxH <= 0.5f) { ready = false; return }
            val s1 = (seed * 1.43f) % 6.283f
            val s2 = (seed * 2.87f + 0.9f) % 6.283f
            val s3 = (seed * 4.61f + 2.2f) % 6.283f
            val s4 = (seed * 7.31f + 0.5f) % 6.283f
            val steps = Math.max(24, (w / Math.max(2.4f, 2.0f * d)).toInt().coerceAtMost(160))
            val xs = FloatArray(steps + 1)
            val topYs = FloatArray(steps + 1)
            val midYs = FloatArray(steps + 1)
            val botYs = FloatArray(steps + 1)
            val effEdge = Math.min(edgeR, w * 0.28f)
            // Natural asymmetric windward mound bias (one side slightly deeper than the other)
            val windBias = if ((seed and 1) == 0) 0.32f else 0.68f

            for (i in 0..steps) {
                val u = i.toFloat() / steps
                val x = left + u * w
                val distE = Math.min(x - left, right - x)
                val taper = if (effEdge > 0.5f && distE < effEdge) {
                    val t = distE / effEdge
                    t * t * (3f - 2f * t) // smoothstep taper: silky thin edge instead of blunt cap
                } else 1f
                val mound = 0.62f + 0.38f * Math.exp(-((u - windBias) * (u - windBias) / 0.16).toDouble()).toFloat()
                val wave = 0.42f +
                        0.26f * Math.sin((u * 2.1f * Math.PI + s1).toDouble()).toFloat() +
                        0.16f * Math.sin((u * 4.9f * Math.PI + s2).toDouble()).toFloat() +
                        0.08f * Math.sin((u * 9.7f * Math.PI + s3).toDouble()).toFloat() +
                        0.03f * Math.sin((u * 16.5f * Math.PI + s4).toDouble()).toFloat()
                val h = maxH * (wave * mound).coerceIn(0.16f, 1.0f) * taper
                val bWave = dip * (0.35f + 0.65f * Math.sin((u * 3.8f * Math.PI + s2).toDouble()).toFloat()) * taper
                xs[i] = x
                topYs[i] = baseY - h
                midYs[i] = baseY - h * 0.44f
                botYs[i] = baseY + bWave
            }

            body.reset()
            crestLine.reset()
            ridgeBody.reset()
            body.moveTo(xs[0], baseY)
            crestLine.moveTo(xs[0], topYs[0])
            ridgeBody.moveTo(xs[0], baseY)
            for (i in 0..steps) {
                body.lineTo(xs[i], topYs[i])
                ridgeBody.lineTo(xs[i], topYs[i])
                if (i > 0) crestLine.lineTo(xs[i], topYs[i])
            }
            for (i in steps downTo 0) {
                body.lineTo(xs[i], botYs[i])
                ridgeBody.lineTo(xs[i], midYs[i])
            }
            body.close()
            ridgeBody.close()

            // Pick up to 3 natural peak points for tiny moonlight ice glints
            glintCount = 0
            val picks = intArrayOf(steps / 5, (steps * 52) / 100, (steps * 80) / 100)
            for (pi in picks) {
                if (pi in 2 until steps - 2 && baseY - topYs[pi] > maxH * 0.42f && glintCount < 3) {
                    glintX[glintCount] = xs[pi]
                    glintY[glintCount] = topYs[pi] + 0.8f * d
                    glintR[glintCount] = (0.75f + (glintCount % 2) * 0.30f) * d
                    glintCount++
                }
            }

            drawShadow = withShadow
            shadowDy1 = 2.0f * d
            shadowDy2 = 1.0f * d
            shadowWideP.color = ((0x22 * bodyAlpha / 255) shl 24) or 0x020814
            shadowTightP.color = ((0x3A * bodyAlpha / 255) shl 24) or 0x040B1A

            // Volumetric 3-stop arctic snow shading: bright moonlit crown -> icy blue shadow underside
            fillP.alpha = bodyAlpha
            fillP.shader = LinearGradient(
                0f, baseY - maxH, 0f, baseY + dip,
                intArrayOf(0xFFF6FBFF.toInt(), 0xFFD9ECFF.toInt(), 0xFF9EBFDF.toInt()),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
            // Soft bright moonlit top pillow highlight
            ridgeP.alpha = (bodyAlpha * 0.72f).toInt()
            ridgeP.shader = LinearGradient(
                0f, baseY - maxH, 0f, baseY,
                intArrayOf(0xFFFFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            // Specular edge rim fades gracefully to 0 at left and right tips
            rimP.strokeWidth = 0.85f * d
            rimP.shader = LinearGradient(
                left, 0f, right, 0f,
                intArrayOf(0x00FFFFFF, ((0xEC * bodyAlpha / 255) shl 24) or 0xFFFFFF, ((0xEC * bodyAlpha / 255) shl 24) or 0xFFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 0.14f, 0.86f, 1f),
                Shader.TileMode.CLAMP
            )
            glintP.color = ((0xD8 * bodyAlpha / 255) shl 24) or 0xFFFFFF
            ready = true
        }

        fun draw(c: Canvas) {
            if (!ready) return
            if (drawShadow) {
                c.save()
                c.translate(0f, shadowDy1)
                c.drawPath(body, shadowWideP)
                c.restore()
                c.save()
                c.translate(0f, shadowDy2)
                c.drawPath(body, shadowTightP)
                c.restore()
            }
            c.drawPath(body, fillP)
            c.drawPath(ridgeBody, ridgeP)
            c.drawPath(crestLine, rimP)
            for (i in 0 until glintCount) {
                c.drawCircle(glintX[i], glintY[i], glintR[i], glintP)
            }
        }
    }

    // Draws pre-rounded frost corners, cold glass rim and subtle moonlit top-edge sheen with ZERO Canvas.clipPath() (0 alloc)
    private inner class WinterOverlayDrawable(
        private val radius: Float,
        private val topOnly: Boolean = false,
        private val frostAlpha: Float = 0.88f,
        private val drawRim: Boolean = true
    ) : Drawable() {
        private val rimPath = Path()
        private val rimRect = RectF()
        private val dst1 = RectF()
        private val dst2 = RectF()
        private val bmpP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val sheenP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val a1 = (frostAlpha * 255f).toInt().coerceIn(0, 255)
        private val a2 = (frostAlpha * (if (topOnly) 0.54f else 0.62f) * 255f).toInt().coerceIn(0, 255)
        private var cachedFrost: Bitmap? = null
        private var sheenX1 = 0f
        private var sheenX2 = 0f
        private var sheenY = 0f
        private var lastW = -1
        private var lastH = -1

        private fun rebuild(w: Float, h: Float) {
            val d = resources.displayMetrics.density
            if (frostAlpha > 0.01f) {
                val frost = FrostAtlas.corner(d, radius)
                cachedFrost = frost
                val fw = Math.min(frost.width.toFloat(), w * 0.72f)
                val fh = Math.min(frost.height.toFloat(), h * 0.95f)
                dst1.set(w - fw, 0f, w, fh)
                dst2.set(-fw, 0f, 0f, fh)
            }
            if (drawRim) {
                rimP.strokeWidth = 0.95f * d
                rimP.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0x3EE0F2FF.toInt(), 0x1288B4E0.toInt(), 0x22ACD4FA.toInt()),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                val ins = rimP.strokeWidth * 0.5f
                rimRect.set(ins, ins, w - ins, h - ins)
                if (topOnly) {
                    rimPath.reset()
                    rimPath.addRoundRect(rimRect, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
                }
                // Whisper-thin specular glass catchlight along the top horizontal edge
                val pad = Math.min(radius + 4f * d, w * 0.25f)
                sheenX1 = pad
                sheenX2 = w - pad
                sheenY = 1.0f * d
                sheenP.strokeWidth = 0.85f * d
                sheenP.shader = LinearGradient(
                    sheenX1, 0f, sheenX2, 0f,
                    intArrayOf(0x00FFFFFF, 0x36EAF6FF, 0x48FFFFFF, 0x26D4ECFF, 0x00FFFFFF),
                    floatArrayOf(0f, 0.28f, 0.54f, 0.80f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            if (bounds.width() != lastW || bounds.height() != lastH) {
                lastW = bounds.width()
                lastH = bounds.height()
                rebuild(w, h)
            }
            c.save()
            c.translate(bounds.left.toFloat(), bounds.top.toFloat())

            if (frostAlpha > 0.01f) {
                val frost = cachedFrost ?: FrostAtlas.corner(resources.displayMetrics.density, radius).also { cachedFrost = it }
                bmpP.alpha = a1
                c.drawBitmap(frost, null, dst1, bmpP)

                if (topOnly) {
                    c.save()
                    c.scale(-1f, 1f, w * 0.5f, 0f)
                    bmpP.alpha = a2
                    c.drawBitmap(frost, null, dst1, bmpP)
                    c.restore()
                } else {
                    c.save()
                    c.translate(0f, h)
                    c.scale(-1f, -1f)
                    bmpP.alpha = a2
                    c.drawBitmap(frost, null, dst2, bmpP)
                    c.restore()
                }
            }

            if (drawRim) {
                if (topOnly) c.drawPath(rimPath, rimP)
                else c.drawRoundRect(rimRect, radius, radius, rimP)
                if (sheenX2 > sheenX1 + 8f) c.drawLine(sheenX1, sheenY, sheenX2, sheenY, sheenP)
            }
            c.restore()
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    // Wind-sculpted organic snow pillow resting on the top edge of a card (precomputed, 0 alloc onDraw)
    private inner class SnowCapView(
        private val seed: Int,
        private val insetDp: Int = 9,
        private val maxHDp: Float = 5.4f
    ) : View(this@MainActivity) {
        private val drift = SnowDriftCache()

        init {
            isClickable = false
            isFocusable = false
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val d = resources.displayMetrics.density
            val ins = insetDp * d
            val mh = Math.min(maxHDp * d, h - 2.0f * d)
            drift.build(ins, w - ins, h - 1.6f * d, mh, 18f * d, seed, d, dip = 1.1f * d, withShadow = true, bodyAlpha = 248)
        }

        override fun onDraw(c: Canvas) = drift.draw(c)
    }

    // Full-width layered Nordic snow drift crowning the bottom navigation bar (precomputed, 0 alloc onDraw)
    private inner class NavSnowDriftView : View(this@MainActivity) {
        private val barFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0A0F1A.toInt() }
        private val backFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val backP = Path()
        private val drift = SnowDriftCache()
        private var barTop = 0f

        init {
            isClickable = false
            isFocusable = false
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val d = resources.displayMetrics.density
            val wf = w.toFloat()
            val baseY = h - 2.2f * d
            barTop = baseY - 0.5f * d

            val steps = Math.max(24, (wf / (2.6f * d)).toInt().coerceAtMost(140))
            backP.reset()
            backP.moveTo(0f, baseY + d)
            for (i in 0..steps) {
                val u = i.toFloat() / steps
                val wave = 0.46f +
                        0.28f * Math.sin((u * 2.7f * Math.PI + 1.5f).toDouble()).toFloat() +
                        0.16f * Math.sin((u * 6.3f * Math.PI + 0.6f).toDouble()).toFloat()
                backP.lineTo(u * wf, baseY - (7.4f * d) * wave.coerceIn(0.24f, 1f))
            }
            backP.lineTo(wf, baseY + d)
            backP.close()
            backFill.shader = LinearGradient(
                0f, baseY - 7.5f * d, 0f, baseY + d,
                intArrayOf(0x64B4D6F6, 0x266A94BE),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )

            drift.build(0f, wf, baseY, 7.6f * d, 8f * d, 25, d, dip = 1.5f * d, withShadow = true, bodyAlpha = 255)
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            c.drawRect(0f, barTop, w, h, barFill)
            c.drawPath(backP, backFill)
            drift.draw(c)
        }
    }

    // Pre-baked TPDF-dithered Nordic winter night sky with whisper-subtle glacial aurora mist (1 GPU blit, 0 banding, 0 per-frame shader cost)
    private inner class WinterSkyDrawable : Drawable() {
        private val bgP = Paint().apply { color = BG }
        private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dst = RectF()
        private var cachedSky: Bitmap? = null
        private var skyH = 0f
        private var lastW = -1
        private var lastH = -1
        private var lastTop = -1

        private fun bakeSky(vw: Int, sh: Float) {
            val bw = Math.min(vw, 440).coerceAtLeast(160)
            val bh = ((sh / vw.coerceAtLeast(1)) * bw).toInt().coerceIn(100, 380)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val wf = bw.toFloat()
            val hf = bh.toFloat()

            // 1. Deep Nordic midnight zenith -> pure OLED dark base
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0xFF0B1629.toInt(), 0xFF091120.toInt(), 0xFF070A11.toInt(), BG),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, wf, hf, p)

            // 2. Whisper-subtle moonlight cold sapphire wash in upper-right sky
            c.save()
            c.scale(1.35f, 0.78f, wf * 0.84f, hf * 0.14f)
            p.shader = RadialGradient(
                wf * 0.84f, hf * 0.14f, wf * 0.68f,
                intArrayOf(0x283A76B8, 0x12265088, 0x00162E50),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.84f, hf * 0.14f, wf * 0.68f, p)
            c.restore()

            // 3. Restrained, editorial glacial aurora ribbon (muted arctic teal-ice, zero neon slop)
            c.save()
            c.rotate(-11f, wf * 0.42f, hf * 0.24f)
            c.scale(1.9f, 0.42f, wf * 0.42f, hf * 0.24f)
            p.shader = RadialGradient(
                wf * 0.42f, hf * 0.24f, wf * 0.46f,
                intArrayOf(0x1C34B8A8, 0x0E2A82AA, 0x001A4A6E),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.42f, hf * 0.24f, wf * 0.46f, p)
            c.restore()

            // 4. Fine 1-LSB TPDF dither so OLED displays have zero horizontal banding in dark blues
            val px = IntArray(bw * bh)
            bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
            var seed = 0x51C39B2D
            for (i in px.indices) {
                seed = seed * 1664525 + 1013904223
                val t1 = ((seed ushr 16) and 0xFF)
                seed = seed * 1664525 + 1013904223
                val t2 = ((seed ushr 16) and 0xFF)
                val dth = (t1 - t2) shr 8 // -1, 0, or +1 triangular dither
                if (dth != 0) {
                    val col = px[i]
                    val r = ((col ushr 16) and 0xFF) + dth
                    val g = ((col ushr 8) and 0xFF) + dth
                    val b = (col and 0xFF) + dth
                    px[i] = (0xFF shl 24) or
                            (r.coerceIn(0, 255) shl 16) or
                            (g.coerceIn(0, 255) shl 8) or
                            b.coerceIn(0, 255)
                }
            }
            bmp.setPixels(px, 0, bw, 0, 0, bw, bh)
            cachedSky?.recycle()
            cachedSky = bmp
        }

        override fun draw(c: Canvas) {
            val w = bounds.width()
            val h = bounds.height()
            if (w <= 0 || h <= 0) return
            if (w != lastW || h != lastH || insetTop != lastTop) {
                lastW = w
                lastH = h
                lastTop = insetTop
                skyH = Math.min(h.toFloat(), 300f * resources.displayMetrics.density + insetTop)
                bakeSky(w, skyH)
                dst.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.top + skyH)
            }
            c.drawRect(bounds, bgP)
            cachedSky?.let { if (!it.isRecycled) c.drawBitmap(it, null, dst, bmpP) }
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    // Precomputed 256-entry sine/cosine lookup table for 0-trig snowfall animation
    private val SIN_LUT = FloatArray(256) { i -> Math.sin(i * (2.0 * Math.PI / 256.0)).toFloat() }
    private val RAD_TO_LUT = (256.0 / (2.0 * Math.PI)).toFloat()
    private fun fastSin(rad: Float): Float = SIN_LUT[(rad * RAD_TO_LUT).toInt() and 255]

    // Ultra-lightweight sprite-based Nordic snowfall: soft bokeh + 3 ornate tumbling crystal designs + gentle breeze + Heavy Snowfall mode (0 alloc, 0 trig, 0 mesh overhead)
    private inner class WinterSnowView(private val fg: Boolean) : View(this@MainActivity) {
        private val maxCount = if (fg) 16 else 104
        private val normalCount = if (fg) 9 else 48
        private val x = FloatArray(maxCount)
        private val y = FloatArray(maxCount)
        private val sz = FloatArray(maxCount)
        private val vy = FloatArray(maxCount)
        private val vxMul = FloatArray(maxCount)
        private val swayAmp = FloatArray(maxCount)
        private val swaySpd = FloatArray(maxCount)
        private val phase = FloatArray(maxCount)
        private val rot = FloatArray(maxCount)
        private val rotSpd = FloatArray(maxCount)
        private val baseA = FloatArray(maxCount)
        private val kind = IntArray(maxCount) // 0 = far soft dot, 1 = mid crisp flake, 2 = tumbling ornate crystal, 3 = fg bokeh puff

        private val starCount = if (fg) 0 else 16
        private val sx = FloatArray(starCount)
        private val sy = FloatArray(starCount)
        private val sr = FloatArray(starCount)
        private val sp = FloatArray(starCount)
        private val ss = FloatArray(starCount)

        // Pre-allocated 14x2 vertex mesh buffers for silky undulating northern lights (0 allocation per frame)
        private val aurCols = 14
        private val aurRows = 2
        private val aurVerts = FloatArray((aurCols + 1) * (aurRows + 1) * 2)
        private val aurColors = IntArray((aurCols + 1) * (aurRows + 1))
        private val aurEdgeEnv = FloatArray(aurCols + 1) { c ->
            val u = c.toFloat() / aurCols.toFloat()
            Math.pow(Math.sin(u * Math.PI), 0.72).toFloat()
        }

        private val starP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val spriteP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val auroraP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dst = RectF()
        private var inited = false
        private var running = false
        private var lastMs = 0L
        private var elapsed = 0f
        var scrollShift = 0f

        init {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }

        private fun activeCount(): Int = if (snowHeavy) maxCount else normalCount

        private fun seedParticles(w: Int, h: Int) {
            val d = resources.displayMetrics.density
            SnowSpriteAtlas.ensure(d)
            if (!fg) AuroraAtlas.ensure()
            val rnd = java.util.Random(if (fg) 9907L else 20261231L)
            for (i in 0 until maxCount) {
                val kv = if (fg) 3 else {
                    val m = i % 6
                    when {
                        m <= 2 -> 0   // 50% far soft dust
                        m <= 4 -> 1   // 33% mid luminous flakes
                        else -> 2     // 17% tumbling ornate crystal snowflakes (3 distinct designs)
                    }
                }
                kind[i] = kv
                x[i] = rnd.nextFloat() * w
                y[i] = rnd.nextFloat() * h
                phase[i] = rnd.nextFloat() * 6.283f
                rot[i] = rnd.nextFloat() * 360f
                when (kv) {
                    0 -> { // Distant dreamy dust flakes
                        sz[i] = (2.3f + rnd.nextFloat() * 1.7f) * d
                        vy[i] = (11f + rnd.nextFloat() * 10f) * d
                        vxMul[i] = 0.36f + rnd.nextFloat() * 0.26f
                        swayAmp[i] = (4f + rnd.nextFloat() * 6f) * d
                        swaySpd[i] = 0.45f + rnd.nextFloat() * 0.45f
                        rotSpd[i] = 0f
                        baseA[i] = 0.30f + rnd.nextFloat() * 0.34f
                    }
                    1 -> { // Mid luminous snow flakes
                        sz[i] = (3.8f + rnd.nextFloat() * 2.2f) * d
                        vy[i] = (19f + rnd.nextFloat() * 14f) * d
                        vxMul[i] = 0.68f + rnd.nextFloat() * 0.34f
                        swayAmp[i] = (7f + rnd.nextFloat() * 10f) * d
                        swaySpd[i] = 0.60f + rnd.nextFloat() * 0.55f
                        rotSpd[i] = 0f
                        baseA[i] = 0.48f + rnd.nextFloat() * 0.36f
                    }
                    2 -> { // Delicate tumbling ornate crystal snowflakes (dendrite / frost star / ice plate)
                        sz[i] = (8.4f + rnd.nextFloat() * 4.2f) * d
                        vy[i] = (21f + rnd.nextFloat() * 12f) * d
                        vxMul[i] = 0.88f + rnd.nextFloat() * 0.34f
                        swayAmp[i] = (10f + rnd.nextFloat() * 12f) * d
                        swaySpd[i] = 0.55f + rnd.nextFloat() * 0.45f
                        rotSpd[i] = (if (rnd.nextBoolean()) 1f else -1f) * (15f + rnd.nextFloat() * 24f)
                        baseA[i] = 0.52f + rnd.nextFloat() * 0.32f
                    }
                    else -> { // Foreground cinema out-of-focus bokeh puffs (very subtle, never blocks UI)
                        sz[i] = (9.5f + rnd.nextFloat() * 5.2f) * d
                        vy[i] = (29f + rnd.nextFloat() * 16f) * d
                        vxMul[i] = 1.15f + rnd.nextFloat() * 0.42f
                        swayAmp[i] = (13f + rnd.nextFloat() * 15f) * d
                        swaySpd[i] = 0.65f + rnd.nextFloat() * 0.50f
                        rotSpd[i] = 0f
                        baseA[i] = 0.14f + rnd.nextFloat() * 0.13f
                    }
                }
            }
            for (i in 0 until starCount) {
                sx[i] = rnd.nextFloat() * w
                sy[i] = rnd.nextFloat() * Math.min(h * 0.30f, 240f * d)
                sr[i] = (0.55f + rnd.nextFloat() * 0.65f) * d
                sp[i] = rnd.nextFloat() * 6.283f
                ss[i] = 0.55f + rnd.nextFloat() * 1.1f
            }
            inited = true
        }

        private val ticker = object : Runnable {
            override fun run() {
                if (!running) return
                val now = SystemClock.uptimeMillis()
                val diff = now - lastMs
                if (diff < 12L) {
                    postOnAnimation(this)
                    return
                }
                val dt = (diff / 1000f).coerceIn(0.001f, 0.05f)
                lastMs = now
                elapsed += dt
                if (elapsed > 3600f) elapsed -= 3600f
                val w = width.toFloat()
                val h = height.toFloat()
                if (inited && w > 0f && h > 0f) {
                    val d = resources.displayMetrics.density
                    val heavy = snowHeavy
                    val spdMul = if (heavy) 1.75f else 1.0f
                    val wind = if (heavy) {
                        (30f + 18f * fastSin(elapsed * 0.42f) + 8f * fastSin(elapsed * 1.05f)) * d
                    } else {
                        (7.5f + 6.0f * fastSin(elapsed * 0.22f)) * d
                    }
                    val cnt = activeCount()
                    for (i in 0 until cnt) {
                        y[i] += vy[i] * spdMul * dt
                        x[i] += wind * vxMul[i] * dt
                        if (rotSpd[i] != 0f) rot[i] = (rot[i] + rotSpd[i] * (if (heavy) 1.55f else 1f) * dt) % 360f
                        val pad = sz[i] * 1.2f
                        if (y[i] > h + pad) {
                            y[i] = -pad
                            x[i] = ((x[i] + w * 0.37f + i * 31f) % w + w) % w
                        }
                        if (x[i] > w + pad) x[i] -= w + pad * 2f
                        else if (x[i] < -pad) x[i] += w + pad * 2f
                    }
                }
                invalidate()
                postOnAnimation(this)
            }
        }

        fun setActive(on: Boolean) {
            if (on) {
                visibility = View.VISIBLE
                if (!running) {
                    running = true
                    lastMs = SystemClock.uptimeMillis()
                    postOnAnimation(ticker)
                }
            } else {
                running = false
                removeCallbacks(ticker)
                visibility = View.GONE
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0) seedParticles(w, h)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            running = false
            removeCallbacks(ticker)
        }

        // Draws one organically rippling, dancing northern-lights silk curtain via 14x2 GPU vertex mesh (0 alloc, 0 trig)
        private fun drawAuroraCurtain(
            c: Canvas, bmp: Bitmap, w: Float, d: Float, topFade: Float,
            baseY: Float, ribbonH: Float, waveSpd: Float, waveFreq: Float,
            ampY: Float, foldX: Float, tiltX: Float, shimmerSpd: Float,
            phaseOff: Float, maxAlpha: Float
        ) {
            val cols1 = aurCols + 1
            val xStart = -w * 0.08f
            val xSpan = w * 1.16f
            val t = elapsed
            for (col in 0..aurCols) {
                val u = col.toFloat() / aurCols.toFloat()
                val baseX = xStart + u * xSpan
                val slopeY = (u - 0.5f) * 26f * d * (if (phaseOff < 1f) -1f else 0.7f)

                val wBot = fastSin(u * waveFreq - t * waveSpd + phaseOff) * ampY +
                        fastSin(u * (waveFreq * 1.85f) + t * (waveSpd * 0.65f) + phaseOff * 1.7f) * (ampY * 0.42f)
                val wMid = fastSin(u * waveFreq - t * waveSpd + phaseOff - 0.52f) * (ampY * 0.90f) +
                        fastSin(u * (waveFreq * 1.85f) + t * (waveSpd * 0.65f) + phaseOff * 1.7f - 0.35f) * (ampY * 0.36f)
                val wTop = fastSin(u * waveFreq - t * waveSpd + phaseOff - 1.05f) * (ampY * 0.72f)

                val fxBot = fastSin(u * (waveFreq * 1.15f) - t * (waveSpd * 0.78f) + phaseOff + 1.2f) * foldX
                val fxMid = fastSin(u * (waveFreq * 1.15f) - t * (waveSpd * 0.78f) + phaseOff + 0.6f) * (foldX * 0.85f)
                val fxTop = fastSin(u * (waveFreq * 1.15f) - t * (waveSpd * 0.78f) + phaseOff) * (foldX * 0.65f)

                val localH = ribbonH * (0.78f + 0.30f * (0.5f + 0.5f * fastSin(u * 5.2f + t * 0.85f + phaseOff)))
                val y2 = baseY + slopeY + wBot
                val y1 = y2 - localH * 0.50f + (wMid - wBot) * 0.45f
                val y0 = y2 - localH + (wTop - wBot) * 0.55f

                val i0 = col
                val i1 = cols1 + col
                val i2 = cols1 * 2 + col
                aurVerts[i0 * 2] = baseX + fxTop + tiltX * 2f
                aurVerts[i0 * 2 + 1] = y0
                aurVerts[i1 * 2] = baseX + fxMid + tiltX
                aurVerts[i1 * 2 + 1] = y1
                aurVerts[i2 * 2] = baseX + fxBot
                aurVerts[i2 * 2 + 1] = y2

                val shimmer = 0.36f + 0.64f * (0.5f + 0.5f * fastSin(u * 6.8f - t * shimmerSpd + phaseOff)) *
                        (0.65f + 0.35f * (0.5f + 0.5f * fastSin(u * 12.4f + t * (shimmerSpd * 0.72f) + phaseOff * 2.1f)))
                val env = aurEdgeEnv[col] * topFade * shimmer * maxAlpha
                val a2 = (env * 255f).toInt().coerceIn(0, 235)
                val a1 = (env * 0.86f * 255f).toInt().coerceIn(0, 210)
                val a0 = (env * 0.48f * 255f).toInt().coerceIn(0, 140)
                aurColors[i0] = (a0 shl 24) or 0xFFFFFF
                aurColors[i1] = (a1 shl 24) or 0xFFFFFF
                aurColors[i2] = (a2 shl 24) or 0xFFFFFF
            }
            auroraP.alpha = 255
            c.drawBitmapMesh(bmp, aurCols, aurRows, aurVerts, 0, aurColors, 0, auroraP)
        }

        private fun drawAurora(c: Canvas, w: Float) {
            val d = resources.displayMetrics.density
            val topFade = (1f - (scrollShift / (270f * d))).coerceIn(0f, 1f)
            if (topFade <= 0.02f) return
            val cg = AuroraAtlas.curtainGreen ?: return
            val ct = AuroraAtlas.curtainTeal ?: return
            val yAnchor = insetTop.toFloat() - scrollShift * 0.14f

            // Back curtain: misty teal-blue-violet upper aurora flowing in counter-wave
            drawAuroraCurtain(
                c, ct, w, d, topFade,
                baseY = yAnchor + 148f * d,
                ribbonH = 148f * d,
                waveSpd = 0.82f,
                waveFreq = 4.6f,
                ampY = 20f * d,
                foldX = 16f * d,
                tiltX = -9f * d,
                shimmerSpd = 1.25f,
                phaseOff = 2.4f,
                maxAlpha = 0.62f
            )
            // Front curtain: vivid emerald-green dancing northern lights ribbon rippling gracefully across the upper sky
            drawAuroraCurtain(
                c, cg, w, d, topFade,
                baseY = yAnchor + 132f * d,
                ribbonH = 136f * d,
                waveSpd = 1.15f,
                waveFreq = 5.4f,
                ampY = 24f * d,
                foldX = 20f * d,
                tiltX = 10f * d,
                shimmerSpd = 1.65f,
                phaseOff = 0.3f,
                maxAlpha = 0.82f
            )
        }

        override fun onDraw(c: Canvas) {
            if (!inited) return
            val w = width.toFloat()
            val h = height.toFloat()
            if (!fg) {
                drawAurora(c, w)
                val starShift = scrollShift * 0.04f
                for (i in 0 until starCount) {
                    val syPos = sy[i] - starShift
                    if (syPos < -4f) continue
                    val tw = 0.25f + 0.75f * (0.5f + 0.5f * fastSin(elapsed * ss[i] + sp[i]))
                    val a = (tw * 142f).toInt().coerceIn(16, 160)
                    starP.color = (a shl 24) or if (i % 3 == 0) 0xCBE6FF else 0xFFFFFF
                    c.drawCircle(sx[i], syPos, sr[i], starP)
                }
            }
            val spDot = SnowSpriteAtlas.softDot ?: return
            val spMid = SnowSpriteAtlas.crispFlake ?: return
            val spDen = SnowSpriteAtlas.hexDendrite ?: return
            val spStar = SnowSpriteAtlas.hexStar ?: return
            val spPlt = SnowSpriteAtlas.hexPlate ?: return
            val spBok = SnowSpriteAtlas.bokehPuff ?: return
            val cnt = activeCount()
            val heavyMul = if (snowHeavy) 1.18f else 1.0f
            val szMul = if (snowHeavy) 1.08f else 1.0f
            for (i in 0 until cnt) {
                val kv = kind[i]
                val dx = fastSin(elapsed * swaySpd[i] + phase[i]) * swayAmp[i]
                val paraY = when (kv) {
                    0 -> scrollShift * 0.04f
                    1 -> scrollShift * 0.09f
                    2 -> scrollShift * 0.12f
                    else -> scrollShift * 0.18f
                }
                val s = sz[i] * szMul
                val half = s * 0.5f
                var px = x[i] + dx
                if (px < -half) px += w + s
                else if (px > w + half) px -= w + s
                var py = (y[i] - paraY) % (h + s * 2f)
                if (py < -half) py += h + s * 2f
                val tw = if (kv == 0) 0.72f + 0.28f * fastSin(elapsed * 1.7f + phase[i]) else 1f
                spriteP.alpha = (baseA[i] * heavyMul * tw * 255f).toInt().coerceIn(12, 248)
                dst.set(px - half, py - half, px + half, py + half)
                when (kv) {
                    0 -> c.drawBitmap(spDot, null, dst, spriteP)
                    1 -> c.drawBitmap(spMid, null, dst, spriteP)
                    2 -> {
                        val sp = when (i % 3) {
                            0 -> spDen
                            1 -> spStar
                            else -> spPlt
                        }
                        c.save()
                        c.rotate(rot[i], px, py)
                        c.drawBitmap(sp, null, dst, spriteP)
                        c.restore()
                    }
                    else -> c.drawBitmap(spBok, null, dst, spriteP)
                }
            }
        }
    }

    // Minimalist vector 6-point ice crystal icon (precomputed path, 0 trig per draw, API 26+)
    private fun snowflakeIcon(tint: Int = 0xFFB8DCFF.toInt()): View = object : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val path = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            path.reset()
            val cx = w * 0.5f
            val cy = h * 0.5f
            val rad = Math.min(cx, cy) * 0.84f
            p.strokeWidth = Math.max(1f, rad * 0.19f)
            for (i in 0 until 6) {
                val a = Math.toRadians(i * 60.0 - 90.0)
                val cos = Math.cos(a).toFloat()
                val sin = Math.sin(a).toFloat()
                path.moveTo(cx, cy)
                path.lineTo(cx + cos * rad, cy + sin * rad)
                val bx = cx + cos * rad * 0.58f
                val by = cy + sin * rad * 0.58f
                val bl = rad * 0.30f
                for (sign in intArrayOf(-1, 1)) {
                    val ba = a + sign * Math.toRadians(52.0)
                    path.moveTo(bx, by)
                    path.lineTo(bx + Math.cos(ba).toFloat() * bl, by + Math.sin(ba).toFloat() * bl)
                }
            }
        }

        override fun onDraw(c: Canvas) = c.drawPath(path, p)
    }

    // ---------- New Year's Eve theme engine (Midnight Champagne, Fireworks & Metallic Confetti, 0 alloc onDraw, API 26+) ----------

    // Pre-rounded top-right champagne-gold corner glow & diamond starlight glints (DST_IN -> 0 clipPath on draw)
    private object NewYearGlintAtlas {
        private var cachedD = -1f
        private val byRad = HashMap<Int, Bitmap>()

        fun corner(d: Float, radiusPx: Float): Bitmap {
            if (cachedD != d) {
                cachedD = d
                byRad.clear()
            }
            val key = Math.round(radiusPx).coerceAtLeast(0)
            byRad[key]?.let { if (!it.isRecycled) return it }

            val w = (104f * d).toInt().coerceIn(96, 360)
            val h = (48f * d).toInt().coerceIn(48, 176)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val wf = w.toFloat()
            val hf = h.toFloat()

            // 1. Soft champagne-gold corner bloom hugging the top-right curve
            c.save()
            c.scale(1.45f, 0.80f, wf * 0.94f, hf * 0.08f)
            p.shader = RadialGradient(
                wf * 0.94f, hf * 0.08f, wf * 0.62f,
                intArrayOf(0x30FDE68A, 0x16E2B055, 0x06B47B32, 0x00000000),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.94f, hf * 0.08f, wf * 0.62f, p)
            c.restore()

            // 2. Whisper-subtle rose-gold secondary warmth
            c.save()
            c.scale(1.30f, 0.70f, wf * 0.66f, hf * 0.02f)
            p.shader = RadialGradient(
                wf * 0.66f, hf * 0.02f, wf * 0.36f,
                intArrayOf(0x16F9A8D4, 0x06D4829E, 0x00000000),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.66f, hf * 0.02f, wf * 0.36f, p)
            c.restore()

            // 3. Delicate 4-point jewelry starlight glints + fine gold dust
            p.shader = null
            fun drawGlint(gx: Float, gy: Float, r: Float, alpha: Int, col: Int = 0xFFF5CC) {
                p.color = ((alpha * 0.34f).toInt() shl 24) or col
                c.drawCircle(gx, gy, r * 0.55f, p)
                val path = Path().apply {
                    moveTo(gx, gy - r)
                    quadTo(gx, gy, gx + r, gy)
                    quadTo(gx, gy, gx, gy + r)
                    quadTo(gx, gy, gx - r, gy)
                    quadTo(gx, gy, gx, gy - r)
                    close()
                }
                p.color = (alpha shl 24) or col
                c.drawPath(path, p)
            }
            drawGlint(wf - 13f * d, 11f * d, 4.4f * d, 210, 0xFFF8DF)
            drawGlint(wf - 27f * d, 19f * d, 2.7f * d, 155, 0xFDE68A)
            drawGlint(wf - 9f * d, 25f * d, 2.2f * d, 130, 0xFBCFE8)

            val rnd = java.util.Random(20270101L)
            for (i in 0 until 14) {
                val u = rnd.nextFloat() * rnd.nextFloat()
                val v = rnd.nextFloat() * rnd.nextFloat()
                val px = wf - u * wf * 0.85f
                val py = v * hf * 0.84f
                val al = ((1f - (u + v) * 0.55f) * 145f).toInt().coerceIn(20, 150)
                p.color = (al shl 24) or if (i % 3 == 0) 0xFFF8DF else 0xFDE68A
                c.drawCircle(px, py, (0.45f + rnd.nextFloat() * 0.70f) * d, p)
            }

            if (key > 0) {
                val r = Math.min(key.toFloat(), Math.min(wf * 0.9f, hf * 0.9f))
                val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val mc = Canvas(mask)
                val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
                mc.drawRoundRect(RectF(-r * 2f, 0f, wf, hf + r * 2f), r, r, mp)
                val xfer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                }
                c.drawBitmap(mask, 0f, 0f, xfer)
                mask.recycle()
            }
            byRad[key] = b
            return b
        }
    }

    // Pre-baked tiny GPU firework ember, diamond star & metallic foil confetti sprites (<26 KB total RAM, 0 alloc onDraw)
    private object NewYearSpriteAtlas {
        var emberGold: Bitmap? = null
        var emberRose: Bitmap? = null
        var emberPearl: Bitmap? = null
        var emberViolet: Bitmap? = null
        var emberMint: Bitmap? = null
        var spark4: Bitmap? = null
        var goldBokeh: Bitmap? = null
        var roseBokeh: Bitmap? = null
        var foilGold: Bitmap? = null
        var foilRose: Bitmap? = null
        var foilSilver: Bitmap? = null

        private fun bakeEmber(midRgb: Int, outerRgb: Int): Bitmap {
            val s = 18
            val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val cx = s * 0.5f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                cx, cx, cx,
                intArrayOf(0xFFFFFFFF.toInt(), (0xEC shl 24) or midRgb, (0x66 shl 24) or outerRgb, outerRgb),
                floatArrayOf(0f, 0.28f, 0.64f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cx, cx, p)
            return b
        }

        private fun bakeBokeh(coreRgb: Int, edgeRgb: Int): Bitmap {
            val s = 24
            val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val cx = s * 0.5f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                cx, cx, cx,
                intArrayOf((0x96 shl 24) or coreRgb, (0x54 shl 24) or coreRgb, (0x18 shl 24) or edgeRgb, edgeRgb),
                floatArrayOf(0f, 0.44f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cx, cx, p)
            return b
        }

        private fun bakeFoil(darkCol: Int, brightCol: Int, hiCol: Int): Bitmap {
            val w = 18
            val h = 10
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                intArrayOf(darkCol, brightCol, hiCol, brightCol, darkCol),
                floatArrayOf(0f, 0.30f, 0.52f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRoundRect(RectF(1f, 1.2f, w - 1f, h - 1.2f), 2.4f, 2.4f, p)
            return b
        }

        fun ensure() {
            if (emberGold != null) return
            emberGold = bakeEmber(0xFFE49E, 0xF59E0B)
            emberRose = bakeEmber(0xFFBFD3, 0xEC4899)
            emberPearl = bakeEmber(0xE8F4FF, 0x60A5FA)
            emberViolet = bakeEmber(0xDFC4FF, 0xA855F7)
            emberMint = bakeEmber(0x9EF5D0, 0x10B981)

            // Crisp 4-point diamond starlight sprite (28px)
            run {
                val s = 28
                val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                val cx = s * 0.5f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = RadialGradient(
                    cx, cx, cx * 0.75f,
                    intArrayOf(0x88FFF4CC.toInt(), 0x26FDE68A, 0x00FDE68A),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cx, cx * 0.75f, p)
                p.shader = null
                p.color = 0xFFFFFAEB.toInt()
                val r = cx * 0.92f
                val path = Path().apply {
                    moveTo(cx, cx - r)
                    quadTo(cx, cx, cx + r, cx)
                    quadTo(cx, cx, cx, cx + r)
                    quadTo(cx, cx, cx - r, cx)
                    quadTo(cx, cx, cx, cx - r)
                    close()
                }
                c.drawPath(path, p)
                spark4 = b
            }

            goldBokeh = bakeBokeh(0xFDE68A, 0xD97706)
            roseBokeh = bakeBokeh(0xFBCFE8, 0xDB2777)

            foilGold = bakeFoil(0xFFB47824.toInt(), 0xFFF3C669.toInt(), 0xFFFFF8DC.toInt())
            foilRose = bakeFoil(0xFFB85D7A.toInt(), 0xFFF5A7BE.toInt(), 0xFFFFECF2.toInt())
            foilSilver = bakeFoil(0xFF8C97AB.toInt(), 0xFFD9E2F2.toInt(), 0xFFFFFFFF.toInt())
        }
    }

    // Draws pre-rounded champagne-gold glints, warm gold glass bezel and top-edge specular sheen with ZERO Canvas.clipPath() (0 alloc)
    private inner class NewYearOverlayDrawable(
        private val radius: Float,
        private val topOnly: Boolean = false,
        private val glintAlpha: Float = 0.85f,
        private val drawRim: Boolean = true
    ) : Drawable() {
        private val rimPath = Path()
        private val rimRect = RectF()
        private val dst1 = RectF()
        private val dst2 = RectF()
        private val bmpP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val sheenP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val a1 = (glintAlpha * 255f).toInt().coerceIn(0, 255)
        private val a2 = (glintAlpha * (if (topOnly) 0.50f else 0.56f) * 255f).toInt().coerceIn(0, 255)
        private var cachedGlint: Bitmap? = null
        private var sheenX1 = 0f
        private var sheenX2 = 0f
        private var sheenY = 0f
        private var lastW = -1
        private var lastH = -1

        private fun rebuild(w: Float, h: Float) {
            val d = resources.displayMetrics.density
            if (glintAlpha > 0.01f) {
                val glint = NewYearGlintAtlas.corner(d, radius)
                cachedGlint = glint
                val gw = Math.min(glint.width.toFloat(), w * 0.72f)
                val gh = Math.min(glint.height.toFloat(), h * 0.95f)
                dst1.set(w - gw, 0f, w, gh)
                dst2.set(-gw, 0f, 0f, gh)
            }
            if (drawRim) {
                rimP.strokeWidth = 0.95f * d
                rimP.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0x42FDE68A, 0x14B88B4A, 0x24F5D08A),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                val ins = rimP.strokeWidth * 0.5f
                rimRect.set(ins, ins, w - ins, h - ins)
                if (topOnly) {
                    rimPath.reset()
                    rimPath.addRoundRect(rimRect, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
                }
                val pad = Math.min(radius + 4f * d, w * 0.25f)
                sheenX1 = pad
                sheenX2 = w - pad
                sheenY = 1.0f * d
                sheenP.strokeWidth = 0.85f * d
                sheenP.shader = LinearGradient(
                    sheenX1, 0f, sheenX2, 0f,
                    intArrayOf(0x00FFFFFF, 0x3AFDE68A, 0x54FFF8DF, 0x2AF5D08A, 0x00FFFFFF),
                    floatArrayOf(0f, 0.28f, 0.52f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            if (bounds.width() != lastW || bounds.height() != lastH) {
                lastW = bounds.width()
                lastH = bounds.height()
                rebuild(w, h)
            }
            c.save()
            c.translate(bounds.left.toFloat(), bounds.top.toFloat())
            if (glintAlpha > 0.01f) {
                val glint = cachedGlint ?: NewYearGlintAtlas.corner(resources.displayMetrics.density, radius).also { cachedGlint = it }
                bmpP.alpha = a1
                c.drawBitmap(glint, null, dst1, bmpP)
                if (topOnly) {
                    c.save()
                    c.scale(-1f, 1f, w * 0.5f, 0f)
                    bmpP.alpha = a2
                    c.drawBitmap(glint, null, dst1, bmpP)
                    c.restore()
                } else {
                    c.save()
                    c.translate(0f, h)
                    c.scale(-1f, -1f)
                    bmpP.alpha = a2
                    c.drawBitmap(glint, null, dst2, bmpP)
                    c.restore()
                }
            }
            if (drawRim) {
                if (topOnly) c.drawPath(rimPath, rimP)
                else c.drawRoundRect(rimRect, radius, radius, rimP)
                if (sheenX2 > sheenX1 + 8f) c.drawLine(sheenX1, sheenY, sheenX2, sheenY, sheenP)
            }
            c.restore()
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    // Sleek champagne-gold hairline crest crowning the bottom navigation bar (precomputed, 0 alloc onDraw)
    private inner class NavNewYearTrimView : View(this@MainActivity) {
        private val glowP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val starP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFF6D6.toInt() }
        private val starPaths = Path()
        private var lineY = 0f

        init {
            isClickable = false
            isFocusable = false
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val d = resources.displayMetrics.density
            val wf = w.toFloat()
            val hf = h.toFloat()
            lineY = hf - 1.2f * d
            glowP.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0x00FDE68A, 0x1AFDE68A, 0x30F5C96B),
                floatArrayOf(0f, 0.62f, 1f),
                Shader.TileMode.CLAMP
            )
            lineP.strokeWidth = 1.05f * d
            lineP.shader = LinearGradient(
                0f, 0f, wf, 0f,
                intArrayOf(0x16F5C96B, 0x62FDE68A, 0x98FFF8DC.toInt(), 0x62FDE68A, 0x16F5C96B),
                floatArrayOf(0f, 0.26f, 0.50f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
            starPaths.reset()
            val xs = floatArrayOf(wf * 0.16f, wf * 0.84f)
            val r = 2.6f * d
            for (sx in xs) {
                val sy = lineY
                starPaths.moveTo(sx, sy - r)
                starPaths.quadTo(sx, sy, sx + r, sy)
                starPaths.quadTo(sx, sy, sx, sy + r)
                starPaths.quadTo(sx, sy, sx - r, sy)
                starPaths.quadTo(sx, sy, sx, sy - r)
                starPaths.close()
            }
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            c.drawRect(0f, 0f, w, h, glowP)
            c.drawLine(0f, lineY, w, lineY, lineP)
            c.drawPath(starPaths, starP)
        }
    }

    // Pre-baked TPDF-dithered midnight velvet & champagne celebration sky (1 GPU blit, 0 OLED banding, 0 per-frame shader cost)
    private inner class NewYearSkyDrawable : Drawable() {
        private val bgP = Paint().apply { color = BG }
        private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dst = RectF()
        private var cachedSky: Bitmap? = null
        private var skyH = 0f
        private var lastW = -1
        private var lastH = -1
        private var lastTop = -1

        private fun bakeSky(vw: Int, sh: Float) {
            val bw = Math.min(vw, 440).coerceAtLeast(160)
            val bh = ((sh / vw.coerceAtLeast(1)) * bw).toInt().coerceIn(100, 380)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val wf = bw.toFloat()
            val hf = bh.toFloat()

            // 1. Deep velvet midnight plum-indigo zenith -> pure OLED dark base
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0xFF171128.toInt(), 0xFF100C1C.toInt(), 0xFF0A0810.toInt(), BG),
                floatArrayOf(0f, 0.36f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, wf, hf, p)

            // 2. Warm champagne-gold celebration horizon wash in upper-right sky
            c.save()
            c.scale(1.38f, 0.76f, wf * 0.82f, hf * 0.16f)
            p.shader = RadialGradient(
                wf * 0.82f, hf * 0.16f, wf * 0.66f,
                intArrayOf(0x2EF5C96B, 0x15C68938, 0x00482A10),
                floatArrayOf(0f, 0.46f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.82f, hf * 0.16f, wf * 0.66f, p)
            c.restore()

            // 3. Restrained royal amethyst-rose celebration glow in upper-left sky
            c.save()
            c.rotate(-9f, wf * 0.28f, hf * 0.22f)
            c.scale(1.75f, 0.50f, wf * 0.28f, hf * 0.22f)
            p.shader = RadialGradient(
                wf * 0.28f, hf * 0.22f, wf * 0.48f,
                intArrayOf(0x1EC874D6, 0x0F9B4E8A, 0x00341838),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.28f, hf * 0.22f, wf * 0.48f, p)
            c.restore()

            // 4. Fine 1-LSB TPDF dither for band-free OLED dark gradients
            val px = IntArray(bw * bh)
            bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
            var seed = 0x2027CAFE
            for (i in px.indices) {
                seed = seed * 1664525 + 1013904223
                val t1 = ((seed ushr 16) and 0xFF)
                seed = seed * 1664525 + 1013904223
                val t2 = ((seed ushr 16) and 0xFF)
                val dth = (t1 - t2) shr 8
                if (dth != 0) {
                    val col = px[i]
                    val r = ((col ushr 16) and 0xFF) + dth
                    val g = ((col ushr 8) and 0xFF) + dth
                    val b = (col and 0xFF) + dth
                    px[i] = (0xFF shl 24) or
                            (r.coerceIn(0, 255) shl 16) or
                            (g.coerceIn(0, 255) shl 8) or
                            b.coerceIn(0, 255)
                }
            }
            bmp.setPixels(px, 0, bw, 0, 0, bw, bh)
            cachedSky?.recycle()
            cachedSky = bmp
        }

        override fun draw(c: Canvas) {
            val w = bounds.width()
            val h = bounds.height()
            if (w <= 0 || h <= 0) return
            if (w != lastW || h != lastH || insetTop != lastTop) {
                lastW = w
                lastH = h
                lastTop = insetTop
                skyH = Math.min(h.toFloat(), 320f * resources.displayMetrics.density + insetTop)
                bakeSky(w, skyH)
                dst.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.top + skyH)
            }
            c.drawRect(bounds, bgP)
            cachedSky?.let { if (!it.isRecycled) c.drawBitmap(it, null, dst, bmpP) }
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    // Ultra-lightweight New Year's Eve renderer: multi-stage willow/chrysanthemum fireworks + 3D metallic foil confetti + champagne bokeh (0 alloc, 0 trig in hot loop)
    private inner class NewYearFxView(private val fg: Boolean) : View(this@MainActivity) {
        private val maxBursts = if (fg) 0 else 6
        private val normalBursts = if (fg) 0 else 3
        private val sparksPerBurst = 22
        private val maxConf = if (fg) 12 else 50
        private val normalConf = if (fg) 6 else 22
        private val starCount = if (fg) 0 else 18

        // Firework burst slots (allocated only for back layer)
        private val bState = IntArray(maxBursts)      // 0 = waiting, 1 = launching rocket, 2 = blooming & cascading
        private val bTimer = FloatArray(maxBursts)
        private val bDur = FloatArray(maxBursts)
        private val bPal = IntArray(maxBursts)        // 0 = champagne gold, 1 = rose gold, 2 = pearl ice, 3 = amethyst gold, 4 = emerald gold
        private val bStartX = FloatArray(maxBursts)
        private val bStartY = FloatArray(maxBursts)
        private val bTargetX = FloatArray(maxBursts)
        private val bTargetY = FloatArray(maxBursts)
        private val bCurX = FloatArray(maxBursts)
        private val bCurY = FloatArray(maxBursts)
        private val bPrevX = FloatArray(maxBursts)
        private val bPrevY = FloatArray(maxBursts)
        private val bScale = FloatArray(maxBursts)

        // Flat spark pool (maxBursts * sparksPerBurst)
        private val eX = FloatArray(maxBursts * sparksPerBurst)
        private val eY = FloatArray(maxBursts * sparksPerBurst)
        private val eVx = FloatArray(maxBursts * sparksPerBurst)
        private val eVy = FloatArray(maxBursts * sparksPerBurst)
        private val eSz = FloatArray(maxBursts * sparksPerBurst)
        private val eDrag = FloatArray(maxBursts * sparksPerBurst)
        private val eGrav = FloatArray(maxBursts * sparksPerBurst)
        private val eSprite = IntArray(maxBursts * sparksPerBurst)
        private val eTwinkle = FloatArray(maxBursts * sparksPerBurst)

        // Confetti & champagne bubbles / foreground bokeh
        private val cX = FloatArray(maxConf)
        private val cY = FloatArray(maxConf)
        private val cVy = FloatArray(maxConf)
        private val cSwayAmp = FloatArray(maxConf)
        private val cSwaySpd = FloatArray(maxConf)
        private val cPhase = FloatArray(maxConf)
        private val cRot = FloatArray(maxConf)
        private val cRotSpd = FloatArray(maxConf)
        private val cFlip = FloatArray(maxConf)
        private val cFlipSpd = FloatArray(maxConf)
        private val cSz = FloatArray(maxConf)
        private val cKind = IntArray(maxConf) // Back: 0=gold foil, 1=rose foil, 2=silver foil, 3=rising gold bubble | Fg: 0=gold bokeh, 1=rose bokeh, 2=spark4
        private val cAlpha = FloatArray(maxConf)

        // Upper-sky diamond stars
        private val stX = FloatArray(starCount)
        private val stY = FloatArray(starCount)
        private val stSz = FloatArray(starCount)
        private val stPhase = FloatArray(starCount)
        private val stSpd = FloatArray(starCount)
        private val stGold = BooleanArray(starCount)

        private val spriteP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val trailP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val starP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dst = RectF()
        private var inited = false
        private var running = false
        private var lastMs = 0L
        private var elapsed = 0f
        private var rngState = if (fg) 0x51A79B1D else 0x20270101
        var scrollShift = 0f

        init {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }

        private fun nextRand(): Float {
            rngState = rngState * 1664525 + 1013904223
            return ((rngState ushr 8) and 0xFFFFFF) / 16777216f
        }

        private fun activeBursts(): Int = if (nyBurst) maxBursts else normalBursts
        private fun activeConf(): Int = if (nyBurst) maxConf else normalConf

        private fun palRgb(spIdx: Int): Int = when (spIdx) {
            0 -> 0xFDE68A
            1 -> 0xFBCFE8
            2 -> 0xDCEEFF
            3 -> 0xDFC4FF
            else -> 0x86EFAC
        }

        private fun spriteByIdx(spIdx: Int): Bitmap? = when (spIdx) {
            0 -> NewYearSpriteAtlas.emberGold
            1 -> NewYearSpriteAtlas.emberRose
            2 -> NewYearSpriteAtlas.emberPearl
            3 -> NewYearSpriteAtlas.emberViolet
            else -> NewYearSpriteAtlas.emberMint
        }

        private fun launchBurst(bi: Int, w: Float, h: Float) {
            val d = resources.displayMetrics.density
            val topBase = insetTop.toFloat() + 18f * d
            val skySpan = Math.min(h * 0.36f, 240f * d)
            val tx = w * (0.12f + nextRand() * 0.76f)
            val ty = topBase + skySpan * (0.12f + nextRand() * 0.72f)
            bTargetX[bi] = tx
            bTargetY[bi] = ty
            bStartX[bi] = (tx + (nextRand() - 0.5f) * 58f * d).coerceIn(w * 0.08f, w * 0.92f)
            bStartY[bi] = ty + (135f + nextRand() * 85f) * d
            bCurX[bi] = bStartX[bi]
            bCurY[bi] = bStartY[bi]
            bPrevX[bi] = bStartX[bi]
            bPrevY[bi] = bStartY[bi]
            bPal[bi] = ((bi + (nextRand() * 5f).toInt()) % 5 + 5) % 5
            bScale[bi] = 0.82f + nextRand() * 0.42f
            bState[bi] = 1
            bTimer[bi] = 0f
            bDur[bi] = 0.40f + nextRand() * 0.16f
        }

        private fun detonateBurst(bi: Int) {
            val d = resources.displayMetrics.density
            val cx = bTargetX[bi]
            val cy = bTargetY[bi]
            val pal = bPal[bi]
            val innerPal = when (pal) {
                0 -> 2 // Gold outer -> Pearl core
                1 -> 0 // Rose outer -> Gold core
                2 -> 0 // Pearl outer -> Gold core
                3 -> 0 // Violet outer -> Gold core
                else -> 0 // Emerald outer -> Gold core
            }
            val sc = bScale[bi]
            val baseSpd = (78f + nextRand() * 30f) * d * sc
            val off = bi * sparksPerBurst
            val outerN = 14
            val innerN = sparksPerBurst - outerN

            // Outer chrysanthemum / willow ring
            for (j in 0 until outerN) {
                val k = off + j
                val angle = (j.toFloat() / outerN) * 6.283185f + (nextRand() - 0.5f) * 0.24f
                val spd = baseSpd * (0.86f + nextRand() * 0.28f)
                eX[k] = cx
                eY[k] = cy
                eVx[k] = fastSin(angle + 1.570796f) * spd
                eVy[k] = fastSin(angle) * spd
                eSz[k] = (4.6f + nextRand() * 2.4f) * d
                eDrag[k] = 1.65f + nextRand() * 0.45f
                eGrav[k] = (34f + nextRand() * 14f) * d
                eSprite[k] = pal
                eTwinkle[k] = nextRand() * 6.283f
            }
            // Inner contrasting core ring
            for (j in 0 until innerN) {
                val k = off + outerN + j
                val angle = (j.toFloat() / innerN) * 6.283185f + 0.35f + (nextRand() - 0.5f) * 0.30f
                val spd = baseSpd * (0.42f + nextRand() * 0.18f)
                eX[k] = cx
                eY[k] = cy
                eVx[k] = fastSin(angle + 1.570796f) * spd
                eVy[k] = fastSin(angle) * spd
                eSz[k] = (3.8f + nextRand() * 1.8f) * d
                eDrag[k] = 1.95f + nextRand() * 0.35f
                eGrav[k] = (26f + nextRand() * 10f) * d
                eSprite[k] = innerPal
                eTwinkle[k] = nextRand() * 6.283f
            }
            bState[bi] = 2
            bTimer[bi] = 0f
            bDur[bi] = 1.75f + nextRand() * 0.55f
        }

        private fun seedParticles(w: Int, h: Int) {
            val d = resources.displayMetrics.density
            NewYearSpriteAtlas.ensure()
            for (i in 0 until maxBursts) {
                bState[i] = 0
                bTimer[i] = 0f
                // Immediate graceful stagger on opening so user sees celebration right away
                bDur[i] = when (i) {
                    0 -> 0.18f
                    1 -> 0.95f
                    2 -> 1.85f
                    else -> 0.55f + (i - 2) * 0.55f
                }
            }
            for (i in 0 until maxConf) {
                cX[i] = nextRand() * w
                cY[i] = nextRand() * h
                cPhase[i] = nextRand() * 6.283f
                cRot[i] = nextRand() * 360f
                cFlip[i] = nextRand() * 6.283f
                if (fg) {
                    val kv = if (i % 4 == 0) 2 else i % 2
                    cKind[i] = kv
                    cSz[i] = if (kv == 2) (6.5f + nextRand() * 4.5f) * d else (10.5f + nextRand() * 6.5f) * d
                    cVy[i] = (if (kv == 2) -9f else 11f + nextRand() * 10f) * d
                    cSwayAmp[i] = (8f + nextRand() * 12f) * d
                    cSwaySpd[i] = 0.45f + nextRand() * 0.45f
                    cRotSpd[i] = 0f
                    cFlipSpd[i] = 0f
                    cAlpha[i] = if (kv == 2) 0.16f + nextRand() * 0.16f else 0.10f + nextRand() * 0.11f
                } else {
                    val kv = if (i % 5 == 0) 3 else i % 3
                    cKind[i] = kv
                    if (kv == 3) {
                        // Rising warm champagne effervescence bubble
                        cSz[i] = (2.2f + nextRand() * 2.0f) * d
                        cVy[i] = -(14f + nextRand() * 14f) * d
                        cSwayAmp[i] = (5f + nextRand() * 7f) * d
                        cSwaySpd[i] = 0.65f + nextRand() * 0.55f
                        cRotSpd[i] = 0f
                        cFlipSpd[i] = 0f
                        cAlpha[i] = 0.28f + nextRand() * 0.30f
                    } else {
                        // Slowly tumbling metallic foil confetti ribbon
                        cSz[i] = (5.4f + nextRand() * 3.4f) * d
                        cVy[i] = (14f + nextRand() * 14f) * d
                        cSwayAmp[i] = (9f + nextRand() * 12f) * d
                        cSwaySpd[i] = 0.55f + nextRand() * 0.55f
                        cRotSpd[i] = (if (nextRand() > 0.5f) 1f else -1f) * (24f + nextRand() * 48f)
                        cFlipSpd[i] = 1.6f + nextRand() * 2.4f
                        cAlpha[i] = 0.42f + nextRand() * 0.34f
                    }
                }
            }
            for (i in 0 until starCount) {
                stX[i] = nextRand() * w
                stY[i] = insetTop.toFloat() + nextRand() * Math.min(h * 0.34f, 250f * d)
                stSz[i] = if (i % 4 == 0) (5.4f + nextRand() * 3.4f) * d else (0.70f + nextRand() * 0.75f) * d
                stPhase[i] = nextRand() * 6.283f
                stSpd[i] = 0.75f + nextRand() * 1.25f
                stGold[i] = i % 3 != 0
            }
            inited = true
        }

        private val ticker = object : Runnable {
            override fun run() {
                if (!running) return
                val now = SystemClock.uptimeMillis()
                val diff = now - lastMs
                if (diff < 12L) {
                    postOnAnimation(this)
                    return
                }
                val dt = (diff / 1000f).coerceIn(0.001f, 0.05f)
                lastMs = now
                elapsed += dt
                if (elapsed > 3600f) elapsed -= 3600f
                val w = width.toFloat()
                val h = height.toFloat()
                if (inited && w > 0f && h > 0f) {
                    val show = nyBurst
                    // 1. Update fireworks (back layer only)
                    if (!fg) {
                        val bCnt = activeBursts()
                        for (bi in 0 until bCnt) {
                            bTimer[bi] += dt
                            when (bState[bi]) {
                                0 -> if (bTimer[bi] >= bDur[bi]) launchBurst(bi, w, h)
                                1 -> {
                                    val u = (bTimer[bi] / bDur[bi]).coerceIn(0f, 1f)
                                    val inv = 1f - u
                                    val easeU = 1f - inv * inv * inv
                                    bPrevX[bi] = bCurX[bi]
                                    bPrevY[bi] = bCurY[bi]
                                    bCurX[bi] = bStartX[bi] + (bTargetX[bi] - bStartX[bi]) * easeU
                                    bCurY[bi] = bStartY[bi] + (bTargetY[bi] - bStartY[bi]) * easeU
                                    if (u >= 1f) detonateBurst(bi)
                                }
                                2 -> {
                                    val off = bi * sparksPerBurst
                                    for (j in 0 until sparksPerBurst) {
                                        val k = off + j
                                        val drag = (1f - eDrag[k] * dt).coerceIn(0.80f, 0.995f)
                                        eVx[k] *= drag
                                        eVy[k] = eVy[k] * drag + eGrav[k] * dt
                                        eX[k] += eVx[k] * dt
                                        eY[k] += eVy[k] * dt
                                    }
                                    if (bTimer[bi] >= bDur[bi]) {
                                        bState[bi] = 0
                                        bTimer[bi] = 0f
                                        bDur[bi] = if (show) (0.35f + nextRand() * 1.15f) else (1.35f + nextRand() * 2.25f)
                                    }
                                }
                            }
                        }
                    }

                    // 2. Update foil confetti, bubbles & foreground bokeh
                    val cCnt = activeConf()
                    val spdMul = if (show) 1.30f else 1.0f
                    for (i in 0 until cCnt) {
                        cY[i] += cVy[i] * spdMul * dt
                        if (cRotSpd[i] != 0f) cRot[i] = (cRot[i] + cRotSpd[i] * dt) % 360f
                        if (cFlipSpd[i] != 0f) cFlip[i] = (cFlip[i] + cFlipSpd[i] * dt) % 6.283185f
                        val pad = cSz[i] * 1.6f
                        if (cVy[i] > 0f && cY[i] > h + pad) {
                            cY[i] = -pad
                            cX[i] = ((cX[i] + w * 0.41f + i * 29f) % w + w) % w
                        } else if (cVy[i] < 0f && cY[i] < -pad) {
                            cY[i] = h + pad
                            cX[i] = ((cX[i] + w * 0.37f + i * 23f) % w + w) % w
                        }
                    }
                }
                invalidate()
                postOnAnimation(this)
            }
        }

        fun setActive(on: Boolean) {
            if (on) {
                visibility = View.VISIBLE
                if (!inited && width > 0 && height > 0) seedParticles(width, height)
                if (!running) {
                    running = true
                    lastMs = SystemClock.uptimeMillis()
                    postOnAnimation(ticker)
                }
            } else {
                running = false
                removeCallbacks(ticker)
                visibility = View.GONE
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0 && (running || visibility == View.VISIBLE)) seedParticles(w, h)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            running = false
            removeCallbacks(ticker)
        }

        override fun onDraw(c: Canvas) {
            if (!inited) return
            val w = width.toFloat()
            val h = height.toFloat()
            val d = resources.displayMetrics.density
            val spSpark = NewYearSpriteAtlas.spark4 ?: return

            if (!fg) {
                val topFade = (1f - (scrollShift / (310f * d))).coerceIn(0f, 1f)
                // 1. Upper-sky diamond stars & warm starlight dots
                if (topFade > 0.02f) {
                    val starShift = scrollShift * 0.04f
                    for (i in 0 until starCount) {
                        val syPos = stY[i] - starShift
                        if (syPos < -12f) continue
                        val tw = 0.25f + 0.75f * (0.5f + 0.5f * fastSin(elapsed * stSpd[i] + stPhase[i]))
                        if (i % 4 == 0) {
                            val half = stSz[i] * 0.5f
                            spriteP.alpha = (tw * topFade * 175f).toInt().coerceIn(12, 195)
                            dst.set(stX[i] - half, syPos - half, stX[i] + half, syPos + half)
                            c.drawBitmap(spSpark, null, dst, spriteP)
                        } else {
                            val a = (tw * topFade * 150f).toInt().coerceIn(14, 165)
                            starP.color = (a shl 24) or if (stGold[i]) 0xFDE68A else 0xFFFFFF
                            c.drawCircle(stX[i], syPos, stSz[i], starP)
                        }
                    }

                    // 2. Fireworks bursts (rockets + bloom flash + willow ember trails)
                    val fwShift = scrollShift * 0.20f
                    val bCnt = activeBursts()
                    val goldHead = NewYearSpriteAtlas.emberGold ?: return
                    for (bi in 0 until bCnt) {
                        when (bState[bi]) {
                            1 -> {
                                val u = (bTimer[bi] / bDur[bi]).coerceIn(0f, 1f)
                                val cx = bCurX[bi]
                                val cy = bCurY[bi] - fwShift
                                val tailX = bCurX[bi] - (bTargetX[bi] - bStartX[bi]) * 0.14f * (1f - u * 0.6f)
                                val tailY = cy + (bStartY[bi] - bTargetY[bi]) * 0.14f * (1f - u * 0.6f)
                                val a = ((0.35f + 0.65f * (1f - u * 0.35f)) * topFade * 185f).toInt().coerceIn(0, 210)
                                trailP.strokeWidth = 1.45f * d
                                trailP.color = (a shl 24) or 0xFDE68A
                                c.drawLine(tailX, tailY, cx, cy, trailP)
                                val hr = 4.6f * d
                                spriteP.alpha = (topFade * 225f).toInt().coerceIn(0, 235)
                                dst.set(cx - hr, cy - hr, cx + hr, cy + hr)
                                c.drawBitmap(goldHead, null, dst, spriteP)
                            }
                            2 -> {
                                val u = (bTimer[bi] / bDur[bi]).coerceIn(0f, 1f)
                                val inv = 1f - u
                                val fade = inv * inv * topFade
                                if (fade <= 0.01f) continue

                                // Soft sky-lighting flash halo during initial bloom (0..0.34)
                                if (u < 0.34f) {
                                    val fu = u / 0.34f
                                    val haloR = (28f + 56f * fu) * d * bScale[bi]
                                    val haloA = ((1f - fu) * (1f - fu) * 0.30f * topFade * 255f).toInt().coerceIn(0, 96)
                                    val haloBmp = spriteByIdx(bPal[bi]) ?: goldHead
                                    val bx = bTargetX[bi]
                                    val by = bTargetY[bi] - fwShift
                                    spriteP.alpha = haloA
                                    dst.set(bx - haloR, by - haloR, bx + haloR, by + haloR)
                                    c.drawBitmap(haloBmp, null, dst, spriteP)
                                }

                                val off = bi * sparksPerBurst
                                trailP.strokeWidth = (1.35f * (0.45f + 0.55f * inv)) * d
                                val trailScale = 0.085f + 0.045f * inv
                                for (j in 0 until sparksPerBurst) {
                                    val k = off + j
                                    val ex = eX[k]
                                    val ey = eY[k] - fwShift
                                    val crackle = if (u > 0.58f) {
                                        0.48f + 0.52f * fastSin(elapsed * 24f + eTwinkle[k])
                                    } else 1f
                                    val alpha = (fade * crackle).coerceIn(0f, 1f)
                                    val aTrail = (alpha * 140f).toInt().coerceIn(0, 170)
                                    if (aTrail > 6) {
                                        trailP.color = (aTrail shl 24) or palRgb(eSprite[k])
                                        c.drawLine(ex - eVx[k] * trailScale, ey - eVy[k] * trailScale, ex, ey, trailP)
                                    }
                                    val sp = spriteByIdx(eSprite[k]) ?: goldHead
                                    val half = eSz[k] * (0.55f + 0.45f * inv) * 0.5f
                                    spriteP.alpha = (alpha * 242f).toInt().coerceIn(0, 248)
                                    dst.set(ex - half, ey - half, ex + half, ey + half)
                                    c.drawBitmap(sp, null, dst, spriteP)
                                }
                            }
                        }
                    }
                }
            }

            // 3. Drifting 3D metallic foil confetti / rising champagne bubbles (back) or soft cinema bokeh (front)
            val fGold = NewYearSpriteAtlas.foilGold ?: return
            val fRose = NewYearSpriteAtlas.foilRose ?: return
            val fSilv = NewYearSpriteAtlas.foilSilver ?: return
            val bGold = NewYearSpriteAtlas.goldBokeh ?: return
            val bRose = NewYearSpriteAtlas.roseBokeh ?: return
            val cCnt = activeConf()
            val showMul = if (nyBurst) 1.15f else 1.0f
            for (i in 0 until cCnt) {
                val kv = cKind[i]
                val dx = fastSin(elapsed * cSwaySpd[i] + cPhase[i]) * cSwayAmp[i]
                val paraY = if (fg) scrollShift * 0.16f else if (kv == 3) scrollShift * 0.06f else scrollShift * 0.11f
                val s = cSz[i]
                var px = cX[i] + dx
                if (px < -s) px += w + s * 2f
                else if (px > w + s) px -= w + s * 2f
                var py = (cY[i] - paraY) % (h + s * 2f)
                if (py < -s) py += h + s * 2f

                if (fg) {
                    val half = s * 0.5f
                    val tw = if (kv == 2) 0.55f + 0.45f * fastSin(elapsed * 2.2f + cPhase[i]) else 1f
                    spriteP.alpha = (cAlpha[i] * showMul * tw * 255f).toInt().coerceIn(8, 86)
                    dst.set(px - half, py - half, px + half, py + half)
                    c.drawBitmap(when (kv) { 0 -> bGold; 1 -> bRose; else -> spSpark }, null, dst, spriteP)
                } else if (kv == 3) {
                    // Rising golden champagne effervescence bubble
                    val half = s * 0.5f
                    val tw = 0.65f + 0.35f * fastSin(elapsed * 2.8f + cPhase[i])
                    spriteP.alpha = (cAlpha[i] * showMul * tw * 255f).toInt().coerceIn(14, 180)
                    dst.set(px - half, py - half, px + half, py + half)
                    c.drawBitmap(bGold, null, dst, spriteP)
                } else {
                    // 3D tumbling foil confetti ribbon (glints brightest when flat toward viewer)
                    val flipCos = fastSin(cFlip[i])
                    val scaleY = (0.22f + 0.78f * Math.abs(flipCos))
                    val glintBoost = 0.72f + 0.40f * Math.abs(flipCos)
                    val hw = s * 0.58f
                    val hh = s * 0.32f * scaleY
                    spriteP.alpha = (cAlpha[i] * showMul * glintBoost * 255f).toInt().coerceIn(24, 232)
                    val bmp = when (kv) { 0 -> fGold; 1 -> fRose; else -> fSilv }
                    c.save()
                    c.rotate(cRot[i], px, py)
                    dst.set(px - hw, py - hh, px + hw, py + hh)
                    c.drawBitmap(bmp, null, dst, spriteP)
                    c.restore()
                }
            }
        }
    }

    // Minimalist vector 4-point champagne sparkle icon (precomputed path, 0 alloc onDraw, API 26+)
    private fun sparkleIcon(tint: Int = 0xFFFDE68A.toInt()): View = object : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.FILL
        }
        private val path = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            path.reset()
            val wf = w.toFloat()
            val hf = h.toFloat()
            val s = Math.min(wf, hf)
            fun addStar(cx: Float, cy: Float, r: Float) {
                path.moveTo(cx, cy - r)
                path.quadTo(cx, cy, cx + r, cy)
                path.quadTo(cx, cy, cx, cy + r)
                path.quadTo(cx, cy, cx - r, cy)
                path.quadTo(cx, cy, cx, cy - r)
                path.close()
            }
            addStar(wf * 0.44f, hf * 0.52f, s * 0.42f)
            addStar(wf * 0.80f, hf * 0.24f, s * 0.19f)
        }

        override fun onDraw(c: Canvas) = c.drawPath(path, p)
    }

    // ---------- Halloween theme engine ("Midnight Hollow": Harvest Moon, Haunted Mist Mesh, Flapping Bats, Silk Cobwebs & Embers — 0 alloc onDraw, API 26+) ----------

    // Pre-rounded top-right geometric monoline silk cobweb + tiny gothic spider & amethyst-amber corner glow (DST_IN -> 0 clipPath)
    private object HalloweenWebAtlas {
        private var cachedD = -1f
        private val byRad = HashMap<Int, Bitmap>()

        fun corner(d: Float, radiusPx: Float): Bitmap {
            if (cachedD != d) {
                cachedD = d
                byRad.clear()
            }
            val key = Math.round(radiusPx).coerceAtLeast(0)
            byRad[key]?.let { if (!it.isRecycled) return it }

            val w = (108f * d).toInt().coerceIn(96, 376)
            val h = (54f * d).toInt().coerceIn(50, 192)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val wf = w.toFloat()
            val hf = h.toFloat()

            // 1. Subtle gothic amethyst mist hugging the top-right curve
            c.save()
            c.scale(1.45f, 0.82f, wf * 0.94f, hf * 0.08f)
            p.shader = RadialGradient(
                wf * 0.94f, hf * 0.08f, wf * 0.64f,
                intArrayOf(0x2A9333EA, 0x146B21A8, 0x053B0764, 0x00000000),
                floatArrayOf(0f, 0.38f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.94f, hf * 0.08f, wf * 0.64f, p)
            c.restore()

            // 2. Whisper-subtle warm jack-o'-lantern candlelight kiss along upper rim
            c.save()
            c.scale(1.28f, 0.68f, wf * 0.68f, hf * 0.02f)
            p.shader = RadialGradient(
                wf * 0.68f, hf * 0.02f, wf * 0.38f,
                intArrayOf(0x1DFB923C, 0x09EA580C, 0x00000000),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.68f, hf * 0.02f, wf * 0.38f, p)
            c.restore()

            // 3. Razor-thin monoline geometric silk cobweb anchored at top-right corner
            val ax = wf - 1.4f * d
            val ay = 1.4f * d
            val maxR = Math.min(wf * 0.56f, hf * 1.15f)
            val anglesDeg = floatArrayOf(100f, 118f, 136f, 155f, 173f)
            val cosA = FloatArray(anglesDeg.size) { i -> Math.cos(Math.toRadians(anglesDeg[i].toDouble())).toFloat() }
            val sinA = FloatArray(anglesDeg.size) { i -> Math.sin(Math.toRadians(anglesDeg[i].toDouble())).toFloat() }

            val webP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = Math.max(0.75f, 0.68f * d)
                shader = RadialGradient(
                    ax, ay, maxR,
                    intArrayOf(0x78EDE9FE, 0x48C4B5FD, 0x1E9333EA, 0x009333EA),
                    floatArrayOf(0f, 0.42f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            val webPath = Path()
            // Radial silk spokes
            for (i in anglesDeg.indices) {
                val len = maxR * (if (i == 0 || i == anglesDeg.lastIndex) 0.88f else 1.0f)
                webPath.moveTo(ax, ay)
                webPath.lineTo(ax + cosA[i] * len, ay + sinA[i] * len)
            }
            // 4 delicate sagging catenary silk rings
            val rings = floatArrayOf(0.24f, 0.44f, 0.66f, 0.88f)
            for (rf in rings) {
                val r = maxR * rf
                for (i in 0 until anglesDeg.size - 1) {
                    val x1 = ax + cosA[i] * r
                    val y1 = ay + sinA[i] * r
                    val x2 = ax + cosA[i + 1] * r
                    val y2 = ay + sinA[i + 1] * r
                    val midA = Math.toRadians(((anglesDeg[i] + anglesDeg[i + 1]) * 0.5).toDouble())
                    val sag = r * 0.82f
                    val cx = ax + Math.cos(midA).toFloat() * sag
                    val cy = ay + Math.sin(midA).toFloat() * sag
                    webPath.moveTo(x1, y1)
                    webPath.quadTo(cx, cy, x2, y2)
                }
            }
            c.drawPath(webPath, webP)

            // Subtle moonlit dewdrop pearls on silk intersections
            p.shader = null
            for (ri in 0..2) {
                val r = maxR * rings[ri]
                val si = (ri + 1) % (anglesDeg.size - 1)
                val dx = ax + cosA[si] * r
                val dy = ay + sinA[si] * r
                p.color = 0xAAFFF7ED.toInt()
                c.drawCircle(dx, dy, 0.85f * d, p)
            }

            // 4. Whisper-fine hanging thread + tiny minimalist gothic spider silhouette
            val spX = wf - 12.2f * d
            val spTop = 10.5f * d
            val spY = Math.min(hf - 12f * d, 30f * d)
            if (spY > spTop + 6f * d) {
                val thrP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = Math.max(0.6f, 0.52f * d)
                    color = 0x52DDD6FE
                }
                c.drawLine(spX, spTop, spX, spY - 2.0f * d, thrP)
                p.color = 0xB8E9D5FF.toInt()
                c.drawCircle(spX, spY, 1.85f * d, p)              // abdomen
                c.drawCircle(spX, spY + 2.0f * d, 1.05f * d, p)   // head
                p.color = 0x90FB923C.toInt()
                c.drawCircle(spX, spY, 0.55f * d, p)              // tiny ember back-mark
                thrP.color = 0x96DDD6FE.toInt()
                thrP.strokeWidth = Math.max(0.65f, 0.58f * d)
                val legP = Path()
                for (side in intArrayOf(-1, 1)) {
                    val s = side.toFloat()
                    // 4 tiny curved arachnid legs per side
                    legP.moveTo(spX + s * 0.8f * d, spY + 0.2f * d)
                    legP.quadTo(spX + s * 3.4f * d, spY - 2.0f * d, spX + s * 4.4f * d, spY - 0.5f * d)
                    legP.moveTo(spX + s * 0.9f * d, spY + 0.8f * d)
                    legP.quadTo(spX + s * 3.8f * d, spY - 0.4f * d, spX + s * 4.7f * d, spY + 1.3f * d)
                    legP.moveTo(spX + s * 0.9f * d, spY + 1.4f * d)
                    legP.quadTo(spX + s * 3.5f * d, spY + 1.6f * d, spX + s * 4.2f * d, spY + 3.2f * d)
                    legP.moveTo(spX + s * 0.7f * d, spY + 2.0f * d)
                    legP.quadTo(spX + s * 2.6f * d, spY + 3.2f * d, spX + s * 3.0f * d, spY + 4.6f * d)
                }
                c.drawPath(legP, thrP)
            }

            if (key > 0) {
                val r = Math.min(key.toFloat(), Math.min(wf * 0.9f, hf * 0.9f))
                val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val mc = Canvas(mask)
                val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
                mc.drawRoundRect(RectF(-r * 2f, 0f, wf, hf + r * 2f), r, r, mp)
                val xfer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                }
                c.drawBitmap(mask, 0f, 0f, xfer)
                mask.recycle()
            }
            byRad[key] = b
            return b
        }
    }

    // Pre-baked eerie haunted mist ribbons deformed smoothly via Canvas.drawBitmapMesh() (2 GPU calls, 0 alloc)
    private object HalloweenMistAtlas {
        var mistViolet: Bitmap? = null
        var mistAmber: Bitmap? = null

        private fun bakeMist(topRgb: Int, midRgb: Int, botRgb: Int, seed: Long): Bitmap {
            val w = 160
            val h = 92
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val wf = w.toFloat()
            val hf = h.toFloat()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)

            // 1. Soft misty atmospheric veil
            p.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(
                    topRgb,
                    (0x1C shl 24) or topRgb,
                    (0x46 shl 24) or midRgb,
                    (0x66 shl 24) or botRgb,
                    (0x28 shl 24) or botRgb,
                    botRgb
                ),
                floatArrayOf(0f, 0.18f, 0.48f, 0.76f, 0.92f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, wf, hf, p)

            // 2. Overlapping soft billowing cloud puffs for natural creeping fog density
            val rnd = java.util.Random(seed)
            for (i in 0 until 20) {
                val cx = (0.06f + rnd.nextFloat() * 0.88f) * wf
                val cy = (0.32f + rnd.nextFloat() * 0.44f) * hf
                val rx = (18f + rnd.nextFloat() * 34f)
                val ry = (12f + rnd.nextFloat() * 20f)
                val col = if (i % 3 == 0) midRgb else botRgb
                val al = 0x16 + rnd.nextInt(0x28)
                c.save()
                c.scale(1f, ry / rx, cx, cy)
                p.shader = RadialGradient(
                    cx, cy, rx,
                    intArrayOf((al shl 24) or col, ((al / 3) shl 24) or topRgb, col),
                    floatArrayOf(0f, 0.56f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, rx, p)
                c.restore()
            }

            // 3. Soft horizontal edge feathering
            val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val mc = Canvas(mask)
            val mp = Paint(Paint.ANTI_ALIAS_FLAG)
            mp.shader = LinearGradient(
                0f, 0f, wf, 0f,
                intArrayOf(0x00FFFFFF, 0xCCFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xCCFFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.14f, 0.5f, 0.86f, 1f),
                Shader.TileMode.CLAMP
            )
            mc.drawRect(0f, 0f, wf, hf, mp)
            val xfer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            c.drawBitmap(mask, 0f, 0f, xfer)
            mask.recycle()
            return b
        }

        fun ensure() {
            if (mistViolet != null) return
            mistViolet = bakeMist(0x4C1D95, 0x7E22CE, 0xA855F7, 20261031L)
            mistAmber = bakeMist(0x581C87, 0xC2410C, 0xF97316, 13102026L)
        }
    }

    // Pre-baked 4-frame wing-flapping bat silhouettes + will-o'-wisp & jack-o'-lantern ember sprites (<28 KB RAM, 0 alloc onDraw)
    private object HalloweenSpriteAtlas {
        var bat0: Bitmap? = null  // wings arched high up
        var bat1: Bitmap? = null  // wings level mid-stroke
        var bat2: Bitmap? = null  // wings swept powerfully down
        var bat3: Bitmap? = null  // wide sleek glide silhouette
        var emberAmber: Bitmap? = null
        var emberGold: Bitmap? = null
        var wispViolet: Bitmap? = null
        var wispCyan: Bitmap? = null
        var amberBokeh: Bitmap? = null
        var violetBokeh: Bitmap? = null

        private fun bakeBat(wingTipY: Float, midJointY: Float, scallopY: Float, spanScale: Float): Bitmap {
            val w = 48
            val h = 28
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val cx = w * 0.5f
            val cy = h * 0.52f

            val path = Path().apply {
                // Tiny pointed ears & head
                moveTo(cx, cy - 2.2f)
                lineTo(cx + 1.4f, cy - 4.4f)
                lineTo(cx + 2.5f, cy - 1.8f)
                // Right wing leading edge -> sharp tip
                val tipX = cx + 20.5f * spanScale
                val tipY = cy + wingTipY
                val midX = cx + 10.5f * spanScale
                val midY = cy + midJointY
                quadTo(midX, midY - 2.6f, tipX, tipY)
                // Scalloped bat wing trailing membrane (2 crisp arches back to body)
                val sc1X = cx + 12.6f * spanScale
                val sc1Y = cy + scallopY
                val sc2X = cx + 5.8f * spanScale
                val sc2Y = cy + scallopY * 0.72f + 1.8f
                quadTo(cx + 16.2f * spanScale, cy + (wingTipY + scallopY) * 0.52f - 1.2f, sc1X, sc1Y)
                quadTo(cx + 9.2f * spanScale, cy + scallopY - 1.4f, sc2X, sc2Y)
                quadTo(cx + 2.8f * spanScale, cy + 2.4f, cx + 1.2f, cy + 4.4f)
                // Tail point
                lineTo(cx, cy + 5.4f)
                lineTo(cx - 1.2f, cy + 4.4f)
                // Left wing mirror
                quadTo(cx - 2.8f * spanScale, cy + 2.4f, cx - 5.8f * spanScale, sc2Y)
                quadTo(cx - 9.2f * spanScale, cy + scallopY - 1.4f, cx - 12.6f * spanScale, sc1Y)
                quadTo(cx - 16.2f * spanScale, cy + (wingTipY + scallopY) * 0.52f - 1.2f, cx - 20.5f * spanScale, tipY)
                quadTo(cx - 10.5f * spanScale, midY - 2.6f, cx - 2.5f, cy - 1.8f)
                lineTo(cx - 1.4f, cy - 4.4f)
                close()
            }

            // Whisper-soft moonlit violet rim aura behind silhouette so bats always read crisply against dark OLED skies
            val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.6f
                strokeJoin = Paint.Join.ROUND
                color = 0x52D8B4FE
            }
            c.drawPath(path, rimP)

            val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = 0xF2120A1E.toInt()
            }
            c.drawPath(path, fillP)
            return b
        }

        private fun bakeOrb(size: Int, coreCol: Int, midCol: Int, outerCol: Int): Bitmap {
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val cx = size * 0.5f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                cx, cx, cx,
                intArrayOf(coreCol, midCol, outerCol, outerCol and 0x00FFFFFF),
                floatArrayOf(0f, 0.28f, 0.66f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cx, cx, p)
            return b
        }

        fun ensure() {
            if (bat0 != null) return
            bat0 = bakeBat(wingTipY = -9.5f, midJointY = -6.2f, scallopY = -1.5f, spanScale = 0.88f)
            bat1 = bakeBat(wingTipY = -1.8f, midJointY = -3.4f, scallopY = 2.6f, spanScale = 1.00f)
            bat2 = bakeBat(wingTipY = 7.4f, midJointY = 1.2f, scallopY = 6.2f, spanScale = 0.90f)
            bat3 = bakeBat(wingTipY = -4.2f, midJointY = -4.8f, scallopY = 1.8f, spanScale = 1.04f)

            emberAmber = bakeOrb(18, 0xFFFFF7ED.toInt(), 0xECFB923C.toInt(), 0x62EA580C)
            emberGold = bakeOrb(16, 0xFFFFFBEB.toInt(), 0xE8FDE047.toInt(), 0x56D97706)
            wispViolet = bakeOrb(26, 0xFFF5F3FF.toInt(), 0xB8C084FC.toInt(), 0x3C7E22CE)
            wispCyan = bakeOrb(26, 0xFFECFEFF.toInt(), 0xAE67E8F9.toInt(), 0x360891B2)
            amberBokeh = bakeOrb(24, 0x86FDBA74.toInt(), 0x48FB923C, 0x16C2410C)
            violetBokeh = bakeOrb(24, 0x82D8B4FE.toInt(), 0x469333EA, 0x16581C87)
        }
    }

    // Draws pre-rounded geometric silk cobweb corners, gothic amber-amethyst rim and top candlelight sheen with ZERO clipPath (0 alloc)
    private inner class HalloweenOverlayDrawable(
        private val radius: Float,
        private val topOnly: Boolean = false,
        private val webAlpha: Float = 0.85f,
        private val drawRim: Boolean = true
    ) : Drawable() {
        private val rimPath = Path()
        private val rimRect = RectF()
        private val dst1 = RectF()
        private val dst2 = RectF()
        private val bmpP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val sheenP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val a1 = (webAlpha * 255f).toInt().coerceIn(0, 255)
        private val a2 = (webAlpha * (if (topOnly) 0.52f else 0.58f) * 255f).toInt().coerceIn(0, 255)
        private var cachedWeb: Bitmap? = null
        private var sheenX1 = 0f
        private var sheenX2 = 0f
        private var sheenY = 0f
        private var lastW = -1
        private var lastH = -1

        private fun rebuild(w: Float, h: Float) {
            val d = resources.displayMetrics.density
            if (webAlpha > 0.01f) {
                val web = HalloweenWebAtlas.corner(d, radius)
                cachedWeb = web
                val ww = Math.min(web.width.toFloat(), w * 0.72f)
                val wh = Math.min(web.height.toFloat(), h * 0.95f)
                dst1.set(w - ww, 0f, w, wh)
                dst2.set(-ww, 0f, 0f, wh)
            }
            if (drawRim) {
                rimP.strokeWidth = 0.95f * d
                rimP.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0x46FB923C, 0x1E9333EA, 0x2AC084FC),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                val ins = rimP.strokeWidth * 0.5f
                rimRect.set(ins, ins, w - ins, h - ins)
                if (topOnly) {
                    rimPath.reset()
                    rimPath.addRoundRect(rimRect, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
                }
                val pad = Math.min(radius + 4f * d, w * 0.25f)
                sheenX1 = pad
                sheenX2 = w - pad
                sheenY = 1.0f * d
                sheenP.strokeWidth = 0.85f * d
                sheenP.shader = LinearGradient(
                    sheenX1, 0f, sheenX2, 0f,
                    intArrayOf(0x00FFFFFF, 0x36FB923C, 0x52FED7AA, 0x2EC084FC, 0x00FFFFFF),
                    floatArrayOf(0f, 0.26f, 0.52f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            if (bounds.width() != lastW || bounds.height() != lastH) {
                lastW = bounds.width()
                lastH = bounds.height()
                rebuild(w, h)
            }
            c.save()
            c.translate(bounds.left.toFloat(), bounds.top.toFloat())
            if (webAlpha > 0.01f) {
                val web = cachedWeb ?: HalloweenWebAtlas.corner(resources.displayMetrics.density, radius).also { cachedWeb = it }
                bmpP.alpha = a1
                c.drawBitmap(web, null, dst1, bmpP)
                if (topOnly) {
                    c.save()
                    c.scale(-1f, 1f, w * 0.5f, 0f)
                    bmpP.alpha = a2
                    c.drawBitmap(web, null, dst1, bmpP)
                    c.restore()
                } else {
                    c.save()
                    c.translate(0f, h)
                    c.scale(-1f, -1f)
                    bmpP.alpha = a2
                    c.drawBitmap(web, null, dst2, bmpP)
                    c.restore()
                }
            }
            if (drawRim) {
                if (topOnly) c.drawPath(rimPath, rimP)
                else c.drawRoundRect(rimRect, radius, radius, rimP)
                if (sheenX2 > sheenX1 + 8f) c.drawLine(sheenX1, sheenY, sheenX2, sheenY, sheenP)
            }
            c.restore()
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    // Creeping violet mist ridge + glowing jack-o'-lantern amber crest crowning the bottom nav bar (precomputed, 0 alloc onDraw)
    private inner class NavHalloweenMistView : View(this@MainActivity) {
        private val barFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0C0910.toInt() }
        private val mistP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val dotP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val mistPath = Path()
        private var lineY = 0f
        private var ember1X = 0f
        private var ember2X = 0f
        private var emberR = 0f

        init {
            isClickable = false
            isFocusable = false
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val d = resources.displayMetrics.density
            val wf = w.toFloat()
            val hf = h.toFloat()
            lineY = hf - 1.2f * d
            ember1X = wf * 0.17f
            ember2X = wf * 0.83f
            emberR = 2.0f * d

            val steps = Math.max(24, (wf / (3.0f * d)).toInt().coerceAtMost(120))
            mistPath.reset()
            mistPath.moveTo(0f, hf)
            for (i in 0..steps) {
                val u = i.toFloat() / steps
                val wave = 0.42f +
                        0.32f * Math.sin((u * 3.1f * Math.PI + 0.9f).toDouble()).toFloat() +
                        0.18f * Math.sin((u * 7.2f * Math.PI + 2.1f).toDouble()).toFloat()
                mistPath.lineTo(u * wf, lineY - (5.6f * d) * wave.coerceIn(0.18f, 1f))
            }
            mistPath.lineTo(wf, hf)
            mistPath.close()

            mistP.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0x3E9333EA, 0x1E6B21A8, 0x0A3B0764),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            lineP.strokeWidth = 1.05f * d
            lineP.shader = LinearGradient(
                0f, 0f, wf, 0f,
                intArrayOf(0x1CF97316, 0x62FB923C, 0x90FED7AA.toInt(), 0x62C084FC, 0x1C9333EA),
                floatArrayOf(0f, 0.25f, 0.50f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            c.drawRect(0f, lineY, w, h, barFill)
            c.drawPath(mistPath, mistP)
            c.drawLine(0f, lineY, w, lineY, lineP)
            dotP.color = 0x55FB923C
            c.drawCircle(ember1X, lineY, emberR * 1.9f, dotP)
            c.drawCircle(ember2X, lineY, emberR * 1.9f, dotP)
            dotP.color = 0xDCFED7AA.toInt()
            c.drawCircle(ember1X, lineY, emberR * 0.75f, dotP)
            c.drawCircle(ember2X, lineY, emberR * 0.75f, dotP)
        }
    }

    // Pre-baked TPDF-dithered haunted midnight sky with glowing Harvest Moon & wispy cloud veil (1 GPU blit, 0 OLED banding)
    private inner class HalloweenSkyDrawable : Drawable() {
        private val bgP = Paint().apply { color = BG }
        private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dst = RectF()
        private var cachedSky: Bitmap? = null
        private var skyH = 0f
        private var lastW = -1
        private var lastH = -1
        private var lastTop = -1

        private fun bakeSky(vw: Int, sh: Float) {
            val bw = Math.min(vw, 440).coerceAtLeast(160)
            val bh = ((sh / vw.coerceAtLeast(1)) * bw).toInt().coerceIn(100, 390)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val wf = bw.toFloat()
            val hf = bh.toFloat()
            val sc = bw.toFloat() / vw.coerceAtLeast(1).toFloat()
            val d = resources.displayMetrics.density * sc

            // 1. Deep haunted obsidian-plum zenith -> gothic violet -> pure OLED BG
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0xFF150A22.toInt(), 0xFF0F0819.toInt(), 0xFF0A0710.toInt(), BG),
                floatArrayOf(0f, 0.36f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, wf, hf, p)

            // 2. Eerie amethyst atmospheric mist wash in upper-left sky
            c.save()
            c.rotate(-8f, wf * 0.26f, hf * 0.24f)
            c.scale(1.85f, 0.56f, wf * 0.26f, hf * 0.24f)
            p.shader = RadialGradient(
                wf * 0.26f, hf * 0.24f, wf * 0.52f,
                intArrayOf(0x229333EA, 0x116B21A8, 0x00240B38),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.26f, hf * 0.24f, wf * 0.52f, p)
            c.restore()

            // 3. Luminous Harvest Moon in upper-right sky (positioned clear of white header icons, soft corona + lunar maria + cloud veil)
            val mx = wf * 0.82f
            val my = (insetTop * sc) + 82f * d
            val mr = 24f * d

            // Outer ambient moonlight + amethyst corona
            p.shader = RadialGradient(
                mx, my, mr * 5.2f,
                intArrayOf(0x2CFDE68A, 0x18F59E0B, 0x109333EA, 0x00150A22),
                floatArrayOf(0f, 0.26f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(mx, my, mr * 5.2f, p)

            // Velvety warm harvest-gold lunar disc (rich atmosphere without washing out foreground icons)
            p.shader = RadialGradient(
                mx - mr * 0.28f, my - mr * 0.26f, mr * 1.35f,
                intArrayOf(0xA8FFF5D6.toInt(), 0x90F5C96B.toInt(), 0x6EC87F32.toInt()),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(mx, my, mr, p)

            // Whisper-subtle lunar maria craters (natural full moon texture)
            p.shader = null
            p.color = 0x1B6B4620
            c.drawCircle(mx - mr * 0.26f, my - mr * 0.14f, mr * 0.30f, p)
            c.drawCircle(mx + mr * 0.22f, my - mr * 0.24f, mr * 0.22f, p)
            c.drawCircle(mx + mr * 0.12f, my + mr * 0.26f, mr * 0.28f, p)
            p.color = 0x14503214
            c.drawCircle(mx - mr * 0.38f, my + mr * 0.22f, mr * 0.18f, p)

            // Translucent dark wispy cloud band softly veiling the lower edge of the moon
            c.save()
            c.scale(2.4f, 0.42f, mx + mr * 0.25f, my + mr * 0.72f)
            p.shader = RadialGradient(
                mx + mr * 0.25f, my + mr * 0.72f, mr * 1.15f,
                intArrayOf(0x88130A20.toInt(), 0x4C130A20, 0x00130A20),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(mx + mr * 0.25f, my + mr * 0.72f, mr * 1.15f, p)
            c.restore()

            // 4. Faint warm jack-o'-lantern ember horizon glow in lower-left sky
            c.save()
            c.scale(1.5f, 0.55f, wf * 0.14f, hf * 0.62f)
            p.shader = RadialGradient(
                wf * 0.14f, hf * 0.62f, wf * 0.44f,
                intArrayOf(0x16F97316, 0x08B45309, 0x00000000),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.14f, hf * 0.62f, wf * 0.44f, p)
            c.restore()

            // 5. Fine 1-LSB TPDF dither so OLED displays have zero banding in deep purples
            val px = IntArray(bw * bh)
            bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
            var seed = 0x1031BEEF
            for (i in px.indices) {
                seed = seed * 1664525 + 1013904223
                val t1 = ((seed ushr 16) and 0xFF)
                seed = seed * 1664525 + 1013904223
                val t2 = ((seed ushr 16) and 0xFF)
                val dth = (t1 - t2) shr 8
                if (dth != 0) {
                    val col = px[i]
                    val r = ((col ushr 16) and 0xFF) + dth
                    val g = ((col ushr 8) and 0xFF) + dth
                    val b = (col and 0xFF) + dth
                    px[i] = (0xFF shl 24) or
                            (r.coerceIn(0, 255) shl 16) or
                            (g.coerceIn(0, 255) shl 8) or
                            b.coerceIn(0, 255)
                }
            }
            bmp.setPixels(px, 0, bw, 0, 0, bw, bh)
            cachedSky?.recycle()
            cachedSky = bmp
        }

        override fun draw(c: Canvas) {
            val w = bounds.width()
            val h = bounds.height()
            if (w <= 0 || h <= 0) return
            if (w != lastW || h != lastH || insetTop != lastTop) {
                lastW = w
                lastH = h
                lastTop = insetTop
                skyH = Math.min(h.toFloat(), 325f * resources.displayMetrics.density + insetTop)
                bakeSky(w, skyH)
                dst.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.top + skyH)
            }
            c.drawRect(bounds, bgP)
            cachedSky?.let { if (!it.isRecycled) c.drawBitmap(it, null, dst, bmpP) }
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    // Ultra-lightweight Halloween renderer: undulating haunted mist mesh + 4-frame flapping bats + drifting will-o'-wisps + rising hearth embers (0 alloc, 0 trig in hot loop)
    private inner class HalloweenFxView(private val fg: Boolean) : View(this@MainActivity) {
        private val maxBats = if (fg) 0 else 9
        private val normalBats = if (fg) 0 else 4
        private val maxWisps = if (fg) 0 else 11
        private val normalWisps = if (fg) 0 else 5
        private val maxEmbers = if (fg) 11 else 44
        private val normalEmbers = if (fg) 5 else 18
        private val starCount = if (fg) 0 else 14

        // Pre-allocated 14x2 vertex mesh buffers for billowing haunted mist curtains (0 alloc)
        private val mCols = 14
        private val mRows = 2
        private val mVerts = FloatArray((mCols + 1) * (mRows + 1) * 2)
        private val mColors = IntArray((mCols + 1) * (mRows + 1))
        private val mEdgeEnv = FloatArray(mCols + 1) { c ->
            val u = c.toFloat() / mCols.toFloat()
            Math.pow(Math.sin(u * Math.PI), 0.70).toFloat()
        }

        // Animated flying bats
        private val bX = FloatArray(maxBats)
        private val bBaseY = FloatArray(maxBats)
        private val bVx = FloatArray(maxBats)
        private val bBobAmp = FloatArray(maxBats)
        private val bBobSpd = FloatArray(maxBats)
        private val bPhase = FloatArray(maxBats)
        private val bFlapPhase = FloatArray(maxBats)
        private val bFlapSpd = FloatArray(maxBats)
        private val bSz = FloatArray(maxBats)
        private val bAlpha = FloatArray(maxBats)

        // Ethereal floating will-o'-wisps
        private val wX = FloatArray(maxWisps)
        private val wY = FloatArray(maxWisps)
        private val wAmpX = FloatArray(maxWisps)
        private val wAmpY = FloatArray(maxWisps)
        private val wSpd = FloatArray(maxWisps)
        private val wPhase = FloatArray(maxWisps)
        private val wSz = FloatArray(maxWisps)
        private val wCyan = BooleanArray(maxWisps)
        private val wAlpha = FloatArray(maxWisps)

        // Rising jack-o'-lantern embers (back) or soft cinema bokeh (front)
        private val eX = FloatArray(maxEmbers)
        private val eY = FloatArray(maxEmbers)
        private val eVy = FloatArray(maxEmbers)
        private val eSwayAmp = FloatArray(maxEmbers)
        private val eSwaySpd = FloatArray(maxEmbers)
        private val ePhase = FloatArray(maxEmbers)
        private val eSz = FloatArray(maxEmbers)
        private val eKind = IntArray(maxEmbers)
        private val eAlpha = FloatArray(maxEmbers)

        // Eerie upper-sky stars
        private val stX = FloatArray(starCount)
        private val stY = FloatArray(starCount)
        private val stR = FloatArray(starCount)
        private val stPhase = FloatArray(starCount)
        private val stSpd = FloatArray(starCount)

        private val spriteP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val mistP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val starP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val flashP = Paint()
        private val dst = RectF()
        private var inited = false
        private var running = false
        private var lastMs = 0L
        private var elapsed = 0f
        private var nextStormT = 4.5f
        private var stormTimer = -1f
        private var rngState = if (fg) 0x3110C0DE else 0x1031F00D
        var scrollShift = 0f

        init {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }

        private fun nextRand(): Float {
            rngState = rngState * 1664525 + 1013904223
            return ((rngState ushr 8) and 0xFFFFFF) / 16777216f
        }

        private fun activeBats(): Int = if (hwSpooky) maxBats else normalBats
        private fun activeWisps(): Int = if (hwSpooky) maxWisps else normalWisps
        private fun activeEmbers(): Int = if (hwSpooky) maxEmbers else normalEmbers

        private fun seedParticles(w: Int, h: Int) {
            val d = resources.displayMetrics.density
            HalloweenSpriteAtlas.ensure()
            if (!fg) HalloweenMistAtlas.ensure()
            val topBase = insetTop.toFloat() + 20f * d
            val batSpan = Math.min(h * 0.36f, 245f * d)

            for (i in 0 until maxBats) {
                val depth = 0.56f + (i % 3) * 0.22f + nextRand() * 0.14f
                val dir = if (i % 2 == 0) 1f else -1f
                bX[i] = w * (0.06f + nextRand() * 0.88f)
                bBaseY[i] = topBase + batSpan * (0.10f + nextRand() * 0.78f)
                bVx[i] = dir * (28f + nextRand() * 34f) * d * depth
                bBobAmp[i] = (8f + nextRand() * 14f) * d * depth
                bBobSpd[i] = 1.05f + nextRand() * 0.95f
                bPhase[i] = nextRand() * 6.283f
                bFlapPhase[i] = nextRand() * 6.283f
                bFlapSpd[i] = 24f + nextRand() * 13f
                bSz[i] = (17f + nextRand() * 11f) * d * depth
                bAlpha[i] = (0.48f + depth * 0.38f).coerceIn(0.45f, 0.92f)
            }
            for (i in 0 until maxWisps) {
                wX[i] = w * (0.08f + nextRand() * 0.84f)
                wY[i] = topBase + nextRand() * Math.min(h * 0.62f, 440f * d)
                wAmpX[i] = (18f + nextRand() * 34f) * d
                wAmpY[i] = (12f + nextRand() * 24f) * d
                wSpd[i] = 0.28f + nextRand() * 0.34f
                wPhase[i] = nextRand() * 6.283f
                wSz[i] = (10f + nextRand() * 9f) * d
                wCyan[i] = i % 3 == 0
                wAlpha[i] = 0.34f + nextRand() * 0.34f
            }
            for (i in 0 until maxEmbers) {
                eX[i] = nextRand() * w
                eY[i] = nextRand() * h
                ePhase[i] = nextRand() * 6.283f
                if (fg) {
                    eKind[i] = i % 2
                    eSz[i] = (10f + nextRand() * 7f) * d
                    eVy[i] = -(9f + nextRand() * 9f) * d
                    eSwayAmp[i] = (9f + nextRand() * 13f) * d
                    eSwaySpd[i] = 0.45f + nextRand() * 0.45f
                    eAlpha[i] = 0.09f + nextRand() * 0.10f
                } else {
                    eKind[i] = if (i % 3 == 0) 1 else 0
                    eSz[i] = (2.6f + nextRand() * 3.0f) * d
                    eVy[i] = -(15f + nextRand() * 22f) * d
                    eSwayAmp[i] = (8f + nextRand() * 14f) * d
                    eSwaySpd[i] = 0.70f + nextRand() * 0.80f
                    eAlpha[i] = 0.40f + nextRand() * 0.42f
                }
            }
            for (i in 0 until starCount) {
                stX[i] = nextRand() * w
                stY[i] = insetTop.toFloat() + nextRand() * Math.min(h * 0.30f, 230f * d)
                stR[i] = (0.55f + nextRand() * 0.65f) * d
                stPhase[i] = nextRand() * 6.283f
                stSpd[i] = 0.65f + nextRand() * 1.15f
            }
            inited = true
        }

        private val ticker = object : Runnable {
            override fun run() {
                if (!running) return
                val now = SystemClock.uptimeMillis()
                val diff = now - lastMs
                if (diff < 12L) {
                    postOnAnimation(this)
                    return
                }
                val dt = (diff / 1000f).coerceIn(0.001f, 0.05f)
                lastMs = now
                elapsed += dt
                if (elapsed > 3600f) elapsed -= 3600f
                val w = width.toFloat()
                val h = height.toFloat()
                if (inited && w > 0f && h > 0f) {
                    val d = resources.displayMetrics.density
                    val spooky = hwSpooky
                    if (!fg) {
                        val bCnt = activeBats()
                        val batSpdMul = if (spooky) 1.24f else 1.0f
                        val topBase = insetTop.toFloat() + 20f * d
                        val batSpan = Math.min(h * 0.36f, 245f * d)
                        for (i in 0 until bCnt) {
                            bX[i] += bVx[i] * batSpdMul * dt
                            bFlapPhase[i] = (bFlapPhase[i] + bFlapSpd[i] * dt) % 6.283185f
                            val pad = bSz[i] * 1.8f
                            if (bVx[i] > 0f && bX[i] > w + pad) {
                                bX[i] = -pad
                                bBaseY[i] = topBase + batSpan * (0.10f + nextRand() * 0.78f)
                            } else if (bVx[i] < 0f && bX[i] < -pad) {
                                bX[i] = w + pad
                                bBaseY[i] = topBase + batSpan * (0.10f + nextRand() * 0.78f)
                            }
                        }
                        // Gentle distant storm glow timer (only in Haunted Night mode)
                        if (spooky) {
                            if (stormTimer >= 0f) {
                                stormTimer += dt
                                if (stormTimer > 0.55f) {
                                    stormTimer = -1f
                                    nextStormT = 7.5f + nextRand() * 5.0f
                                }
                            } else {
                                nextStormT -= dt
                                if (nextStormT <= 0f) stormTimer = 0f
                            }
                        } else {
                            stormTimer = -1f
                        }
                    }

                    val eCnt = activeEmbers()
                    val emSpdMul = if (spooky) 1.38f else 1.0f
                    val wind = (if (spooky) 12f else 4.5f) * d * fastSin(elapsed * 0.32f)
                    for (i in 0 until eCnt) {
                        eY[i] += eVy[i] * emSpdMul * dt
                        eX[i] += wind * dt
                        val pad = eSz[i] * 1.8f
                        if (eY[i] < -pad) {
                            eY[i] = h + pad
                            eX[i] = ((eX[i] + w * 0.39f + i * 27f) % w + w) % w
                        }
                        if (eX[i] > w + pad) eX[i] -= w + pad * 2f
                        else if (eX[i] < -pad) eX[i] += w + pad * 2f
                    }
                }
                invalidate()
                postOnAnimation(this)
            }
        }

        fun setActive(on: Boolean) {
            if (on) {
                visibility = View.VISIBLE
                if (!inited && width > 0 && height > 0) seedParticles(width, height)
                if (!running) {
                    running = true
                    lastMs = SystemClock.uptimeMillis()
                    postOnAnimation(ticker)
                }
            } else {
                running = false
                removeCallbacks(ticker)
                visibility = View.GONE
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0 && (running || visibility == View.VISIBLE)) seedParticles(w, h)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            running = false
            removeCallbacks(ticker)
        }

        // Draws one slowly billowing spectral mist ribbon via 14x2 GPU vertex mesh (0 alloc, 0 trig)
        private fun drawMistRibbon(
            c: Canvas, bmp: Bitmap, w: Float, topFade: Float,
            baseY: Float, ribbonH: Float, driftSpd: Float, waveFreq: Float,
            ampY: Float, foldX: Float, phaseOff: Float, maxAlpha: Float
        ) {
            val cols1 = mCols + 1
            val xStart = -w * 0.08f
            val xSpan = w * 1.16f
            val t = elapsed
            for (col in 0..mCols) {
                val u = col.toFloat() / mCols.toFloat()
                val baseX = xStart + u * xSpan
                val wBot = fastSin(u * waveFreq - t * driftSpd + phaseOff) * ampY +
                        fastSin(u * (waveFreq * 1.7f) + t * (driftSpd * 0.55f) + phaseOff * 1.5f) * (ampY * 0.40f)
                val wTop = fastSin(u * waveFreq - t * driftSpd + phaseOff - 0.85f) * (ampY * 0.72f)
                val fxBot = fastSin(u * (waveFreq * 1.1f) - t * (driftSpd * 0.7f) + phaseOff) * foldX
                val fxTop = fastSin(u * (waveFreq * 1.1f) - t * (driftSpd * 0.7f) + phaseOff + 0.9f) * (foldX * 0.70f)
                val localH = ribbonH * (0.80f + 0.26f * (0.5f + 0.5f * fastSin(u * 4.4f + t * 0.55f + phaseOff)))
                val y2 = baseY + wBot
                val y1 = y2 - localH * 0.50f + (wTop - wBot) * 0.35f
                val y0 = y2 - localH + (wTop - wBot) * 0.50f

                val i0 = col
                val i1 = cols1 + col
                val i2 = cols1 * 2 + col
                mVerts[i0 * 2] = baseX + fxTop
                mVerts[i0 * 2 + 1] = y0
                mVerts[i1 * 2] = baseX + (fxBot + fxTop) * 0.5f
                mVerts[i1 * 2 + 1] = y1
                mVerts[i2 * 2] = baseX + fxBot
                mVerts[i2 * 2 + 1] = y2

                val breath = 0.45f + 0.55f * (0.5f + 0.5f * fastSin(u * 5.2f - t * (driftSpd * 0.9f) + phaseOff))
                val env = mEdgeEnv[col] * topFade * breath * maxAlpha
                val a2 = (env * 235f).toInt().coerceIn(0, 220)
                val a1 = (env * 0.82f * 235f).toInt().coerceIn(0, 195)
                val a0 = (env * 0.42f * 235f).toInt().coerceIn(0, 120)
                mColors[i0] = (a0 shl 24) or 0xFFFFFF
                mColors[i1] = (a1 shl 24) or 0xFFFFFF
                mColors[i2] = (a2 shl 24) or 0xFFFFFF
            }
            mistP.alpha = 255
            c.drawBitmapMesh(bmp, mCols, mRows, mVerts, 0, mColors, 0, mistP)
        }

        override fun onDraw(c: Canvas) {
            if (!inited) return
            val w = width.toFloat()
            val h = height.toFloat()
            val d = resources.displayMetrics.density
            val spooky = hwSpooky

            if (!fg) {
                val topFade = (1f - (scrollShift / (310f * d))).coerceIn(0f, 1f)
                // 1. Optional gentle distant storm pulse in upper clouds (Haunted Night mode only)
                if (stormTimer >= 0f && topFade > 0.05f) {
                    val s = stormTimer
                    val pulse = when {
                        s < 0.08f -> s / 0.08f
                        s < 0.19f -> 1f - (s - 0.08f) / 0.11f
                        s < 0.27f -> ((s - 0.19f) / 0.08f) * 0.65f
                        s < 0.52f -> (1f - (s - 0.27f) / 0.25f) * 0.65f
                        else -> 0f
                    }
                    val fa = (pulse * topFade * 28f).toInt().coerceIn(0, 32)
                    if (fa > 0) {
                        flashP.color = (fa shl 24) or 0xD8B4FE
                        c.drawRect(0f, 0f, w, Math.min(h, 280f * d + insetTop), flashP)
                    }
                }

                // 2. Undulating haunted violet & amber mist ribbons (2 GPU mesh draws)
                if (topFade > 0.02f) {
                    val mv = HalloweenMistAtlas.mistViolet
                    val ma = HalloweenMistAtlas.mistAmber
                    val yAnchor = insetTop.toFloat() - scrollShift * 0.14f
                    val mMul = if (spooky) 1.30f else 1.0f
                    if (mv != null) {
                        drawMistRibbon(
                            c, mv, w, topFade,
                            baseY = yAnchor + 165f * d,
                            ribbonH = 140f * d,
                            driftSpd = if (spooky) 0.72f else 0.48f,
                            waveFreq = 4.2f,
                            ampY = 18f * d,
                            foldX = 18f * d,
                            phaseOff = 0.5f,
                            maxAlpha = (0.64f * mMul).coerceAtMost(0.88f)
                        )
                    }
                    if (ma != null) {
                        drawMistRibbon(
                            c, ma, w, topFade,
                            baseY = yAnchor + 195f * d,
                            ribbonH = 112f * d,
                            driftSpd = if (spooky) -0.58f else -0.36f,
                            waveFreq = 5.0f,
                            ampY = 14f * d,
                            foldX = 15f * d,
                            phaseOff = 2.8f,
                            maxAlpha = (0.34f * mMul).coerceAtMost(0.52f)
                        )
                    }

                    // 3. Eerie twinkling upper-sky stars
                    val starShift = scrollShift * 0.04f
                    for (i in 0 until starCount) {
                        val syPos = stY[i] - starShift
                        if (syPos < -4f) continue
                        val tw = 0.25f + 0.75f * (0.5f + 0.5f * fastSin(elapsed * stSpd[i] + stPhase[i]))
                        val a = (tw * topFade * 135f).toInt().coerceIn(14, 150)
                        starP.color = (a shl 24) or if (i % 3 == 0) 0xE9D5FF else 0xFEF3C7
                        c.drawCircle(stX[i], syPos, stR[i], starP)
                    }

                    // 4. 4-frame wing-flapping silhouette bats crossing the Harvest Moon & haunted sky
                    val b0 = HalloweenSpriteAtlas.bat0
                    val b1 = HalloweenSpriteAtlas.bat1
                    val b2 = HalloweenSpriteAtlas.bat2
                    val b3 = HalloweenSpriteAtlas.bat3
                    if (b0 != null && b1 != null && b2 != null && b3 != null) {
                        val batShift = scrollShift * 0.18f
                        val bCnt = activeBats()
                        for (i in 0 until bCnt) {
                            val bobPhase = elapsed * bBobSpd[i] + bPhase[i]
                            val py = bBaseY[i] + fastSin(bobPhase) * bBobAmp[i] - batShift
                            if (py < -30f || py > h + 30f) continue
                            val px = bX[i]
                            // Smooth gliding pause every few seconds, otherwise natural 4-frame wingbeat
                            val gliding = fastSin(elapsed * 0.85f + bPhase[i]) > 0.74f
                            val wWave = fastSin(bFlapPhase[i])
                            val bmp = when {
                                gliding -> b3
                                wWave > 0.36f -> b0
                                wWave < -0.36f -> b2
                                else -> b1
                            }
                            // Derivative of bob gives climb/dive velocity for natural aerodynamic banking tilt
                            val vyApprox = fastSin(bobPhase + 1.570796f) * bBobAmp[i] * bBobSpd[i]
                            val slope = (vyApprox / (Math.abs(bVx[i]) + 18f * d)).coerceIn(-0.42f, 0.42f)
                            val tiltDeg = slope * (if (bVx[i] >= 0f) 24f else -24f)
                            val pulseScale = if (gliding) 1.02f else (0.96f + 0.06f * wWave)
                            val hw = bSz[i] * 0.56f * pulseScale
                            val hh = hw * (28f / 48f)
                            spriteP.alpha = (bAlpha[i] * topFade * 255f).toInt().coerceIn(0, 240)
                            c.save()
                            c.rotate(tiltDeg, px, py)
                            dst.set(px - hw, py - hh, px + hw, py + hh)
                            c.drawBitmap(bmp, null, dst, spriteP)
                            c.restore()
                        }
                    }
                }

                // 5. Floating spectral will-o'-wisps (slow figure-8 bioluminescent drift)
                val wV = HalloweenSpriteAtlas.wispViolet
                val wC = HalloweenSpriteAtlas.wispCyan
                if (wV != null && wC != null) {
                    val wCnt = activeWisps()
                    val wShift = scrollShift * 0.10f
                    for (i in 0 until wCnt) {
                        val t = elapsed * wSpd[i] + wPhase[i]
                        val px = wX[i] + fastSin(t) * wAmpX[i]
                        val py = wY[i] + fastSin(t * 2f + 0.7f) * wAmpY[i] - wShift
                        if (py < -40f || py > h + 40f) continue
                        val breath = 0.45f + 0.55f * (0.5f + 0.5f * fastSin(elapsed * 1.8f + wPhase[i]))
                        val half = wSz[i] * (0.85f + 0.25f * breath) * 0.5f
                        spriteP.alpha = (wAlpha[i] * breath * (if (spooky) 1.22f else 1f) * 255f).toInt().coerceIn(18, 225)
                        dst.set(px - half, py - half, px + half, py + half)
                        c.drawBitmap(if (wCyan[i]) wC else wV, null, dst, spriteP)
                    }
                }
            }

            // 6. Rising jack-o'-lantern candle embers (back) or soft amber/violet bokeh (front)
            val emA = HalloweenSpriteAtlas.emberAmber ?: return
            val emG = HalloweenSpriteAtlas.emberGold ?: return
            val bkA = HalloweenSpriteAtlas.amberBokeh ?: return
            val bkV = HalloweenSpriteAtlas.violetBokeh ?: return
            val eCnt = activeEmbers()
            val boost = if (spooky) 1.18f else 1.0f
            for (i in 0 until eCnt) {
                val dx = fastSin(elapsed * eSwaySpd[i] + ePhase[i]) * eSwayAmp[i]
                val paraY = if (fg) scrollShift * 0.17f else scrollShift * 0.08f
                val s = eSz[i]
                val half = s * 0.5f
                var px = eX[i] + dx
                if (px < -s) px += w + s * 2f
                else if (px > w + s) px -= w + s * 2f
                var py = (eY[i] - paraY) % (h + s * 2f)
                if (py < -s) py += h + s * 2f
                val flicker = if (fg) 1f else (0.58f + 0.42f * fastSin(elapsed * 5.2f + ePhase[i]))
                spriteP.alpha = (eAlpha[i] * boost * flicker * 255f).toInt().coerceIn(10, if (fg) 76 else 242)
                dst.set(px - half, py - half, px + half, py + half)
                val bmp = if (fg) {
                    if (eKind[i] == 0) bkA else bkV
                } else {
                    if (eKind[i] == 0) emA else emG
                }
                c.drawBitmap(bmp, null, dst, spriteP)
            }
        }
    }

    // Minimalist carved jack-o'-lantern vector icon (EVEN_ODD cutouts, precomputed in onSizeChanged, 0 alloc onDraw, API 26+)
    private fun pumpkinIcon(tint: Int = 0xFFFB923C.toInt()): View = object : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.FILL
        }
        private val path = Path().apply { fillType = Path.FillType.EVEN_ODD }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            path.reset()
            val wf = w.toFloat()
            val hf = h.toFloat()
            val cx = wf * 0.5f
            val cy = hf * 0.58f
            val rx = wf * 0.44f
            val ry = hf * 0.36f
            // Smooth pumpkin body
            path.addOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), Path.Direction.CW)
            // Tiny curved stem
            path.moveTo(cx - wf * 0.06f, cy - ry + hf * 0.03f)
            path.quadTo(cx - wf * 0.04f, hf * 0.08f, cx + wf * 0.10f, hf * 0.09f)
            path.lineTo(cx + wf * 0.13f, hf * 0.16f)
            path.quadTo(cx + wf * 0.05f, hf * 0.17f, cx + wf * 0.06f, cy - ry + hf * 0.03f)
            path.close()
            // Carved triangular eyes (cut out via EVEN_ODD)
            val ey = cy - ry * 0.18f
            val es = rx * 0.26f
            for (side in intArrayOf(-1, 1)) {
                val ex = cx + side * rx * 0.36f
                path.moveTo(ex, ey - es * 0.85f)
                path.lineTo(ex + es * 0.75f, ey + es * 0.55f)
                path.lineTo(ex - es * 0.75f, ey + es * 0.55f)
                path.close()
            }
            // Carved grin (cut out via EVEN_ODD)
            val my = cy + ry * 0.32f
            path.moveTo(cx - rx * 0.50f, my - ry * 0.06f)
            path.lineTo(cx - rx * 0.22f, my + ry * 0.14f)
            path.lineTo(cx, my - ry * 0.02f)
            path.lineTo(cx + rx * 0.22f, my + ry * 0.14f)
            path.lineTo(cx + rx * 0.50f, my - ry * 0.06f)
            path.lineTo(cx + rx * 0.30f, my + ry * 0.34f)
            path.lineTo(cx, my + ry * 0.22f)
            path.lineTo(cx - rx * 0.30f, my + ry * 0.34f)
            path.close()
        }

        override fun onDraw(c: Canvas) = c.drawPath(path, p)
    }

    // ---------- Valentine's Day theme engine ("Velvet Rose & Rose-Gold Midnight": Silk Light Mesh, 3D Velvet Rose Petals, Glass Hearts & Filigree — 0 alloc onDraw, API 26+) ----------

    // Pre-rounded top-right rose-gold corner filigree, tiny crystal heart & velvet crimson glow (DST_IN -> 0 clipPath)
    private object ValentineFiligreeAtlas {
        private var cachedD = -1f
        private val byRad = HashMap<Int, Bitmap>()

        fun corner(d: Float, radiusPx: Float): Bitmap {
            if (cachedD != d) {
                cachedD = d
                byRad.clear()
            }
            val key = Math.round(radiusPx).coerceAtLeast(0)
            byRad[key]?.let { if (!it.isRecycled) return it }

            val w = (106f * d).toInt().coerceIn(96, 368)
            val h = (50f * d).toInt().coerceIn(48, 180)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val wf = w.toFloat()
            val hf = h.toFloat()

            // 1. Velvet garnet-rose corner bloom hugging the top-right curve
            c.save()
            c.scale(1.45f, 0.80f, wf * 0.94f, hf * 0.08f)
            p.shader = RadialGradient(
                wf * 0.94f, hf * 0.08f, wf * 0.62f,
                intArrayOf(0x2EF43F5E, 0x16BE123C, 0x06881337, 0x00000000),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.94f, hf * 0.08f, wf * 0.62f, p)
            c.restore()

            // 2. Soft polished rose-gold sheen along upper edge
            c.save()
            c.scale(1.30f, 0.70f, wf * 0.66f, hf * 0.02f)
            p.shader = RadialGradient(
                wf * 0.66f, hf * 0.02f, wf * 0.38f,
                intArrayOf(0x1CFDA4AF, 0x08F472B6, 0x00000000),
                floatArrayOf(0f, 0.54f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.66f, hf * 0.02f, wf * 0.38f, p)
            c.restore()

            // 3. Delicate fine-line rose-gold botanical corner scrolls
            val ax = wf - 2.2f * d
            val ay = 2.2f * d
            val filP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = Math.max(0.75f, 0.72f * d)
                shader = RadialGradient(
                    ax, ay, Math.min(wf * 0.56f, hf * 1.08f),
                    intArrayOf(0x78FFF1F2, 0x48FDA4AF, 0x1AF43F5E, 0x00F43F5E),
                    floatArrayOf(0f, 0.44f, 0.80f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            val scrollP = Path().apply {
                // Upper sweeping curve
                moveTo(wf - 6f * d, 3.5f * d)
                cubicTo(wf - 20f * d, 4f * d, wf - 34f * d, 9f * d, wf - 46f * d, 5.5f * d)
                // Inner delicate flourish
                moveTo(wf - 4.5f * d, 6.5f * d)
                cubicTo(wf - 10f * d, 18f * d, wf - 18f * d, 25f * d, wf - 29f * d, 23f * d)
                // Side trailing curl
                moveTo(wf - 3.5f * d, 7.5f * d)
                cubicTo(wf - 4f * d, 20f * d, wf - 9f * d, 30f * d, wf - 6f * d, 39f * d)
            }
            c.drawPath(scrollP, filP)

            // 4. Tiny jeweler-grade luminous rose-gold crystal heart nestled in the corner
            val hx = wf - 14.5f * d
            val hy = 13.0f * d
            val hs = 4.6f * d
            val hPath = Path().apply {
                moveTo(hx, hy + hs * 0.72f)
                cubicTo(hx - hs * 1.15f, hy + hs * 0.05f, hx - hs * 0.92f, hy - hs * 0.92f, hx, hy - hs * 0.28f)
                cubicTo(hx + hs * 0.92f, hy - hs * 0.92f, hx + hs * 1.15f, hy + hs * 0.05f, hx, hy + hs * 0.72f)
                close()
            }
            p.shader = RadialGradient(
                hx, hy, hs * 1.4f,
                intArrayOf(0x4CFDA4AF, 0x1CF43F5E, 0x00F43F5E),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawPath(hPath, p)
            filP.shader = null
            filP.strokeWidth = Math.max(0.8f, 0.80f * d)
            filP.color = 0xAAFFE4E6.toInt()
            c.drawPath(hPath, filP)

            // 5. Fine rose-gold shimmer dust & pinpoint pearls
            p.shader = null
            val rnd = java.util.Random(20270214L)
            for (i in 0 until 14) {
                val u = rnd.nextFloat() * rnd.nextFloat()
                val v = rnd.nextFloat() * rnd.nextFloat()
                val px = wf - u * wf * 0.84f
                val py = v * hf * 0.82f
                val al = ((1f - (u + v) * 0.55f) * 145f).toInt().coerceIn(20, 150)
                p.color = (al shl 24) or if (i % 3 == 0) 0xFFF1F2 else 0xFDA4AF
                c.drawCircle(px, py, (0.45f + rnd.nextFloat() * 0.70f) * d, p)
            }

            if (key > 0) {
                val r = Math.min(key.toFloat(), Math.min(wf * 0.9f, hf * 0.9f))
                val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val mc = Canvas(mask)
                val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
                mc.drawRoundRect(RectF(-r * 2f, 0f, wf, hf + r * 2f), r, r, mp)
                val xfer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                }
                c.drawBitmap(mask, 0f, 0f, xfer)
                mask.recycle()
            }
            byRad[key] = b
            return b
        }
    }

    // Pre-baked velvety crimson & rose-gold ambient silk curtains deformed via Canvas.drawBitmapMesh() (2 GPU calls, 0 alloc)
    private object ValentineSilkAtlas {
        var silkRose: Bitmap? = null
        var silkGold: Bitmap? = null

        private fun bakeSilk(topRgb: Int, midRgb: Int, botRgb: Int, seed: Long): Bitmap {
            val w = 160
            val h = 92
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val wf = w.toFloat()
            val hf = h.toFloat()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)

            p.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(
                    topRgb,
                    (0x1A shl 24) or topRgb,
                    (0x46 shl 24) or midRgb,
                    (0x64 shl 24) or botRgb,
                    (0x28 shl 24) or botRgb,
                    botRgb
                ),
                floatArrayOf(0f, 0.18f, 0.50f, 0.78f, 0.93f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, wf, hf, p)

            val rnd = java.util.Random(seed)
            for (i in 0 until 22) {
                val cx = (0.06f + rnd.nextFloat() * 0.88f) * wf
                val cy = (0.28f + rnd.nextFloat() * 0.48f) * hf
                val rx = 18f + rnd.nextFloat() * 34f
                val ry = 12f + rnd.nextFloat() * 20f
                val col = if (i % 3 == 0) midRgb else botRgb
                val al = 0x16 + rnd.nextInt(0x24)
                c.save()
                c.scale(1f, ry / rx, cx, cy)
                p.shader = RadialGradient(
                    cx, cy, rx,
                    intArrayOf((al shl 24) or col, ((al / 3) shl 24) or topRgb, col),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, rx, p)
                c.restore()
            }

            val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val mc = Canvas(mask)
            val mp = Paint(Paint.ANTI_ALIAS_FLAG)
            mp.shader = LinearGradient(
                0f, 0f, wf, 0f,
                intArrayOf(0x00FFFFFF, 0xCCFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xCCFFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.14f, 0.5f, 0.86f, 1f),
                Shader.TileMode.CLAMP
            )
            mc.drawRect(0f, 0f, wf, hf, mp)
            val xfer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            c.drawBitmap(mask, 0f, 0f, xfer)
            mask.recycle()
            return b
        }

        fun ensure() {
            if (silkRose != null) return
            silkRose = bakeSilk(0x500724, 0x9F1239, 0xF43F5E, 20270214L)
            silkGold = bakeSilk(0x831843, 0xEC4899, 0xFDA4AF, 14022027L)
        }
    }

    // Pre-baked sculpted velvet rose petals (3 hues) + translucent rose-gold glass heart + candlelight bokeh (<28 KB RAM, 0 alloc onDraw)
    private object ValentineSpriteAtlas {
        var petalRuby: Bitmap? = null
        var petalRose: Bitmap? = null
        var petalBlush: Bitmap? = null
        var glassHeart: Bitmap? = null
        var roseSpark: Bitmap? = null
        var roseBokeh: Bitmap? = null
        var goldBokeh: Bitmap? = null

        private fun bakePetal(hiCol: Int, midCol: Int, deepCol: Int, rimCol: Int): Bitmap {
            val w = 32
            val h = 24
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val path = Path().apply {
                // Organic curved rose-petal silhouette (tapered base -> softly cleft velvet outer rim)
                moveTo(3.5f, 13.5f)
                cubicTo(7.5f, 3.0f, 19.5f, 1.5f, 27.5f, 7.0f)
                quadTo(30.0f, 10.5f, 27.2f, 13.2f)
                quadTo(29.8f, 16.4f, 25.5f, 19.8f)
                cubicTo(18.0f, 23.0f, 8.2f, 20.5f, 3.5f, 13.5f)
                close()
            }
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                21f, 8.5f, 22f,
                intArrayOf(hiCol, midCol, deepCol),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawPath(path, p)

            // Soft satin specular ridge along the upper petal curl
            p.shader = null
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.25f
            p.strokeCap = Paint.Cap.ROUND
            p.color = rimCol
            val ridge = Path().apply {
                moveTo(8.5f, 9.8f)
                quadTo(17.5f, 4.6f, 25.6f, 8.2f)
            }
            c.drawPath(ridge, p)
            return b
        }

        private fun bakeBokeh(coreCol: Int, midCol: Int, edgeCol: Int): Bitmap {
            val s = 24
            val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val cx = s * 0.5f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                cx, cx, cx,
                intArrayOf(coreCol, midCol, edgeCol, edgeCol and 0x00FFFFFF),
                floatArrayOf(0f, 0.42f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cx, cx, p)
            return b
        }

        fun ensure() {
            if (petalRuby != null) return
            petalRuby = bakePetal(0xF5FB7185.toInt(), 0xEEBE123C.toInt(), 0xE65C0A24.toInt(), 0x62FFE4E6)
            petalRose = bakePetal(0xF5FDA4AF.toInt(), 0xEEE11D48.toInt(), 0xE67A0D2E.toInt(), 0x70FFF1F2)
            petalBlush = bakePetal(0xF5FFF1F2.toInt(), 0xE8F9A8D4.toInt(), 0xDC9D174D.toInt(), 0x80FFFFFF.toInt())

            // Translucent rose-gold glass heart sprite (28px)
            run {
                val s = 28
                val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                val cx = s * 0.5f
                val cy = s * 0.52f
                val r = 8.4f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                // Soft rosy ambient aura
                p.shader = RadialGradient(
                    cx, cy, s * 0.5f,
                    intArrayOf(0x52FDA4AF, 0x22F43F5E, 0x00F43F5E),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, s * 0.5f, p)

                val hPath = Path().apply {
                    moveTo(cx, cy + r * 0.76f)
                    cubicTo(cx - r * 1.18f, cy + r * 0.04f, cx - r * 0.94f, cy - r * 0.96f, cx, cy - r * 0.28f)
                    cubicTo(cx + r * 0.94f, cy - r * 0.96f, cx + r * 1.18f, cy + r * 0.04f, cx, cy + r * 0.76f)
                    close()
                }
                p.shader = LinearGradient(
                    cx - r, cy - r, cx + r, cy + r,
                    intArrayOf(0x96FFF1F2.toInt(), 0x66FDA4AF, 0x52F43F5E),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawPath(hPath, p)
                p.shader = null
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.25f
                p.color = 0xD8FFE4E6.toInt()
                c.drawPath(hPath, p)
                glassHeart = b
            }

            // Soft rose-gold 4-point starlight sparkle (24px)
            run {
                val s = 24
                val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                val cx = s * 0.5f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = RadialGradient(
                    cx, cx, cx * 0.78f,
                    intArrayOf(0x88FFE4E6.toInt(), 0x2AFDA4AF, 0x00FDA4AF),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cx, cx * 0.78f, p)
                p.shader = null
                p.color = 0xFFFFF5F6.toInt()
                val r = cx * 0.88f
                val path = Path().apply {
                    moveTo(cx, cx - r)
                    quadTo(cx, cx, cx + r, cx)
                    quadTo(cx, cx, cx, cx + r)
                    quadTo(cx, cx, cx - r, cx)
                    quadTo(cx, cx, cx, cx - r)
                    close()
                }
                c.drawPath(path, p)
                roseSpark = b
            }

            roseBokeh = bakeBokeh(0x86FDA4AF.toInt(), 0x4CF43F5E, 0x169F1239)
            goldBokeh = bakeBokeh(0x82FFE4E6.toInt(), 0x48F5C2C7, 0x16BE123C)
        }
    }

    // Draws pre-rounded rose-gold filigree corners, metallic rose-gold bezel and top specular sheen with ZERO clipPath (0 alloc)
    private inner class ValentineOverlayDrawable(
        private val radius: Float,
        private val topOnly: Boolean = false,
        private val filAlpha: Float = 0.85f,
        private val drawRim: Boolean = true
    ) : Drawable() {
        private val rimPath = Path()
        private val rimRect = RectF()
        private val dst1 = RectF()
        private val dst2 = RectF()
        private val bmpP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val sheenP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val a1 = (filAlpha * 255f).toInt().coerceIn(0, 255)
        private val a2 = (filAlpha * (if (topOnly) 0.50f else 0.54f) * 255f).toInt().coerceIn(0, 255)
        private var cachedFil: Bitmap? = null
        private var sheenX1 = 0f
        private var sheenX2 = 0f
        private var sheenY = 0f
        private var lastW = -1
        private var lastH = -1

        private fun rebuild(w: Float, h: Float) {
            val d = resources.displayMetrics.density
            if (filAlpha > 0.01f) {
                val fil = ValentineFiligreeAtlas.corner(d, radius)
                cachedFil = fil
                val fw = Math.min(fil.width.toFloat(), w * 0.72f)
                val fh = Math.min(fil.height.toFloat(), h * 0.95f)
                dst1.set(w - fw, 0f, w, fh)
                dst2.set(-fw, 0f, 0f, fh)
            }
            if (drawRim) {
                rimP.strokeWidth = 0.95f * d
                rimP.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0x48FDA4AF, 0x1A9F1239, 0x2AF9C6D0),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                val ins = rimP.strokeWidth * 0.5f
                rimRect.set(ins, ins, w - ins, h - ins)
                if (topOnly) {
                    rimPath.reset()
                    rimPath.addRoundRect(rimRect, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
                }
                val pad = Math.min(radius + 4f * d, w * 0.25f)
                sheenX1 = pad
                sheenX2 = w - pad
                sheenY = 1.0f * d
                sheenP.strokeWidth = 0.85f * d
                sheenP.shader = LinearGradient(
                    sheenX1, 0f, sheenX2, 0f,
                    intArrayOf(0x00FFFFFF, 0x38FDA4AF, 0x54FFF1F2, 0x2AF9A8D4, 0x00FFFFFF),
                    floatArrayOf(0f, 0.28f, 0.52f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            if (bounds.width() != lastW || bounds.height() != lastH) {
                lastW = bounds.width()
                lastH = bounds.height()
                rebuild(w, h)
            }
            c.save()
            c.translate(bounds.left.toFloat(), bounds.top.toFloat())
            if (filAlpha > 0.01f) {
                val fil = cachedFil ?: ValentineFiligreeAtlas.corner(resources.displayMetrics.density, radius).also { cachedFil = it }
                bmpP.alpha = a1
                c.drawBitmap(fil, null, dst1, bmpP)
                if (topOnly) {
                    c.save()
                    c.scale(-1f, 1f, w * 0.5f, 0f)
                    bmpP.alpha = a2
                    c.drawBitmap(fil, null, dst1, bmpP)
                    c.restore()
                } else {
                    c.save()
                    c.translate(0f, h)
                    c.scale(-1f, -1f)
                    bmpP.alpha = a2
                    c.drawBitmap(fil, null, dst2, bmpP)
                    c.restore()
                }
            }
            if (drawRim) {
                if (topOnly) c.drawPath(rimPath, rimP)
                else c.drawRoundRect(rimRect, radius, radius, rimP)
                if (sheenX2 > sheenX1 + 8f) c.drawLine(sheenX1, sheenY, sheenX2, sheenY, sheenP)
            }
            c.restore()
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    // Polished rose-gold hairline crest with soft crimson bloom crowning the bottom nav bar (precomputed, 0 alloc onDraw)
    private inner class NavValentineTrimView : View(this@MainActivity) {
        private val glowP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val starP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFE4E6.toInt() }
        private val starPaths = Path()
        private var lineY = 0f

        init {
            isClickable = false
            isFocusable = false
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val d = resources.displayMetrics.density
            val wf = w.toFloat()
            val hf = h.toFloat()
            lineY = hf - 1.2f * d
            glowP.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0x00F43F5E, 0x1CF43F5E, 0x34FDA4AF),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
            lineP.strokeWidth = 1.05f * d
            lineP.shader = LinearGradient(
                0f, 0f, wf, 0f,
                intArrayOf(0x1CF43F5E, 0x64FDA4AF, 0x98FFF1F2.toInt(), 0x64FDA4AF, 0x1CF43F5E),
                floatArrayOf(0f, 0.25f, 0.50f, 0.75f, 1f),
                Shader.TileMode.CLAMP
            )
            starPaths.reset()
            val xs = floatArrayOf(wf * 0.16f, wf * 0.84f)
            val r = 2.5f * d
            for (sx in xs) {
                val sy = lineY
                starPaths.moveTo(sx, sy - r)
                starPaths.quadTo(sx, sy, sx + r, sy)
                starPaths.quadTo(sx, sy, sx, sy + r)
                starPaths.quadTo(sx, sy, sx - r, sy)
                starPaths.quadTo(sx, sy, sx, sy - r)
                starPaths.close()
            }
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            c.drawRect(0f, 0f, w, h, glowP)
            c.drawLine(0f, lineY, w, lineY, lineP)
            c.drawPath(starPaths, starP)
        }
    }

    // Pre-baked TPDF-dithered velvet garnet & rose-gold midnight sky (1 GPU blit, 0 OLED banding)
    private inner class ValentineSkyDrawable : Drawable() {
        private val bgP = Paint().apply { color = BG }
        private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dst = RectF()
        private var cachedSky: Bitmap? = null
        private var skyH = 0f
        private var lastW = -1
        private var lastH = -1
        private var lastTop = -1

        private fun bakeSky(vw: Int, sh: Float) {
            val bw = Math.min(vw, 440).coerceAtLeast(160)
            val bh = ((sh / vw.coerceAtLeast(1)) * bw).toInt().coerceIn(100, 380)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val wf = bw.toFloat()
            val hf = bh.toFloat()

            // 1. Deep velvet garnet-obsidian zenith -> wine onyx -> pure OLED BG
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0xFF1F0B15.toInt(), 0xFF150910.toInt(), 0xFF0B070A.toInt(), BG),
                floatArrayOf(0f, 0.36f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, wf, hf, p)

            // 2. Warm polished rose-gold candlelight wash in upper-right sky
            c.save()
            c.scale(1.40f, 0.78f, wf * 0.82f, hf * 0.16f)
            p.shader = RadialGradient(
                wf * 0.82f, hf * 0.16f, wf * 0.68f,
                intArrayOf(0x2CFDA4AF, 0x16BE123C, 0x004C0519),
                floatArrayOf(0f, 0.46f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.82f, hf * 0.16f, wf * 0.68f, p)
            c.restore()

            // 3. Crushed-velvet crimson romantic glow in upper-left sky
            c.save()
            c.rotate(-10f, wf * 0.28f, hf * 0.24f)
            c.scale(1.80f, 0.48f, wf * 0.28f, hf * 0.24f)
            p.shader = RadialGradient(
                wf * 0.28f, hf * 0.24f, wf * 0.48f,
                intArrayOf(0x22E11D48, 0x10881337, 0x003B0516),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.28f, hf * 0.24f, wf * 0.48f, p)
            c.restore()

            // 4. Fine 1-LSB TPDF dither for band-free OLED dark crimsons
            val px = IntArray(bw * bh)
            bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
            var seed = 0x1402F00D
            for (i in px.indices) {
                seed = seed * 1664525 + 1013904223
                val t1 = ((seed ushr 16) and 0xFF)
                seed = seed * 1664525 + 1013904223
                val t2 = ((seed ushr 16) and 0xFF)
                val dth = (t1 - t2) shr 8
                if (dth != 0) {
                    val col = px[i]
                    val r = ((col ushr 16) and 0xFF) + dth
                    val g = ((col ushr 8) and 0xFF) + dth
                    val b = (col and 0xFF) + dth
                    px[i] = (0xFF shl 24) or
                            (r.coerceIn(0, 255) shl 16) or
                            (g.coerceIn(0, 255) shl 8) or
                            b.coerceIn(0, 255)
                }
            }
            bmp.setPixels(px, 0, bw, 0, 0, bw, bh)
            cachedSky?.recycle()
            cachedSky = bmp
        }

        override fun draw(c: Canvas) {
            val w = bounds.width()
            val h = bounds.height()
            if (w <= 0 || h <= 0) return
            if (w != lastW || h != lastH || insetTop != lastTop) {
                lastW = w
                lastH = h
                lastTop = insetTop
                skyH = Math.min(h.toFloat(), 320f * resources.displayMetrics.density + insetTop)
                bakeSky(w, skyH)
                dst.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.top + skyH)
            }
            c.drawRect(bounds, bgP)
            cachedSky?.let { if (!it.isRecycled) c.drawBitmap(it, null, dst, bmpP) }
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    // Ultra-lightweight Valentine's Day renderer: silky rose-gold light ribbons + 3D tumbling velvet rose petals + rising glass hearts + bokeh (0 alloc, 0 trig in hot loop)
    private inner class ValentineFxView(private val fg: Boolean) : View(this@MainActivity) {
        private val maxPetals = if (fg) 0 else 44
        private val normalPetals = if (fg) 0 else 18
        private val maxHearts = if (fg) 0 else 15
        private val normalHearts = if (fg) 0 else 6
        private val maxFg = if (fg) 12 else 0
        private val normalFg = if (fg) 6 else 0
        private val starCount = if (fg) 0 else 16

        // Pre-allocated 14x2 vertex mesh buffers for silky romantic light veils (0 alloc)
        private val sCols = 14
        private val sRows = 2
        private val sVerts = FloatArray((sCols + 1) * (sRows + 1) * 2)
        private val sColors = IntArray((sCols + 1) * (sRows + 1))
        private val sEdgeEnv = FloatArray(sCols + 1) { c ->
            val u = c.toFloat() / sCols.toFloat()
            Math.pow(Math.sin(u * Math.PI), 0.72).toFloat()
        }

        // Falling 3D-tumbling velvet rose petals
        private val pX = FloatArray(maxPetals)
        private val pY = FloatArray(maxPetals)
        private val pVy = FloatArray(maxPetals)
        private val pSwayAmp = FloatArray(maxPetals)
        private val pSwaySpd = FloatArray(maxPetals)
        private val pPhase = FloatArray(maxPetals)
        private val pRot = FloatArray(maxPetals)
        private val pRotSpd = FloatArray(maxPetals)
        private val pFlip = FloatArray(maxPetals)
        private val pFlipSpd = FloatArray(maxPetals)
        private val pSz = FloatArray(maxPetals)
        private val pKind = IntArray(maxPetals) // 0 = ruby, 1 = rose, 2 = blush
        private val pAlpha = FloatArray(maxPetals)

        // Gently rising translucent rose-gold glass hearts
        private val hX = FloatArray(maxHearts)
        private val hY = FloatArray(maxHearts)
        private val hVy = FloatArray(maxHearts)
        private val hSwayAmp = FloatArray(maxHearts)
        private val hSwaySpd = FloatArray(maxHearts)
        private val hPhase = FloatArray(maxHearts)
        private val hSz = FloatArray(maxHearts)
        private val hAlpha = FloatArray(maxHearts)

        // Foreground dreamy candlelight bokeh
        private val fX = FloatArray(maxFg)
        private val fY = FloatArray(maxFg)
        private val fVy = FloatArray(maxFg)
        private val fSwayAmp = FloatArray(maxFg)
        private val fSwaySpd = FloatArray(maxFg)
        private val fPhase = FloatArray(maxFg)
        private val fSz = FloatArray(maxFg)
        private val fKind = IntArray(maxFg)
        private val fAlpha = FloatArray(maxFg)

        // Upper-sky rose-gold shimmer stars
        private val stX = FloatArray(starCount)
        private val stY = FloatArray(starCount)
        private val stSz = FloatArray(starCount)
        private val stPhase = FloatArray(starCount)
        private val stSpd = FloatArray(starCount)

        private val spriteP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val silkP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val starP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dst = RectF()
        private var inited = false
        private var running = false
        private var lastMs = 0L
        private var elapsed = 0f
        private var rngState = if (fg) 0x1402B0CE else 0x20270214
        var scrollShift = 0f

        init {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }

        private fun nextRand(): Float {
            rngState = rngState * 1664525 + 1013904223
            return ((rngState ushr 8) and 0xFFFFFF) / 16777216f
        }

        private fun activePetals(): Int = if (valPetals) maxPetals else normalPetals
        private fun activeHearts(): Int = if (valPetals) maxHearts else normalHearts
        private fun activeFg(): Int = if (valPetals) maxFg else normalFg

        private fun seedParticles(w: Int, h: Int) {
            val d = resources.displayMetrics.density
            ValentineSpriteAtlas.ensure()
            if (!fg) ValentineSilkAtlas.ensure()

            for (i in 0 until maxPetals) {
                pX[i] = nextRand() * w
                pY[i] = nextRand() * h
                pVy[i] = (15f + nextRand() * 16f) * d
                pSwayAmp[i] = (11f + nextRand() * 16f) * d
                pSwaySpd[i] = 0.55f + nextRand() * 0.55f
                pPhase[i] = nextRand() * 6.283f
                pRot[i] = nextRand() * 360f
                pRotSpd[i] = (if (nextRand() > 0.5f) 1f else -1f) * (18f + nextRand() * 34f)
                pFlip[i] = nextRand() * 6.283f
                pFlipSpd[i] = 1.25f + nextRand() * 1.90f
                pSz[i] = (8.5f + nextRand() * 6.5f) * d
                pKind[i] = i % 3
                pAlpha[i] = 0.44f + nextRand() * 0.38f
            }
            for (i in 0 until maxHearts) {
                hX[i] = w * (0.08f + nextRand() * 0.84f)
                hY[i] = nextRand() * h
                hVy[i] = -(11f + nextRand() * 13f) * d
                hSwayAmp[i] = (7f + nextRand() * 11f) * d
                hSwaySpd[i] = 0.55f + nextRand() * 0.55f
                hPhase[i] = nextRand() * 6.283f
                hSz[i] = (8.5f + nextRand() * 6.0f) * d
                hAlpha[i] = 0.28f + nextRand() * 0.34f
            }
            for (i in 0 until maxFg) {
                fX[i] = nextRand() * w
                fY[i] = nextRand() * h
                fVy[i] = (if (i % 3 == 0) -8f else 10f + nextRand() * 9f) * d
                fSwayAmp[i] = (9f + nextRand() * 12f) * d
                fSwaySpd[i] = 0.45f + nextRand() * 0.45f
                fPhase[i] = nextRand() * 6.283f
                fKind[i] = if (i % 4 == 0) 2 else i % 2
                fSz[i] = if (fKind[i] == 2) (6.5f + nextRand() * 4.0f) * d else (11f + nextRand() * 7f) * d
                fAlpha[i] = if (fKind[i] == 2) 0.14f + nextRand() * 0.14f else 0.09f + nextRand() * 0.10f
            }
            for (i in 0 until starCount) {
                stX[i] = nextRand() * w
                stY[i] = insetTop.toFloat() + nextRand() * Math.min(h * 0.32f, 240f * d)
                stSz[i] = if (i % 4 == 0) (5.0f + nextRand() * 3.0f) * d else (0.65f + nextRand() * 0.70f) * d
                stPhase[i] = nextRand() * 6.283f
                stSpd[i] = 0.70f + nextRand() * 1.15f
            }
            inited = true
        }

        private val ticker = object : Runnable {
            override fun run() {
                if (!running) return
                val now = SystemClock.uptimeMillis()
                val diff = now - lastMs
                if (diff < 12L) {
                    postOnAnimation(this)
                    return
                }
                val dt = (diff / 1000f).coerceIn(0.001f, 0.05f)
                lastMs = now
                elapsed += dt
                if (elapsed > 3600f) elapsed -= 3600f
                val w = width.toFloat()
                val h = height.toFloat()
                if (inited && w > 0f && h > 0f) {
                    val d = resources.displayMetrics.density
                    val lush = valPetals
                    val breeze = (if (lush) 13f else 6.5f) * d * (0.45f + 0.55f * fastSin(elapsed * 0.28f))
                    if (!fg) {
                        val pCnt = activePetals()
                        val spdMul = if (lush) 1.32f else 1.0f
                        for (i in 0 until pCnt) {
                            pY[i] += pVy[i] * spdMul * dt
                            pX[i] += breeze * dt
                            pRot[i] = (pRot[i] + pRotSpd[i] * dt) % 360f
                            pFlip[i] = (pFlip[i] + pFlipSpd[i] * dt) % 6.283185f
                            val pad = pSz[i] * 1.6f
                            if (pY[i] > h + pad) {
                                pY[i] = -pad
                                pX[i] = ((pX[i] + w * 0.37f + i * 31f) % w + w) % w
                            }
                            if (pX[i] > w + pad) pX[i] -= w + pad * 2f
                            else if (pX[i] < -pad) pX[i] += w + pad * 2f
                        }
                        val hCnt = activeHearts()
                        for (i in 0 until hCnt) {
                            hY[i] += hVy[i] * (if (lush) 1.20f else 1.0f) * dt
                            val pad = hSz[i] * 1.6f
                            if (hY[i] < -pad) {
                                hY[i] = h + pad
                                hX[i] = ((hX[i] + w * 0.43f + i * 29f) % w + w) % w
                            }
                        }
                    } else {
                        val fCnt = activeFg()
                        for (i in 0 until fCnt) {
                            fY[i] += fVy[i] * dt
                            val pad = fSz[i] * 1.6f
                            if (fVy[i] > 0f && fY[i] > h + pad) {
                                fY[i] = -pad
                                fX[i] = ((fX[i] + w * 0.41f + i * 23f) % w + w) % w
                            } else if (fVy[i] < 0f && fY[i] < -pad) {
                                fY[i] = h + pad
                                fX[i] = ((fX[i] + w * 0.39f + i * 19f) % w + w) % w
                            }
                        }
                    }
                }
                invalidate()
                postOnAnimation(this)
            }
        }

        fun setActive(on: Boolean) {
            if (on) {
                visibility = View.VISIBLE
                if (!inited && width > 0 && height > 0) seedParticles(width, height)
                if (!running) {
                    running = true
                    lastMs = SystemClock.uptimeMillis()
                    postOnAnimation(ticker)
                }
            } else {
                running = false
                removeCallbacks(ticker)
                visibility = View.GONE
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0 && (running || visibility == View.VISIBLE)) seedParticles(w, h)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            running = false
            removeCallbacks(ticker)
        }

        // Draws one slowly breathing velvet-rose / rose-gold silk light veil via 14x2 GPU vertex mesh (0 alloc, 0 trig)
        private fun drawSilkRibbon(
            c: Canvas, bmp: Bitmap, w: Float, topFade: Float,
            baseY: Float, ribbonH: Float, driftSpd: Float, waveFreq: Float,
            ampY: Float, foldX: Float, phaseOff: Float, maxAlpha: Float
        ) {
            val cols1 = sCols + 1
            val xStart = -w * 0.08f
            val xSpan = w * 1.16f
            val t = elapsed
            for (col in 0..sCols) {
                val u = col.toFloat() / sCols.toFloat()
                val baseX = xStart + u * xSpan
                val wBot = fastSin(u * waveFreq - t * driftSpd + phaseOff) * ampY +
                        fastSin(u * (waveFreq * 1.65f) + t * (driftSpd * 0.55f) + phaseOff * 1.4f) * (ampY * 0.38f)
                val wTop = fastSin(u * waveFreq - t * driftSpd + phaseOff - 0.80f) * (ampY * 0.68f)
                val fxBot = fastSin(u * (waveFreq * 1.1f) - t * (driftSpd * 0.65f) + phaseOff) * foldX
                val fxTop = fastSin(u * (waveFreq * 1.1f) - t * (driftSpd * 0.65f) + phaseOff + 0.85f) * (foldX * 0.68f)
                val localH = ribbonH * (0.82f + 0.24f * (0.5f + 0.5f * fastSin(u * 4.2f + t * 0.50f + phaseOff)))
                val y2 = baseY + wBot
                val y1 = y2 - localH * 0.50f + (wTop - wBot) * 0.36f
                val y0 = y2 - localH + (wTop - wBot) * 0.50f

                val i0 = col
                val i1 = cols1 + col
                val i2 = cols1 * 2 + col
                sVerts[i0 * 2] = baseX + fxTop
                sVerts[i0 * 2 + 1] = y0
                sVerts[i1 * 2] = baseX + (fxBot + fxTop) * 0.5f
                sVerts[i1 * 2 + 1] = y1
                sVerts[i2 * 2] = baseX + fxBot
                sVerts[i2 * 2 + 1] = y2

                val breath = 0.44f + 0.56f * (0.5f + 0.5f * fastSin(u * 5.0f - t * (driftSpd * 0.85f) + phaseOff))
                val env = sEdgeEnv[col] * topFade * breath * maxAlpha
                val a2 = (env * 232f).toInt().coerceIn(0, 215)
                val a1 = (env * 0.82f * 232f).toInt().coerceIn(0, 190)
                val a0 = (env * 0.40f * 232f).toInt().coerceIn(0, 115)
                sColors[i0] = (a0 shl 24) or 0xFFFFFF
                sColors[i1] = (a1 shl 24) or 0xFFFFFF
                sColors[i2] = (a2 shl 24) or 0xFFFFFF
            }
            silkP.alpha = 255
            c.drawBitmapMesh(bmp, sCols, sRows, sVerts, 0, sColors, 0, silkP)
        }

        override fun onDraw(c: Canvas) {
            if (!inited) return
            val w = width.toFloat()
            val h = height.toFloat()
            val d = resources.displayMetrics.density
            val spSpark = ValentineSpriteAtlas.roseSpark ?: return

            if (!fg) {
                val topFade = (1f - (scrollShift / (310f * d))).coerceIn(0f, 1f)
                if (topFade > 0.02f) {
                    // 1. Silky romantic velvet-rose & rose-gold light ribbons
                    val sr = ValentineSilkAtlas.silkRose
                    val sg = ValentineSilkAtlas.silkGold
                    val yAnchor = insetTop.toFloat() - scrollShift * 0.14f
                    if (sr != null) {
                        drawSilkRibbon(
                            c, sr, w, topFade,
                            baseY = yAnchor + 156f * d,
                            ribbonH = 136f * d,
                            driftSpd = 0.44f,
                            waveFreq = 4.0f,
                            ampY = 17f * d,
                            foldX = 16f * d,
                            phaseOff = 0.4f,
                            maxAlpha = 0.58f
                        )
                    }
                    if (sg != null) {
                        drawSilkRibbon(
                            c, sg, w, topFade,
                            baseY = yAnchor + 178f * d,
                            ribbonH = 114f * d,
                            driftSpd = -0.34f,
                            waveFreq = 4.8f,
                            ampY = 14f * d,
                            foldX = 14f * d,
                            phaseOff = 2.6f,
                            maxAlpha = 0.42f
                        )
                    }

                    // 2. Twinkling rose-gold upper-sky stars
                    val starShift = scrollShift * 0.04f
                    for (i in 0 until starCount) {
                        val syPos = stY[i] - starShift
                        if (syPos < -10f) continue
                        val tw = 0.25f + 0.75f * (0.5f + 0.5f * fastSin(elapsed * stSpd[i] + stPhase[i]))
                        if (i % 4 == 0) {
                            val half = stSz[i] * 0.5f
                            spriteP.alpha = (tw * topFade * 170f).toInt().coerceIn(12, 190)
                            dst.set(stX[i] - half, syPos - half, stX[i] + half, syPos + half)
                            c.drawBitmap(spSpark, null, dst, spriteP)
                        } else {
                            val a = (tw * topFade * 145f).toInt().coerceIn(14, 160)
                            starP.color = (a shl 24) or if (i % 3 == 0) 0xFDA4AF else 0xFFF1F2
                            c.drawCircle(stX[i], syPos, stSz[i], starP)
                        }
                    }
                }

                // 3. Rising translucent rose-gold glass hearts
                val gHeart = ValentineSpriteAtlas.glassHeart
                if (gHeart != null) {
                    val hCnt = activeHearts()
                    val hShift = scrollShift * 0.08f
                    for (i in 0 until hCnt) {
                        val dx = fastSin(elapsed * hSwaySpd[i] + hPhase[i]) * hSwayAmp[i]
                        var px = hX[i] + dx
                        val s = hSz[i]
                        if (px < -s) px += w + s * 2f
                        else if (px > w + s) px -= w + s * 2f
                        var py = (hY[i] - hShift) % (h + s * 2f)
                        if (py < -s) py += h + s * 2f
                        val breath = 0.52f + 0.48f * (0.5f + 0.5f * fastSin(elapsed * 1.9f + hPhase[i]))
                        val half = s * (0.90f + 0.14f * breath) * 0.5f
                        spriteP.alpha = (hAlpha[i] * breath * (if (valPetals) 1.15f else 1f) * 255f).toInt().coerceIn(18, 215)
                        dst.set(px - half, py - half, px + half, py + half)
                        c.drawBitmap(gHeart, null, dst, spriteP)
                    }
                }

                // 4. Falling 3D-tumbling velvet rose petals
                val pRuby = ValentineSpriteAtlas.petalRuby ?: return
                val pRose = ValentineSpriteAtlas.petalRose ?: return
                val pBlush = ValentineSpriteAtlas.petalBlush ?: return
                val pCnt = activePetals()
                val lushMul = if (valPetals) 1.10f else 1.0f
                for (i in 0 until pCnt) {
                    val dx = fastSin(elapsed * pSwaySpd[i] + pPhase[i]) * pSwayAmp[i]
                    val s = pSz[i]
                    var px = pX[i] + dx
                    if (px < -s) px += w + s * 2f
                    else if (px > w + s) px -= w + s * 2f
                    var py = (pY[i] - scrollShift * 0.12f) % (h + s * 2f)
                    if (py < -s) py += h + s * 2f

                    val flipWave = fastSin(pFlip[i])
                    val scaleY = 0.30f + 0.70f * Math.abs(flipWave)
                    val hw = s * 0.62f
                    val hh = hw * (24f / 32f) * scaleY
                    val sheenBoost = 0.80f + 0.25f * Math.abs(flipWave)
                    spriteP.alpha = (pAlpha[i] * lushMul * sheenBoost * 255f).toInt().coerceIn(28, 236)
                    val bmp = when (pKind[i]) { 0 -> pRuby; 1 -> pRose; else -> pBlush }
                    c.save()
                    c.rotate(pRot[i], px, py)
                    dst.set(px - hw, py - hh, px + hw, py + hh)
                    c.drawBitmap(bmp, null, dst, spriteP)
                    c.restore()
                }
            } else {
                // Foreground dreamy candlelight rose-gold bokeh
                val bkR = ValentineSpriteAtlas.roseBokeh ?: return
                val bkG = ValentineSpriteAtlas.goldBokeh ?: return
                val fCnt = activeFg()
                val lushMul = if (valPetals) 1.15f else 1.0f
                for (i in 0 until fCnt) {
                    val dx = fastSin(elapsed * fSwaySpd[i] + fPhase[i]) * fSwayAmp[i]
                    val s = fSz[i]
                    val half = s * 0.5f
                    var px = fX[i] + dx
                    if (px < -s) px += w + s * 2f
                    else if (px > w + s) px -= w + s * 2f
                    var py = (fY[i] - scrollShift * 0.16f) % (h + s * 2f)
                    if (py < -s) py += h + s * 2f
                    val tw = if (fKind[i] == 2) 0.55f + 0.45f * fastSin(elapsed * 2.2f + fPhase[i]) else 1f
                    spriteP.alpha = (fAlpha[i] * lushMul * tw * 255f).toInt().coerceIn(8, 78)
                    dst.set(px - half, py - half, px + half, py + half)
                    c.drawBitmap(when (fKind[i]) { 0 -> bkR; 1 -> bkG; else -> spSpark }, null, dst, spriteP)
                }
            }
        }
    }

    // Minimalist vector heart + tiny companion rose-gold sparkle icon (precomputed in onSizeChanged, 0 alloc onDraw, API 26+)
    private fun heartIcon(tint: Int = 0xFFFB7185.toInt()): View = object : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.FILL
        }
        private val path = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            path.reset()
            val wf = w.toFloat()
            val hf = h.toFloat()
            val cx = wf * 0.46f
            val cy = hf * 0.56f
            val r = Math.min(wf, hf) * 0.38f
            path.moveTo(cx, cy + r * 0.78f)
            path.cubicTo(cx - r * 1.18f, cy + r * 0.04f, cx - r * 0.94f, cy - r * 0.98f, cx, cy - r * 0.28f)
            path.cubicTo(cx + r * 0.94f, cy - r * 0.98f, cx + r * 1.18f, cy + r * 0.04f, cx, cy + r * 0.78f)
            path.close()
            // Tiny rose-gold sparkle accent in upper-right
            val sx = wf * 0.84f
            val sy = hf * 0.22f
            val sr = Math.min(wf, hf) * 0.14f
            path.moveTo(sx, sy - sr)
            path.quadTo(sx, sy, sx + sr, sy)
            path.quadTo(sx, sy, sx, sy + sr)
            path.quadTo(sx, sy, sx - sr, sy)
            path.quadTo(sx, sy, sx, sy - sr)
            path.close()
        }

        override fun onDraw(c: Canvas) = c.drawPath(path, p)
    }

    // ---------- Sakura 2.0 theme engine ("Living Yozakura Cherry Grove": 3-Part Articulated Swaying Tree Canopy, Live Bar-Landing & Gust-Takeoff Petals, Breathing Wind Streams — 0 alloc onDraw, API 26+) ----------

    // Pre-baked 3-piece articulated Yozakura Cherry Tree Canopy (fine realistic dark cherry wood, small moody night-lit blossom bouquets, zero glare, 100% clear of Total Balance! 0 alloc onDraw)
    private object SakuraCanopyAtlas {
        private var cachedD = -1f
        var scaleS = 1.5f
        var rightMain: Bitmap? = null    // Primary gnarled arching cherry bough + forked twigs + delicate blossom bouquets
        var rightDroop: Bitmap? = null   // Slender weeping shidare-zakura branch cascading along right edge (delayed spring sway)
        var rightTip: Bitmap? = null     // Airy slender outer twig high in upper sky (flutters sensitively in gusts)

        var mainPx = 0f; var mainPy = 0f
        var droopPx = 0f; var droopPy = 0f
        var tipPx = 0f; var tipPy = 0f

        private fun drawBlossom(
            c: Canvas, cx: Float, cy: Float, r: Float, rotDeg: Float,
            outerCol: Int, innerCol: Int, stamenCol: Int = 0xB8E6C687.toInt()
        ) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val petal = Path().apply {
                moveTo(0f, 0f)
                cubicTo(-r * 0.46f, -r * 0.24f, -r * 0.50f, -r * 0.80f, -r * 0.14f, -r * 0.99f)
                lineTo(0f, -r * 0.77f)
                lineTo(r * 0.14f, -r * 0.99f)
                cubicTo(r * 0.50f, -r * 0.80f, r * 0.46f, -r * 0.24f, 0f, 0f)
                close()
            }
            c.save()
            c.translate(cx, cy)
            c.rotate(rotDeg)
            p.shader = RadialGradient(0f, 0f, r, intArrayOf(innerCol, outerCol), floatArrayOf(0.22f, 1f), Shader.TileMode.CLAMP)
            for (i in 0 until 5) {
                c.drawPath(petal, p)
                c.rotate(72f)
            }
            p.shader = null
            p.color = stamenCol
            c.drawCircle(0f, 0f, r * 0.16f, p)
            c.restore()
        }

        // Subtle dark-twilight foliage shadow cloud (gives lush depth without brightening OLED darks)
        private fun drawShadowPuff(c: Canvas, cx: Float, cy: Float, r: Float, col: Int) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                cx, cy, r,
                intArrayOf(col, (col and 0x00FFFFFF) or (((col ushr 24) / 2) shl 24), col and 0x00FFFFFF),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, r, p)
        }

        // Draws a realistic tiny cluster (2-3 small blossoms + bud) clinging organically to a twig
        private fun drawCluster(c: Canvas, cx: Float, cy: Float, s: Float, seed: Int, lit: Boolean) {
            val r1 = (5.0f + (seed % 3) * 0.75f) * s
            val r2 = (3.8f + ((seed + 1) % 3) * 0.65f) * s
            val r3 = (3.3f + ((seed + 2) % 2) * 0.60f) * s
            val ang = (seed * 37 % 360).toFloat()
            val dx = ((seed % 5) - 2) * 2.1f * s
            val dy = (((seed * 3) % 5) - 2) * 1.7f * s

            // Deep shadow blossom behind for 3D botanical layering
            drawBlossom(c, cx - dx * 0.9f, cy + dy * 0.8f, r2, ang + 48f, 0xB85E1D40.toInt(), 0xCC8A305C.toInt(), 0x70D4A86A)
            // Mid moonlit blossom
            val midOut = if (lit) 0xCCBA4E7D.toInt() else 0xC4943260.toInt()
            val midIn = if (lit) 0xDCE6A4BE.toInt() else 0xD2C86A94.toInt()
            drawBlossom(c, cx + dx * 0.6f, cy - dy * 0.5f, r1, ang, midOut, midIn)
            // Tiny companion blossom
            drawBlossom(
                c, cx + dy * 1.3f, cy + dx * 0.9f, r3, ang - 28f,
                if (lit) 0xC4C9608E.toInt() else 0xBA9E3A68.toInt(),
                if (lit) 0xD4F0BDD0.toInt() else 0xC8D884A8.toInt()
            )
        }

        private fun drawBud(c: Canvas, x: Float, y: Float, r: Float, rotDeg: Float) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            c.save()
            c.translate(x, y)
            c.rotate(rotDeg)
            p.color = 0xCCAD3F70.toInt()
            c.drawOval(RectF(-r * 0.52f, -r * 1.12f, r * 0.52f, r * 0.42f), p)
            p.color = 0xD4E8AAC2.toInt()
            c.drawOval(RectF(-r * 0.26f, -r * 0.92f, r * 0.24f, r * 0.10f), p)
            p.color = 0xD829162B.toInt()
            c.drawOval(RectF(-r * 0.40f, r * 0.16f, r * 0.40f, r * 0.66f), p)
            c.restore()
        }

        // Draws a tapered, gnarled nocturnal cherry-wood branch with subtle moonlight top rim
        private fun drawTaperedBranch(
            c: Canvas, pts: FloatArray, rStart: Float, rEnd: Float, s: Float
        ) {
            val segs = 24
            if (pts.size < 8) return
            val x0 = pts[0]; val y0 = pts[1]
            val x1 = pts[2]; val y1 = pts[3]
            val x2 = pts[4]; val y2 = pts[5]
            val x3 = pts[6]; val y3 = pts[7]
            val lx = FloatArray(segs + 1)
            val ly = FloatArray(segs + 1)
            val rx = FloatArray(segs + 1)
            val ry = FloatArray(segs + 1)

            for (i in 0..segs) {
                val t = i.toFloat() / segs.toFloat()
                val it = 1f - t
                val bx = it * it * it * x0 + 3f * it * it * t * x1 + 3f * it * t * t * x2 + t * t * t * x3
                val by = it * it * it * y0 + 3f * it * it * t * y1 + 3f * it * t * t * y2 + t * t * t * y3
                val tx = 3f * it * it * (x1 - x0) + 6f * it * t * (x2 - x1) + 3f * t * t * (x3 - x2)
                val ty = 3f * it * it * (y1 - y0) + 6f * it * t * (y2 - y1) + 3f * t * t * (y3 - y2)
                val len = Math.sqrt((tx * tx + ty * ty).toDouble()).toFloat().coerceAtLeast(0.001f)
                val nx = -ty / len
                val ny = tx / len
                val gnarl = 1f + 0.12f * Math.sin(t * 15.0).toFloat()
                val rad = (rStart + (rEnd - rStart) * t) * gnarl
                lx[i] = bx + nx * rad; ly[i] = by + ny * rad
                rx[i] = bx - nx * rad; ry[i] = by - ny * rad
            }

            val body = Path().apply {
                moveTo(lx[0], ly[0])
                for (i in 1..segs) lineTo(lx[i], ly[i])
                for (i in segs downTo 0) lineTo(rx[i], ry[i])
                close()
            }
            val barkP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    x0, y0 - rStart, x3, y3 + rStart * 2f,
                    intArrayOf(0xF62A1B2E.toInt(), 0xF51D1222.toInt(), 0xEE130B18.toInt()),
                    floatArrayOf(0f, 0.50f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            c.drawPath(body, barkP)

            val topX = if (ly[0] < ry[0]) lx else rx
            val topY = if (ly[0] < ry[0]) ly else ry
            val rim = Path().apply {
                moveTo(topX[0], topY[0])
                for (i in 1..segs) lineTo(topX[i], topY[i])
            }
            val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = Math.max(0.75f, 0.72f * s)
                shader = LinearGradient(
                    x0, y0, x3, y3,
                    intArrayOf(0x40E2D4F0, 0x2CF5B8D0, 0x10E2D4F0),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            c.drawPath(rim, rimP)
        }

        fun ensure(d: Float) {
            if (cachedD == d && rightMain != null && rightMain?.isRecycled == false) return
            cachedD = d
            rightMain?.recycle(); rightDroop?.recycle(); rightTip?.recycle()

            // Crisp, compact atlas (~120 KB total across all 3 articulated pieces -> ultra-low RAM & fast GPU fill)
            val s = (d * 0.78f).coerceIn(1.2f, 2.35f)
            scaleS = s

            // 1. PRIMARY RIGHT ARCHING CHERRY BOUGH (188 x 114 logical units — stays strictly in right 46% of screen!)
            run {
                val w = Math.round(188f * s)
                val h = Math.round(114f * s)
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                mainPx = 182f * s
                mainPy = 24f * s

                // Subtle dark-rose depth canopy puffs behind wood (adds volume without glare)
                drawShadowPuff(c, 152f * s, 26f * s, 28f * s, 0x4C5E183A)
                drawShadowPuff(c, 114f * s, 32f * s, 24f * s, 0x446E1D45)
                drawShadowPuff(c, 74f * s, 40f * s, 20f * s, 0x3C7D224E)
                drawShadowPuff(c, 146f * s, 56f * s, 22f * s, 0x405E183A)

                // Sculpted gnarled primary cherry bough sweeping naturally from top-right edge
                drawTaperedBranch(
                    c,
                    floatArrayOf(188f * s, 20f * s, 144f * s, 18f * s, 100f * s, 36f * s, 48f * s, 42f * s),
                    6.8f * s, 1.9f * s, s
                )
                // Upper slender arching twig
                drawTaperedBranch(
                    c,
                    floatArrayOf(140f * s, 23f * s, 120f * s, 12f * s, 96f * s, 9f * s, 72f * s, 15f * s),
                    2.6f * s, 0.85f * s, s
                )
                // Right-lower gnarled fork
                drawTaperedBranch(
                    c,
                    floatArrayOf(164f * s, 24f * s, 154f * s, 42f * s, 144f * s, 58f * s, 130f * s, 68f * s),
                    2.9f * s, 0.90f * s, s
                )
                // Fine inner shoot
                drawTaperedBranch(
                    c,
                    floatArrayOf(102f * s, 34f * s, 92f * s, 48f * s, 80f * s, 58f * s, 68f * s, 64f * s),
                    1.8f * s, 0.70f * s, s
                )

                // Delicate night-lit blossom bouquets (small 3.5..6.5dp flowers — realistic Japanese tree proportion!)
                drawCluster(c, 166f * s, 17f * s, s, 1, lit = false)
                drawCluster(c, 144f * s, 22f * s, s, 4, lit = true)
                drawCluster(c, 118f * s, 15f * s, s, 7, lit = true)
                drawCluster(c, 86f * s, 14f * s, s, 11, lit = false)
                drawCluster(c, 152f * s, 46f * s, s, 14, lit = false)
                drawCluster(c, 134f * s, 64f * s, s, 17, lit = true)
                drawCluster(c, 108f * s, 36f * s, s, 21, lit = true)
                drawCluster(c, 78f * s, 42f * s, s, 24, lit = true)
                drawCluster(c, 74f * s, 60f * s, s, 29, lit = false)
                drawCluster(c, 54f * s, 42f * s, s, 33, lit = true)
                drawBud(c, 68f * s, 15f * s, 2.8f * s, -65f)
                drawBud(c, 124f * s, 72f * s, 2.7f * s, 140f)
                drawBud(c, 62f * s, 66f * s, 2.6f * s, -125f)
                rightMain = b
            }

            // 2. SLENDER WEEPING SHIDARE-ZAKURA BRANCH (114 x 110 logical units — cascades along right side, clear of Total Balance!)
            run {
                val w = Math.round(114f * s)
                val h = Math.round(110f * s)
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                droopPx = 86f * s
                droopPy = 12f * s

                drawShadowPuff(c, 68f * s, 44f * s, 18f * s, 0x366E1D45)
                drawShadowPuff(c, 46f * s, 72f * s, 16f * s, 0x307D224E)

                // Slender weeping main stem + trailing side shoot
                drawTaperedBranch(
                    c,
                    floatArrayOf(88f * s, 10f * s, 74f * s, 34f * s, 56f * s, 64f * s, 28f * s, 90f * s),
                    2.5f * s, 0.72f * s, s
                )
                drawTaperedBranch(
                    c,
                    floatArrayOf(68f * s, 42f * s, 74f * s, 64f * s, 68f * s, 82f * s, 58f * s, 96f * s),
                    1.45f * s, 0.60f * s, s
                )

                drawCluster(c, 78f * s, 26f * s, s, 3, lit = false)
                drawCluster(c, 62f * s, 50f * s, s, 8, lit = true)
                drawCluster(c, 44f * s, 72f * s, s, 13, lit = true)
                drawCluster(c, 70f * s, 72f * s, s, 19, lit = false)
                drawBlossom(c, 32f * s, 86f * s, 4.4f * s, -18f, 0xC4BA4E7D.toInt(), 0xD8E8A8C2.toInt())
                drawBlossom(c, 60f * s, 91f * s, 4.0f * s, 26f, 0xB89E3A68.toInt(), 0xCCD888AA.toInt())
                drawBud(c, 24f * s, 94f * s, 2.6f * s, -135f)
                drawBud(c, 55f * s, 99f * s, 2.4f * s, 162f)
                rightDroop = b
            }

            // 3. ULTRA-SLENDER AIRY OUTER TIP TWIG (86 x 58 logical units — stays strictly high above Total Balance!)
            run {
                val w = Math.round(86f * s)
                val h = Math.round(58f * s)
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                tipPx = 76f * s
                tipPy = 24f * s

                drawShadowPuff(c, 48f * s, 26f * s, 14f * s, 0x2C7D224E)

                drawTaperedBranch(
                    c,
                    floatArrayOf(78f * s, 24f * s, 56f * s, 20f * s, 34f * s, 26f * s, 12f * s, 32f * s),
                    1.9f * s, 0.65f * s, s
                )
                drawTaperedBranch(
                    c,
                    floatArrayOf(50f * s, 22f * s, 40f * s, 14f * s, 30f * s, 10f * s, 20f * s, 11f * s),
                    1.2f * s, 0.55f * s, s
                )

                drawCluster(c, 60f * s, 22f * s, s, 5, lit = true)
                drawCluster(c, 36f * s, 26f * s, s, 12, lit = false)
                drawBlossom(c, 28f * s, 12f * s, 4.2f * s, -32f, 0xC0B84C7C.toInt(), 0xD4E6A6C0.toInt())
                drawBlossom(c, 20f * s, 30f * s, 3.8f * s, 20f, 0xB8A6406E.toInt(), 0xCCDE96B4.toInt())
                drawBud(c, 10f * s, 33f * s, 2.4f * s, -104f)
                drawBud(c, 17f * s, 11f * s, 2.2f * s, -74f)
                rightTip = b
            }
        }
    }

    // Pre-rounded soft moonlit sakura corner sheen for cards (pure atmospheric glass glow, ZERO frozen static flower stickers! DST_IN -> 0 clipPath)
    private object SakuraSheenAtlas {
        private var cachedD = -1f
        private val byRad = HashMap<Int, Bitmap>()

        fun corner(d: Float, radiusPx: Float): Bitmap {
            if (cachedD != d) {
                cachedD = d
                byRad.clear()
            }
            val key = Math.round(radiusPx).coerceAtLeast(0)
            byRad[key]?.let { if (!it.isRecycled) return it }

            val w = (104f * d).toInt().coerceIn(96, 360)
            val h = (48f * d).toInt().coerceIn(48, 176)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val wf = w.toFloat()
            val hf = h.toFloat()

            // 1. Soft moonlit sakura-pink corner glow hugging the top-right curve
            c.save()
            c.scale(1.48f, 0.82f, wf * 0.92f, hf * 0.08f)
            p.shader = RadialGradient(
                wf * 0.92f, hf * 0.08f, wf * 0.64f,
                intArrayOf(0x2CFBCFE8, 0x16F472B6, 0x066366F1, 0x00000000),
                floatArrayOf(0f, 0.38f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.92f, hf * 0.08f, wf * 0.64f, p)
            c.restore()

            // 2. Whisper-subtle cool moonlight lavender halo along upper rim
            c.save()
            c.scale(1.30f, 0.68f, wf * 0.62f, hf * 0.02f)
            p.shader = RadialGradient(
                wf * 0.62f, hf * 0.02f, wf * 0.36f,
                intArrayOf(0x16E0E7FF, 0x08818CF8, 0x00000000),
                floatArrayOf(0f, 0.54f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.62f, hf * 0.02f, wf * 0.36f, p)
            c.restore()

            // 3. Delicate moonlight micro-shimmer dust (purely atmospheric glass reflection)
            p.shader = null
            val rnd = java.util.Random(20270401L)
            for (i in 0 until 12) {
                val u = rnd.nextFloat() * rnd.nextFloat()
                val v = rnd.nextFloat() * rnd.nextFloat()
                val px = wf - u * wf * 0.84f
                val py = v * hf * 0.80f
                val al = ((1f - (u + v) * 0.55f) * 130f).toInt().coerceIn(16, 135)
                p.color = (al shl 24) or if (i % 2 == 0) 0xFFF5F7 else 0xFBCFE8
                c.drawCircle(px, py, (0.45f + rnd.nextFloat() * 0.68f) * d, p)
            }

            if (key > 0) {
                val r = Math.min(key.toFloat(), Math.min(wf * 0.9f, hf * 0.9f))
                val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val mc = Canvas(mask)
                val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
                mc.drawRoundRect(RectF(-r * 2f, 0f, wf, hf + r * 2f), r, r, mp)
                val xfer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                }
                c.drawBitmap(mask, 0f, 0f, xfer)
                mask.recycle()
            }
            byRad[key] = b
            return b
        }
    }

    // Pre-baked dreamy twilight indigo & sakura-blush mist veils deformed via Canvas.drawBitmapMesh() (2 GPU calls, 0 alloc)
    private object SakuraMistAtlas {
        var veilPink: Bitmap? = null
        var veilIndigo: Bitmap? = null

        private fun bakeVeil(topRgb: Int, midRgb: Int, botRgb: Int, seed: Long): Bitmap {
            val w = 160
            val h = 90
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val wf = w.toFloat()
            val hf = h.toFloat()
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(
                    topRgb,
                    (0x16 shl 24) or topRgb,
                    (0x3E shl 24) or midRgb,
                    (0x58 shl 24) or botRgb,
                    (0x22 shl 24) or botRgb,
                    botRgb
                ),
                floatArrayOf(0f, 0.18f, 0.50f, 0.78f, 0.92f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, wf, hf, p)

            val rnd = java.util.Random(seed)
            for (i in 0 until 20) {
                val cx = (0.06f + rnd.nextFloat() * 0.88f) * wf
                val cy = (0.28f + rnd.nextFloat() * 0.46f) * hf
                val rx = 18f + rnd.nextFloat() * 34f
                val ry = 12f + rnd.nextFloat() * 19f
                val col = if (i % 3 == 0) midRgb else botRgb
                val al = 0x14 + rnd.nextInt(0x22)
                c.save()
                c.scale(1f, ry / rx, cx, cy)
                p.shader = RadialGradient(
                    cx, cy, rx,
                    intArrayOf((al shl 24) or col, ((al / 3) shl 24) or topRgb, col),
                    floatArrayOf(0f, 0.56f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, rx, p)
                c.restore()
            }

            val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val mc = Canvas(mask)
            val mp = Paint(Paint.ANTI_ALIAS_FLAG)
            mp.shader = LinearGradient(
                0f, 0f, wf, 0f,
                intArrayOf(0x00FFFFFF, 0xCCFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xCCFFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.14f, 0.5f, 0.86f, 1f),
                Shader.TileMode.CLAMP
            )
            mc.drawRect(0f, 0f, wf, hf, mp)
            val xfer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            c.drawBitmap(mask, 0f, 0f, xfer)
            mask.recycle()
            return b
        }

        fun ensure() {
            if (veilPink != null) return
            veilPink = bakeVeil(0x312E81, 0xF472B6, 0xFBCFE8, 20270328L)
            veilIndigo = bakeVeil(0x1E1B4B, 0x6366F1, 0xF9A8D4, 28032027L)
        }
    }

    // Pre-baked authentic notched Sakura petals (4 variants) + intact 5-petal mini blossom + pastel bokeh (<30 KB RAM, 0 alloc onDraw)
    private object SakuraSpriteAtlas {
        var petalPearl: Bitmap? = null
        var petalSoft: Bitmap? = null
        var petalDeep: Bitmap? = null
        var petalTiny: Bitmap? = null
        var blossomMini: Bitmap? = null
        var sakuraBokeh: Bitmap? = null
        var moonBokeh: Bitmap? = null

        private fun bakeNotchedPetal(w: Int, h: Int, tipCol: Int, midCol: Int, baseCol: Int, hiCol: Int): Bitmap {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val wf = w.toFloat()
            val hf = h.toFloat()
            val path = Path().apply {
                // Iconic horizontal notched sakura-bira silhouette (tapered base on left -> wide soft lobes -> V-cleft notch on right)
                moveTo(wf * 0.10f, hf * 0.52f)
                cubicTo(wf * 0.28f, hf * 0.10f, wf * 0.72f, hf * 0.06f, wf * 0.90f, hf * 0.34f)
                lineTo(wf * 0.77f, hf * 0.50f) // signature Sakura cleft notch
                lineTo(wf * 0.90f, hf * 0.66f)
                cubicTo(wf * 0.72f, hf * 0.94f, wf * 0.28f, hf * 0.90f, wf * 0.10f, hf * 0.52f)
                close()
            }
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                wf * 0.10f, hf * 0.50f, wf * 0.92f, hf * 0.42f,
                intArrayOf(baseCol, midCol, tipCol),
                floatArrayOf(0f, 0.54f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawPath(path, p)

            p.shader = null
            p.style = Paint.Style.STROKE
            p.strokeWidth = Math.max(0.8f, wf * 0.042f)
            p.strokeCap = Paint.Cap.ROUND
            p.color = hiCol
            val vein = Path().apply {
                moveTo(wf * 0.24f, hf * 0.50f)
                quadTo(wf * 0.52f, hf * 0.34f, wf * 0.76f, hf * 0.36f)
            }
            c.drawPath(vein, p)
            return b
        }

        private fun bakeBokeh(coreCol: Int, midCol: Int, edgeCol: Int): Bitmap {
            val s = 24
            val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val cx = s * 0.5f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                cx, cx, cx,
                intArrayOf(coreCol, midCol, edgeCol, edgeCol and 0x00FFFFFF),
                floatArrayOf(0f, 0.44f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cx, cx, p)
            return b
        }

        fun ensure() {
            if (petalPearl != null) return
            petalPearl = bakeNotchedPetal(26, 20, 0xFAFFFFFF.toInt(), 0xF2FFE4EC.toInt(), 0xE6F9A8D4.toInt(), 0x80FFFFFF.toInt())
            petalSoft = bakeNotchedPetal(26, 20, 0xFAFFF0F5.toInt(), 0xF2FFB7C5.toInt(), 0xE6F472B6.toInt(), 0x72FFF5F7)
            petalDeep = bakeNotchedPetal(26, 20, 0xFAFFE4EC.toInt(), 0xF0F472B6.toInt(), 0xE6DB2777.toInt(), 0x64FFF0F5)
            petalTiny = bakeNotchedPetal(16, 13, 0xE8FFF5F7.toInt(), 0xDCFFB7C5.toInt(), 0xCCF472B6.toInt(), 0x48FFFFFF)

            run {
                val s = 28
                val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                val cx = s * 0.5f
                val r = 11.8f
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                val petal = Path().apply {
                    moveTo(0f, 0f)
                    cubicTo(-r * 0.44f, -r * 0.24f, -r * 0.48f, -r * 0.80f, -r * 0.14f, -r * 0.98f)
                    lineTo(0f, -r * 0.78f)
                    lineTo(r * 0.14f, -r * 0.98f)
                    cubicTo(r * 0.48f, -r * 0.80f, r * 0.44f, -r * 0.24f, 0f, 0f)
                    close()
                }
                c.save()
                c.translate(cx, cx)
                p.shader = RadialGradient(0f, 0f, r, intArrayOf(0xF5FFF5F7.toInt(), 0xEEFFB7C5.toInt(), 0xE2F472B6.toInt()), floatArrayOf(0f, 0.56f, 1f), Shader.TileMode.CLAMP)
                for (i in 0 until 5) {
                    c.drawPath(petal, p)
                    c.rotate(72f)
                }
                p.shader = null
                p.color = 0xE6FDE68A.toInt()
                c.drawCircle(0f, 0f, 2.0f, p)
                c.restore()
                blossomMini = b
            }

            sakuraBokeh = bakeBokeh(0x88FBCFE8.toInt(), 0x4CF472B6, 0x16831843)
            moonBokeh = bakeBokeh(0x82E0E7FF.toInt(), 0x44A5B4FC, 0x16312E81)
        }
    }

    // Draws pre-rounded moonlit sakura-glass corner sheen, subtle sakura-indigo rim and top highlight with ZERO clipPath (0 alloc)
    private inner class SakuraOverlayDrawable(
        private val radius: Float,
        private val topOnly: Boolean = false,
        private val branchAlpha: Float = 0.85f,
        private val drawRim: Boolean = true
    ) : Drawable() {
        private val rimPath = Path()
        private val rimRect = RectF()
        private val dst1 = RectF()
        private val dst2 = RectF()
        private val bmpP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val sheenP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val a1 = (branchAlpha * 255f).toInt().coerceIn(0, 255)
        private val a2 = (branchAlpha * (if (topOnly) 0.48f else 0.50f) * 255f).toInt().coerceIn(0, 255)
        private var cachedSheen: Bitmap? = null
        private var sheenX1 = 0f
        private var sheenX2 = 0f
        private var sheenY = 0f
        private var lastW = -1
        private var lastH = -1

        private fun rebuild(w: Float, h: Float) {
            val d = resources.displayMetrics.density
            if (branchAlpha > 0.01f) {
                val sh = SakuraSheenAtlas.corner(d, radius)
                cachedSheen = sh
                val bw = Math.min(sh.width.toFloat(), w * 0.72f)
                val bh = Math.min(sh.height.toFloat(), h * 0.95f)
                dst1.set(w - bw, 0f, w, bh)
                dst2.set(-bw, 0f, 0f, bh)
            }
            if (drawRim) {
                rimP.strokeWidth = 0.95f * d
                rimP.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0x46FBCFE8, 0x18818CF8, 0x28FFB7C5),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                val ins = rimP.strokeWidth * 0.5f
                rimRect.set(ins, ins, w - ins, h - ins)
                if (topOnly) {
                    rimPath.reset()
                    rimPath.addRoundRect(rimRect, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
                }
                val pad = Math.min(radius + 4f * d, w * 0.25f)
                sheenX1 = pad
                sheenX2 = w - pad
                sheenY = 1.0f * d
                sheenP.strokeWidth = 0.85f * d
                sheenP.shader = LinearGradient(
                    sheenX1, 0f, sheenX2, 0f,
                    intArrayOf(0x00FFFFFF, 0x38FBCFE8, 0x54FFF5F7, 0x28F9A8D4, 0x00FFFFFF),
                    floatArrayOf(0f, 0.28f, 0.52f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            if (bounds.width() != lastW || bounds.height() != lastH) {
                lastW = bounds.width()
                lastH = bounds.height()
                rebuild(w, h)
            }
            c.save()
            c.translate(bounds.left.toFloat(), bounds.top.toFloat())
            if (branchAlpha > 0.01f) {
                val sh = cachedSheen ?: SakuraSheenAtlas.corner(resources.displayMetrics.density, radius).also { cachedSheen = it }
                bmpP.alpha = a1
                c.drawBitmap(sh, null, dst1, bmpP)
                if (topOnly) {
                    c.save()
                    c.scale(-1f, 1f, w * 0.5f, 0f)
                    bmpP.alpha = a2
                    c.drawBitmap(sh, null, dst1, bmpP)
                    c.restore()
                } else {
                    c.save()
                    c.translate(0f, h)
                    c.scale(-1f, -1f)
                    bmpP.alpha = a2
                    c.drawBitmap(sh, null, dst2, bmpP)
                    c.restore()
                }
            }
            if (drawRim) {
                if (topOnly) c.drawPath(rimPath, rimP)
                else c.drawRoundRect(rimRect, radius, radius, rimP)
                if (sheenX2 > sheenX1 + 8f) c.drawLine(sheenX1, sheenY, sheenX2, sheenY, sheenP)
            }
            c.restore()
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    // Clean moonlit sakura horizon rim crowning the bottom nav bar (ZERO static glued petals — live falling petals physically land & rest right here!)
    private inner class NavSakuraDriftView : View(this@MainActivity) {
        private val barFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0A0B12.toInt() }
        private val glowP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private var lineY = 0f

        init {
            isClickable = false
            isFocusable = false
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val d = resources.displayMetrics.density
            val wf = w.toFloat()
            val hf = h.toFloat()
            lineY = hf - 1.2f * d

            glowP.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0x00F472B6, 0x1CF9A8D4, 0x38FBCFE8),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
            lineP.strokeWidth = 1.05f * d
            lineP.shader = LinearGradient(
                0f, 0f, wf, 0f,
                intArrayOf(0x1CF472B6, 0x64FBCFE8, 0x94FFF5F7.toInt(), 0x64FBCFE8, 0x1CF472B6),
                floatArrayOf(0f, 0.26f, 0.50f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            c.drawRect(0f, lineY, w, h, barFill)
            c.drawRect(0f, 0f, w, lineY, glowP)
            c.drawLine(0f, lineY, w, lineY, lineP)
        }
    }

    // Pre-baked TPDF-dithered Yozakura spring twilight sky with soft backlighting spring moon (living swaying tree renders in SakuraFxView! 0 OLED banding)
    private inner class SakuraSkyDrawable : Drawable() {
        private val bgP = Paint().apply { color = BG }
        private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dst = RectF()
        private var cachedSky: Bitmap? = null
        private var skyH = 0f
        private var lastW = -1
        private var lastH = -1
        private var lastTop = -1

        private fun bakeSky(vw: Int, sh: Float) {
            val bw = Math.min(vw, 440).coerceAtLeast(160)
            val bh = ((sh / vw.coerceAtLeast(1)) * bw).toInt().coerceIn(100, 390)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val wf = bw.toFloat()
            val hf = bh.toFloat()
            val sc = bw.toFloat() / vw.coerceAtLeast(1).toFloat()
            val d = resources.displayMetrics.density * sc

            // 1. Serene Japanese spring-night indigo zenith -> deep twilight -> pure OLED BG
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0xFF121830.toInt(), 0xFF0E1224.toInt(), 0xFF090B14.toInt(), BG),
                floatArrayOf(0f, 0.36f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, wf, hf, p)

            // 2. Soft pale spring moon softly backlighting the right cherry tree canopy (moody, never glares)
            val mx = wf * 0.72f
            val my = (insetTop * sc) + 60f * d
            val mr = 19f * d
            p.shader = RadialGradient(
                mx, my, mr * 5.2f,
                intArrayOf(0x20FBCFE8, 0x12A5B4FC, 0x086366F1, 0x00121830),
                floatArrayOf(0f, 0.28f, 0.60f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(mx, my, mr * 5.2f, p)
            p.shader = RadialGradient(
                mx - mr * 0.24f, my - mr * 0.24f, mr * 1.35f,
                intArrayOf(0x62FFF5FA, 0x46D8DDF8, 0x28818CF8),
                floatArrayOf(0f, 0.60f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(mx, my, mr, p)

            // 3. Soft moonlit sakura-pink twilight glow behind upper-right tree bough
            c.save()
            c.scale(1.42f, 0.80f, wf * 0.88f, hf * 0.16f)
            p.shader = RadialGradient(
                wf * 0.88f, hf * 0.16f, wf * 0.66f,
                intArrayOf(0x2AF9A8D4, 0x15F472B6, 0x086366F1, 0x00121830),
                floatArrayOf(0f, 0.38f, 0.70f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.88f, hf * 0.16f, wf * 0.66f, p)
            c.restore()

            // 4. Whisper-subtle lavender-blush moonlight wash on upper-left sky
            c.save()
            c.rotate(-9f, wf * 0.22f, hf * 0.24f)
            c.scale(1.85f, 0.52f, wf * 0.22f, hf * 0.24f)
            p.shader = RadialGradient(
                wf * 0.22f, hf * 0.24f, wf * 0.46f,
                intArrayOf(0x1AFBCFE8, 0x0D818CF8, 0x00121830),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.22f, hf * 0.24f, wf * 0.46f, p)
            c.restore()

            // 5. Fine 1-LSB TPDF dither for band-free OLED deep indigo gradients
            val px = IntArray(bw * bh)
            bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
            var seed = 0x0405CAFE
            for (i in px.indices) {
                seed = seed * 1664525 + 1013904223
                val t1 = ((seed ushr 16) and 0xFF)
                seed = seed * 1664525 + 1013904223
                val t2 = ((seed ushr 16) and 0xFF)
                val dth = (t1 - t2) shr 8
                if (dth != 0) {
                    val col = px[i]
                    val r = ((col ushr 16) and 0xFF) + dth
                    val g = ((col ushr 8) and 0xFF) + dth
                    val b = (col and 0xFF) + dth
                    px[i] = (0xFF shl 24) or
                            (r.coerceIn(0, 255) shl 16) or
                            (g.coerceIn(0, 255) shl 8) or
                            b.coerceIn(0, 255)
                }
            }
            bmp.setPixels(px, 0, bw, 0, 0, bw, bh)
            cachedSky?.recycle()
            cachedSky = bmp
        }

        override fun draw(c: Canvas) {
            val w = bounds.width()
            val h = bounds.height()
            if (w <= 0 || h <= 0) return
            if (w != lastW || h != lastH || insetTop != lastTop) {
                lastW = w
                lastH = h
                lastTop = insetTop
                skyH = Math.min(h.toFloat(), 330f * resources.displayMetrics.density + insetTop)
                bakeSky(w, skyH)
                dst.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.top + skyH)
            }
            c.drawRect(bounds, bgP)
            cachedSky?.let { if (!it.isRecycled) c.drawBitmap(it, null, dst, bmpP) }
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    // Living Sakura 2.0 Renderer: 3-part articulated swaying cherry tree canopy + canopy-shedding petals + whisper wind streams + REAL bottom-bar landing, resting, rustling & gust-takeoff petals (0 alloc, 0 trig in hot loop)
    private inner class SakuraFxView(private val fg: Boolean) : View(this@MainActivity) {
        private val maxCount = if (fg) 34 else 116
        private val normalCount = if (fg) 20 else 62
        private val starCount = if (fg) 0 else 16
        private val windCount = if (fg) 0 else 4

        // Pre-allocated 14x2 vertex mesh buffers for silky twilight sakura mist veils (0 alloc)
        private val mCols = 14
        private val mRows = 2
        private val mVerts = FloatArray((mCols + 1) * (mRows + 1) * 2)
        private val mColors = IntArray((mCols + 1) * (mRows + 1))
        private val mEdgeEnv = FloatArray(mCols + 1) { c ->
            val u = c.toFloat() / mCols.toFloat()
            Math.pow(Math.sin(u * Math.PI), 0.72).toFloat()
        }

        // Rich multi-depth petal & blossom arrays (zero allocations during animation)
        private val pX = FloatArray(maxCount)
        private val pY = FloatArray(maxCount)
        private val pVy = FloatArray(maxCount)
        private val pWindMul = FloatArray(maxCount)
        private val pSwayAmp = FloatArray(maxCount)
        private val pSwaySpd = FloatArray(maxCount)
        private val pPhase = FloatArray(maxCount)
        private val pRot = FloatArray(maxCount)
        private val pRotSpd = FloatArray(maxCount)
        private val pFlip = FloatArray(maxCount)
        private val pFlipSpd = FloatArray(maxCount)
        private val pSz = FloatArray(maxCount)
        private val pKind = IntArray(maxCount)  // Back: 0=far tiny, 1=mid notched, 2=near notched, 3=spinning 5-petal blossom | Fg: 0=live landing petal, 1=sakura bokeh, 2=moon bokeh
        private val pHue = IntArray(maxCount)   // 0=pearl, 1=soft cherry pink, 2=deep sakura pink
        private val pAlpha = FloatArray(maxCount)

        // Foreground live bottom-bar landing physics state (0 = airborne, 1 = resting on nav bar, 2 = lifting off in gust)
        private val pState = IntArray(maxCount)
        private val pLandX = FloatArray(maxCount)
        private val pLandY = FloatArray(maxCount)
        private val pLandTimer = FloatArray(maxCount)
        private val pLandDur = FloatArray(maxCount)
        private val pRestRot = FloatArray(maxCount)
        private val pSlideVx = FloatArray(maxCount)
        private val pLiftVy = FloatArray(maxCount)

        // Whisper-thin curved spring breeze streamlines
        private val wProgress = FloatArray(windCount)
        private val wSpd = FloatArray(windCount)
        private val wBaseY = FloatArray(windCount)
        private val wAmp = FloatArray(windCount)
        private val wPhase = FloatArray(windCount)
        private val wLen = FloatArray(windCount)

        // Gentle twilight stars
        private val stX = FloatArray(starCount)
        private val stY = FloatArray(starCount)
        private val stR = FloatArray(starCount)
        private val stPhase = FloatArray(starCount)
        private val stSpd = FloatArray(starCount)

        private val spriteP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val canopyP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val mistP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val starP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val windP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val windPath = Path()
        private val dst = RectF()
        private var inited = false
        private var running = false
        private var lastMs = 0L
        private var elapsed = 0f
        private var curGust = 0.25f
        private var rngState = if (fg) 0x0405F600 else 0x20270328
        var scrollShift = 0f

        init {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }

        private fun nextRand(): Float {
            rngState = rngState * 1664525 + 1013904223
            return ((rngState ushr 8) and 0xFFFFFF) / 16777216f
        }

        private fun activeCount(): Int = if (sakStorm) maxCount else normalCount

        // Spawns a back-layer petal either directly from the overhanging right cherry tree canopy (~62%) or the breeze edges (~38%)
        private fun respawnBackPetal(i: Int, w: Float, d: Float) {
            val fromTree = nextRand() < 0.62f
            if (fromTree) {
                val topAnchor = insetTop.toFloat()
                pX[i] = w * (0.50f + nextRand() * 0.50f)
                pY[i] = topAnchor + (12f + nextRand() * 92f) * d
            } else {
                pY[i] = -pSz[i] * 1.4f
                pX[i] = nextRand() * w
            }
            pPhase[i] = nextRand() * 6.283f
        }

        private fun seedParticles(w: Int, h: Int) {
            val d = resources.displayMetrics.density
            SakuraSpriteAtlas.ensure()
            if (!fg) {
                SakuraMistAtlas.ensure()
                SakuraCanopyAtlas.ensure(d)
            }
            val navY = if (fg && screen == 0 && (navHost?.height ?: 0) > 0) {
                (navHost?.top ?: h).toFloat() + 2.2f * d
            } else -1f
            var preLanded = 0

            for (i in 0 until maxCount) {
                pX[i] = nextRand() * w
                pY[i] = nextRand() * h
                pPhase[i] = nextRand() * 6.283f
                pRot[i] = nextRand() * 360f
                pFlip[i] = nextRand() * 6.283f
                pHue[i] = i % 3
                pState[i] = 0

                if (fg) {
                    val kv = if (i % 5 == 4) (if (i % 2 == 0) 1 else 2) else 0 // 80% live landing sakura petals, 20% soft bokeh
                    pKind[i] = kv
                    if (kv == 0) {
                        pSz[i] = (8.8f + nextRand() * 5.2f) * d
                        pVy[i] = (20f + nextRand() * 16f) * d
                        pWindMul[i] = 1.05f + nextRand() * 0.42f
                        pSwayAmp[i] = (10f + nextRand() * 14f) * d
                        pSwaySpd[i] = 0.58f + nextRand() * 0.50f
                        pRotSpd[i] = (if (nextRand() > 0.5f) 1f else -1f) * (24f + nextRand() * 38f)
                        pFlipSpd[i] = 1.40f + nextRand() * 1.90f
                        pAlpha[i] = 0.28f + nextRand() * 0.20f
                        // Seed 4 live petals already gently resting on the bottom bar so life is visible immediately
                        if (navY > 0f && preLanded < 4 && i < normalCount) {
                            val sideLeft = preLanded % 2 == 0
                            val rx = if (sideLeft) w * (0.08f + nextRand() * 0.28f) else w * (0.64f + nextRand() * 0.28f)
                            pState[i] = 1
                            pLandX[i] = rx
                            pLandY[i] = navY + (nextRand() - 0.4f) * 2.6f * d
                            pLandTimer[i] = nextRand() * 2.5f
                            pLandDur[i] = 4.2f + nextRand() * 4.0f
                            pRestRot[i] = (nextRand() - 0.5f) * 32f
                            pRot[i] = pRestRot[i]
                            pSlideVx[i] = 0f
                            preLanded++
                        }
                    } else {
                        pSz[i] = (10.5f + nextRand() * 7.0f) * d
                        pVy[i] = (10f + nextRand() * 10f) * d
                        pWindMul[i] = 0.72f + nextRand() * 0.35f
                        pSwayAmp[i] = (9f + nextRand() * 12f) * d
                        pSwaySpd[i] = 0.42f + nextRand() * 0.42f
                        pRotSpd[i] = 0f
                        pFlipSpd[i] = 0f
                        pAlpha[i] = 0.08f + nextRand() * 0.08f
                    }
                } else {
                    val m = i % 9
                    val kv = when {
                        m <= 2 -> 0 // 33% far dreamy tiny sakura petals
                        m <= 6 -> 1 // 44% mid crisp notched sakura petals (Minecraft Cherry Grove feel!)
                        m == 7 -> 2 // 11% closer vibrant sakura petals
                        else -> 3   // 11% rare intact spinning 5-petal mini cherry blossoms
                    }
                    pKind[i] = kv
                    when (kv) {
                        0 -> {
                            pSz[i] = (4.2f + nextRand() * 2.4f) * d
                            pVy[i] = (9f + nextRand() * 9f) * d
                            pWindMul[i] = 0.42f + nextRand() * 0.28f
                            pSwayAmp[i] = (6f + nextRand() * 8f) * d
                            pSwaySpd[i] = 0.48f + nextRand() * 0.45f
                            pRotSpd[i] = (if (nextRand() > 0.5f) 1f else -1f) * (16f + nextRand() * 26f)
                            pFlipSpd[i] = 1.0f + nextRand() * 1.4f
                            pAlpha[i] = 0.36f + nextRand() * 0.30f
                        }
                        1 -> {
                            pSz[i] = (7.4f + nextRand() * 3.8f) * d
                            pVy[i] = (14f + nextRand() * 13f) * d
                            pWindMul[i] = 0.80f + nextRand() * 0.36f
                            pSwayAmp[i] = (10f + nextRand() * 14f) * d
                            pSwaySpd[i] = 0.62f + nextRand() * 0.55f
                            pRotSpd[i] = (if (nextRand() > 0.5f) 1f else -1f) * (22f + nextRand() * 40f)
                            pFlipSpd[i] = 1.45f + nextRand() * 2.15f
                            pAlpha[i] = 0.56f + nextRand() * 0.34f
                        }
                        2 -> {
                            pSz[i] = (10.2f + nextRand() * 4.2f) * d
                            pVy[i] = (18f + nextRand() * 13f) * d
                            pWindMul[i] = 1.04f + nextRand() * 0.38f
                            pSwayAmp[i] = (13f + nextRand() * 16f) * d
                            pSwaySpd[i] = 0.68f + nextRand() * 0.55f
                            pRotSpd[i] = (if (nextRand() > 0.5f) 1f else -1f) * (20f + nextRand() * 36f)
                            pFlipSpd[i] = 1.55f + nextRand() * 2.0f
                            pAlpha[i] = 0.66f + nextRand() * 0.28f
                        }
                        else -> {
                            pSz[i] = (11.2f + nextRand() * 4.4f) * d
                            pVy[i] = (13f + nextRand() * 10f) * d
                            pWindMul[i] = 0.86f + nextRand() * 0.32f
                            pSwayAmp[i] = (11f + nextRand() * 13f) * d
                            pSwaySpd[i] = 0.50f + nextRand() * 0.42f
                            pRotSpd[i] = (if (nextRand() > 0.5f) 1f else -1f) * (18f + nextRand() * 28f)
                            pFlipSpd[i] = 0.85f + nextRand() * 1.15f
                            pAlpha[i] = 0.58f + nextRand() * 0.30f
                        }
                    }
                }
            }
            for (i in 0 until windCount) {
                wProgress[i] = i * 0.32f
                wSpd[i] = 0.14f + i * 0.025f
                wBaseY[i] = insetTop.toFloat() + h * (0.12f + i * 0.17f)
                wAmp[i] = (14f + i * 4.5f) * d
                wPhase[i] = i * 1.9f
                wLen[i] = w * (0.34f + i * 0.05f)
            }
            for (i in 0 until starCount) {
                stX[i] = nextRand() * w
                stY[i] = insetTop.toFloat() + nextRand() * Math.min(h * 0.32f, 240f * d)
                stR[i] = (0.55f + nextRand() * 0.65f) * d
                stPhase[i] = nextRand() * 6.283f
                stSpd[i] = 0.60f + nextRand() * 1.10f
            }
            inited = true
        }

        private val ticker = object : Runnable {
            override fun run() {
                if (!running) return
                val now = SystemClock.uptimeMillis()
                val diff = now - lastMs
                if (diff < 12L) {
                    postOnAnimation(this)
                    return
                }
                val dt = (diff / 1000f).coerceIn(0.001f, 0.05f)
                lastMs = now
                elapsed += dt
                if (elapsed > 3600f) elapsed -= 3600f
                val w = width.toFloat()
                val h = height.toFloat()
                if (inited && w > 0f && h > 0f) {
                    val d = resources.displayMetrics.density
                    val storm = sakStorm
                    // Organic breathing spring breeze: calm float -> soft sweeping gust -> calm float
                    val gust = (0.5f + 0.5f * fastSin(elapsed * 0.44f)) * (0.5f + 0.5f * fastSin(elapsed * 0.20f + 1.1f))
                    curGust = gust
                    val windX = (if (storm) (34f + 56f * gust) else (14f + 28f * gust)) * d
                    val liftMul = (1.0f - gust * 0.25f) * (if (storm) 1.30f else 1.0f)
                    val rotMul = (1.0f + gust * 0.55f) * (if (storm) 1.35f else 1.0f)
                    val cnt = activeCount()

                    if (!fg) {
                        for (i in 0 until cnt) {
                            pY[i] += pVy[i] * liftMul * dt
                            pX[i] += windX * pWindMul[i] * dt
                            if (pRotSpd[i] != 0f) pRot[i] = (pRot[i] + pRotSpd[i] * rotMul * dt) % 360f
                            if (pFlipSpd[i] != 0f) pFlip[i] = (pFlip[i] + pFlipSpd[i] * (1f + gust * 0.4f) * dt) % 6.283185f
                            val pad = pSz[i] * 1.5f
                            if (pY[i] > h + pad) {
                                respawnBackPetal(i, w, d)
                            }
                            if (pX[i] > w + pad) pX[i] -= w + pad * 2f
                            else if (pX[i] < -pad) pX[i] += w + pad * 2f
                        }
                        val wMul = (1.0f + gust * 0.95f) * (if (storm) 1.45f else 1.0f)
                        for (i in 0 until windCount) {
                            wProgress[i] += wSpd[i] * wMul * dt
                            if (wProgress[i] > 1.55f) {
                                wProgress[i] = -0.35f - nextRand() * 0.45f
                                wBaseY[i] = insetTop.toFloat() + h * (0.10f + nextRand() * 0.56f)
                            }
                        }
                    } else {
                        // Live bottom-bar landing, resting, rustling & gust-takeoff physics!
                        val navVisible = screen == 0 && (navHost?.height ?: 0) > 0
                        val navY = if (navVisible) (navHost?.top ?: h).toFloat() + 2.2f * d else -1f
                        val maxLanded = if (storm) 14 else 9
                        var landedNow = 0
                        for (i in 0 until cnt) if (pState[i] == 1) landedNow++

                        for (i in 0 until cnt) {
                            val kv = pKind[i]
                            if (kv != 0) {
                                // Bokeh orb
                                pY[i] += pVy[i] * dt
                                pX[i] += windX * pWindMul[i] * dt
                                val pad = pSz[i] * 1.5f
                                if (pY[i] > h + pad) {
                                    pY[i] = -pad
                                    pX[i] = ((pX[i] + w * 0.37f + i * 23f) % w + w) % w
                                }
                                if (pX[i] > w + pad) pX[i] -= w + pad * 2f
                                continue
                            }

                            when (pState[i]) {
                                0 -> { // AIRBORNE: drifting down through the spring breeze
                                    pY[i] += pVy[i] * liftMul * dt
                                    pX[i] += windX * pWindMul[i] * dt
                                    pRot[i] = (pRot[i] + pRotSpd[i] * rotMul * dt) % 360f
                                    pFlip[i] = (pFlip[i] + pFlipSpd[i] * (1f + gust * 0.35f) * dt) % 6.283185f

                                    val dx = fastSin(elapsed * pSwaySpd[i] + pPhase[i]) * pSwayAmp[i]
                                    val screenX = pX[i] + dx
                                    // Physically land on top edge of the bottom navigation bar (clear of the center + FAB!)
                                    if (navY > 0f && landedNow < maxLanded &&
                                        pY[i] >= navY - 4f * d && pY[i] <= navY + 14f * d &&
                                        screenX > 10f * d && screenX < w - 10f * d &&
                                        Math.abs(screenX - w * 0.5f) > 34f * d
                                    ) {
                                        pState[i] = 1
                                        pLandX[i] = screenX
                                        pLandY[i] = navY + (nextRand() - 0.40f) * 2.8f * d
                                        pLandTimer[i] = 0f
                                        pLandDur[i] = 4.2f + nextRand() * 5.0f
                                        pRestRot[i] = (nextRand() - 0.5f) * 34f
                                        pSlideVx[i] = windX * 0.24f
                                        landedNow++
                                    } else {
                                        val pad = pSz[i] * 1.5f
                                        if (pY[i] > h + pad) {
                                            // Respawn cleanly from the upper sky / cherry canopy zone
                                            pY[i] = -pad
                                            pX[i] = if (nextRand() < 0.65f) w * (0.28f + nextRand() * 0.72f) else nextRand() * w
                                        }
                                        if (pX[i] > w + pad) pX[i] -= w + pad * 2f
                                        else if (pX[i] < -pad) pX[i] += w + pad * 2f
                                    }
                                }
                                1 -> { // RESTING LIVE ON THE BOTTOM BAR: settles with friction, rustles in breeze, lifts off in gusts!
                                    if (!navVisible) {
                                        // Screen changed away from main tabs -> sweep smoothly back into air
                                        pState[i] = 0
                                        pX[i] = pLandX[i]
                                        pY[i] = pLandY[i]
                                    } else {
                                        pLandTimer[i] += dt
                                        // Keep pinned vertically even if bar inset adjusts
                                        pLandY[i] += (navY - pLandY[i]) * Math.min(1f, 3f * dt)
                                        // Touchdown friction slide
                                        pSlideVx[i] *= (1f - 5.5f * dt).coerceIn(0.6f, 0.99f)
                                        pLandX[i] += pSlideVx[i] * dt
                                        // Smoothly ease angle flat onto the bar
                                        var dRot = pRestRot[i] - pRot[i]
                                        while (dRot > 180f) dRot -= 360f
                                        while (dRot < -180f) dRot += 360f
                                        pRot[i] += dRot * Math.min(1f, 8f * dt)

                                        // Lift back up into the wind when rest time ends OR a strong gust catches it!
                                        val gustLift = gust > 0.76f && pLandTimer[i] > 2.4f && nextRand() < (dt * 1.6f)
                                        if (pLandTimer[i] >= pLandDur[i] || gustLift || pLandX[i] > w - 8f * d) {
                                            pState[i] = 2
                                            pLandTimer[i] = 0f
                                            pSlideVx[i] = windX * (0.95f + nextRand() * 0.55f)
                                            pLiftVy[i] = -(22f + nextRand() * 24f) * d
                                        }
                                    }
                                }
                                else -> { // 2 = LIFTING OFF INTO THE BREEZE!
                                    pLandTimer[i] += dt
                                    pLandX[i] += pSlideVx[i] * dt
                                    pLandY[i] += pLiftVy[i] * dt
                                    pLiftVy[i] += 14f * d * dt // gentle upward arc curving into wind
                                    pRot[i] = (pRot[i] + pRotSpd[i] * 1.4f * dt) % 360f
                                    pFlip[i] = (pFlip[i] + pFlipSpd[i] * 1.5f * dt) % 6.283185f
                                    if (pLandTimer[i] > 1.15f || pLandX[i] > w + pSz[i] * 2f) {
                                        pState[i] = 0
                                        pY[i] = -pSz[i] * 1.5f
                                        pX[i] = w * (0.20f + nextRand() * 0.80f)
                                    }
                                }
                            }
                        }
                    }
                }
                invalidate()
                postOnAnimation(this)
            }
        }

        fun setActive(on: Boolean) {
            if (on) {
                visibility = View.VISIBLE
                if (!inited && width > 0 && height > 0) seedParticles(width, height)
                if (!running) {
                    running = true
                    lastMs = SystemClock.uptimeMillis()
                    postOnAnimation(ticker)
                }
            } else {
                running = false
                removeCallbacks(ticker)
                visibility = View.GONE
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0 && (running || visibility == View.VISIBLE)) seedParticles(w, h)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            running = false
            removeCallbacks(ticker)
        }

        // Draws one silky twilight sakura mist veil via 14x2 GPU vertex mesh (0 alloc, 0 trig)
        private fun drawMistVeil(
            c: Canvas, bmp: Bitmap, w: Float, topFade: Float,
            baseY: Float, ribbonH: Float, driftSpd: Float, waveFreq: Float,
            ampY: Float, foldX: Float, phaseOff: Float, maxAlpha: Float
        ) {
            val cols1 = mCols + 1
            val xStart = -w * 0.08f
            val xSpan = w * 1.16f
            val t = elapsed
            for (col in 0..mCols) {
                val u = col.toFloat() / mCols.toFloat()
                val baseX = xStart + u * xSpan
                val wBot = fastSin(u * waveFreq - t * driftSpd + phaseOff) * ampY +
                        fastSin(u * (waveFreq * 1.7f) + t * (driftSpd * 0.5f) + phaseOff * 1.5f) * (ampY * 0.38f)
                val wTop = fastSin(u * waveFreq - t * driftSpd + phaseOff - 0.8f) * (ampY * 0.68f)
                val fxBot = fastSin(u * (waveFreq * 1.1f) - t * (driftSpd * 0.65f) + phaseOff) * foldX
                val fxTop = fastSin(u * (waveFreq * 1.1f) - t * (driftSpd * 0.65f) + phaseOff + 0.85f) * (foldX * 0.68f)
                val localH = ribbonH * (0.82f + 0.24f * (0.5f + 0.5f * fastSin(u * 4.2f + t * 0.5f + phaseOff)))
                val y2 = baseY + wBot
                val y1 = y2 - localH * 0.50f + (wTop - wBot) * 0.36f
                val y0 = y2 - localH + (wTop - wBot) * 0.50f

                val i0 = col
                val i1 = cols1 + col
                val i2 = cols1 * 2 + col
                mVerts[i0 * 2] = baseX + fxTop
                mVerts[i0 * 2 + 1] = y0
                mVerts[i1 * 2] = baseX + (fxBot + fxTop) * 0.5f
                mVerts[i1 * 2 + 1] = y1
                mVerts[i2 * 2] = baseX + fxBot
                mVerts[i2 * 2 + 1] = y2

                val breath = 0.44f + 0.56f * (0.5f + 0.5f * fastSin(u * 5.0f - t * (driftSpd * 0.85f) + phaseOff))
                val env = mEdgeEnv[col] * topFade * breath * maxAlpha
                val a2 = (env * 228f).toInt().coerceIn(0, 210)
                val a1 = (env * 0.82f * 228f).toInt().coerceIn(0, 185)
                val a0 = (env * 0.40f * 228f).toInt().coerceIn(0, 110)
                mColors[i0] = (a0 shl 24) or 0xFFFFFF
                mColors[i1] = (a1 shl 24) or 0xFFFFFF
                mColors[i2] = (a2 shl 24) or 0xFFFFFF
            }
            mistP.alpha = 255
            c.drawBitmapMesh(bmp, mCols, mRows, mVerts, 0, mColors, 0, mistP)
        }

        // Draws the 3-piece articulated, moody night-lit Yozakura Cherry Tree on the right side (100% clear of Total Balance! 3 GPU draws, 0 alloc, 0 trig)
        private fun drawSwayingCanopy(c: Canvas, w: Float, d: Float, topFade: Float) {
            val mainBmp = SakuraCanopyAtlas.rightMain ?: return
            val droopBmp = SakuraCanopyAtlas.rightDroop ?: return
            val tipBmp = SakuraCanopyAtlas.rightTip ?: return

            val storm = sakStorm
            val gust = curGust
            val ampMul = if (storm) 1.50f else 1.0f
            val yAnchor = insetTop.toFloat() - scrollShift * 0.34f
            val s = SakuraCanopyAtlas.scaleS
            val treeScale = (w / (370f * d)).coerceIn(0.86f, 1.12f) * (d / s)

            // Smooth hierarchical wind sway angles (outer twigs sway wider & lag behind main bough like real wood!)
            val mainAng = (-0.4f + gust * 2.0f + fastSin(elapsed * 0.85f) * 0.65f) * ampMul
            val droopAng = (-0.7f + gust * 3.4f + fastSin(elapsed * 1.15f - 0.6f) * 1.35f) * ampMul
            val tipAng = (-0.9f + gust * 4.8f + fastSin(elapsed * 1.55f - 1.1f) * 1.80f) * ampMul

            canopyP.alpha = (topFade * 212f).toInt().coerceIn(0, 216)

            // Anchored cleanly at upper-right corner so Total Balance on the left stays 100% unobstructed & razor-sharp
            val rootX = w + 4f * d
            val rootY = yAnchor + 6f * d
            c.save()
            c.translate(rootX, rootY)
            c.rotate(mainAng)
            c.scale(treeScale, treeScale)

            // 1. Slender weeping shidare-zakura branch (pivots pixel-perfectly from right-mid fork with delayed spring sway)
            c.save()
            c.translate(-56f * s, 14f * s)
            c.rotate(droopAng - mainAng * 0.45f)
            c.drawBitmap(droopBmp, -SakuraCanopyAtlas.droopPx, -SakuraCanopyAtlas.droopPy, canopyP)
            c.restore()

            // 2. Airy outer tip twig (pivots from outer end high above header text, flutters sensitively in gusts)
            c.save()
            c.translate(-126f * s, 18f * s)
            c.rotate(tipAng - mainAng * 0.50f)
            c.drawBitmap(tipBmp, -SakuraCanopyAtlas.tipPx, -SakuraCanopyAtlas.tipPy, canopyP)
            c.restore()

            // 3. Primary gnarled arching cherry bough + delicate night-lit blossom bouquets
            c.drawBitmap(mainBmp, -SakuraCanopyAtlas.mainPx, -SakuraCanopyAtlas.mainPy, canopyP)
            c.restore()
        }

        // Draws 4 whisper-thin curving spring breeze streamlines so the user literally FEELS the wind gliding past (0 alloc, 0 trig)
        private fun drawWindStreams(c: Canvas, w: Float, d: Float) {
            val storm = sakStorm
            val gustBoost = 0.45f + 0.55f * curGust
            val yShift = scrollShift * 0.08f
            windP.strokeWidth = (if (storm) 1.45f else 1.15f) * d
            for (i in 0 until windCount) {
                val prog = wProgress[i]
                if (prog < -0.25f || prog > 1.35f) continue
                val env = fastSin(((prog + 0.25f) / 1.60f).coerceIn(0f, 1f) * 3.14159f)
                val al = (env * gustBoost * (if (storm) 46f else 30f)).toInt().coerceIn(0, 56)
                if (al < 3) continue
                val headX = prog * (w + wLen[i]) - wLen[i] * 0.35f
                val tailX = headX - wLen[i]
                val by = wBaseY[i] - yShift
                windPath.reset()
                val segs = 10
                for (s in 0..segs) {
                    val f = s.toFloat() / segs.toFloat()
                    val sx = tailX + (headX - tailX) * f
                    val sy = by + f * 18f * d + fastSin(f * 5.2f + wPhase[i] + elapsed * 0.8f) * wAmp[i] * (0.4f + 0.6f * f)
                    if (s == 0) windPath.moveTo(sx, sy) else windPath.lineTo(sx, sy)
                }
                windP.color = (al shl 24) or if (i % 2 == 0) 0xFBCFE8 else 0xE0E7FF
                c.drawPath(windPath, windP)
            }
        }

        override fun onDraw(c: Canvas) {
            if (!inited) return
            val w = width.toFloat()
            val h = height.toFloat()
            val d = resources.displayMetrics.density

            if (!fg) {
                val topFade = (1f - (scrollShift / (280f * d))).coerceIn(0f, 1f)
                if (topFade > 0.02f) {
                    // 1. Soft twilight sakura & indigo mist veils
                    val vp = SakuraMistAtlas.veilPink
                    val vi = SakuraMistAtlas.veilIndigo
                    val yAnchor = insetTop.toFloat() - scrollShift * 0.14f
                    if (vi != null) {
                        drawMistVeil(
                            c, vi, w, topFade,
                            baseY = yAnchor + 150f * d,
                            ribbonH = 132f * d,
                            driftSpd = 0.42f,
                            waveFreq = 4.2f,
                            ampY = 16f * d,
                            foldX = 16f * d,
                            phaseOff = 2.4f,
                            maxAlpha = 0.46f
                        )
                    }
                    if (vp != null) {
                        drawMistVeil(
                            c, vp, w, topFade,
                            baseY = yAnchor + 170f * d,
                            ribbonH = 118f * d,
                            driftSpd = 0.56f,
                            waveFreq = 4.8f,
                            ampY = 14f * d,
                            foldX = 14f * d,
                            phaseOff = 0.4f,
                            maxAlpha = 0.40f
                        )
                    }

                    // 2. Calm twinkling spring twilight stars
                    val starShift = scrollShift * 0.04f
                    for (i in 0 until starCount) {
                        val syPos = stY[i] - starShift
                        if (syPos < -4f) continue
                        val tw = 0.25f + 0.75f * (0.5f + 0.5f * fastSin(elapsed * stSpd[i] + stPhase[i]))
                        val a = (tw * topFade * 140f).toInt().coerceIn(14, 155)
                        starP.color = (a shl 24) or if (i % 3 == 0) 0xFBCFE8 else 0xEEF2FF
                        c.drawCircle(stX[i], syPos, stR[i], starP)
                    }

                    // 3. LIVING ARTICULATED WIND-SWAYING YOZAKURA CHERRY TREE CANOPY!
                    drawSwayingCanopy(c, w, d, topFade)
                }

                // 4. Whisper-thin breeze streamlines across the screen
                drawWindStreams(c, w, d)
            }

            // 5. Rich multi-depth authentic notched Sakura petals, spinning 5-petal mini blossoms & live bottom-bar landing petals
            val spPearl = SakuraSpriteAtlas.petalPearl ?: return
            val spSoft = SakuraSpriteAtlas.petalSoft ?: return
            val spDeep = SakuraSpriteAtlas.petalDeep ?: return
            val spTiny = SakuraSpriteAtlas.petalTiny ?: return
            val spBlos = SakuraSpriteAtlas.blossomMini ?: return
            val bkSak = SakuraSpriteAtlas.sakuraBokeh ?: return
            val bkMoon = SakuraSpriteAtlas.moonBokeh ?: return

            val cnt = activeCount()
            val stormMul = if (sakStorm) 1.08f else 1.0f
            for (i in 0 until cnt) {
                val kv = pKind[i]
                val s = pSz[i]

                if (fg) {
                    if (kv != 0) {
                        // Foreground soft bokeh orb
                        val dx = fastSin(elapsed * pSwaySpd[i] + pPhase[i]) * pSwayAmp[i]
                        val half = s * 0.5f
                        var px = pX[i] + dx
                        if (px < -s) px += w + s * 2f
                        else if (px > w + s) px -= w + s * 2f
                        var py = (pY[i] - scrollShift * 0.16f) % (h + s * 2f)
                        if (py < -s) py += h + s * 2f
                        spriteP.alpha = (pAlpha[i] * stormMul * 255f).toInt().coerceIn(8, 66)
                        dst.set(px - half, py - half, px + half, py + half)
                        c.drawBitmap(if (kv == 1) bkSak else bkMoon, null, dst, spriteP)
                        continue
                    }

                    val bmp = when (pHue[i]) { 0 -> spPearl; 1 -> spSoft; else -> spDeep }
                    when (pState[i]) {
                        0 -> { // Airborne foreground petal drifting toward the bottom bar
                            val dx = fastSin(elapsed * pSwaySpd[i] + pPhase[i]) * pSwayAmp[i]
                            var px = pX[i] + dx
                            if (px < -s) px += w + s * 2f
                            else if (px > w + s) px -= w + s * 2f
                            val py = pY[i]
                            val flipW = fastSin(pFlip[i])
                            val scaleY = 0.28f + 0.72f * Math.abs(flipW)
                            val hw = s * 0.58f
                            val hh = hw * (20f / 26f) * scaleY
                            // Softly brightens as it descends near the bottom bar to land crisply!
                            val nearBar = ((py - h * 0.72f) / (h * 0.20f)).coerceIn(0f, 1f)
                            val al = (pAlpha[i] + nearBar * 0.45f) * stormMul
                            spriteP.alpha = (al * 255f).toInt().coerceIn(32, 230)
                            c.save()
                            c.rotate(pRot[i], px, py)
                            dst.set(px - hw, py - hh, px + hw, py + hh)
                            c.drawBitmap(bmp, null, dst, spriteP)
                            c.restore()
                        }
                        1 -> { // PHYSICALLY RESTING ON THE BOTTOM BAR (rustles gently when wind gusts!)
                            val rustle = if (curGust > 0.52f) fastSin(elapsed * 14f + pPhase[i]) * (curGust - 0.52f) else 0f
                            val px = pLandX[i] + rustle * 2.0f * d
                            val py = pLandY[i] - Math.abs(rustle) * 1.1f * d
                            val rotDeg = pRot[i] + rustle * 9f
                            val hw = s * 0.54f
                            val hh = hw * (20f / 26f) * 0.58f
                            spriteP.alpha = 228
                            c.save()
                            c.rotate(rotDeg, px, py)
                            dst.set(px - hw, py - hh, px + hw, py + hh)
                            c.drawBitmap(bmp, null, dst, spriteP)
                            c.restore()
                        }
                        else -> { // 2 = LIFTING OFF THE BAR INTO THE WIND!
                            val u = (pLandTimer[i] / 1.15f).coerceIn(0f, 1f)
                            val fade = (1f - u) * (1f - u * 0.35f)
                            val flipW = fastSin(pFlip[i])
                            val scaleY = 0.32f + 0.68f * Math.abs(flipW)
                            val hw = s * 0.56f
                            val hh = hw * (20f / 26f) * scaleY
                            spriteP.alpha = (fade * 225f).toInt().coerceIn(0, 228)
                            c.save()
                            c.rotate(pRot[i], pLandX[i], pLandY[i])
                            dst.set(pLandX[i] - hw, pLandY[i] - hh, pLandX[i] + hw, pLandY[i] + hh)
                            c.drawBitmap(bmp, null, dst, spriteP)
                            c.restore()
                        }
                    }
                } else {
                    // Back-layer multi-depth falling Sakura petals & spinning 5-petal mini blossoms
                    val dx = fastSin(elapsed * pSwaySpd[i] + pPhase[i]) * pSwayAmp[i]
                    val paraY = when (kv) {
                        0 -> scrollShift * 0.04f
                        1 -> scrollShift * 0.10f
                        2 -> scrollShift * 0.14f
                        else -> scrollShift * 0.12f
                    }
                    var px = pX[i] + dx
                    if (px < -s) px += w + s * 2f
                    else if (px > w + s) px -= w + s * 2f
                    var py = (pY[i] - paraY) % (h + s * 2f)
                    if (py < -s) py += h + s * 2f

                    if (kv == 3) {
                        val flipW = fastSin(pFlip[i])
                        val half = s * 0.5f
                        val halfY = half * (0.68f + 0.32f * Math.abs(flipW))
                        spriteP.alpha = (pAlpha[i] * stormMul * 255f).toInt().coerceIn(30, 232)
                        c.save()
                        c.rotate(pRot[i], px, py)
                        dst.set(px - half, py - halfY, px + half, py + halfY)
                        c.drawBitmap(spBlos, null, dst, spriteP)
                        c.restore()
                    } else {
                        val flipW = fastSin(pFlip[i])
                        val scaleY = 0.28f + 0.72f * Math.abs(flipW)
                        val hw = s * 0.58f
                        val hh = hw * (20f / 26f) * scaleY
                        val glint = 0.78f + 0.26f * Math.abs(flipW)
                        spriteP.alpha = (pAlpha[i] * stormMul * glint * 255f).toInt().coerceIn(18, 240)
                        val bmp = if (kv == 0) spTiny else when (pHue[i]) {
                            0 -> spPearl
                            1 -> spSoft
                            else -> spDeep
                        }
                        c.save()
                        c.rotate(pRot[i], px, py)
                        dst.set(px - hw, py - hh, px + hw, py + hh)
                        c.drawBitmap(bmp, null, dst, spriteP)
                        c.restore()
                    }
                }
            }
        }
    }

    // Minimalist authentic 5-petal notched Sakura blossom vector icon (EVEN_ODD center cutout, precomputed in onSizeChanged, 0 alloc)
    private fun sakuraIcon(tint: Int = 0xFFFFB7C5.toInt()): View = object : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.FILL
        }
        private val path = Path().apply { fillType = Path.FillType.EVEN_ODD }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            path.reset()
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = Math.min(cx, cy) * 0.92f
            val mat = android.graphics.Matrix()
            val one = Path().apply {
                moveTo(0f, -r * 0.14f)
                cubicTo(-r * 0.44f, -r * 0.28f, -r * 0.46f, -r * 0.80f, -r * 0.14f, -r * 0.98f)
                lineTo(0f, -r * 0.78f)
                lineTo(r * 0.14f, -r * 0.98f)
                cubicTo(r * 0.46f, -r * 0.80f, r * 0.44f, -r * 0.28f, 0f, -r * 0.14f)
                close()
            }
            val tmp = Path()
            for (i in 0 until 5) {
                tmp.set(one)
                mat.reset()
                mat.postRotate(i * 72f)
                mat.postTranslate(cx, cy)
                tmp.transform(mat)
                path.addPath(tmp)
            }
            path.addCircle(cx, cy, r * 0.16f, Path.Direction.CW)
        }

        override fun onDraw(c: Canvas) = c.drawPath(path, p)
    }

    // ---------- Perseid Meteor Shower theme engine (Astronomical Deep-Space OLED: Milky Way Dust Band, Perseus Radiant Constellation, Real Perspective Meteors & Bolide Ionization Trains — 0 alloc onDraw, API 26+) ----------

    // Pre-rounded top-right deep-space nebula cyan-indigo shimmer & pinpoint stars for cards (DST_IN -> 0 clipPath)
    private object PerseidGlowAtlas {
        private var cachedD = -1f
        private val byRad = HashMap<Int, Bitmap>()

        fun corner(d: Float, radiusPx: Float): Bitmap {
            if (cachedD != d) {
                cachedD = d
                byRad.clear()
            }
            val key = Math.round(radiusPx).coerceAtLeast(0)
            byRad[key]?.let { if (!it.isRecycled) return it }

            val w = (104f * d).toInt().coerceIn(96, 360)
            val h = (48f * d).toInt().coerceIn(48, 176)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val wf = w.toFloat()
            val hf = h.toFloat()

            // 1. Subtle deep-space aurora-cyan & nebula-indigo corner luminescence
            c.save()
            c.scale(1.48f, 0.80f, wf * 0.92f, hf * 0.08f)
            p.shader = RadialGradient(
                wf * 0.92f, hf * 0.08f, wf * 0.64f,
                intArrayOf(0x2838BDF8, 0x154F46E5, 0x061E1B4B, 0x00000000),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.92f, hf * 0.08f, wf * 0.64f, p)
            c.restore()

            // 2. Whisper-subtle Perseid magnesium-emerald edge tint
            c.save()
            c.scale(1.28f, 0.68f, wf * 0.64f, hf * 0.02f)
            p.shader = RadialGradient(
                wf * 0.64f, hf * 0.02f, wf * 0.36f,
                intArrayOf(0x162DD4BF, 0x080EA5E9, 0x00000000),
                floatArrayOf(0f, 0.54f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(wf * 0.64f, hf * 0.02f, wf * 0.36f, p)
            c.restore()

            // 3. Delicate pinpoint astronomical stars + faint stardust
            p.shader = null
            fun drawStar(gx: Float, gy: Float, r: Float, alpha: Int, col: Int) {
                p.color = ((alpha * 0.32f).toInt() shl 24) or col
                c.drawCircle(gx, gy, r * 0.58f, p)
                val path = Path().apply {
                    moveTo(gx, gy - r)
                    quadTo(gx, gy, gx + r, gy)
                    quadTo(gx, gy, gx, gy + r)
                    quadTo(gx, gy, gx - r, gy)
                    quadTo(gx, gy, gx, gy - r)
                    close()
                }
                p.color = (alpha shl 24) or col
                c.drawPath(path, p)
            }
            drawStar(wf - 13f * d, 11f * d, 3.8f * d, 195, 0xE0F2FE)
            drawStar(wf - 28f * d, 17f * d, 2.3f * d, 145, 0x99F6E4)
            drawStar(wf - 9.5f * d, 24f * d, 2.0f * d, 125, 0xC7D2FE)

            val rnd = java.util.Random(20270812L)
            for (i in 0 until 14) {
                val u = rnd.nextFloat() * rnd.nextFloat()
                val v = rnd.nextFloat() * rnd.nextFloat()
                val px = wf - u * wf * 0.84f
                val py = v * hf * 0.82f
                val al = ((1f - (u + v) * 0.55f) * 140f).toInt().coerceIn(18, 145)
                p.color = (al shl 24) or if (i % 3 == 0) 0xBAE6FD else 0xF8FAFC
                c.drawCircle(px, py, (0.42f + rnd.nextFloat() * 0.65f) * d, p)
            }

            if (key > 0) {
                val r = Math.min(key.toFloat(), Math.min(wf * 0.9f, hf * 0.9f))
                val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val mc = Canvas(mask)
                val mp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
                mc.drawRoundRect(RectF(-r * 2f, 0f, wf, hf + r * 2f), r, r, mp)
                val xfer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                }
                c.drawBitmap(mask, 0f, 0f, xfer)
                mask.recycle()
            }
            byRad[key] = b
            return b
        }
    }

    // Pre-baked high-DPI Perseid spectral meteor streaks (emerald green / ionized cyan / multi-color green-to-gold bolide), optical glint heads, 4-color live jewel star sprites & emerald ionization train (~112 KB RAM, 0 alloc onDraw)
    private object PerseidSpriteAtlas {
        var streakGreen: Bitmap? = null     // Iconic Perseid magnesium-oxygen emerald green -> mint -> blinding white head
        var streakCyan: Bitmap? = null      // Ionized turquoise-cyan -> ice-white Perseid streak
        var streakBolide: Bitmap? = null    // Multi-spectral Perseid fireball: emerald green tail -> blazing gold mid -> diamond white head!
        var headGreenGlint: Bitmap? = null  // Incandescent white-emerald coma + delicate 4-point optical diffraction glint
        var headGoldGlint: Bitmap? = null   // Incandescent white-gold bolide coma + delicate 4-point optical diffraction glint
        var trainMist: Bitmap? = null       // Ghostly glowing 557.7nm oxygen emerald-green persistent ionization train
        var starSprites: Array<Bitmap>? = null // 4 crisp high-DPI jewel star sprites (sapphire, diamond white, warm cream, amber gold)

        private fun bakeMultiStreak(tailCol: Int, midCol: Int, frontCol: Int): Bitmap {
            val w = 224
            val h = 28
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val wf = w.toFloat()
            val cy = h * 0.5f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val tRgb = tailCol and 0x00FFFFFF
            val mRgb = midCol and 0x00FFFFFF
            val fRgb = frontCol and 0x00FFFFFF

            // 1. Wide luminous atmospheric plasma halo (true Perseid green/cyan/gold aura, zero hard cutoff)
            val halo = Path().apply {
                moveTo(0f, cy)
                quadTo(wf * 0.56f, cy - 6.6f, wf - 8.0f, cy - 11.4f)
                quadTo(wf - 0.5f, cy, wf - 8.0f, cy + 11.4f)
                quadTo(wf * 0.56f, cy + 6.6f, 0f, cy)
                close()
            }
            p.shader = LinearGradient(
                0f, cy, wf, cy,
                intArrayOf(tRgb, tRgb or 0x26000000, mRgb or 0x5C000000, fRgb or 0x7A000000, fRgb),
                floatArrayOf(0f, 0.28f, 0.64f, 0.93f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawPath(halo, p)

            // 2. Vivid spectral plasma sheath (tail -> mid -> incandescent front)
            val sheath = Path().apply {
                moveTo(wf * 0.03f, cy)
                quadTo(wf * 0.60f, cy - 2.9f, wf - 5.8f, cy - 4.8f)
                quadTo(wf - 0.8f, cy, wf - 5.8f, cy + 4.8f)
                quadTo(wf * 0.60f, cy + 2.9f, wf * 0.03f, cy)
                close()
            }
            p.shader = LinearGradient(
                wf * 0.03f, cy, wf, cy,
                intArrayOf(tRgb, tRgb or 0x48000000, mRgb or 0xC4000000.toInt(), fRgb or 0xF5000000.toInt(), 0xFFFFFFFF.toInt()),
                floatArrayOf(0f, 0.26f, 0.62f, 0.90f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawPath(sheath, p)

            // 3. Razor-sharp blinding pure-white incandescent filament needle
            val needle = Path().apply {
                moveTo(wf * 0.14f, cy)
                quadTo(wf * 0.66f, cy - 1.05f, wf - 4.0f, cy - 1.75f)
                quadTo(wf - 1.0f, cy, wf - 4.0f, cy + 1.75f)
                quadTo(wf * 0.66f, cy + 1.05f, wf * 0.14f, cy)
                close()
            }
            p.shader = LinearGradient(
                wf * 0.14f, cy, wf - 1.0f, cy,
                intArrayOf(0x00FFFFFF, 0x62FFFFFF, 0xE6FFFFFF.toInt(), 0xFFFFFFFF.toInt()),
                floatArrayOf(0f, 0.34f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawPath(needle, p)

            // 4. Superheated pinpoint leading meteoroid core
            p.shader = null
            p.color = 0xFFFFFFFF.toInt()
            c.drawCircle(wf - 3.2f, cy, 2.25f, p)
            return b
        }

        private fun bakeGlintHead(midCol: Int, outerCol: Int): Bitmap {
            val size = 36
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val cx = size * 0.5f
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                cx, cx, cx,
                intArrayOf(0xFFFFFFFF.toInt(), midCol, outerCol, outerCol and 0x00FFFFFF),
                floatArrayOf(0f, 0.24f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cx, cx, p)
            // Crisp 4-point optical star-diffraction cross (blooms dramatically during bolide flares!)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.1f
            p.shader = LinearGradient(
                1.5f, cx, size - 1.5f, cx,
                intArrayOf(0x00FFFFFF, 0xC0FFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawLine(1.5f, cx, size - 1.5f, cx, p)
            p.shader = LinearGradient(
                cx, 1.5f, cx, size - 1.5f,
                intArrayOf(0x00FFFFFF, 0xC0FFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawLine(cx, 1.5f, cx, size - 1.5f, p)
            return b
        }

        private fun bakeJewelStar(tintCol: Int): Bitmap {
            val size = 36
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val cx = size * 0.5f
            val rgb = tintCol and 0x00FFFFFF
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            // Soft chromatic atmospheric halo + pinpoint diamond core
            p.shader = RadialGradient(
                cx, cx, cx * 0.88f,
                intArrayOf(0xFFFFFFFF.toInt(), rgb or 0xD8000000.toInt(), rgb or 0x46000000, rgb or 0x10000000, rgb),
                floatArrayOf(0f, 0.14f, 0.34f, 0.64f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cx, cx * 0.88f, p)
            // Delicate razor-thin 4-point star sparkle rays
            p.style = Paint.Style.STROKE
            p.strokeWidth = 0.9f
            p.shader = LinearGradient(
                3f, cx, size - 3f, cx,
                intArrayOf(rgb, 0xAAFFFFFF.toInt(), rgb),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawLine(3f, cx, size - 3f, cx, p)
            p.shader = LinearGradient(
                cx, 3f, cx, size - 3f,
                intArrayOf(rgb, 0xAAFFFFFF.toInt(), rgb),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawLine(cx, 3f, cx, size - 3f, p)
            return b
        }

        fun ensure() {
            if (streakGreen != null) return
            // Authentic Perseid atomic emission spectra (magnesium 518nm + oxygen 557.7nm green + sodium 589nm gold)
            streakGreen = bakeMultiStreak(0xFF00E676.toInt(), 0xFF34D399.toInt(), 0xFFA7F3D0.toInt())
            streakCyan = bakeMultiStreak(0xFF06B6D4.toInt(), 0xFF38BDF8.toInt(), 0xFFCFFAFE.toInt())
            streakBolide = bakeMultiStreak(0xFF10B981.toInt(), 0xFFFBBF24.toInt(), 0xFFFEF08A.toInt())

            headGreenGlint = bakeGlintHead(0xDCE6FFF5.toInt(), 0x5A10B981)
            headGoldGlint = bakeGlintHead(0xDCFEF3C7.toInt(), 0x5CF59E0B)

            starSprites = arrayOf(
                bakeJewelStar(0xFF8CC8FF.toInt()), // Sapphire blue-white (Rigel / Vega)
                bakeJewelStar(0xFFFFFFFF.toInt()), // Pure diamond white (Deneb / Altair)
                bakeJewelStar(0xFFFFF2D6.toInt()), // Warm ivory (Polaris / Procyon)
                bakeJewelStar(0xFFFFCA7A.toInt())  // Amber gold (Capella / Arcturus)
            )

            // Ghostly luminous emerald-green persistent ionization train (557.7nm forbidden oxygen line!)
            run {
                val w = 128
                val h = 14
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                val wf = w.toFloat()
                val hf = h.toFloat()
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = LinearGradient(
                    0f, 0f, wf, 0f,
                    intArrayOf(0x0010B981, 0x3834D399, 0x666EE7B7, 0x44A7F3D0, 0x0010B981),
                    floatArrayOf(0f, 0.24f, 0.56f, 0.84f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, wf, hf, p)
                val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val mc = Canvas(mask)
                val mp = Paint(Paint.ANTI_ALIAS_FLAG)
                mp.shader = LinearGradient(
                    0f, 0f, 0f, hf,
                    intArrayOf(0x00FFFFFF, 0xFFFFFFFF.toInt(), 0x00FFFFFF),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                mc.drawRect(0f, 0f, wf, hf, mp)
                val xfer = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
                c.drawBitmap(mask, 0f, 0f, xfer)
                mask.recycle()
                trainMist = b
            }
        }
    }

    // Draws pre-rounded cosmic starlight corners, aurora-cyan/indigo rim and top catchlight with ZERO clipPath (0 alloc)
    private inner class PerseidOverlayDrawable(
        private val radius: Float,
        private val topOnly: Boolean = false,
        private val glowAlpha: Float = 0.85f,
        private val drawRim: Boolean = true
    ) : Drawable() {
        private val rimPath = Path()
        private val rimRect = RectF()
        private val dst1 = RectF()
        private val dst2 = RectF()
        private val bmpP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val sheenP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val a1 = (glowAlpha * 255f).toInt().coerceIn(0, 255)
        private val a2 = (glowAlpha * (if (topOnly) 0.48f else 0.52f) * 255f).toInt().coerceIn(0, 255)
        private var cachedGlow: Bitmap? = null
        private var sheenX1 = 0f
        private var sheenX2 = 0f
        private var sheenY = 0f
        private var lastW = -1
        private var lastH = -1

        private fun rebuild(w: Float, h: Float) {
            val d = resources.displayMetrics.density
            if (glowAlpha > 0.01f) {
                val gl = PerseidGlowAtlas.corner(d, radius)
                cachedGlow = gl
                val gw = Math.min(gl.width.toFloat(), w * 0.72f)
                val gh = Math.min(gl.height.toFloat(), h * 0.95f)
                dst1.set(w - gw, 0f, w, gh)
                dst2.set(-gw, 0f, 0f, gh)
            }
            if (drawRim) {
                rimP.strokeWidth = 0.95f * d
                rimP.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0x427DD3FC, 0x1A4F46E5, 0x265EEAD4),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                val ins = rimP.strokeWidth * 0.5f
                rimRect.set(ins, ins, w - ins, h - ins)
                if (topOnly) {
                    rimPath.reset()
                    rimPath.addRoundRect(rimRect, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW)
                }
                val pad = Math.min(radius + 4f * d, w * 0.25f)
                sheenX1 = pad
                sheenX2 = w - pad
                sheenY = 1.0f * d
                sheenP.strokeWidth = 0.85f * d
                sheenP.shader = LinearGradient(
                    sheenX1, 0f, sheenX2, 0f,
                    intArrayOf(0x00FFFFFF, 0x367DD3FC, 0x52E0F2FE, 0x2A5EEAD4, 0x00FFFFFF),
                    floatArrayOf(0f, 0.28f, 0.52f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return
            if (bounds.width() != lastW || bounds.height() != lastH) {
                lastW = bounds.width()
                lastH = bounds.height()
                rebuild(w, h)
            }
            c.save()
            c.translate(bounds.left.toFloat(), bounds.top.toFloat())
            if (glowAlpha > 0.01f) {
                val gl = cachedGlow ?: PerseidGlowAtlas.corner(resources.displayMetrics.density, radius).also { cachedGlow = it }
                bmpP.alpha = a1
                c.drawBitmap(gl, null, dst1, bmpP)
                if (topOnly) {
                    c.save()
                    c.scale(-1f, 1f, w * 0.5f, 0f)
                    bmpP.alpha = a2
                    c.drawBitmap(gl, null, dst1, bmpP)
                    c.restore()
                } else {
                    c.save()
                    c.translate(0f, h)
                    c.scale(-1f, -1f)
                    bmpP.alpha = a2
                    c.drawBitmap(gl, null, dst2, bmpP)
                    c.restore()
                }
            }
            if (drawRim) {
                if (topOnly) c.drawPath(rimPath, rimP)
                else c.drawRoundRect(rimRect, radius, radius, rimP)
                if (sheenX2 > sheenX1 + 8f) c.drawLine(sheenX1, sheenY, sheenX2, sheenY, sheenP)
            }
            c.restore()
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    // Sleek cosmic starlight horizon crest crowning the bottom nav bar (precomputed in onSizeChanged, 0 alloc onDraw)
    private inner class NavPerseidHorizonView : View(this@MainActivity) {
        private val barFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF080B13.toInt() }
        private val glowP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val starP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD8E0F2FE.toInt() }
        private val starPaths = Path()
        private var lineY = 0f

        init {
            isClickable = false
            isFocusable = false
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val d = resources.displayMetrics.density
            val wf = w.toFloat()
            val hf = h.toFloat()
            lineY = hf - 1.2f * d
            glowP.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(0x004F46E5, 0x1A38BDF8, 0x325EEAD4),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
            lineP.strokeWidth = 1.05f * d
            lineP.shader = LinearGradient(
                0f, 0f, wf, 0f,
                intArrayOf(0x184F46E5, 0x627DD3FC, 0x90E0F2FE.toInt(), 0x625EEAD4, 0x184F46E5),
                floatArrayOf(0f, 0.26f, 0.50f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
            starPaths.reset()
            val xs = floatArrayOf(wf * 0.16f, wf * 0.84f)
            val r = 2.4f * d
            for (sx in xs) {
                val sy = lineY
                starPaths.moveTo(sx, sy - r)
                starPaths.quadTo(sx, sy, sx + r, sy)
                starPaths.quadTo(sx, sy, sx, sy + r)
                starPaths.quadTo(sx, sy, sx - r, sy)
                starPaths.quadTo(sx, sy, sx, sy - r)
                starPaths.close()
            }
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            c.drawRect(0f, lineY, w, h, barFill)
            c.drawRect(0f, 0f, w, lineY, glowP)
            c.drawLine(0f, lineY, w, lineY, lineP)
            c.drawPath(starPaths, starP)
        }
    }

    // Procedural TPDF-dithered Bortle 1-2 Milky Way Nebula Sky: domain-warped organic star-clouds, warm golden Galactic Core, sapphire arms & dark Great Rift dust lane — ZERO static .png star dots (1 GPU blit, 0 banding)
    private inner class PerseidSkyDrawable : Drawable() {
        private val bgP = Paint().apply { color = BG }
        private val bmpP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dst = RectF()
        private var cachedSky: Bitmap? = null
        private var skyH = 0f
        private var lastW = -1
        private var lastH = -1
        private var lastTop = -1

        private fun bakeSky(vw: Int, sh: Float) {
            // Pure smooth nebula/Milky Way canvas (all stars are rendered LIVE at native screen DPI in PerseidFxView!)
            val bw = Math.min(vw, 280).coerceAtLeast(160)
            val bh = ((sh / vw.coerceAtLeast(1)) * bw).toInt().coerceIn(140, 440)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val px = IntArray(bw * bh)
            val invW = 1f / bw.toFloat()
            val invH = 1f / bh.toFloat()
            var seed = 0x109B01DE
            var idx = 0

            for (y in 0 until bh) {
                val v = y * invH
                // Smoothstep vertical melt into pure OLED BG (#070708) at the bottom
                val vf = (1f - v).coerceIn(0f, 1f)
                val skyMask = vf * vf * (3f - 2f * vf)
                val baseR = 7f
                val baseG = 7f + 5f * skyMask
                val baseB = 8f + 19f * skyMask

                for (x in 0 until bw) {
                    val u = x * invW
                    // Milky Way river centerline sweeping lower-left (0.76) -> upper-right (0.12)
                    val s = u * 0.78f + (1f - v) * 0.62f
                    val t = v - (0.76f - u * 0.64f)

                    // 3-octave domain-warped cosmic cloud wisps (using SIN_LUT -> ~3ms total once!)
                    val n1 = 0.5f + 0.5f * fastSin(s * 8.6f + t * 4.8f + 0.7f) * fastSin(s * 5.8f - t * 10.4f + 2.1f)
                    val n2 = 0.5f + 0.5f * fastSin(s * 17.5f - t * 21.5f + 1.4f) * fastSin(s * 13.2f + t * 16.4f + 4.0f)
                    val n3 = 0.5f + 0.5f * fastSin(s * 34.0f + t * 38.0f + 2.6f)
                    val cloud = n1 * 0.50f + n2 * 0.34f + n3 * 0.16f

                    // Organic billowing warp along the Milky Way river
                    val tWarp = t + (n1 - 0.5f) * 0.11f + (n2 - 0.5f) * 0.045f

                    // Broad outer sapphire starlight halo
                    val ht = tWarp / 0.44f
                    val halo = if (ht > -1f && ht < 1f) { val q = 1f - ht * ht; q * q } else 0f

                    // Luminous inner Milky Way star-clouds
                    val bt = tWarp / 0.25f
                    val band = if (bt > -1f && bt < 1f) { val q = 1f - bt * bt; q * q } else 0f

                    // Iconic dark cosmic dust lane (Great Rift) carving through the middle of the Milky Way!
                    val rt = (tWarp - 0.012f + (n2 - 0.5f) * 0.055f) / 0.072f
                    val rift = if (rt > -1f && rt < 1f) {
                        val q = 1f - rt * rt
                        q * q * (0.58f + 0.42f * n3)
                    } else 0f

                    // Warm champagne-gold Galactic Core near lower-mid -> cool silver-sapphire upper arm + faint H-alpha rose
                    val coreW = (1f - s * 0.82f).coerceIn(0f, 1f)
                    val haloAmt = halo * (0.52f + 0.48f * n1) * skyMask
                    val cloudAmt = band * (0.38f + 0.92f * cloud) * (1f - rift * 0.78f) * skyMask
                    val nebAmt = band * n2 * n3 * (1f - rift) * skyMask

                    var rF = baseR + haloAmt * 18f + cloudAmt * (34f + coreW * 38f) + nebAmt * 26f
                    var gF = baseG + haloAmt * 32f + cloudAmt * (52f + coreW * 12f) + nebAmt * 12f
                    var bF = baseB + haloAmt * 66f + cloudAmt * (98f - coreW * 34f) + nebAmt * 34f

                    // Subtle 1-LSB TPDF dither so OLED displays have zero color banding
                    seed = seed * 1664525 + 1013904223
                    val t1 = ((seed ushr 16) and 0xFF)
                    seed = seed * 1664525 + 1013904223
                    val t2 = ((seed ushr 16) and 0xFF)
                    val dth = (t1 - t2) shr 8

                    val r = (rF.toInt() + dth).coerceIn(0, 255)
                    val g = (gF.toInt() + dth).coerceIn(0, 255)
                    val b = (bF.toInt() + dth).coerceIn(0, 255)
                    px[idx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            bmp.setPixels(px, 0, bw, 0, 0, bw, bh)
            cachedSky?.recycle()
            cachedSky = bmp
        }

        override fun draw(c: Canvas) {
            val w = bounds.width()
            val h = bounds.height()
            if (w <= 0 || h <= 0) return
            if (w != lastW || h != lastH || insetTop != lastTop) {
                lastW = w
                lastH = h
                lastTop = insetTop
                skyH = Math.min(h.toFloat(), 620f * resources.displayMetrics.density + insetTop)
                bakeSky(w, skyH)
                dst.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.top + skyH)
            }
            c.drawRect(bounds, bgP)
            cachedSky?.let { if (!it.isRecycled) c.drawBitmap(it, null, dst, bmpP) }
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    // Living Dark-Sky Perseid Renderer: 215 Native-Resolution Multi-Frequency Twinkling Stars (Milky Way River + 32 4-Point Diamond Jewel Stars, 0 .png blur!) + Unified Parallel Green/Cyan/Gold Perseid Meteors + Terminal Flares, Micro-Sparks & Emerald Ionization Trains (0 alloc, 0 trig, 0 sqrt in onDraw)
    private inner class PerseidFxView : View(this@MainActivity) {
        private val maxMeteors = 10
        private val normalMeteors = 5
        private val pinStarCount = 184   // Crisp native-pixel twinkling stars (124 along Milky Way + 60 open dark sky)
        private val jewelStarCount = 32  // Luminous 1st-magnitude 4-point diamond jewel stars with subtle 3D parallax

        // Meteor & persistent ionization train pool (flat primitive arrays -> 0 alloc)
        private val mState = IntArray(maxMeteors)      // 0 = waiting, 1 = streaking, 2 = lingering emerald ionization train
        private val mTimer = FloatArray(maxMeteors)
        private val mDur = FloatArray(maxMeteors)
        private val mStartX = FloatArray(maxMeteors)
        private val mStartY = FloatArray(maxMeteors)
        private val mEndX = FloatArray(maxMeteors)
        private val mEndY = FloatArray(maxMeteors)
        private val mTravel = FloatArray(maxMeteors)
        private val mAngDeg = FloatArray(maxMeteors)
        private val mTailMax = FloatArray(maxMeteors)
        private val mHalfW = FloatArray(maxMeteors)
        private val mHue = IntArray(maxMeteors)        // 0 = Perseid emerald green, 1 = ionized cyan, 2 = green-to-gold bolide
        private val mTier = IntArray(maxMeteors)       // 0 = quick Perseid, 1 = sweeping bright Perseid, 2 = fireball bolide
        private val mFlareU = FloatArray(maxMeteors)
        private val mFlareAmp = FloatArray(maxMeteors)
        private val mTrainDur = FloatArray(maxMeteors)
        private val mDriftX = FloatArray(maxMeteors)
        private val mDriftY = FloatArray(maxMeteors)

        // Native-resolution pinpoint live stars (2-frequency organic atmospheric scintillation!)
        private val stX = FloatArray(pinStarCount)
        private val stY = FloatArray(pinStarCount)
        private val stR = FloatArray(pinStarCount)
        private val stP1 = FloatArray(pinStarCount)
        private val stS1 = FloatArray(pinStarCount)
        private val stP2 = FloatArray(pinStarCount)
        private val stS2 = FloatArray(pinStarCount)
        private val stCol = IntArray(pinStarCount)
        private val stMaxA = FloatArray(pinStarCount)

        // Luminous 1st-magnitude jewel stars (4-point diffraction diamond sprites, gentle breathing sparkle + parallax)
        private val jsX = FloatArray(jewelStarCount)
        private val jsY = FloatArray(jewelStarCount)
        private val jsHalf = FloatArray(jewelStarCount)
        private val jsP1 = FloatArray(jewelStarCount)
        private val jsS1 = FloatArray(jewelStarCount)
        private val jsP2 = FloatArray(jewelStarCount)
        private val jsS2 = FloatArray(jewelStarCount)
        private val jsKind = IntArray(jewelStarCount)
        private val jsMaxA = FloatArray(jewelStarCount)

        private val spriteP = Paint(Paint.FILTER_BITMAP_FLAG)
        private val starP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dst = RectF()
        private var inited = false
        private var running = false
        private var lastMs = 0L
        private var elapsed = 0f
        private var rngState = 0x1095A120
        var scrollShift = 0f

        init {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }

        private fun nextRand(): Float {
            rngState = rngState * 1664525 + 1013904223
            return ((rngState ushr 8) and 0xFFFFFF) / 16777216f
        }

        private fun activeMeteors(): Int = if (perStorm) maxMeteors else normalMeteors

        // Spawns a Perseid anywhere across the sky sweeping uniformly top-right -> bottom-left (~133°..144° from distant off-screen radiant!)
        private fun launchMeteor(i: Int, w: Float, h: Float, d: Float) {
            val rx = w * 2.95f
            val ry = -w * 1.95f
            val skySpan = Math.min(h * 0.48f, 380f * d)

            val sx = (0.24f + nextRand() * 0.84f) * w
            val sy = insetTop.toFloat() - 8f * d + nextRand() * skySpan

            val dx = sx - rx
            val dy = sy - ry
            val invLen = 1f / Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
            val ux = dx * invLen
            val uy = dy * invLen
            val deg = (Math.atan2(uy.toDouble(), ux.toDouble()) * (180.0 / Math.PI)).toFloat()

            val r = nextRand()
            val tier = when {
                r < (if (perStorm) 0.32f else 0.20f) -> 2  // Showstopper green-to-gold / bright emerald bolide fireball
                r < 0.64f -> 1                             // Sweeping bright Perseid (vivid emerald green / cyan)
                else -> 0                                  // Quick razor-sharp Perseid streak
            }

            val travel: Float
            when (tier) {
                0 -> {
                    travel = (95f + nextRand() * 105f) * d
                    mTailMax[i] = (travel * (0.50f + nextRand() * 0.22f)).coerceIn(54f * d, 135f * d)
                    mHalfW[i] = (2.6f + nextRand() * 1.0f) * d
                    mDur[i] = 0.26f + nextRand() * 0.20f
                    mHue[i] = if (nextRand() < 0.64f) 0 else 1 // Mostly Perseid emerald-green & ionized cyan
                    mFlareAmp[i] = 0f
                    mFlareU[i] = 0.65f
                    mTrainDur[i] = 0f
                }
                1 -> {
                    travel = (175f + nextRand() * 150f) * d
                    mTailMax[i] = (travel * (0.52f + nextRand() * 0.22f)).coerceIn(92f * d, Math.min(w * 0.64f, 225f * d))
                    mHalfW[i] = (3.5f + nextRand() * 1.2f) * d
                    mDur[i] = 0.42f + nextRand() * 0.28f
                    mHue[i] = if (nextRand() < 0.68f) 0 else 1 // Iconic Perseid green + turquoise-cyan
                    mFlareAmp[i] = 0.35f
                    mFlareU[i] = 0.56f + nextRand() * 0.18f
                    mTrainDur[i] = 0f
                }
                else -> {
                    travel = (240f + nextRand() * 165f) * d
                    mTailMax[i] = (travel * (0.56f + nextRand() * 0.22f)).coerceIn(138f * d, Math.min(w * 0.78f, 285f * d))
                    mHalfW[i] = (4.8f + nextRand() * 1.4f) * d
                    mDur[i] = 0.56f + nextRand() * 0.34f
                    mHue[i] = if (nextRand() < 0.62f) 2 else 0 // Multi-color green->gold fireball OR vivid emerald bolide!
                    mFlareAmp[i] = 1.05f
                    mFlareU[i] = 0.60f + nextRand() * 0.15f
                    mTrainDur[i] = 1.85f + nextRand() * 1.15f
                }
            }

            mStartX[i] = sx
            mStartY[i] = sy
            mEndX[i] = sx + ux * travel
            mEndY[i] = sy + uy * travel
            mTravel[i] = travel
            mAngDeg[i] = deg
            mTier[i] = tier
            mDriftX[i] = (-3.5f - nextRand() * 4.5f) * d
            mDriftY[i] = (1.5f + nextRand() * 3.5f) * d
            mTimer[i] = 0f
            mState[i] = 1
        }

        private fun seedParticles(w: Int, h: Int) {
            val d = resources.displayMetrics.density
            PerseidSpriteAtlas.ensure()
            for (i in 0 until maxMeteors) {
                mState[i] = 0
                mTimer[i] = 0f
                mDur[i] = when (i) {
                    0 -> 0.15f
                    1 -> 0.80f
                    2 -> 1.60f
                    3 -> 2.40f
                    4 -> 3.25f
                    else -> 0.30f + (i - 4) * 0.36f
                }
            }

            val skyH = Math.min(h.toFloat(), 620f * d + insetTop)
            val cols = intArrayOf(0xFFFFFF, 0xFFFFFF, 0xDCEBFF, 0xB8DCFF, 0xFFF4DF, 0xFFE0B2, 0xC8F7E8)

            // 1. 184 LIVE native-resolution pinpoint stars: 124 densely shimmering along the Milky Way river + 60 across clear dark sky
            for (i in 0 until pinStarCount) {
                val u = nextRand()
                val v: Float
                if (i < 124) {
                    val bandY = 0.76f - u * 0.64f
                    var spread = (nextRand() + nextRand() - 1f) * 0.25f
                    // Respect the Great Rift dark dust lane slightly for organic contrast
                    if (Math.abs(spread) < 0.032f && nextRand() < 0.65f) {
                        spread += if (spread >= 0f) 0.055f else -0.055f
                    }
                    v = (bandY + spread).coerceIn(0.01f, 0.90f)
                } else {
                    v = nextRand() * 0.88f
                }
                val vf = (1f - v / 0.92f).coerceIn(0f, 1f)
                val fadeBot = vf * vf * (3f - 2f * vf)
                stX[i] = u * w
                stY[i] = v * skyH
                stR[i] = (0.50f + nextRand() * 0.72f) * d
                stP1[i] = nextRand() * 6.283f
                stS1[i] = 0.85f + nextRand() * 1.95f
                stP2[i] = nextRand() * 6.283f
                stS2[i] = 2.6f + nextRand() * 4.2f
                stCol[i] = cols[i % cols.size]
                stMaxA[i] = (115f + nextRand() * 130f) * fadeBot
            }

            // 2. 32 LIVE luminous 1st-magnitude 4-point diamond jewel stars (half along Milky Way, half open sky)
            for (i in 0 until jewelStarCount) {
                val u = 0.03f + nextRand() * 0.94f
                val v = if (i < 16) {
                    val bandY = 0.74f - u * 0.62f
                    (bandY + (nextRand() + nextRand() - 1f) * 0.22f).coerceIn(0.03f, 0.76f)
                } else {
                    0.03f + nextRand() * 0.72f
                }
                val vf = (1f - v / 0.82f).coerceIn(0f, 1f)
                val fadeBot = vf * vf * (3f - 2f * vf)
                jsX[i] = u * w
                jsY[i] = v * skyH
                jsHalf[i] = (4.8f + nextRand() * 4.6f) * d
                jsP1[i] = nextRand() * 6.283f
                jsS1[i] = 0.75f + nextRand() * 1.55f
                jsP2[i] = nextRand() * 6.283f
                jsS2[i] = 2.9f + nextRand() * 3.8f
                jsKind[i] = when {
                    i % 7 == 0 -> 3 // Amber gold
                    i % 5 == 0 -> 2 // Warm ivory
                    i % 2 == 0 -> 0 // Sapphire blue-white
                    else -> 1       // Pure diamond white
                }
                jsMaxA[i] = (175f + nextRand() * 75f) * fadeBot
            }
            inited = true
        }

        private val ticker = object : Runnable {
            override fun run() {
                if (!running) return
                val now = SystemClock.uptimeMillis()
                val diff = now - lastMs
                if (diff < 12L) {
                    postOnAnimation(this)
                    return
                }
                val dt = (diff / 1000f).coerceIn(0.001f, 0.05f)
                lastMs = now
                elapsed += dt
                if (elapsed > 3600f) elapsed -= 3600f
                val w = width.toFloat()
                val h = height.toFloat()
                if (inited && w > 0f && h > 0f) {
                    val d = resources.displayMetrics.density
                    val storm = perStorm
                    val cnt = activeMeteors()
                    for (i in 0 until cnt) {
                        mTimer[i] += dt
                        when (mState[i]) {
                            0 -> if (mTimer[i] >= mDur[i]) launchMeteor(i, w, h, d)
                            1 -> if (mTimer[i] >= mDur[i]) {
                                if (mTier[i] == 2 && mTrainDur[i] > 0.1f) {
                                    mState[i] = 2
                                    mTimer[i] = 0f
                                } else {
                                    mState[i] = 0
                                    mTimer[i] = 0f
                                    mDur[i] = if (storm) (0.14f + nextRand() * 0.62f) else (0.65f + nextRand() * 1.65f)
                                }
                            }
                            2 -> if (mTimer[i] >= mTrainDur[i]) {
                                mState[i] = 0
                                mTimer[i] = 0f
                                mDur[i] = if (storm) (0.18f + nextRand() * 0.68f) else (0.75f + nextRand() * 1.75f)
                            }
                        }
                    }
                }
                invalidate()
                postOnAnimation(this)
            }
        }

        fun setActive(on: Boolean) {
            if (on) {
                visibility = View.VISIBLE
                if (!inited && width > 0 && height > 0) seedParticles(width, height)
                if (!running) {
                    running = true
                    lastMs = SystemClock.uptimeMillis()
                    postOnAnimation(ticker)
                }
            } else {
                running = false
                removeCallbacks(ticker)
                visibility = View.GONE
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0 && (running || visibility == View.VISIBLE)) seedParticles(w, h)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            running = false
            removeCallbacks(ticker)
        }

        override fun onDraw(c: Canvas) {
            if (!inited) return
            val h = height.toFloat()
            val d = resources.displayMetrics.density

            // 1. 184 LIVE native-resolution twinkling Milky Way & dark-sky stars (2-frequency organic atmospheric scintillation!)
            val pinShift = scrollShift * 0.03f
            for (i in 0 until pinStarCount) {
                val syPos = stY[i] - pinShift
                if (syPos < -4f || syPos > h + 4f) continue
                val baseA = stMaxA[i]
                if (baseA < 8f) continue
                val w1 = 0.5f + 0.5f * fastSin(elapsed * stS1[i] + stP1[i])
                val w2 = 0.5f + 0.5f * fastSin(elapsed * stS2[i] + stP2[i])
                val tw = 0.24f + 0.76f * (w1 * 0.62f + w1 * w2 * 0.38f)
                val a = (tw * baseA).toInt().coerceIn(8, 250)
                starP.color = (a shl 24) or stCol[i]
                c.drawCircle(stX[i], syPos, stR[i], starP)
            }

            // 2. 32 LIVE luminous 1st-magnitude 4-point diamond jewel stars (subtle 3D scroll parallax + organic breathing sparkle!)
            val jSprites = PerseidSpriteAtlas.starSprites
            if (jSprites != null) {
                val jewelShift = scrollShift * 0.068f
                for (i in 0 until jewelStarCount) {
                    val jyPos = jsY[i] - jewelShift
                    val baseR = jsHalf[i]
                    if (jyPos < -baseR || jyPos > h + baseR) continue
                    val baseA = jsMaxA[i]
                    if (baseA < 12f) continue
                    val w1 = 0.5f + 0.5f * fastSin(elapsed * jsS1[i] + jsP1[i])
                    val w2 = 0.5f + 0.5f * fastSin(elapsed * jsS2[i] + jsP2[i])
                    val tw = 0.36f + 0.64f * (w1 * 0.58f + w1 * w2 * 0.42f)
                    val half = baseR * (0.82f + 0.34f * tw)
                    spriteP.alpha = (tw * baseA).toInt().coerceIn(14, 255)
                    dst.set(jsX[i] - half, jyPos - half, jsX[i] + half, jyPos + half)
                    c.drawBitmap(jSprites[jsKind[i]], null, dst, spriteP)
                }
            }

            // 3. Parallel-sweeping iconic Perseid green/cyan/bolide meteors + terminal flares + micro-sparks + emerald ionization trains (0 alloc, 0 sqrt!)
            val sGreen = PerseidSpriteAtlas.streakGreen ?: return
            val sCyan = PerseidSpriteAtlas.streakCyan ?: return
            val sBolide = PerseidSpriteAtlas.streakBolide ?: return
            val hGreen = PerseidSpriteAtlas.headGreenGlint ?: return
            val hGold = PerseidSpriteAtlas.headGoldGlint ?: return
            val trMist = PerseidSpriteAtlas.trainMist ?: return

            val mShift = scrollShift * 0.14f
            val cnt = activeMeteors()
            for (i in 0 until cnt) {
                when (mState[i]) {
                    1 -> {
                        val u = (mTimer[i] / mDur[i]).coerceIn(0f, 1f)
                        val pos = u * (1.10f - 0.10f * u)
                        val sx = mStartX[i]
                        val sy = mStartY[i] - mShift
                        val ex = mEndX[i]
                        val ey = mEndY[i] - mShift
                        val dxPath = ex - sx
                        val dyPath = ey - sy
                        val hx = sx + dxPath * pos
                        val hy = sy + dyPath * pos

                        // Crisp ignition -> bright high-velocity Perseid flight -> clean burnout + terminal atmospheric flare
                        val rise = (u / 0.15f).coerceIn(0f, 1f)
                        val fall = ((1f - u) / 0.32f).coerceIn(0f, 1f)
                        val df = (u - mFlareU[i]) / 0.13f
                        val flare = if (mFlareAmp[i] > 0f && df > -1f && df < 1f) {
                            val q = 1f - df * df
                            q * q * mFlareAmp[i]
                        } else 0f
                        val env = (rise * fall * (0.76f + 0.24f * fall) + flare * 0.52f).coerceIn(0f, 1f)
                        if (env <= 0.01f) continue

                        val distTraveled = mTravel[i] * pos
                        val curTail = Math.min(distTraveled, mTailMax[i]) * (0.42f + 0.58f * fall)
                        val hw = mHalfW[i] * (0.74f + 0.26f * env + flare * 0.30f)

                        val bmp = when (mHue[i]) { 0 -> sGreen; 1 -> sCyan; else -> sBolide }
                        val maxA = when (mTier[i]) { 0 -> 215f; 1 -> 246f; else -> 255f }
                        spriteP.alpha = (env * maxA).toInt().coerceIn(0, 255)
                        c.save()
                        c.translate(hx, hy)
                        c.rotate(mAngDeg[i])
                        dst.set(-curTail, -hw, hw * 0.55f, hw)
                        c.drawBitmap(bmp, null, dst, spriteP)
                        c.restore()

                        // Incandescent pinpoint head & blooming 4-point optical diffraction glint
                        val tierHeadScale = when (mTier[i]) { 0 -> 1.25f; 1 -> 1.65f; else -> 2.15f }
                        val headR = hw * (tierHeadScale + flare * 2.05f)
                        val hBmp = if (mHue[i] == 2) hGold else hGreen
                        val headA = ((env * (if (mTier[i] == 0) 175f else 238f)) + flare * 95f).toInt().coerceIn(0, 255)
                        spriteP.alpha = headA
                        dst.set(hx - headR, hy - headR, hx + headR, hy + headR)
                        c.drawBitmap(hBmp, null, dst, spriteP)

                        // Tiny glowing fragmentation micro-sparks trailing right behind bright bolides (0 alloc!)
                        if (mTier[i] == 2 && env > 0.30f) {
                            val spA = (env * 195f).toInt().coerceIn(0, 220)
                            val spCol = if (mHue[i] == 2) 0xFEF08A else 0x6EE7B7
                            for (k in 1..3) {
                                val back = (pos - k * 0.048f).coerceAtLeast(0f)
                                val jit = ((k * 1.7f - 3.4f) * (0.6f + flare) * d)
                                val pxSp = sx + dxPath * back + jit
                                val pySp = sy + dyPath * back - jit * 0.6f
                                starP.color = ((spA / k) shl 24) or spCol
                                c.drawCircle(pxSp, pySp, (1.15f - k * 0.22f) * d, starP)
                            }
                        }
                    }
                    2 -> {
                        // Ghostly glowing 557.7nm oxygen emerald-green persistent ionization train drifting in upper-atmospheric wind!
                        val tu = (mTimer[i] / mTrainDur[i]).coerceIn(0f, 1f)
                        val inv = 1f - tu
                        val al = (inv * inv * 138f).toInt().coerceIn(0, 145)
                        if (al < 3) continue
                        val drift = mTimer[i]
                        val sx = mStartX[i] + mDriftX[i] * drift
                        val sy = mStartY[i] - mShift + mDriftY[i] * drift
                        val ex = mEndX[i] + mDriftX[i] * drift * 1.25f
                        val ey = mEndY[i] - mShift + mDriftY[i] * drift * 1.25f
                        val midX = sx + (ex - sx) * 0.58f
                        val midY = sy + (ey - sy) * 0.58f
                        val len = mTravel[i] * 0.68f
                        val halfH = (2.1f + tu * 4.4f) * d

                        spriteP.alpha = al
                        c.save()
                        c.translate(midX, midY)
                        c.rotate(mAngDeg[i])
                        dst.set(-len * 0.5f, -halfH, len * 0.5f, halfH)
                        c.drawBitmap(trMist, null, dst, spriteP)
                        c.restore()
                    }
                }
            }
        }
    }

    // Crisp minimalist shooting-star / meteor vector icon (precomputed in onSizeChanged, 0 alloc onDraw, API 26+)
    private fun meteorIcon(tint: Int = 0xFF5EEAD4.toInt()): View = object : View(this@MainActivity) {
        private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.FILL
        }
        private val tailP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (tint and 0x00FFFFFF) or 0xAA000000.toInt()
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val headPath = Path()
        private val tailPath = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            headPath.reset()
            tailPath.reset()
            val wf = w.toFloat()
            val hf = h.toFloat()
            val s = Math.min(wf, hf)
            tailP.strokeWidth = Math.max(1f, s * 0.11f)
            // Shooting star head in lower-left (4-point diamond star)
            val cx = wf * 0.30f
            val cy = hf * 0.70f
            val r = s * 0.27f
            headPath.moveTo(cx, cy - r)
            headPath.quadTo(cx, cy, cx + r, cy)
            headPath.quadTo(cx, cy, cx, cy + r)
            headPath.quadTo(cx, cy, cx - r, cy)
            headPath.quadTo(cx, cy, cx, cy - r)
            headPath.close()
            // Sleek diagonal plasma trails sweeping from upper-right radiant
            tailPath.moveTo(cx + s * 0.12f, cy - s * 0.12f)
            tailPath.lineTo(wf * 0.88f, hf * 0.12f)
            tailPath.moveTo(cx + s * 0.22f, cy - s * 0.02f)
            tailPath.lineTo(wf * 0.78f, hf * 0.40f)
            tailPath.moveTo(cx + s * 0.02f, cy - s * 0.22f)
            tailPath.lineTo(wf * 0.60f, hf * 0.22f)
        }

        override fun onDraw(c: Canvas) {
            c.drawPath(tailPath, tailP)
            c.drawPath(headPath, fillP)
        }
    }

    private fun isWinterSeason(): Boolean {
        val c = Calendar.getInstance()
        val m = c.get(Calendar.MONTH)
        val d = c.get(Calendar.DAY_OF_MONTH)
        return (m == Calendar.DECEMBER && d >= 15) || (m == Calendar.JANUARY && d <= 15)
    }

    private fun isNewYearSeason(): Boolean {
        val c = Calendar.getInstance()
        val m = c.get(Calendar.MONTH)
        val d = c.get(Calendar.DAY_OF_MONTH)
        return (m == Calendar.DECEMBER && d == 31) || (m == Calendar.JANUARY && d == 1)
    }

    private fun isHalloweenSeason(): Boolean {
        val c = Calendar.getInstance()
        val m = c.get(Calendar.MONTH)
        val d = c.get(Calendar.DAY_OF_MONTH)
        return (m == Calendar.OCTOBER && d >= 25) || (m == Calendar.NOVEMBER && d == 1)
    }

    private fun isValentineSeason(): Boolean {
        val c = Calendar.getInstance()
        val m = c.get(Calendar.MONTH)
        val d = c.get(Calendar.DAY_OF_MONTH)
        return m == Calendar.FEBRUARY && d in 13..15
    }

    private fun isSakuraSeason(): Boolean {
        val c = Calendar.getInstance()
        val m = c.get(Calendar.MONTH)
        val d = c.get(Calendar.DAY_OF_MONTH)
        return (m == Calendar.MARCH && d >= 25) || (m == Calendar.APRIL && d <= 10)
    }

    private fun isPerseidSeason(): Boolean {
        val c = Calendar.getInstance()
        val m = c.get(Calendar.MONTH)
        val d = c.get(Calendar.DAY_OF_MONTH)
        return m == Calendar.AUGUST && d in 11..13
    }

    // Active seasonal theme: 0 = Default, 1 = Winter, 2 = New Year, 3 = Halloween, 4 = Valentine's Day, 5 = Sakura, 6 = Perseid Meteor Shower
    private fun activeTheme(): Int {
        if (perMode == 1) return 6
        if (sakMode == 1) return 5
        if (valMode == 1) return 4
        if (hwMode == 1) return 3
        if (nyMode == 1) return 2
        if (winterMode == 1) return 1
        if (perMode == 0 && isPerseidSeason()) return 6
        if (sakMode == 0 && isSakuraSeason()) return 5
        if (valMode == 0 && isValentineSeason()) return 4
        if (hwMode == 0 && isHalloweenSeason()) return 3
        if (nyMode == 0 && isNewYearSeason()) return 2
        if (winterMode == 0 && isWinterSeason()) return 1
        return 0
    }

    private fun isWinter(): Boolean = activeTheme() == 1
    private fun isNewYear(): Boolean = activeTheme() == 2
    private fun isHalloween(): Boolean = activeTheme() == 3
    private fun isValentine(): Boolean = activeTheme() == 4
    private fun isSakura(): Boolean = activeTheme() == 5
    private fun isPerseid(): Boolean = activeTheme() == 6

    private fun wCard(): Int = when (activeTheme()) {
        1 -> 0xFF111622.toInt()
        2 -> 0xFF14111A.toInt()
        3 -> 0xFF131018.toInt()
        4 -> 0xFF170F13.toInt()
        5 -> 0xFF12131D.toInt()
        6 -> 0xFF0E121E.toInt()
        else -> CARD
    }
    private fun wFolder(): Int = when (activeTheme()) {
        1 -> 0xFF161D2C.toInt()
        2 -> 0xFF1C1724.toInt()
        3 -> 0xFF1B1523.toInt()
        4 -> 0xFF21141B.toInt()
        5 -> 0xFF191A28.toInt()
        6 -> 0xFF141A2B.toInt()
        else -> 0xFF1A1A1E.toInt()
    }
    private fun wTxCard(): Int = when (activeTheme()) {
        1 -> 0xFF101520.toInt()
        2 -> 0xFF120F17.toInt()
        3 -> 0xFF110E16.toInt()
        4 -> 0xFF140D11.toInt()
        5 -> 0xFF10111A.toInt()
        6 -> 0xFF0C101A.toInt()
        else -> CARD
    }
    private fun wNavBg(): Int = when (activeTheme()) {
        1 -> 0xFF0A0F1A.toInt()
        2 -> 0xFF0C0A11.toInt()
        3 -> 0xFF0C0910.toInt()
        4 -> 0xFF0E090C.toInt()
        5 -> 0xFF0A0B12.toInt()
        6 -> 0xFF080B13.toInt()
        else -> BG
    }
    private fun wGhost(): Int = when (activeTheme()) {
        1 -> 0xFF2B3B50.toInt()
        2 -> 0xFF3E3548.toInt()
        3 -> 0xFF3E304C.toInt()
        4 -> 0xFF4C303D.toInt()
        5 -> 0xFF393349.toInt()
        6 -> 0xFF28344E.toInt()
        else -> GHOST
    }
    private fun wKey(): Int = when (activeTheme()) {
        1 -> 0xFF1A2130.toInt()
        2 -> 0xFF211C2A.toInt()
        3 -> 0xFF211A2B.toInt()
        4 -> 0xFF261920.toInt()
        5 -> 0xFF1C1D2B.toInt()
        6 -> 0xFF161D30.toInt()
        else -> KEY
    }
    private fun wPillSel(): Int = when (activeTheme()) {
        1 -> 0xFF23324D.toInt()
        2 -> 0xFF2B2238.toInt()
        3 -> 0xFF2E223D.toInt()
        4 -> 0xFF361F2A.toInt()
        5 -> 0xFF28243A.toInt()
        6 -> 0xFF1E2A44.toInt()
        else -> KEY
    }
    private fun wPillDim(): Int = when (activeTheme()) {
        1 -> 0xFF131D30.toInt()
        2 -> 0xFF1B1624.toInt()
        3 -> 0xFF1A1423.toInt()
        4 -> 0xFF1E1319.toInt()
        5 -> 0xFF161724.toInt()
        6 -> 0xFF111829.toInt()
        else -> KEY
    }
    private fun wBadgeBg(): Int = when (activeTheme()) {
        1 -> 0xFF1F2D45.toInt()
        2 -> 0xFF282034.toInt()
        3 -> 0xFF281E36.toInt()
        4 -> 0xFF301C26.toInt()
        5 -> 0xFF242236.toInt()
        6 -> 0xFF1B253D.toInt()
        else -> KEY
    }
    private fun wDarkFill(): Int = when (activeTheme()) {
        1 -> 0xFF0E1626.toInt()
        2 -> 0xFF110E17.toInt()
        3 -> 0xFF100C16.toInt()
        4 -> 0xFF120B0F.toInt()
        5 -> 0xFF0E0F18.toInt()
        6 -> 0xFF0A0E19.toInt()
        else -> BG
    }
    private fun wDashedFill(): Int = when (activeTheme()) {
        1 -> 0x660B0E15
        2 -> 0x660D0B12
        3 -> 0x660C0910
        4 -> 0x660E090C
        5 -> 0x660A0B12
        6 -> 0x66080B13
        else -> BG
    }
    private fun wScrim(): Int = when (activeTheme()) {
        1 -> 0xDE070B14.toInt()
        2 -> 0xDE0A0810.toInt()
        3 -> 0xDE09060E.toInt()
        4 -> 0xDE0C070A.toInt()
        5 -> 0xDE080910.toInt()
        6 -> 0xDE060810.toInt()
        else -> 0xE6070708.toInt()
    }

    private var winterSky: WinterSkyDrawable? = null
    private var nySky: NewYearSkyDrawable? = null
    private var hwSky: HalloweenSkyDrawable? = null
    private var valSky: ValentineSkyDrawable? = null
    private var sakSky: SakuraSkyDrawable? = null
    private var perSky: PerseidSkyDrawable? = null

    private fun updateWinterChrome() {
        val th = activeTheme()
        val win = th == 1
        val ny = th == 2
        val hw = th == 3
        val vt = th == 4
        val sk = th == 5
        val pr = th == 6
        frame?.let { f ->
            when (th) {
                1 -> {
                    val sky = winterSky ?: WinterSkyDrawable().also { winterSky = it }
                    if (f.background !== sky) f.background = sky
                }
                2 -> {
                    val sky = nySky ?: NewYearSkyDrawable().also { nySky = it }
                    if (f.background !== sky) f.background = sky
                    if (nyBack == null) {
                        val nb = NewYearFxView(false)
                        f.addView(nb, 1, FrameLayout.LayoutParams(MATCH, MATCH))
                        nyBack = nb
                    }
                    if (nyFront == null) {
                        val nf = NewYearFxView(true)
                        val idx = successFx?.let { f.indexOfChild(it) } ?: f.childCount
                        f.addView(nf, idx.coerceAtLeast(0), FrameLayout.LayoutParams(MATCH, MATCH))
                        nyFront = nf
                    }
                }
                3 -> {
                    val sky = hwSky ?: HalloweenSkyDrawable().also { hwSky = it }
                    if (f.background !== sky) f.background = sky
                    if (hwBack == null) {
                        val hb = HalloweenFxView(false)
                        f.addView(hb, 1, FrameLayout.LayoutParams(MATCH, MATCH))
                        hwBack = hb
                    }
                    if (hwFront == null) {
                        val hf = HalloweenFxView(true)
                        val idx = successFx?.let { f.indexOfChild(it) } ?: f.childCount
                        f.addView(hf, idx.coerceAtLeast(0), FrameLayout.LayoutParams(MATCH, MATCH))
                        hwFront = hf
                    }
                }
                4 -> {
                    val sky = valSky ?: ValentineSkyDrawable().also { valSky = it }
                    if (f.background !== sky) f.background = sky
                    if (valBack == null) {
                        val vb = ValentineFxView(false)
                        f.addView(vb, 1, FrameLayout.LayoutParams(MATCH, MATCH))
                        valBack = vb
                    }
                    if (valFront == null) {
                        val vf = ValentineFxView(true)
                        val idx = successFx?.let { f.indexOfChild(it) } ?: f.childCount
                        f.addView(vf, idx.coerceAtLeast(0), FrameLayout.LayoutParams(MATCH, MATCH))
                        valFront = vf
                    }
                }
                5 -> {
                    val sky = sakSky ?: SakuraSkyDrawable().also { sakSky = it }
                    if (f.background !== sky) f.background = sky
                    if (sakBack == null) {
                        val sb = SakuraFxView(false)
                        f.addView(sb, 1, FrameLayout.LayoutParams(MATCH, MATCH))
                        sakBack = sb
                    }
                    if (sakFront == null) {
                        val sf = SakuraFxView(true)
                        val idx = successFx?.let { f.indexOfChild(it) } ?: f.childCount
                        f.addView(sf, idx.coerceAtLeast(0), FrameLayout.LayoutParams(MATCH, MATCH))
                        sakFront = sf
                    }
                }
                6 -> {
                    val sky = perSky ?: PerseidSkyDrawable().also { perSky = it }
                    if (f.background !== sky) f.background = sky
                    if (perBack == null) {
                        val pb = PerseidFxView()
                        f.addView(pb, 1, FrameLayout.LayoutParams(MATCH, MATCH))
                        perBack = pb
                    }
                }
                else -> f.setBackgroundColor(BG)
            }
        }
        if (android.os.Build.VERSION.SDK_INT < 30) {
            @Suppress("DEPRECATION")
            window.statusBarColor = when (th) {
                1 -> 0xFF0B1629.toInt()
                2 -> 0xFF171128.toInt()
                3 -> 0xFF150A22.toInt()
                4 -> 0xFF1F0B15.toInt()
                5 -> 0xFF12172E.toInt()
                6 -> 0xFF050814.toInt()
                else -> BG
            }
            @Suppress("DEPRECATION")
            window.navigationBarColor = wNavBg()
        }
        val sy = (sv?.scrollY ?: 0).toFloat()
        when (th) {
            1 -> { snowBack?.scrollShift = sy; snowFront?.scrollShift = sy }
            2 -> { nyBack?.scrollShift = sy; nyFront?.scrollShift = sy }
            3 -> { hwBack?.scrollShift = sy; hwFront?.scrollShift = sy }
            4 -> { valBack?.scrollShift = sy; valFront?.scrollShift = sy }
            5 -> { sakBack?.scrollShift = sy; sakFront?.scrollShift = sy }
            6 -> { perBack?.scrollShift = sy }
        }
        snowBack?.setActive(win)
        snowFront?.setActive(win)
        nyBack?.setActive(ny)
        nyFront?.setActive(ny)
        hwBack?.setActive(hw)
        hwFront?.setActive(hw)
        valBack?.setActive(vt)
        valFront?.setActive(vt)
        sakBack?.setActive(sk)
        sakFront?.setActive(sk)
        perBack?.setActive(pr)
        fabBg?.setStroke(dp(4), wNavBg())
    }

    private fun withWinterOverlay(
        base: Drawable, frostAlpha: Float = 0.85f, drawRim: Boolean = true
    ): Drawable = when (activeTheme()) {
        1 -> LayerDrawable(arrayOf(base, WinterOverlayDrawable(dp(18).toFloat(), false, frostAlpha, drawRim)))
        2 -> LayerDrawable(arrayOf(base, NewYearOverlayDrawable(dp(18).toFloat(), false, frostAlpha, drawRim)))
        3 -> LayerDrawable(arrayOf(base, HalloweenOverlayDrawable(dp(18).toFloat(), false, frostAlpha, drawRim)))
        4 -> LayerDrawable(arrayOf(base, ValentineOverlayDrawable(dp(18).toFloat(), false, frostAlpha, drawRim)))
        5 -> LayerDrawable(arrayOf(base, SakuraOverlayDrawable(dp(18).toFloat(), false, frostAlpha, drawRim)))
        6 -> LayerDrawable(arrayOf(base, PerseidOverlayDrawable(dp(18).toFloat(), false, frostAlpha, drawRim)))
        else -> base
    }

    private fun sheetBg(): Drawable {
        val rad = dp(22).toFloat()
        val base = GradientDrawable().apply {
            setColor(wCard())
            cornerRadii = floatArrayOf(rad, rad, rad, rad, 0f, 0f, 0f, 0f)
        }
        return when (activeTheme()) {
            1 -> LayerDrawable(arrayOf(base, WinterOverlayDrawable(rad, topOnly = true, frostAlpha = 0.84f, drawRim = true)))
            2 -> LayerDrawable(arrayOf(base, NewYearOverlayDrawable(rad, topOnly = true, glintAlpha = 0.84f, drawRim = true)))
            3 -> LayerDrawable(arrayOf(base, HalloweenOverlayDrawable(rad, topOnly = true, webAlpha = 0.84f, drawRim = true)))
            4 -> LayerDrawable(arrayOf(base, ValentineOverlayDrawable(rad, topOnly = true, filAlpha = 0.84f, drawRim = true)))
            5 -> LayerDrawable(arrayOf(base, SakuraOverlayDrawable(rad, topOnly = true, branchAlpha = 0.84f, drawRim = true)))
            6 -> LayerDrawable(arrayOf(base, PerseidOverlayDrawable(rad, topOnly = true, glowAlpha = 0.84f, drawRim = true)))
            else -> base
        }
    }

    // ---------- Premium animated success checkmark (Apple Pay / Stripe style, 0 alloc onDraw, API 26+) ----------
    private inner class SuccessCheckView : View(this@MainActivity) {
        private val glowP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val diskP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val diskRimP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val pulseP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val sparkP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val tickGlowP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val tickP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val ringRect = RectF()
        private val fullTickPath = Path()
        private val drawTickPath = Path()
        private val tickMeasure = PathMeasure()
        private var tickLen = 0f

        // 6 minimalist burst ray directions (precomputed cos/sin, 0 trig per frame)
        private val rayCos = FloatArray(6)
        private val raySin = FloatArray(6)

        private var cx = 0f
        private var cy = 0f
        private var diskR = 0f
        private var ringR = 0f
        private var d = 1f
        private var accent = ACCENT
        private var shaderAccent = 0
        private var shaderTheme = -1
        private var ready = false

        private var running = false
        private var startMs = 0L
        private var durMs = 560L
        private var uStart = 0f
        private var uEnd = 1f
        private var progress = 0f
        private var onDone: (() -> Unit)? = null

        init {
            isClickable = false
            isFocusable = false
            visibility = View.GONE
            for (i in 0 until 6) {
                val a = Math.toRadians(i * 60.0 - 45.0)
                rayCos[i] = Math.cos(a).toFloat()
                raySin[i] = Math.sin(a).toFloat()
            }
        }

        private fun rebuildShaders() {
            if (cx <= 0f || cy <= 0f) return
            val th = activeTheme()
            val rgb = accent and 0x00FFFFFF
            glowP.shader = RadialGradient(
                cx, cy, diskR * 1.95f,
                intArrayOf((0x48 shl 24) or rgb, (0x1A shl 24) or rgb, 0x00000000),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            diskP.shader = LinearGradient(
                cx, cy - diskR, cx, cy + diskR,
                when (th) {
                    1 -> intArrayOf(0xF2182132.toInt(), 0xF20D121C.toInt())
                    2 -> intArrayOf(0xF2201A29.toInt(), 0xF2120E18.toInt())
                    3 -> intArrayOf(0xF21E1529.toInt(), 0xF2100C16.toInt())
                    4 -> intArrayOf(0xF225131B.toInt(), 0xF2130A0E.toInt())
                    5 -> intArrayOf(0xF21A1B2A.toInt(), 0xF20F101A.toInt())
                    6 -> intArrayOf(0xF212182A.toInt(), 0xF20A0D18.toInt())
                    else -> intArrayOf(0xF21B1C22.toInt(), 0xF20F1014.toInt())
                },
                null,
                Shader.TileMode.CLAMP
            )
            diskRimP.strokeWidth = 1.0f * d
            diskRimP.shader = LinearGradient(
                cx, cy - diskR, cx, cy + diskR,
                when (th) {
                    2 -> intArrayOf(0x4AFDE68A, 0x16B88B4A, 0x2AF5D08A)
                    3 -> intArrayOf(0x4AFB923C, 0x1C9333EA, 0x2AC084FC)
                    4 -> intArrayOf(0x4AFDA4AF, 0x1E9F1239, 0x2AF9C6D0)
                    5 -> intArrayOf(0x4AFBCFE8, 0x1A818CF8, 0x2AFFB7C5)
                    6 -> intArrayOf(0x4A7DD3FC, 0x1A4F46E5, 0x2A5EEAD4)
                    else -> intArrayOf(0x40FFFFFF, 0x10FFFFFF, 0x22FFFFFF)
                },
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderAccent = accent
            shaderTheme = th
        }

        private fun rebuildGeometry(w: Int, h: Int) {
            d = resources.displayMetrics.density
            cx = w * 0.5f
            cy = h * 0.5f
            diskR = 38f * d
            ringR = 35.5f * d
            ringRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
            ringP.strokeWidth = 3.2f * d
            tickP.strokeWidth = 4.2f * d
            tickGlowP.strokeWidth = 8.4f * d
            sparkP.strokeWidth = 1.85f * d

            // Optically balanced Apple/Stripe proportion checkmark
            fullTickPath.reset()
            fullTickPath.moveTo(cx - 13.5f * d, cy + 0.5f * d)
            fullTickPath.lineTo(cx - 3.5f * d, cy + 10.5f * d)
            fullTickPath.lineTo(cx + 14.8f * d, cy - 10.2f * d)
            tickMeasure.setPath(fullTickPath, false)
            tickLen = tickMeasure.length
            ready = true
            rebuildShaders()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0) rebuildGeometry(w, h)
        }

        private fun easeOutCubic(t: Float): Float {
            val f = 1f - t.coerceIn(0f, 1f)
            return 1f - f * f * f
        }

        private fun easeInCubic(t: Float): Float {
            val c = t.coerceIn(0f, 1f)
            return c * c * c
        }

        private fun easeOutBack(t: Float): Float {
            val c = t.coerceIn(0f, 1f) - 1f
            val s = 1.42f
            return 1f + c * c * ((s + 1f) * c + s)
        }

        private val ticker = object : Runnable {
            override fun run() {
                if (!running) return
                val raw = (SystemClock.uptimeMillis() - startMs).toFloat() / durMs.toFloat()
                if (raw >= 1f) {
                    running = false
                    progress = uEnd
                    val cb = onDone
                    onDone = null
                    if (cb == null) visibility = View.GONE
                    cb?.invoke()
                    return
                }
                progress = uStart + raw.coerceIn(0f, 1f) * (uEnd - uStart)
                invalidate()
                postOnAnimation(this)
            }
        }

        fun play(color: Int = ACCENT, fast: Boolean = false, onEnd: (() -> Unit)? = null) {
            removeCallbacks(ticker)
            accent = color
            if (ready && (shaderAccent != color || shaderTheme != activeTheme())) rebuildShaders()
            if (fast) {
                uStart = 0.26f
                uEnd = 0.68f
                durMs = 130L
            } else {
                uStart = 0f
                uEnd = 1f
                durMs = 560L
            }
            onDone = onEnd
            progress = uStart
            startMs = SystemClock.uptimeMillis()
            running = true
            visibility = View.VISIBLE
            bringToFront()
            invalidate()
            postOnAnimation(ticker)
        }

        fun stop() {
            running = false
            onDone = null
            removeCallbacks(ticker)
            visibility = View.GONE
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            stop()
        }

        override fun onDraw(c: Canvas) {
            if (!ready || !running) return
            val u = progress
            val rgb = accent and 0x00FFFFFF

            // 1. Master scale, opacity and gentle upward lift on exit
            val inScale = if (u < 0.24f) 0.64f + 0.36f * easeOutBack(u / 0.24f) else 1f
            val popScale = if (u in 0.38f..0.58f) {
                1f + 0.068f * Math.sin(((u - 0.38f) / 0.20f) * Math.PI).toFloat()
            } else 1f
            val outT = if (u > 0.76f) easeInCubic((u - 0.76f) / 0.24f) else 0f
            val inAlpha = if (u < 0.12f) easeOutCubic(u / 0.12f) else 1f
            val masterA = (inAlpha * (1f - outT)).coerceIn(0f, 1f)
            if (masterA <= 0.005f) return
            val scale = inScale * popScale * (1f - 0.12f * outT)
            val liftY = -8f * d * outT

            c.save()
            c.translate(0f, liftY)

            // 2. Expanding outer shock ring + 6 minimalist sparkle rays at completion moment
            if (u in 0.36f..0.76f) {
                val bt = ((u - 0.36f) / 0.40f).coerceIn(0f, 1f)
                val eb = easeOutCubic(bt)
                val fade = (1f - eb) * (1f - eb) * masterA
                val pulseA = (fade * 0.56f * 255f).toInt().coerceIn(0, 255)
                if (pulseA > 2) {
                    pulseP.strokeWidth = (2.4f - 1.6f * eb) * d
                    pulseP.color = (pulseA shl 24) or rgb
                    c.drawCircle(cx, cy, ringR + 22f * d * eb, pulseP)
                }
                val rayA = (Math.sin(bt * Math.PI).toFloat() * masterA * 0.85f * 255f).toInt().coerceIn(0, 255)
                if (rayA > 2) {
                    sparkP.color = (rayA shl 24) or rgb
                    val rIn = diskR + (5f + 13f * eb) * d
                    val rOut = diskR + (10.5f + 14.5f * eb) * d
                    if (rOut > rIn + 0.5f) {
                        for (i in 0 until 6) {
                            val cos = rayCos[i]
                            val sin = raySin[i]
                            c.drawLine(cx + cos * rIn, cy + sin * rIn, cx + cos * rOut, cy + sin * rOut, sparkP)
                        }
                    }
                }
            }

            c.scale(scale, scale, cx, cy)

            // 3. Soft emerald/purple radial aura behind the dark glass badge
            val glowA = (masterA * (0.75f + 0.25f * (if (u in 0.35f..0.60f) 1f else 0.7f)) * 255f).toInt().coerceIn(0, 255)
            glowP.alpha = glowA
            c.drawCircle(cx, cy, diskR * 1.95f, glowP)

            // 4. Dark frosted-glass disc + subtle specular glass rim
            val discA = (masterA * 255f).toInt().coerceIn(0, 255)
            diskP.alpha = discA
            c.drawCircle(cx, cy, diskR, diskP)
            diskRimP.alpha = discA
            c.drawCircle(cx, cy, diskR - 0.5f * d, diskRimP)

            // 5. Smooth circular progress ring sweeping 0 -> 360 deg
            if (u > 0.03f) {
                val rt = easeOutCubic(((u - 0.03f) / 0.30f).coerceIn(0f, 1f))
                val rA = (masterA * 245f).toInt().coerceIn(0, 255)
                ringP.color = (rA shl 24) or rgb
                c.drawArc(ringRect, -90f, 360f * rt, false, ringP)
            }

            // 6. Signature checkmark drawn smoothly via PathMeasure (API 26 HWUI safe via rLineTo(0,0))
            if (u > 0.16f && tickLen > 0f) {
                val tt = easeOutCubic(((u - 0.16f) / 0.28f).coerceIn(0f, 1f))
                drawTickPath.reset()
                tickMeasure.getSegment(0f, tickLen * tt, drawTickPath, true)
                drawTickPath.rLineTo(0f, 0f)
                val tgA = (masterA * 0.28f * 255f).toInt().coerceIn(0, 255)
                tickGlowP.color = (tgA shl 24) or rgb
                c.drawPath(drawTickPath, tickGlowP)
                val tA = (masterA * 255f).toInt().coerceIn(0, 255)
                val tickRgb = if (accent == PURPLE) 0xF8F5FF else 0xF4FFF8
                tickP.color = (tA shl 24) or tickRgb
                c.drawPath(drawTickPath, tickP)
            }

            c.restore()
        }
    }

    private fun playSuccess(color: Int = ACCENT, closeAfter: Boolean = false) {
        val fx = successFx
        if (fx == null) {
            if (closeAfter) quit()
            return
        }
        if (closeAfter) {
            pendingQuit = true
            fx.play(color, fast = true) {
                if (pendingQuit) {
                    pendingQuit = false
                    quit()
                }
            }
        } else {
            fx.play(color, fast = false, onEnd = null)
        }
    }

    private val BG = 0xFF070708.toInt()
    private val CARD = 0xFF131315.toInt()
    private val KEY = 0xFF1D1D20.toInt()
    private val TEXT = 0xFFF5F5F7.toInt()
    private val SUB = 0xFF8C8C93.toInt()
    private val ACCENT = 0xFF4ADE80.toInt()
    private val DANGER = 0xFFFF5A5F.toInt()
    private val BORDER = 0xFF27272B.toInt()   // artık kartlarda çizgi olarak çizilmiyor (box'a bak)
    private val GHOST = 0xFF2E2E33.toInt()    // sadece "+ New" butonlarının ince çizgisi
    private val PILL = 0x2E4ADE80          // ACCENT at ~18% opacity (subtle nav pill)
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    // template / account color palette (white text stays readable on all of them)

    // most commons
    // en çok kullanılanlar: editörde ilk görünür
    private val POPULAR = intArrayOf(
        0xFF3B6FE0.toInt(), // blue
        0xFF047857.toInt(), // green
        0xFFC0392B.toInt(), // red
        0xFFC2570C.toInt(), // orange
        0xFF6D28D9.toInt(), // purple
        0xFFBE185D.toInt()  // pink
    )

    // (>) okuna basınca açılan diğer renkler: 3 satır x 8 sütun
    private val MORE = intArrayOf(
        0xFF4A90D9.toInt(), 0xFF2D5BA8.toInt(), 0xFF1E3A8A.toInt(), 0xFF1B2A5C.toInt(),
        0xFF0369A1.toInt(), 0xFF0E7490.toInt(), 0xFF2A8C9A.toInt(), 0xFF0F766E.toInt(),

        0xFF3F7D4E.toInt(), 0xFF5B8C2A.toInt(), 0xFFB98A1F.toInt(), 0xFF9F1239.toInt(),
        0xFFB5476B.toInt(), 0xFF86198F.toInt(), 0xFF7A3FA0.toInt(), 0xFF4C1D95.toInt(),

        0xFF0B1F3A.toInt(), 0xFF2E3237.toInt(), 0xFF1F2937.toInt(), 0xFF44403C.toInt(),
        0xFF5A6670.toInt(), 0xFFE9E9EC.toInt(), 0xFFE8D9B5.toInt(), 0xFFBFE3D0.toInt()
    )
    private val WHITE = 0xFFFFFFFF.toInt()
    private val WHITE_SUB = 0xCCFFFFFF.toInt()
    private val MENU_ICON = 0xFF8C8C93.toInt()   // settings icon, drawn at 80% opacity

    // animation: very short and subtle, GPU-friendly property animations only
    private val DUR = 120L
    private val DOWN_DUR = 80L
    private val ease = DecelerateInterpolator()
    private val easeIO = AccelerateDecelerateInterpolator()
    private val UNDO_DUR = 60L
    private val easeOut = AccelerateInterpolator()

    private val accs = ArrayList<Acc>()
    private val tpls = ArrayList<Tpl>()
    private val txs = ArrayList<Tx>()
    private val cats = ArrayList<Cat>()    // categories made by the user
    private var nid = 2            // next free account id
    private var active = 0         // id of the active account
    private var tab = 0            // 0 = Templates (home), 1 = Accounts
    private var screen = 0         // 0 = main (tabs), 1 = Settings, 2 = Import & Export, 3 = Reorder categories, 4 = Reports
    private var repPeriod = 0      // 0 = Month, 1 = Year, 2 = All
    private var repMonthKey = -1   // year * 12 + month (0..11)
    private var repYear = -1
    private var repKind = 1        // 1 = Expense, 0 = Income
    private var repBreak = 0       // 0 = Categories, 1 = Templates, 2 = Names
    private var repChart = 0       // 0 = Donut, 1 = Trend, 2 = Insights
    private var picking = false    // a file picker is open: don't reset the screen when we come back
    private var enter = 0          // transition played by the next render(): 1 = Settings opening, 2 = Settings closing, 3 = quick fade
    private var edit = false
    private var autoClose = false
    private var vibrate = true     // Vibration setting (Edit mode)
    private var lang = "tr"        // "tr" or "en", Turkish is the default
    private var winterMode = 0     // 0 = Auto (Dec 15 - Jan 15), 1 = On, 2 = Off
    private var snowHeavy = false  // Heavy snowfall mode ("Sağanak kar") for Winter theme
    private var nyMode = 0         // 0 = Auto (Dec 31 - Jan 1), 1 = On, 2 = Off
    private var nyBurst = false    // Fireworks show mode ("Havai fişek gösterisi") for New Year theme
    private var hwMode = 0         // 0 = Auto (Oct 25 - Nov 1), 1 = On, 2 = Off
    private var hwSpooky = false   // Haunted night mode ("Perili gece") for Halloween theme
    private var valMode = 0        // 0 = Auto (Feb 13 - Feb 15), 1 = On, 2 = Off
    private var valPetals = false  // Petal shower mode ("Gül yağmuru") for Valentine's Day theme
    private var sakMode = 0        // 0 = Auto (Mar 25 - Apr 10), 1 = On, 2 = Off
    private var sakStorm = false   // Sakura storm mode ("Sakura fırtınası") for Sakura theme
    private var perMode = 0        // 0 = Auto (Aug 11 - Aug 13), 1 = On, 2 = Off
    private var perStorm = false   // Meteor storm mode ("Meteor fırtınası") for Perseid Meteor Shower theme
    private var cfgCorrupt = false // true when stored cfg couldn't be parsed: blocks all disk overwrites until restored/reset
    private var cfgRecovered = false // true once on startup if cfg was auto-repaired from cfg_bak

    private val LOC_TR = Locale.forLanguageTag("tr-TR")
    private fun loc(): Locale = if (lang == "tr") LOC_TR else Locale.US

    // O(1) lookup caches and memoized ledger/history state (invalidated on mutations)
    private val accMap = HashMap<Int, Acc>()
    private var accDirty = true
    private val catNameCache = HashMap<String, String>()
    private var catCacheLang = ""
    private var catDirty = true
    private var cachedBals: HashMap<Int, Double>? = null
    private var balDirty = true
    private class MonthGroup(
        val key: Int, val year: Int, val list: ArrayList<Tx>, val tot: Tot,
        var totalCount: Int = 0, var sampleTs: Long = 0L
    )
    private var cachedMonths: LinkedHashMap<Int, MonthGroup>? = null
    private var histDirty = true
    private lateinit var bootFile: File
    private var allTxLoaded = true
    private var bootMaxAccId = -1
    private val bootDeltas = HashMap<Int, Double>()
    private var lastAddedTx: Tx? = null
    private val calCache: Calendar = Calendar.getInstance()
    private var fmtLang = ""
    private var txDfCache: SimpleDateFormat? = null
    private var monDfCache: SimpleDateFormat? = null

    private fun invalidateAccs() {
        accDirty = true
        balDirty = true
        if (allTxLoaded) histDirty = true
    }

    private fun invalidateCats() {
        catDirty = true
    }

    private fun invalidateTx() {
        balDirty = true
        if (allTxLoaded) histDirty = true
    }

    private fun ensureAccMap() {
        if (!accDirty) return
        accMap.clear()
        for (a in accs) accMap[a.id] = a
        accDirty = false
    }

    private fun ensureDateFmts() {
        if (fmtLang == lang && txDfCache != null && monDfCache != null) return
        val l = loc()
        txDfCache = SimpleDateFormat("d MMM, HH:mm", l)
        monDfCache = SimpleDateFormat("MMMM yyyy", l)
        fmtLang = lang
    }

    private fun txDateFmt(): SimpleDateFormat {
        ensureDateFmts()
        return txDfCache!!
    }

    private fun monthDateFmt(): SimpleDateFormat {
        ensureDateFmts()
        return monDfCache!!
    }

    private fun monthKeyOf(t: Long): Int {
        calCache.timeInMillis = t
        return calCache.get(Calendar.YEAR) * 12 + calCache.get(Calendar.MONTH)
    }

    // Fast raw-string extractor for simple ASCII JSON fields like "id"/"ref" before falling back to JSONObject
    private fun jsonField(line: String, token: String): String? {
        val i = line.indexOf(token)
        if (i < 0) return null
        val start = i + token.length
        val end = line.indexOf('"', start)
        return if (end > start) line.substring(start, end) else null
    }

    // English text -> Turkish text. Anything not in this list is shown as it is.
    private val TR = mapOf(
        "Total Balance" to "Toplam Bakiye",
        "Active account" to "Aktif hesap",
        "Active" to "Aktif",
        "Templates" to "Şablonlar",
        "Accounts" to "Hesaplar",
        "Account" to "Hesap",
        "Template" to "Şablon",
        "+ New Template" to "+ Yeni Şablon",
        "+ New Account" to "+ Yeni Hesap",
        "Recent Activity" to "Son Hareketler",
        "No transactions yet" to "Henüz işlem yok",
        "Show less" to "Daha az göster",
        "Expenses" to "Giderler",
        "Incomes" to "Gelirler",
        "Undo" to "Geri al",
        "Edit" to "Düzenle",
        "Done" to "Bitti",
        "Delete" to "Sil",
        "Cancel" to "İptal",
        "Save" to "Kaydet",
        "Import" to "İçe aktar",
        "Name" to "Ad",
        "Amount" to "Tutar",
        "Look" to "Görünüm",
        "Charged from" to "Çekilecek hesap",
        "Expense" to "Gider",
        "Income" to "Gelir",
        "Negative" to "Eksi",
        "Positive" to "Artı",
        "Image ✓" to "Görsel ✓",
        "Choose image" to "Görsel seç",
        "Image" to "Görsel",
        "Select Account" to "Hesap Seç",
        "Edit Account" to "Hesabı Düzenle",
        "New Account" to "Yeni Hesap",
        "Edit Template" to "Şablonu Düzenle",
        "New Template" to "Yeni Şablon",
        "Account name" to "Hesap adı",
        "Account name (e.g. Gold, Dollar, Bitcoin)" to "Hesap adı (örn. Altın, Dolar, Bitcoin)",
        "Account name (e.g. Arcade, Meal card)" to "Hesap adı (örn. Lunapark, Yemekhane kartı)",
        "Current balance" to "Mevcut bakiye",
        "Starting balance" to "Başlangıç bakiyesi",
        "Enter a name" to "Bir ad gir",
        "Enter an amount" to "Bir tutar gir",
        "Note (optional)" to "Not (isteğe bağlı)",
        "From" to "Nereden",
        "To" to "Nereye",
        "Transfer needs two accounts" to "Transfer için iki hesap gerekir",
        "Transaction" to "İşlem",
        "Category" to "Kategori",
        "Category name" to "Kategori adı",
        "Date" to "Tarih",
        "Today" to "Bugün",
        "Yesterday" to "Dün",
        "Edit Transaction" to "İşlemi Düzenle",
        "Template only" to "Sadece şablon",
        "Hidden from the Income and Expense lists" to "Gelir ve Gider listelerinde görünmez",
        "Template only account" to "Sadece şablon hesabı",
        "Ask amount on tap" to "Dokununca tutarı sor",
        "Type the price every time, e.g. coffee or cigarettes" to "Fiyatı her seferinde gir, örn. kahve veya sigara",
        "Default amount (optional)" to "Varsayılan tutar (isteğe bağlı)",
        "+ New" to "+ Yeni",
        "Add" to "Ekle",
        "Groceries" to "Market",
        "Food & Drink" to "Yeme-İçme",
        "Transport" to "Ulaşım",
        "Shopping" to "Alışveriş",
        "Bills" to "Faturalar",
        "Subscriptions" to "Abonelikler",
        "Other" to "Diğer",
        "Salary" to "Maaş",
        "Scholarship / Allowance" to "Burs / Harçlık",
        "Extra income" to "Ek gelir",
        "Investment return" to "Yatırım getirisi",
        "Gift" to "Hediye",
        "Refund" to "İade",
        "Settings" to "Ayarlar",
        "Reorder categories" to "Kategorileri sırala",
        "Change the order of your categories" to "Kategorilerinin sırasını değiştir",
        "Hold a category and drag it to move it" to "Taşımak için bir kategoriye basılı tutup sürükle",
        "Delete category?" to "Kategori silinsin mi?",
        "Danger zone" to "Tehlikeli bölge",
        "Reset my data" to "Verilerimi sıfırla",
        "Delete everything and restore the app settings" to "Her şeyi sil ve uygulama ayarlarını sıfırla",
        "Reset my data?" to "Verilerim sıfırlansın mı?",
        "Are you absolutely sure?" to "Kesinlikle emin misin?",
        "Continue" to "Devam",
        "Reset everything" to "Her şeyi sıfırla",
        "All data was reset" to "Tüm veriler sıfırlandı",
        "Couldn't reset data" to "Veriler sıfırlanamadı",
        "Change category?" to "Kategori değişsin mi?",
        "Yes" to "Evet",
        "No" to "Hayır",
        "No categories" to "Kategori yok",
        "Language" to "Dil",
        "Vibration" to "Titreşim",
        "Save & close app on template tap" to "Şablona dokununca kaydet ve uygulamayı kapat",
        "Edit templates & accounts" to "Şablonları ve hesapları düzenle",
        "Reorder, rename, change look or delete" to "Sırala, yeniden adlandır, görünümü değiştir veya sil",
        "Import & Export" to "İçe ve Dışa Aktar",
        "Back up or restore your data" to "Verilerini yedekle veya geri yükle",
        "Export data" to "Verileri dışa aktar",
        "Save a backup file" to "Yedek dosyası kaydet",
        "Import data" to "Verileri içe aktar",
        "Restore from a backup file" to "Yedek dosyasından geri yükle",
        "A backup keeps your accounts, templates, transactions and photos in one file. Importing replaces everything that is on this phone right now." to
                "Yedek dosyası hesaplarını, şablonlarını, işlemlerini ve fotoğraflarını tek dosyada tutar. İçe aktarmak şu an telefondaki her şeyi değiştirir.",
        "Tap a template to edit it · hold and drag to reorder" to "Düzenlemek için bir şablona dokun · sıralamak için basılı tutup sürükle",
        "Tap an account to rename it, set its balance, change its look or delete it · hold and drag to reorder" to
                "Yeniden adlandırmak, bakiyesini ayarlamak, görünümünü değiştirmek veya silmek için bir hesaba dokun · sıralamak için basılı tutup sürükle",
        "Delete account?" to "Hesap silinsin mi?",
        "Import this backup?" to "Bu yedek içe aktarılsın mı?",
        "Couldn't save entry" to "Kayıt kaydedilemedi",
        "Couldn't delete account" to "Hesap silinemedi",
        "Delete month?" to "Ay silinsin mi?",
        "Delete transaction?" to "İşlem silinsin mi?",
        "Delete template?" to "Şablon silinsin mi?",
        "Couldn't delete month" to "Ay silinemedi",
        "Hold a month to delete it" to "Silmek için bir aya basılı tut",
        "No gallery app found" to "Galeri uygulaması bulunamadı",
        "Couldn't load image" to "Görsel yüklenemedi",
        "No file manager found" to "Dosya yöneticisi bulunamadı",
        "Backup saved" to "Yedek kaydedildi",
        "Couldn't save backup" to "Yedek kaydedilemedi",
        "File is too big" to "Dosya çok büyük",
        "This is not a valid Wallet Fast backup" to "Bu geçerli bir Wallet Fast yedeği değil",
        "Couldn't import" to "İçe aktarılamadı",
        "Data imported" to "Veriler içe aktarıldı",
        "transaction" to "işlem",
        "month" to "ay",
        "account" to "hesap",
        "template" to "şablon",
        "Options" to "Seçenekler",
        "Savings account" to "Birikim hesabı",
        "Savings Accounts" to "Birikim Hesapları",
        "+ New Savings Account" to "+ Yeni Birikim Hesabı",
        "New Savings Account" to "Yeni Birikim Hesabı",
        "Edit Savings Account" to "Birikim Hesabını Düzenle",
        "Savings" to "Birikim",
        "Active Accounts" to "Aktif Hesaplar",
        "Passive Accounts" to "Pasif Hesaplar",
        "+ New Passive Account" to "+ Yeni Pasif Hesap",
        "New Passive Account" to "Yeni Pasif Hesap",
        "Edit Passive Account" to "Pasif Hesabı Düzenle",
        "Passive" to "Pasif",
        "Passive account" to "Pasif hesap",
        "Excluded from Total Balance (e.g. arcade or meal card)" to "Toplam Bakiye'ye dahil edilmez (örn. lunapark veya yemekhane kartı)",
        "Unit" to "Birim",
        "Unit (e.g. gram, USD, BTC)" to "Birim (örn. gram, USD, BTC)",
        "Hide from Income & Expense" to "Gelir ve Gider'de gizle",
        "Still available in Transfer" to "Transfer'de yine de görünür",
        "Hidden" to "Gizli",
        "Can't be the active account" to "Aktif hesap olamaz",
        "Sent" to "Giden",
        "Received" to "Gelen",
        "Winter theme" to "Kış teması",
        "New Year theme" to "Yılbaşı teması",
        "Themes" to "Temalar",
        "Default" to "Varsayılan",
        "Heavy snowfall" to "Sağanak kar",
        "Denser snow & stronger winter wind" to "Daha yoğun kar ve rüzgâr",
        "Auto Dec 15 – Jan 15" to "15 Ara – 15 Oca arası otomatik",
        "Auto Dec 31 – Jan 1" to "31 Ara – 1 Oca arası otomatik",
        "Fireworks show" to "Havai fişek gösterisi",
        "More frequent fireworks & confetti" to "Daha yoğun havai fişek ve konfeti",
        "Halloween theme" to "Cadılar Bayramı teması",
        "Auto Oct 25 – Nov 1" to "25 Eki – 1 Kas arası otomatik",
        "Haunted night" to "Perili gece",
        "More bats, denser mist & embers" to "Daha fazla yarasa, yoğun sis ve kıvılcım",
        "Valentine's Day theme" to "Sevgililer Günü teması",
        "Auto Feb 13 – Feb 15" to "13 – 15 Şub arası otomatik",
        "Petal shower" to "Gül yağmuru",
        "More falling petals & glowing hearts" to "Daha yoğun gül yaprakları ve ışıltılar",
        "Sakura theme" to "Sakura teması",
        "Auto Mar 25 – Apr 10" to "25 Mar – 10 Nis arası otomatik",
        "Sakura storm" to "Sakura fırtınası",
        "Denser petals & stronger spring breeze" to "Daha yoğun yapraklar ve bahar rüzgârı",
        "Perseid Meteor Shower" to "Perseid Meteor Yağmuru",
        "Auto Aug 11 – Aug 13" to "11 – 13 Ağu arası otomatik",
        "Meteor storm" to "Meteor fırtınası",
        "Peak-hour meteors & bright fireballs" to "Daha sık meteorlar ve parlak ateş topları",
        "Auto" to "Oto",
        "On" to "Açık",
        "Off" to "Kapalı",
        "Couldn't read settings" to "Ayarlar okunamadı",
        "Saving is paused so your stored data isn't overwritten. You can restore a backup or reset." to
                "Kayıtlı verilerinin üzerine yazılmaması için kaydetme durduruldu. Yedekten geri yükleyebilir veya verileri sıfırlayabilirsin.",
        "Import backup" to "Yedek yükle",
        "Reset" to "Sıfırla",
        "Settings were repaired from backup" to "Ayarlar otomatik yedekten onarıldı",
        "Saving is paused until settings are restored" to "Ayarlar kurtarılana kadar kaydetme durduruldu",
        "Reports" to "Raporlar",
        "Month" to "Ay",
        "Year" to "Yıl",
        "All" to "Tümü",
        "Net" to "Net",
        "Donut" to "Halka",
        "Trend" to "Zaman",
        "Insights" to "Özet",
        "Categories" to "Kategoriler",
        "Names" to "İsimler",
        "Uncategorized" to "Kategorisiz",
        "Untitled" to "İsimsiz",
        "Non-template" to "Şablon dışı",
        "Deleted" to "Silinmiş",
        "No data for this period" to "Bu dönemde işlem yok",
        "Daily avg" to "Günlük ort.",
        "Monthly avg" to "Aylık ort.",
        "Highest" to "En yüksek",
        "Most frequent" to "En sık",
        "Savings rate" to "Tasarruf oranı",
        "Select month" to "Ay seç",
        "Select year" to "Yıl seç",
        "Total expense" to "Toplam gider",
        "Total income" to "Toplam gelir",
        "Tap a bar to inspect" to "Detay için bir sütuna dokun",
        "All time" to "Tüm zamanlar",
        "avg" to "ort.",

    )

    private fun s(en: String): String = if (lang == "tr") (TR[en] ?: en) else en
    private var lastTap = 0L
    private var lastTapIdx = -1    // which template was tapped last (for per-template cooldown)
    private var navAnim = false    // play the nav pill fade-in on the next render
    private var newTxId: String? = null // newest history row fades in once
    private var frame: FrameLayout? = null
    private var snowBack: WinterSnowView? = null
    private var snowFront: WinterSnowView? = null
    private var nyBack: NewYearFxView? = null
    private var nyFront: NewYearFxView? = null
    private var hwBack: HalloweenFxView? = null
    private var hwFront: HalloweenFxView? = null
    private var valBack: ValentineFxView? = null
    private var valFront: ValentineFxView? = null
    private var sakBack: SakuraFxView? = null
    private var sakFront: SakuraFxView? = null
    private var perBack: PerseidFxView? = null
    private var successFx: SuccessCheckView? = null
    private var pendingQuit = false
    private var sheet: View? = null
    private lateinit var file: File
    private lateinit var fontReg: Typeface
    private lateinit var fontBold: Typeface

    // template / account images
    private val bmpCache = HashMap<String, Bitmap>()
    private var imgCb: ((String?) -> Unit)? = null
    private var onSheetClose: (() -> Unit)? = null

    // swipe tracking
    private var swX = 0f
    private var swY = 0f
    private var swT = 0L
    private var swArmed = false
    private var pullOpen = false
    private var pullClose = false
    private var openSwipeHolder: View? = null
    private var closeOpenSwipe: (() -> Unit)? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setupEdgeToEdge()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        fontReg = resources.getFont(R.font.open_sans_regular)
        fontBold = resources.getFont(R.font.open_sans_bold)
        file = File(filesDir, "transactions.jsonl")
        bootFile = File(filesDir, "tx_boot.json")
        migrateStrayFile()
        loadCfg()
        loadTx()
        buildFrame()
        render()
        if (cfgRecovered) {
            cfgRecovered = false
            frame?.post { snack("Settings were repaired from backup") }
        }
    }

    override fun onRestart() {
        super.onRestart()
        // coming back from our own file picker: stay where we are
        if (picking) {
            picking = false
            return
        }
        // App always comes back on the Templates tab
        if (sheet == null && (tab != 0 || edit || screen != 0)) {
            tab = 0
            edit = false
            screen = 0
            render()
        }
    }

    override fun onResume() {
        super.onResume()
        picking = false   // onRestart (if any) has already run; the picker is closed now
        updateWinterChrome()
        for (a in jig.values) if (a.isPaused) a.resume()
    }

    override fun onPause() {
        super.onPause()
        if (pendingQuit) {
            pendingQuit = false
            quit()
            return
        }
        snowBack?.setActive(false)
        snowFront?.setActive(false)
        nyBack?.setActive(false)
        nyFront?.setActive(false)
        hwBack?.setActive(false)
        hwFront?.setActive(false)
        valBack?.setActive(false)
        valFront?.setActive(false)
        sakBack?.setActive(false)
        sakFront?.setActive(false)
        perBack?.setActive(false)
        successFx?.stop()
        for (a in jig.values) a.pause()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (pendingQuit) return
        when {
            over != null -> closeOver()
            sheet != null -> if (sheet === addMenu) closeAddMenu() else closeSheet()
            screen == 2 || screen == 3 || screen == 5 -> { screen = 1; enter = 3; render() }
            screen == 4 -> { screen = 0; enter = 3; render() }
            screen == 1 -> { screen = 0; enter = 2; render() }
            tab != 0 -> { tab = 0; navAnim = true; render() }
            else -> super.onBackPressed()
        }
    }

    // Swipe left/right anywhere on screen to switch tabs (threshold based, no live drag)
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (pendingQuit) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swX = ev.rawX
                swY = ev.rawY
                swT = ev.eventTime
                swArmed = sheet == null && screen == 0
                // tapping outside an open swiped transaction row closes it
                openSwipeHolder?.let { h ->
                    val loc = IntArray(2)
                    h.getLocationOnScreen(loc)
                    val inside = ev.rawX >= loc[0] && ev.rawX <= loc[0] + h.width &&
                            ev.rawY >= loc[1] && ev.rawY <= loc[1] + h.height
                    if (!inside) closeOpenSwipe?.invoke()
                }
                // "Hitting the wall": Opening/Closing only works when the top wall
                val s = sv
                pullOpen = sheet == null && screen == 0 && !edit && s != null && !s.canScrollVertically(-1)
                pullClose = sheet == null && screen == 1 && s != null && !s.canScrollVertically(1)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                swArmed = false
                pullOpen = false
                pullClose = false
            }
        }
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP && swArmed) {
            swArmed = false
            val dx = ev.rawX - swX
            val dy = ev.rawY - swY
            val fast = ev.eventTime - swT < 600
            val far = Math.abs(dx) > dp(80).toFloat()
            val horizontal = Math.abs(dx) > Math.abs(dy) * 2f
            if (sheet == null && screen == 0 && fast && far && horizontal) {
                val to = if (dx < 0) 1 else 0   // Left -> Accounts, Right -> Templates
                if (to != tab) {
                    tab = to
                    navAnim = true
                    render()
                }
            }
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP && (pullOpen || pullClose)) {
            val open = pullOpen
            val close = pullClose
            pullOpen = false
            pullClose = false
            val dx = ev.rawX - swX
            val dy = ev.rawY - swY
            val fast = ev.eventTime - swT < 700
            val far = Math.abs(dy) > dp(80).toFloat()
            val vertical = Math.abs(dy) > Math.abs(dx) * 2f
            val s = sv
            if (sheet == null && s != null && fast && far && vertical) {
                if (open && dy > 0f && screen == 0 && !edit && !s.canScrollVertically(-1)) {
                    screen = 1          // pull down -> Settings open (with same animation)
                    enter = 1
                    render()
                } else if (close && dy < 0f && screen == 1 && !s.canScrollVertically(1)) {
                    screen = 0          // push up -> Settings close
                    enter = 2
                    render()
                }
            }
        }
        return handled
    }

    // ---------- data ----------
    private fun defaults() {
        accs.clear(); tpls.clear()
        cats.clear(); cats.addAll(builtinCats())
        accs.add(Acc(0, "${s("Account")} 1", 0.0))
        accs.add(Acc(1, "${s("Account")} 2", 0.0))
        nid = 2
        active = 0
        tpls.add(Tpl(if (lang == "tr") "Otobüs" else "Bus", -10.0))
        tpls.add(Tpl(if (lang == "tr") "Yemekhane" else "Cafeteria", -50.0))
        invalidateAccs()
        invalidateCats()
    }

    private fun accOf(id: Int): Acc? {
        ensureAccMap()
        return accMap[id]
    }

    private fun activeAcc(): Acc = accOf(active) ?: accs.firstOrNull { it.plain } ?: accs[0]

    // first free "Account N" / "Passive N" / "Savings N" name (kind: 0 = active, 1 = passive, 2 = savings)
    private fun newAccName(kind: Int = 0): String {
        val used = accs.map { it.name }.toSet()
        val p = s(when (kind) { 2 -> "Savings"; 1 -> "Passive"; else -> "Account" })
        var n = 1
        while ("$p $n" in used) n++
        return "$p $n"
    }

    @SuppressLint("ApplySharedPref")
    private fun loadCfg() {
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        val rawCfg = sp.getString("cfg", null)
        if (rawCfg == null) {
            cfgCorrupt = false
            defaults()
            saveCfg(true)
            return
        }
        try {
            val parsed = parseCfg(JSONObject(rawCfg))
            applyCfg(parsed)
            cfgCorrupt = false
            val bak = sp.getString("cfg_bak", null)
            if (parsed.migrated) {
                val norm = cfgJson().toString()
                val ed = sp.edit()
                var dirty = false
                if (norm != rawCfg) { ed.putString("cfg", norm); dirty = true }
                if (bak != norm) { ed.putString("cfg_bak", norm); dirty = true }
                if (dirty) ed.apply()
            } else if (bak != rawCfg) {
                sp.edit().putString("cfg_bak", rawCfg).apply()
            }
        } catch (e: Exception) {
            // Try automatic self-healing from the last known good backup snapshot first
            val bak = sp.getString("cfg_bak", null)
            if (bak != null) {
                try {
                    applyCfg(parseCfg(JSONObject(bak)))
                    cfgCorrupt = false
                    cfgRecovered = true
                    val norm = cfgJson().toString()
                    sp.edit()
                        .putString("cfg_corrupt", rawCfg)
                        .putString("cfg", norm)
                        .putString("cfg_bak", norm)
                        .commit()
                    return
                } catch (_: Exception) {
                }
            }
            // Never overwrite an existing saved config if parsing fails; lock writes until restored or reset
            cfgCorrupt = true
            defaults()
        }
    }

    // reads the config JSON (also the "cfg" part of a backup); throws if it is not usable
    private fun parseCfg(o: JSONObject): Cfg {
        var migrated = false
        val list = ArrayList<Acc>()
        val a = o.getJSONArray("accs")
        for (i in 0 until a.length()) {
            val x = a.getJSONObject(i)
            // old configs have no "id": the list position was the id back then
            if (!x.has("id")) migrated = true
            list.add(
                Acc(
                    x.optInt("id", i),
                    x.getString("n"),
                    x.getDouble("o"),
                    x.optInt("col", 0),
                    x.optString("img", "").ifEmpty { null },
                    x.optBoolean("tpo", false),
                    x.optBoolean("sav", false),
                    x.optString("unit", ""),
                    x.optBoolean("pas", false)
                )
            )
        }
        if (list.isEmpty()) throw IllegalArgumentException("no accounts")
        val ids = HashSet<Int>()
        var top = 0
        for (ac in list) {
            if (!ids.add(ac.id)) throw IllegalArgumentException("duplicate account id")
            if (ac.id > top) top = ac.id
        }
        // at least one normal account must exist (quick add and the active account need it)
        if (list.none { it.plain }) {
            migrated = true
            val first = list.firstOrNull { !it.sav && !it.pas } ?: list.firstOrNull { !it.sav } ?: list[0]
            first.sav = false
            first.pas = false
            first.tplOnly = false
        }
        val savIds = HashSet<Int>()
        for (ac in list) if (ac.sav) savIds.add(ac.id)
        val tl = ArrayList<Tpl>()
        val t = o.getJSONArray("tpls")
        for (i in 0 until t.length()) {
            val x = t.getJSONObject(i)
            val c = x.optInt("c", -1)
            val validC = if (c in ids && c !in savIds) c else -1
            if (validC != c) migrated = true
            val rawTid = x.optString("tid", "")
            val tid = if (rawTid.isEmpty()) {
                migrated = true
                UUID.randomUUID().toString().replace("-", "").substring(0, 10)
            } else rawTid
            tl.add(
                Tpl(
                    x.getString("l"),
                    x.getDouble("a"),
                    validC,
                    x.optInt("col", 0),
                    x.optString("img", "").ifEmpty { null },
                    x.optInt("ask", 0),
                    x.optString("cat", ""),
                    tid
                )
            )
        }
        val cl = ArrayList<Cat>()
        val ca = o.optJSONArray("cats")
        if (ca != null) {
            for (i in 0 until ca.length()) {
                try {
                    val x = ca.getJSONObject(i)
                    val cid = x.getString("id")
                    if (cid.isEmpty() || cl.any { it.id == cid }) { migrated = true; continue }
                    cl.add(Cat(cid, x.getString("n"), if (x.optInt("k", 1) == 0) 0 else 1))
                } catch (e: Exception) {
                    migrated = true
                }
            }
        }
        // older files hold only the user's own categories: the built-in ones are added in front of them
        if (o.optInt("cv", 0) < 1) {
            migrated = true
            cl.addAll(0, builtinCats())
        }
        val known = HashSet<String>()
        for (c in cl) known.add(c.id)
        for (tp in tl) if (tp.cat.isNotEmpty() && tp.cat !in known) { tp.cat = ""; migrated = true }
        val rawAct = o.optInt("active", 0)
        var act = rawAct
        if (act !in ids || list.any { it.id == act && !it.plain }) {
            migrated = true
            act = (list.firstOrNull { it.plain } ?: list[0]).id
        }
        val rawNid = o.optInt("nid", 0)
        val effNid = Math.max(rawNid, top + 1)
        if (effNid != rawNid) migrated = true
        return Cfg(
            list, tl, act,
            effNid,
            o.optBoolean("ac", false),
            o.optBoolean("vib", true),
            o.optString("lang", "tr").let { if (it == "en") "en" else "tr" },
            cl,
            o.optInt("wm", 0).coerceIn(0, 2),
            migrated,
            o.optBoolean("sh", false),
            o.optInt("nym", 0).coerceIn(0, 2),
            o.optBoolean("nyb", false),
            o.optInt("hwm", 0).coerceIn(0, 2),
            o.optBoolean("hws", false),
            o.optInt("vm", 0).coerceIn(0, 2),
            o.optBoolean("vp", false),
            o.optInt("skm", 0).coerceIn(0, 2),
            o.optBoolean("sks", false),
            o.optInt("pm", 0).coerceIn(0, 2),
            o.optBoolean("ps", false)
        )
    }

    private fun applyCfg(c: Cfg) {
        accs.clear(); accs.addAll(c.accs)
        tpls.clear(); tpls.addAll(c.tpls)
        active = c.active
        nid = c.nid
        autoClose = c.autoClose
        vibrate = c.vibrate
        lang = c.lang
        winterMode = c.winterMode
        snowHeavy = c.snowHeavy
        nyMode = c.nyMode
        nyBurst = c.nyBurst
        hwMode = c.hwMode
        hwSpooky = c.hwSpooky
        valMode = c.valMode
        valPetals = c.valPetals
        sakMode = c.sakMode
        sakStorm = c.sakStorm
        perMode = c.perMode
        perStorm = c.perStorm
        cats.clear(); cats.addAll(c.cats)
        invalidateAccs()
        invalidateCats()
    }

    private fun cfgJson(): JSONObject {
        val a = JSONArray()
        accs.forEach {
            a.put(
                JSONObject().put("id", it.id).put("n", it.name).put("o", it.open)
                    .put("col", it.color).put("img", it.img ?: "").put("tpo", it.tplOnly)
                    .put("sav", it.sav).put("unit", it.unit).put("pas", it.pas)
            )
        }
        val t = JSONArray()
        tpls.forEach {
            t.put(
                JSONObject().put("tid", it.id).put("l", it.label).put("a", it.amt).put("c", it.acc).put("ask", it.ask).put("cat", it.cat)
                    .put("col", it.color).put("img", it.img ?: "")
            )
        }
        return JSONObject().put("accs", a).put("tpls", t).put("active", active)
            .put("nid", nid).put("ac", autoClose).put("vib", vibrate).put("lang", lang)
            .put("wm", winterMode).put("sh", snowHeavy).put("nym", nyMode).put("nyb", nyBurst)
            .put("hwm", hwMode).put("hws", hwSpooky).put("vm", valMode).put("vp", valPetals)
            .put("skm", sakMode).put("sks", sakStorm).put("pm", perMode).put("ps", perStorm)
            .put("cv", 1).put("cats", catsJson())
    }

    @SuppressLint("ApplySharedPref")
    private fun saveCfg(sync: Boolean = false) {
        if (cfgCorrupt) {
            snack("Saving is paused until settings are restored")
            return
        }
        val json = cfgJson().toString()
        val ed = getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("cfg", json)
        if (sync) {
            ed.putString("cfg_bak", json)
            ed.commit()
        } else {
            ed.apply()
        }
    }

    // One-time rescue: an earlier build of this version wrote to "telefon.jsonl" by mistake.
    // If that file exists, its lines are moved back into transactions.jsonl. Safe to delete later.
    private fun migrateStrayFile() {
        val stray = File(filesDir, "telefon.jsonl")
        if (!stray.exists()) return
        try {
            val txt = stray.readText()
            if (txt.isNotEmpty()) {
                if (file.exists() && file.length() > 0L) {
                    val last = file.readText().last()
                    if (last != '\n') file.appendText("\n")
                }
                file.appendText(if (txt.endsWith("\n")) txt else txt + "\n")
            }
            stray.delete()
        } catch (e: Exception) {
        }
    }

    private fun tryLoadBootCache(): Boolean {
        val fileLen = if (file.exists()) file.length() else 0L
        if (fileLen == 0L) {
            txs.clear()
            bootDeltas.clear()
            bootMaxAccId = -1
            allTxLoaded = true
            cachedMonths = LinkedHashMap()
            histDirty = false
            balDirty = true
            return true
        }
        if (!bootFile.exists()) return false
        return try {
            val o = JSONObject(bootFile.readText())
            if (o.optInt("v", 0) != 1) return false
            if (o.optLong("len", -1L) != fileLen) return false
            val maxId = o.optInt("maxId", -1)
            val dObj = o.optJSONObject("deltas") ?: return false
            val deltas = HashMap<Int, Double>()
            val dk = dObj.keys()
            while (dk.hasNext()) {
                val k = dk.next()
                val aid = k.toIntOrNull() ?: return false
                deltas[aid] = dObj.getDouble(k)
            }
            val mArr = o.optJSONArray("months") ?: return false
            val months = LinkedHashMap<Int, MonthGroup>(mArr.length() * 2 + 1)
            var totalAll = 0
            for (i in 0 until mArr.length()) {
                val mj = mArr.getJSONObject(i)
                val k = mj.getInt("k")
                val cnt = mj.getInt("n")
                if (cnt <= 0) continue
                totalAll += cnt
                months[k] = MonthGroup(
                    k, k / 12, ArrayList(),
                    Tot(r2(mj.getDouble("e")), r2(mj.getDouble("i"))),
                    cnt, mj.getLong("ts")
                )
            }
            val rKey = o.optInt("rKey", -1)
            val rArr = o.optJSONArray("rTx") ?: JSONArray()
            val recent = ArrayList<Tx>(rArr.length())
            for (i in 0 until rArr.length()) {
                val x = rArr.getJSONObject(i)
                val acc = x.getInt("acc")
                val to = x.optInt("to", -1)
                if (accOf(acc) == null || (to >= 0 && accOf(to) == null)) return false
                recent.add(
                    Tx(
                        x.getString("id"), x.getLong("t"), acc, x.getString("l"), x.getDouble("a"),
                        to, x.optString("cat", ""), x.optString("tpl", ""), x.optDouble("a2", -1.0)
                    )
                )
            }
            if (recent.isNotEmpty()) {
                val mg = months[rKey] ?: return false
                mg.list.addAll(recent)
            }
            // Verify nowKey has its initial visible rows ready if transactions exist in nowKey
            calCache.timeInMillis = System.currentTimeMillis()
            val nowKey = calCache.get(Calendar.YEAR) * 12 + calCache.get(Calendar.MONTH)
            val curMg = months[nowKey]
            if (curMg != null && curMg.list.size < Math.min(curMg.totalCount, PAGE)) return false

            bootMaxAccId = maxId
            if (maxId >= nid) nid = maxId + 1
            bootDeltas.clear()
            bootDeltas.putAll(deltas)
            txs.clear()
            txs.addAll(recent)
            cachedMonths = months
            histDirty = false
            balDirty = true
            allTxLoaded = (totalAll == recent.size)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun saveBootCache() {
        if (cfgCorrupt) return
        try {
            val fileLen = if (file.exists()) file.length() else 0L
            if (fileLen == 0L) {
                bootFile.delete()
                File(filesDir, "tx_boot.json.tmp").delete()
                return
            }
            val months = ensureHistory()
            // Ensure bootDeltas is populated when allTxLoaded == true
            if (allTxLoaded) {
                bootDeltas.clear()
                for (x in txs) {
                    if (x.to >= 0) {
                        bootDeltas[x.acc] = (bootDeltas[x.acc] ?: 0.0) - x.amt
                        bootDeltas[x.to] = (bootDeltas[x.to] ?: 0.0) + inAmt(x)
                    } else {
                        bootDeltas[x.acc] = (bootDeltas[x.acc] ?: 0.0) + x.amt
                    }
                }
            }
            calCache.timeInMillis = System.currentTimeMillis()
            val nowKey = calCache.get(Calendar.YEAR) * 12 + calCache.get(Calendar.MONTH)
            val curMg = months[nowKey]
            val dObj = JSONObject()
            for ((aid, v) in bootDeltas) if (v != 0.0) dObj.put(aid.toString(), v)
            val mArr = JSONArray()
            for (mg in months.values) {
                if (mg.totalCount <= 0) continue
                mArr.put(
                    JSONObject().put("k", mg.key).put("ts", mg.sampleTs)
                        .put("n", mg.totalCount).put("e", mg.tot.exp).put("i", mg.tot.inc)
                )
            }
            val rArr = JSONArray()
            if (curMg != null) {
                val lim = Math.min(curMg.list.size, PAGE * 2)
                for (i in 0 until lim) {
                    val x = curMg.list[i]
                    val j = JSONObject().put("id", x.id).put("t", x.t).put("acc", x.acc)
                        .put("l", x.label).put("a", x.amt)
                    if (x.to >= 0) j.put("to", x.to)
                    if (x.cat.isNotEmpty()) j.put("cat", x.cat)
                    if (x.tpl.isNotEmpty()) j.put("tpl", x.tpl)
                    if (x.amt2 >= 0.0) j.put("a2", x.amt2)
                    rArr.put(j)
                }
            }
            val root = JSONObject()
                .put("v", 1)
                .put("len", fileLen)
                .put("maxId", bootMaxAccId)
                .put("deltas", dObj)
                .put("months", mArr)
                .put("rKey", nowKey)
                .put("rTx", rArr)
            val tmp = File(filesDir, "tx_boot.json.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(bootFile)) {
                bootFile.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun ensureAllTxLoaded() {
        if (!allTxLoaded) loadFullTx()
    }

    private fun loadTx() {
        if (cfgCorrupt) {
            txs.clear()
            bootDeltas.clear()
            bootMaxAccId = -1
            allTxLoaded = true
            invalidateTx()
            return
        }
        if (tryLoadBootCache()) return
        loadFullTx()
    }

    private fun loadFullTx() {
        if (cfgCorrupt) {
            txs.clear()
            bootDeltas.clear()
            bootMaxAccId = -1
            allTxLoaded = true
            invalidateTx()
            return
        }
        val m = LinkedHashMap<String, Tx>()
        var maxId = -1
        var undoCount = 0
        if (file.exists()) {
            file.forEachLine { line ->
                try {
                    val o = JSONObject(line)
                    when (o.getString("k")) {
                        "tx" -> {
                            val acc = o.getInt("acc")
                            val to = o.optInt("to", -1)
                            if (acc > maxId) maxId = acc
                            if (to > maxId) maxId = to
                            m[o.getString("id")] = Tx(
                                o.getString("id"), o.getLong("t"),
                                acc, o.getString("l"), o.getDouble("a"), to, o.optString("cat", ""), o.optString("tpl", ""), o.optDouble("a2", -1.0)
                            )
                        }
                        "undo" -> {
                            m.remove(o.getString("ref"))
                            undoCount++
                        }
                        else -> {}
                    }
                } catch (e: Exception) {
                }
            }
        }
        // never hand out an id that old lines in the file already use
        bootMaxAccId = maxId
        if (maxId >= nid) nid = maxId + 1
        // Compact dead tx+undo pairs once they accumulate (>60 undo lines) using safe atomic temp-file swap
        if (undoCount > 60 && file.exists()) {
            try {
                val tmp = File(filesDir, "transactions.jsonl.tmp")
                tmp.bufferedWriter().use { w ->
                    for (x in m.values) {
                        val o = JSONObject().put("k", "tx").put("id", x.id).put("t", x.t).put("acc", x.acc)
                            .put("l", x.label).put("a", x.amt)
                        if (x.to >= 0) o.put("to", x.to)
                        if (x.cat.isNotEmpty()) o.put("cat", x.cat)
                        if (x.tpl.isNotEmpty()) o.put("tpl", x.tpl)
                        if (x.amt2 >= 0.0) o.put("a2", x.amt2)
                        w.write(o.toString())
                        w.newLine()
                    }
                }
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
            } catch (_: Exception) {
            }
        }
        txs.clear()
        for (x in m.values) if (accOf(x.acc) != null && (x.to < 0 || accOf(x.to) != null)) txs.add(x)
        allTxLoaded = true
        histDirty = true
        balDirty = true
        saveBootCache()
    }

    private fun append(o: JSONObject) {
        if (cfgCorrupt) {
            snack("Saving is paused until settings are restored")
            return
        }
        try {
            file.appendText(o.toString() + "\n")
        } catch (e: Exception) {
            snack("Couldn't save entry")
        }
    }

    private fun onTxAddedToCache(tx: Tx) {
        if (tx.acc > bootMaxAccId) bootMaxAccId = tx.acc
        if (tx.to > bootMaxAccId) bootMaxAccId = tx.to
        if (tx.to >= 0) {
            bootDeltas[tx.acc] = (bootDeltas[tx.acc] ?: 0.0) - tx.amt
            bootDeltas[tx.to] = (bootDeltas[tx.to] ?: 0.0) + inAmt(tx)
        } else {
            bootDeltas[tx.acc] = (bootDeltas[tx.acc] ?: 0.0) + tx.amt
        }
        if (!balDirty) {
            cachedBals?.let { m ->
                if (tx.to >= 0) {
                    accOf(tx.acc)?.let { a -> m[a.id] = rnd(a, a.open + (bootDeltas[a.id] ?: 0.0)) }
                    accOf(tx.to)?.let { a -> m[a.id] = rnd(a, a.open + (bootDeltas[a.id] ?: 0.0)) }
                } else {
                    accOf(tx.acc)?.let { a -> m[a.id] = rnd(a, a.open + (bootDeltas[a.id] ?: 0.0)) }
                }
            }
        }
        val cm = cachedMonths
        if (!histDirty && cm != null) {
            val key = monthKeyOf(tx.t)
            calCache.timeInMillis = System.currentTimeMillis()
            val nowKey = calCache.get(Calendar.YEAR) * 12 + calCache.get(Calendar.MONTH)
            val mg = cm[key]
            if (mg != null) {
                mg.totalCount++
                if (tx.t > mg.sampleTs) mg.sampleTs = tx.t
                if (allTxLoaded || key == nowKey) {
                    if (mg.list.isEmpty() || tx.t >= mg.list[0].t) {
                        mg.list.add(0, tx)
                    } else {
                        var idx = 0
                        while (idx < mg.list.size && mg.list[idx].t > tx.t) idx++
                        mg.list.add(idx, tx)
                    }
                    if (!allTxLoaded && mg.list.size > PAGE * 2) {
                        mg.list.removeAt(mg.list.size - 1)
                    }
                }
                if (tx.to < 0 && accOf(tx.acc)?.sav != true) {
                    if (tx.amt < 0) mg.tot.exp = r2(mg.tot.exp - tx.amt)
                    else mg.tot.inc = r2(mg.tot.inc + tx.amt)
                }
            } else if (allTxLoaded) {
                histDirty = true
            } else {
                // Insert new MonthGroup in descending key order without forcing full disk load
                val tot = Tot()
                if (tx.to < 0 && accOf(tx.acc)?.sav != true) {
                    if (tx.amt < 0) tot.exp = r2(-tx.amt) else tot.inc = r2(tx.amt)
                }
                val newMg = MonthGroup(
                    key, key / 12,
                    if (key == nowKey) arrayListOf(tx) else ArrayList(),
                    tot, 1, tx.t
                )
                val rebuilt = LinkedHashMap<Int, MonthGroup>(cm.size + 2)
                var inserted = false
                for ((k, v) in cm) {
                    if (!inserted && key > k) {
                        rebuilt[key] = newMg
                        inserted = true
                    }
                    rebuilt[k] = v
                }
                if (!inserted) rebuilt[key] = newMg
                cachedMonths = rebuilt
            }
        }
    }

    private fun onTxRemovedFromCache(tx: Tx): Boolean {
        if (tx.to >= 0) {
            bootDeltas[tx.acc] = (bootDeltas[tx.acc] ?: 0.0) + tx.amt
            bootDeltas[tx.to] = (bootDeltas[tx.to] ?: 0.0) - inAmt(tx)
        } else {
            bootDeltas[tx.acc] = (bootDeltas[tx.acc] ?: 0.0) - tx.amt
        }
        if (!balDirty) {
            cachedBals?.let { m ->
                if (tx.to >= 0) {
                    accOf(tx.acc)?.let { a -> m[a.id] = rnd(a, a.open + (bootDeltas[a.id] ?: 0.0)) }
                    accOf(tx.to)?.let { a -> m[a.id] = rnd(a, a.open + (bootDeltas[a.id] ?: 0.0)) }
                } else {
                    accOf(tx.acc)?.let { a -> m[a.id] = rnd(a, a.open + (bootDeltas[a.id] ?: 0.0)) }
                }
            }
        }
        val cm = cachedMonths
        if (!histDirty && cm != null) {
            val key = monthKeyOf(tx.t)
            val mg = cm[key]
            if (mg != null) {
                mg.list.removeAll { it.id == tx.id }
                mg.totalCount = Math.max(0, mg.totalCount - 1)
                if (mg.totalCount <= 0) {
                    cm.remove(key)
                } else {
                    if (mg.list.isNotEmpty()) mg.sampleTs = mg.list[0].t
                    if (tx.to < 0 && accOf(tx.acc)?.sav != true) {
                        if (tx.amt < 0) mg.tot.exp = r2(Math.max(0.0, mg.tot.exp + tx.amt))
                        else mg.tot.inc = r2(Math.max(0.0, mg.tot.inc - tx.amt))
                    }
                    if (!allTxLoaded && mg.totalCount > mg.list.size && mg.list.size < PAGE) {
                        return true // need full load to refill active month's initial 15 rows
                    }
                }
            } else if (allTxLoaded) {
                histDirty = true
            }
        }
        return false
    }

    private fun addTx(label: String, amt: Double, acc: Int, to: Int = -1, cat: String = "", t: Long = System.currentTimeMillis(), tpl: String = "", amt2: Double = -1.0): Boolean {
        if (cfgCorrupt) {
            snack("Saving is paused until settings are restored")
            return false
        }
        val tx = Tx(UUID.randomUUID().toString(), t, acc, label, amt, to, cat, tpl, amt2)
        lastAddedTx = tx
        calCache.timeInMillis = System.currentTimeMillis()
        val nowKey = calCache.get(Calendar.YEAR) * 12 + calCache.get(Calendar.MONTH)
        if (allTxLoaded || monthKeyOf(t) == nowKey) txs.add(tx)
        newTxId = tx.id
        onTxAddedToCache(tx)
        val o = JSONObject().put("k", "tx").put("id", tx.id).put("t", tx.t).put("acc", tx.acc).put("l", label).put("a", amt)
        if (to >= 0) o.put("to", to)
        if (cat.isNotEmpty()) o.put("cat", cat)
        if (tpl.isNotEmpty()) o.put("tpl", tpl)
        if (amt2 >= 0.0) o.put("a2", amt2)
        append(o)
        saveBootCache()
        return true
    }

    private fun openTxEditor(tx: Tx) =
        openQuickAdd(if (tx.to >= 0) 2 else if (tx.amt > 0) 0 else 1, tx)

    // an edited transaction replaces its own line in transactions.jsonl (same id, so undo lines still point at it)
    private fun updateTx(nw: Tx): Boolean {
        if (cfgCorrupt) {
            snack("Saving is paused until settings are restored")
            return false
        }
        if (!file.exists()) return false
        return try {
            val tmp = File(filesDir, "transactions.jsonl.tmp")
            tmp.bufferedWriter().use { w ->
                file.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    var out = line
                    if (line.contains(nw.id)) {
                        try {
                            val o = JSONObject(line)
                            if (o.getString("k") == "tx" && o.getString("id") == nw.id) {
                                val n = JSONObject().put("k", "tx").put("id", nw.id).put("t", nw.t).put("acc", nw.acc)
                                    .put("l", nw.label).put("a", nw.amt)
                                if (nw.to >= 0) n.put("to", nw.to)
                                if (nw.cat.isNotEmpty()) n.put("cat", nw.cat)
                                if (nw.tpl.isNotEmpty()) n.put("tpl", nw.tpl)
                                if (nw.amt2 >= 0.0) n.put("a2", nw.amt2)
                                out = n.toString()
                            }
                        } catch (e: Exception) {
                        }
                    }
                    w.write(out)
                    w.newLine()
                }
            }
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            false
        }
    }
    // changes the category of these transactions in transactions.jsonl (same ids, so undo lines still point at them)
    private fun retagTx(ids: Set<String>, cat: String): Boolean {
        if (cfgCorrupt) return false
        if (!file.exists()) return true
        return try {
            val tmp = File(filesDir, "transactions.jsonl.tmp")
            tmp.bufferedWriter().use { w ->
                file.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    var out = line
                    val fastId = jsonField(line, "\"id\":\"")
                    val mayMatch = if (fastId != null) fastId in ids else line.contains("\"id\"")
                    if (mayMatch) {
                        try {
                            val o = JSONObject(line)
                            if (o.getString("k") == "tx" && o.getString("id") in ids) {
                                if (cat.isEmpty()) o.remove("cat") else o.put("cat", cat)
                                out = o.toString()
                            }
                        } catch (e: Exception) {
                        }
                    }
                    w.write(out)
                    w.newLine()
                }
            }
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    // after a template's category changed: asks if the transactions made with it should get the new category too
    // (a transaction only remembers the template's name, so they are matched by that name)
    private fun offerRecat(tp: Tpl, label: String, newCat: String) {
        ensureAllTxLoaded()
        val kind = cats.firstOrNull { it.id == newCat }?.kind ?: -1
        val hit = txs.filter {
            (it.tpl == tp.id || (it.tpl.isEmpty() && label.isNotEmpty() && it.label == label)) && it.to < 0 && it.cat != newCat &&
                    (kind < 0 || (kind == 1 && it.amt <= 0.0) || (kind == 0 && it.amt >= 0.0))
        }
        if (hit.isEmpty()) return
        val to = catName(newCat)
        val msg = if (lang == "tr")
            "Bu şablonla daha önce yaptığın ${hit.size} işlemin kategorisi " +
                    (if (to != null) "\u201C$to\u201D olarak değişecek." else "kaldırılacak.")
        else
            "The ${cnt(hit.size, "transaction")} you made earlier with this template will " +
                    (if (to != null) "be moved to \u201C$to\u201D." else "lose their category.")
        val ids = HashSet<String>()
        for (x in hit) ids.add(x.id)
        openConfirm("Change category?", msg, "Yes", "No", ACCENT) {
            if (retagTx(ids, newCat)) {
                for (i in txs.indices) {
                    val x = txs[i]
                    if (x.id in ids) txs[i] = Tx(x.id, x.t, x.acc, x.label, x.amt, x.to, newCat, x.tpl)
                }
                invalidateTx()
                saveBootCache()
                render()
            } else {
                snack("Couldn't save entry")
            }
        }
    }
    private fun undo(tx: Tx) {
        if (cfgCorrupt) {
            snack("Saving is paused until settings are restored")
            return
        }
        txs.removeAll { it.id == tx.id }
        val needRefill = onTxRemovedFromCache(tx)
        append(JSONObject().put("k", "undo").put("ref", tx.id).put("t", System.currentTimeMillis()))
        if (needRefill) ensureAllTxLoaded() else saveBootCache()
        render()
    }

    // balance of every account in one pass over the transactions (account id -> balance), cached until invalidated
    private fun balMap(): HashMap<Int, Double> {
        if (!balDirty) cachedBals?.let { return it }
        val m = HashMap<Int, Double>(accs.size * 2)
        if (!allTxLoaded) {
            for (a in accs) m[a.id] = rnd(a, a.open + (bootDeltas[a.id] ?: 0.0))
        } else {
            bootDeltas.clear()
            for (x in txs) {
                if (x.to >= 0) {                       // transfer: out of one account, into the other
                    bootDeltas[x.acc] = (bootDeltas[x.acc] ?: 0.0) - x.amt
                    bootDeltas[x.to] = (bootDeltas[x.to] ?: 0.0) + inAmt(x)
                } else {
                    bootDeltas[x.acc] = (bootDeltas[x.acc] ?: 0.0) + x.amt
                }
            }
            for (a in accs) m[a.id] = rnd(a, a.open + (bootDeltas[a.id] ?: 0.0))
        }
        cachedBals = m
        balDirty = false
        return m
    }

    private fun balOf(a: Acc): Double = balMap()[a.id] ?: 0.0

    private fun totalOf(bals: Map<Int, Double>): Double {
        var s = 0.0
        for (a in accs) if (!a.sav && !a.pas) s += bals[a.id] ?: 0.0
        return r2(s)
    }

    // ---------- account delete ----------

    // Rewrites transactions.jsonl without any line that belongs to this account
    // (its transactions and the undo lines that point at them). Returns false if it failed.
    private fun purgeAccountTx(accId: Int): Boolean {
        if (cfgCorrupt) return false
        if (!file.exists()) return true
        return try {
            val accTok = "\"acc\":$accId"
            val toTok = "\"to\":$accId"
            val gone = HashSet<String>()
            file.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                if (line.contains(accTok) || line.contains(toTok) || line.contains("\"acc\": ") || line.contains("\"to\": ")) {
                    try {
                        val o = JSONObject(line)
                        if (o.getString("k") == "tx" && (o.getInt("acc") == accId || o.optInt("to", -1) == accId)) gone.add(o.getString("id"))
                    } catch (e: Exception) {
                    }
                }
            }
            val tmp = File(filesDir, "transactions.jsonl.tmp")
            tmp.bufferedWriter().use { w ->
                file.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    var keep = true
                    val fastRef = jsonField(line, "\"ref\":\"")
                    val mayMatch = when {
                        fastRef != null -> fastRef in gone
                        line.contains(accTok) || line.contains(toTok) || line.contains("\"acc\": ") || line.contains("\"to\": ") -> true
                        gone.isNotEmpty() && line.contains("\"ref\"") -> true
                        else -> false
                    }
                    if (mayMatch) {
                        try {
                            val o = JSONObject(line)
                            when (o.getString("k")) {
                                "tx" -> if (o.getInt("acc") == accId || o.optInt("to", -1) == accId) keep = false
                                "undo" -> if (o.getString("ref") in gone) keep = false
                                else -> {}
                            }
                        } catch (e: Exception) {
                        }
                    }
                    if (keep) {
                        w.write(line)
                        w.newLine()
                    }
                }
            }
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    // the last normal (not template-only) account can't be deleted
    private fun canDelete(a: Acc): Boolean = accs.size > 1 && (!a.plain || accs.any { it !== a && it.plain })

    private fun deleteAccount(a: Acc) {
        if (cfgCorrupt) {
            snack("Saving is paused until settings are restored")
            return
        }
        if (!canDelete(a)) return
        ensureAllTxLoaded()
        // Preserve balances of every other account involved in transfers with this account
        val delta = HashMap<Int, Double>()
        for (x in txs) {
            if (x.to < 0) continue
            if (x.acc == a.id && x.to != a.id) {
                delta[x.to] = (delta[x.to] ?: 0.0) + inAmt(x)
            } else if (x.to == a.id && x.acc != a.id) {
                delta[x.acc] = (delta[x.acc] ?: 0.0) - x.amt
            }
        }
        if (!purgeAccountTx(a.id)) {
            snack("Couldn't delete account")
            return
        }
        for (other in accs) {
            if (other.id == a.id) continue
            val d = delta[other.id] ?: continue
            other.open = rnd(other, other.open + d)
        }
        txs.removeAll { it.acc == a.id || it.to == a.id }
        // templates that charged this account go back to "Active account"
        tpls.forEach { if (it.acc == a.id) it.acc = -1 }
        a.img?.let { deleteImg(it) }
        accs.remove(a)
        if (active == a.id) active = (accs.firstOrNull { it.plain } ?: accs[0]).id
        invalidateAccs()
        saveCfg(true)
        saveBootCache()
        render()
    }

    // asks first only if the account has any transaction; an empty account is deleted right away
    private fun requestDeleteAccount(a: Acc) {
        ensureAllTxLoaded()
        val n = txs.count { it.acc == a.id || it.to == a.id }
        if (n == 0) {
            deleteAccount(a)
            return
        }
        val hasXfer = txs.any { it.to >= 0 && (it.acc == a.id || it.to == a.id) }
        val what = cnt(n, "transaction")
        val msg = if (lang == "tr") {
            "\u201C${a.name}\u201D ve içindeki $what kalıcı olarak silinecek." +
                    (if (hasXfer) " Diğer hesapların bakiyesi değişmeyecek." else "") +
                    " Bu işlem geri alınamaz."
        } else {
            "\u201C${a.name}\u201D and its $what will be permanently deleted." +
                    (if (hasXfer) " Other accounts' balances won't change." else "") +
                    " This can't be undone."
        }
        openConfirm("Delete account?", msg, "Delete") { deleteAccount(a) }
    }

    // ---------- template / account images ----------
    private fun imgDir() = File(filesDir, "tpl").apply { mkdirs() }

    private fun loadBmp(name: String): Bitmap? {
        bmpCache[name]?.let { return it }
        val b = BitmapFactory.decodeFile(File(imgDir(), name).path) ?: return null
        bmpCache[name] = b
        return b
    }

    private fun deleteImg(name: String) {
        if (cfgCorrupt) return
        bmpCache.remove(name)
        try {
            File(imgDir(), name).delete()
        } catch (e: Exception) {
        }
    }

    private fun pickImage(cb: (String?) -> Unit) {
        imgCb = cb
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, 77)
        } catch (e: Exception) {
            imgCb = null
            snack("No gallery app found")
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        when (requestCode) {
            77 -> {                                   // photo for a template / account
                val cb = imgCb
                imgCb = null
                if (resultCode != RESULT_OK || uri == null || cb == null) return
                cb(importImage(uri))
            }
            78 -> if (resultCode == RESULT_OK && uri != null) writeBackup(uri)   // export
            79 -> if (resultCode == RESULT_OK && uri != null) readBackup(uri)    // import
        }
    }

    // downscale (~700px), fix EXIF rotation, save as JPEG inside the app (data stays on the phone)
    private fun importImage(uri: Uri): String? {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var s = 1
            while (bounds.outWidth / (s * 2) >= 700 && bounds.outHeight / (s * 2) >= 700) s *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = s }
            var bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
            val ori = try {
                contentResolver.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
                } ?: 1
            } catch (e: Exception) {
                1
            }
            val deg = when (ori) {
                6 -> 90f
                3 -> 180f
                8 -> 270f
                else -> 0f
            }
            if (deg != 0f) {
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
            }
            val name = "t_" + UUID.randomUUID().toString() + ".jpg"
            File(imgDir(), name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            bmpCache[name] = bmp
            return name
        } catch (e: Exception) {
            snack("Couldn't load image")
            return null
        }
    }

    // ---------- format ----------
    private fun r2(n: Double) = Math.round(n * 100.0) / 100.0
    private fun r8(n: Double) = Math.round(n * 1e8) / 1e8

    // savings accounts keep up to 8 decimals (crypto), normal accounts 2
    private fun rnd(a: Acc?, n: Double) = if (a != null && a.sav) r8(n) else r2(n)
    private fun decOf(id: Int) = if (accOf(id)?.sav == true) 8 else 2

    // how much arrives in the "to" account of a transfer
    private fun inAmt(x: Tx) = if (x.amt2 >= 0.0) x.amt2 else x.amt

    // two accounts hold the same unit when both are normal money (₺) or both are savings with the same unit text
    private fun unitKey(a: Acc): String {
        if (!a.sav) return "₺"
        val u = a.unit.trim().lowercase(Locale.ROOT)
        return if (u == "tl" || u == "try" || u == "₺") "₺" else u
    }

    private fun num(n: Double): String {
        val a = Math.abs(n)
        return if (a % 1.0 == 0.0) String.format(loc(), "%,d", a.toLong()) else String.format(loc(), "%,.2f", a)
    }

    // Turkish: 500₺ (symbol after) / English: ₺500 (symbol before)
    private fun money(sign: String, body: String) =
        if (lang == "tr") "$sign$body₺" else "$sign₺$body"

    private fun fmt(n: Double) = money(if (n < 0) "-" else "", num(n))
    private fun sgn(n: Double) = (if (n > 0) "+" else "") + fmt(n)

    // savings accounts: up to 8 decimals, the unit comes after the number ("2 adet", "0.005 BTC")
    private fun numX(n: Double): String {
        val a = Math.abs(n)
        if (a % 1.0 == 0.0) return String.format(loc(), "%,d", a.toLong())
        val dec = if (lang == "tr") ',' else '.'
        return String.format(loc(), "%,.8f", a).trimEnd('0').trimEnd(dec)
    }

    private fun moneyS(sav: Boolean, unit: String, sign: String, body: String) =
        if (sav) sign + body + (if (unit.isEmpty()) "" else " $unit") else money(sign, body)

    private fun moneyA(a: Acc?, sign: String, body: String) = moneyS(a != null && a.sav, a?.unit ?: "", sign, body)
    private fun fmtA(a: Acc?, n: Double) = if (a != null && a.sav) moneyA(a, if (n < 0) "-" else "", numX(n)) else fmt(n)
    private fun sgnA(a: Acc?, n: Double) = (if (n > 0) "+" else "") + fmtA(a, n)

    // "10,000₺ → 2 adet" when the two accounts hold different amounts, otherwise one amount
    private fun xferText(x: Tx): String {
        val out = fmtA(accOf(x.acc), x.amt)
        val inn = fmtA(accOf(x.to), inAmt(x))
        return if (out == inn) out else "$out → $inn"
    }
    private fun raw(n: Double) = if (n % 1.0 == 0.0) n.toLong().toString() else String.format(Locale.US, "%.8f", n).trimEnd('0').trimEnd('.')

    // Turkish: "1234.5" -> "1.234,5" / English: "1,234.5" (keeps what the user typed)
    private fun grp(s: String): String {
        if (s.isEmpty()) return "0"
        val dot = s.indexOf('.')
        val ip = if (dot >= 0) s.substring(0, dot) else s
        val fp = if (dot >= 0) {
            val f = s.substring(dot)
            if (lang == "tr") "," + f.substring(1) else f
        } else ""
        val head = String.format(loc(), "%,d", ip.ifEmpty { "0" }.toLong())
        return head + fp
    }

    // ---------- helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false, user: Boolean = false) = TextView(this).apply {
        this.text = if (user) text else s(text)
        textSize = size
        setTextColor(color)
        typeface = if (bold) fontBold else fontReg
    }

    // shrinks a single-line TextView only if its text exceeds maxW (0px change when it already fits; API 26 safe)
    private fun fitText(t: TextView, maxSp: Float, minSp: Float, maxW: Int) {
        t.maxLines = 1
        t.ellipsize = android.text.TextUtils.TruncateAt.END
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, maxSp)
        if (maxW <= 0) return
        val w = t.paint.measureText(t.text.toString())
        if (w > maxW) {
            val scaled = (maxSp * (maxW * 0.98f) / w).coerceIn(minSp, maxSp)
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, scaled)
        }
    }

    private fun screenW(): Int =
        if ((frame?.width ?: 0) > 0) frame!!.width else resources.displayMetrics.widthPixels

    private fun box(fill: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(18).toFloat()
        if (stroke != 0 && stroke != BORDER) setStroke(dp(2), stroke)
    }

    private fun section(text: String) = tv(text, 11f, SUB, true).apply {
        this.text = this.text.toString().uppercase(loc())
        letterSpacing = 0.14f
        setPadding(dp(2), dp(22), 0, dp(8))
    }

    private fun tap(fill: Int, stroke: Int = 0): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x26FFFFFF), box(fill, stroke), null)

    private fun glass(): Drawable = RippleDrawable(
        ColorStateList.valueOf(0x26FFFFFF),
        when (activeTheme()) {
            1 -> SmoothDrawable(0xFF1C222F.toInt(), 0xFF11151E.toInt(), dp(18).toFloat())
            2 -> SmoothDrawable(0xFF221C2B.toInt(), 0xFF131019.toInt(), dp(18).toFloat())
            3 -> SmoothDrawable(0xFF211A2B.toInt(), 0xFF120E17.toInt(), dp(18).toFloat())
            4 -> SmoothDrawable(0xFF271720.toInt(), 0xFF150C11.toInt(), dp(18).toFloat())
            5 -> SmoothDrawable(0xFF1E1E2E.toInt(), 0xFF11121B.toInt(), dp(18).toFloat())
            6 -> SmoothDrawable(0xFF182034.toInt(), 0xFF0E1320.toInt(), dp(18).toFloat())
            else -> SmoothDrawable(0xFF1B1B1E.toInt(), 0xFF111113.toInt(), dp(18).toFloat())
        },
        box(WHITE)
    )

    private fun shade(c: Int, f: Float): Int {
        val t = if (f < 0f) 0 else 255
        val k = Math.abs(f)
        fun m(v: Int) = (v + (t - v) * k).toInt()
        return (0xFF shl 24) or (m((c shr 16) and 0xFF) shl 16) or (m((c shr 8) and 0xFF) shl 8) or m(c and 0xFF)
    }

    private fun fancy(color: Int, stroke: Int = 0): Drawable {
        val base: Drawable = SmoothDrawable(shade(color, 0.10f), shade(color, -0.16f), dp(18).toFloat())
        val content: Drawable = if (stroke != 0 && stroke != BORDER) {
            LayerDrawable(arrayOf(base, GradientDrawable().apply {
                setColor(0)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(2), stroke)
            }))
        } else base
        return RippleDrawable(ColorStateList.valueOf(0x26FFFFFF), content, box(WHITE))
    }

    // card with a photo: cropped image + dark scrim so the text stays readable
    private fun imgBg(b: Bitmap, stroke: Int = 0): Drawable {
        val scrim = GradientDrawable().apply {
            setColor(0x8C000000.toInt())
            cornerRadius = dp(18).toFloat()
            if (stroke != 0) setStroke(dp(2), stroke)
        }
        return RippleDrawable(
            ColorStateList.valueOf(0x26FFFFFF),
            LayerDrawable(arrayOf(CropDrawable(b), scrim)),
            null
        )
    }

    // perceived brightness: true for colors like the soft white, where dark text is needed
    private fun isLight(c: Int): Boolean {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b) / 255.0 > 0.62
    }

    // text colors for a card that has a color or a photo
    private fun lookOf(color: Int, img: String?): Look {
        val bmp = img?.let { loadBmp(it) }
        val styled = bmp != null || color != 0
        val light = bmp == null && color != 0 && isLight(color)
        val tc = if (light) BG else if (styled) WHITE else TEXT
        val sub = if (light) 0xAA121613.toInt() else if (styled) WHITE_SUB else SUB
        return Look(bmp, styled, light, tc, sub)
    }

    private val roundOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, dp(18).toFloat())
        }
    }

    private val txOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
        }
    }

    private fun txBox(fill: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(14).toFloat()
    }

    private fun lp(w: Int, h: Int, wt: Float = 0f) = LinearLayout.LayoutParams(w, h, wt)

    // Press feedback: view shrinks slightly while the finger is down, eases back on release/cancel.
    // Returns false so clicks, long clicks and scrolling keep working exactly as before.
    @SuppressLint("ClickableViewAccessibility")
    private fun pressFx(v: View, to: Float = 0.97f, target: View = v) {
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    target.animate().scaleX(to).scaleY(to).setDuration(DOWN_DUR).setInterpolator(ease).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    target.animate().scaleX(1f).scaleY(1f).setDuration(DUR).setInterpolator(ease).start()
            }
            false
        }
    }

    private fun buzz() {
        if (!vibrate) return
        try {
            val v = getSystemService(Vibrator::class.java)
            v?.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
        }
    }

    // crisp short haptic tick (WhatsApp-style swipe latch), API 26+ safe
    private fun tick() {
        if (!vibrate) return
        try {
            val v = getSystemService(Vibrator::class.java) ?: return
            val amp = if (v.hasAmplitudeControl()) 130 else VibrationEffect.DEFAULT_AMPLITUDE
            v.vibrate(VibrationEffect.createOneShot(12, amp))
        } catch (e: Exception) {
        }
    }
    // ---------- edit mode: wobble + delete cross ----------
    private val jig = HashMap<View, ObjectAnimator>()

    // iPhone-style wobble: tiny rotation back and forth (GPU property, no redraw)
    private fun jiggle(v: View, amp: Float) {
        stopJiggle(v)
        val sign = if (Math.random() < 0.5) -1f else 1f
        val a = ObjectAnimator.ofFloat(v, View.ROTATION, -amp * sign, amp * sign).apply {
            duration = 100L + (Math.random() * 50).toLong()
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = easeIO
        }
        jig[v] = a
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) {}
            override fun onViewDetachedFromWindow(x: View) {
                x.removeOnAttachStateChangeListener(this)
                stopJiggle(x)
            }
        })
        a.start()
    }

    private fun stopJiggle(v: View) {
        jig.remove(v)?.cancel()
    }

    // small red circle with a white cross (top-right corner of a card in edit mode).
    // When twoTap is true, first tap arms it (? + slight pop) and second tap deletes.
    private fun delBadge(twoTap: Boolean = false, onClick: () -> Unit): View {
        val host = FrameLayout(this)   // 32dp touch area around a 20dp circle
        val circle = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DANGER)
            }
        }
        val cross = object : View(this@MainActivity) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = WHITE
                style = Paint.Style.STROKE
                strokeWidth = dp(2).toFloat()
                strokeCap = Paint.Cap.ROUND
            }

            override fun onDraw(c: Canvas) {
                val m = width * 0.3f
                c.drawLine(m, m, width - m, height - m, p)
                c.drawLine(width - m, m, m, height - m, p)
            }
        }
        val qTv = tv("?", 12f, WHITE, true, user = true).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        circle.addView(cross, FrameLayout.LayoutParams(MATCH, MATCH))
        circle.addView(qTv, FrameLayout.LayoutParams(MATCH, MATCH))
        host.addView(circle, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        var armed = !twoTap
        host.setOnClickListener {
            if (!armed) {
                armed = true
                cross.visibility = View.GONE
                qTv.visibility = View.VISIBLE
                circle.animate().scaleX(1.18f).scaleY(1.18f).setDuration(DUR).setInterpolator(ease).start()
            } else {
                onClick()
            }
        }
        pressFx(host, 0.85f)
        return host
    }

    private fun tplTxCount(t: Tpl): Int {
        ensureAllTxLoaded()
        return txs.count {
            it.to < 0 && (it.tpl == t.id || (it.tpl.isEmpty() && t.label.isNotEmpty() && it.label == t.label))
        }
    }

    private fun requestDeleteTpl(t: Tpl, onDeleteNow: () -> Unit = { deleteTpl(t) }) {
        val n = tplTxCount(t)
        if (n == 0) {
            onDeleteNow()
            return
        }
        val what = cnt(n, "transaction")
        val msg = if (lang == "tr")
            "\u201C${t.label}\u201D şablonu silinecek. Bu şablonla yapılmış $what geçmişte kalmaya devam edecek."
        else
            "\u201C${t.label}\u201D will be deleted. Its $what will remain in your history."
        openConfirm("Delete template?", msg, "Delete") { onDeleteNow() }
    }

    private fun deleteTpl(t: Tpl) {
        val i = tpls.indexOf(t)
        if (i < 0) return
        t.img?.let { deleteImg(it) }
        tpls.removeAt(i)
        lastTapIdx = -1
        saveCfg()
        render()
    }

    // ---------- month delete (edit mode, Recent Activity) ----------

    // rewrites transactions.jsonl without these transactions and the undo lines that point at them
    private fun purgeTx(ids: Set<String>): Boolean {
        if (cfgCorrupt) return false
        if (!file.exists()) return true
        return try {
            val tmp = File(filesDir, "transactions.jsonl.tmp")
            tmp.bufferedWriter().use { w ->
                file.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    var keep = true
                    val fastId = jsonField(line, "\"id\":\"")
                    val fastRef = jsonField(line, "\"ref\":\"")
                    val mayMatch = when {
                        fastId != null && fastRef == null -> fastId in ids
                        fastRef != null && fastId == null -> fastRef in ids
                        else -> line.contains("\"id\"") || line.contains("\"ref\"")
                    }
                    if (mayMatch) {
                        try {
                            val o = JSONObject(line)
                            when (o.getString("k")) {
                                "tx" -> if (o.getString("id") in ids) keep = false
                                "undo" -> if (o.getString("ref") in ids) keep = false
                                else -> {}
                            }
                        } catch (e: Exception) {
                        }
                    }
                    if (keep) {
                        w.write(line)
                        w.newLine()
                    }
                }
            }
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun requestDeleteMonth(key: Int, title: String, list: List<Tx>) {
        val what = cnt(list.size, "transaction")
        val msg = if (lang == "tr")
            "\u201C$title\u201D içindeki $what kalıcı olarak silinecek. Hesap bakiyeleri değişmeyecek. Bu işlem geri alınamaz."
        else
            "The $what in \u201C$title\u201D will be permanently deleted. Account balances won't change. This can't be undone."
        val copy = list.toList()
        openConfirm("Delete month?", msg, "Delete", confirmDelaySec = 3) { deleteMonth(key, copy) }
    }
    private fun deleteMonth(key: Int, list: List<Tx>) {
        val ids = HashSet<String>()
        for (x in list) ids.add(x.id)
        if (!purgeTx(ids)) {
            snack("Couldn't delete month")
            return
        }
        // the history is gone but the money did not go anywhere:
        // the month's total is folded into each account's starting balance, so balances stay the same
        val delta = HashMap<Int, Double>()
        for (x in list) {
            if (x.to >= 0) {
                delta[x.acc] = (delta[x.acc] ?: 0.0) - x.amt
                delta[x.to] = (delta[x.to] ?: 0.0) + inAmt(x)
            } else {
                delta[x.acc] = (delta[x.acc] ?: 0.0) + x.amt
            }
        }
        for (a in accs) a.open = rnd(a, a.open + (delta[a.id] ?: 0.0))
        txs.removeAll { it.id in ids }
        invalidateAccs()
        fold.remove("m$key")
        shown.remove(key)
        saveCfg(true)
        saveBootCache()
        render()
    }

    // removes a single transaction from history while keeping account balances unchanged
    private fun requestDeleteTx(tx: Tx) {
        val msg = if (lang == "tr")
            "Bu kayıt geçmişten kalıcı olarak silinecek. Hesap bakiyesi değişmeyecek. (Parayı geri almak için Geri al'ı kullan.)"
        else
            "This entry will be permanently removed from history. Account balance won't change. (Use Undo to refund the amount.)"
        openConfirm("Delete transaction?", msg, "Delete") { deleteTxKeepBalance(tx) }
    }

    private fun deleteTxKeepBalance(tx: Tx) {
        if (!purgeTx(setOf(tx.id))) {
            snack("Couldn't save entry")
            return
        }
        if (tx.to >= 0) {
            accOf(tx.acc)?.let { it.open = rnd(it, it.open - tx.amt) }
            accOf(tx.to)?.let { it.open = rnd(it, it.open + inAmt(tx)) }
        } else {
            accOf(tx.acc)?.let { it.open = rnd(it, it.open + tx.amt) }
        }
        txs.removeAll { it.id == tx.id }
        val needRefill = onTxRemovedFromCache(tx)
        invalidateAccs()
        saveCfg(true)
        if (needRefill) ensureAllTxLoaded() else saveBootCache()
        render()
    }

    private fun quit() {
        finishAndRemoveTask()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun hideKb() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
    }

    private fun snack(msg: String) {
        val f = frame ?: return
        val t = tv(msg, 14f, TEXT, true).apply {
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = withWinterOverlay(box(wKey(), BORDER), frostAlpha = 0.45f, drawRim = true)
            alpha = 0f
            translationY = dp(10).toFloat()
        }
        f.addView(
            t,
            FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = (if (screen == 0 && !edit) dp(112) else dp(88)) + insetBottom
            }
        )
        t.animate().alpha(1f).translationY(0f).setDuration(DUR).setInterpolator(ease).start()
        t.postDelayed({
            t.animate().alpha(0f).translationY(dp(6).toFloat()).setDuration(DUR).setInterpolator(ease)
                .withEndAction { (t.parent as? ViewGroup)?.removeView(t) }
                .start()
        }, 1900)
    }

    private fun page() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(48) + if (screen != 0) insetBottom else 0)
        clipToPadding = false
        clipChildren = false
    }

    // custom on/off switch (knob slides, track color fades)
    // custom on/off switch (knob slides, track color fades). Sw.set() flips it from code without calling `change`
    private fun switchCtl(on: Boolean, change: (Boolean) -> Unit): Sw {
        var state = on
        val track = FrameLayout(this)
        val trackBg = GradientDrawable().apply {
            setColor(if (on) ACCENT else BORDER)
            cornerRadius = dp(15).toFloat()
        }
        track.background = trackBg
        val knob = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(TEXT)
            }
        }
        val kp = FrameLayout.LayoutParams(dp(22), dp(22)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        track.addView(knob, kp)
        val travel = dp(22).toFloat() // track 50dp - knob 22dp - margins 6dp
        knob.translationX = if (on) travel else 0f
        fun flip(v: Boolean, notify: Boolean) {
            if (state == v) return
            state = v
            knob.animate().translationX(if (state) travel else 0f).setDuration(DUR).setInterpolator(ease).start()
            ValueAnimator.ofObject(ArgbEvaluator(), if (state) BORDER else ACCENT, if (state) ACCENT else BORDER).apply {
                duration = DUR
                interpolator = ease
                addUpdateListener { trackBg.setColor(it.animatedValue as Int) }
                start()
            }
            if (notify) change(state)
        }
        track.setOnClickListener { flip(!state, true) }
        return Sw(track) { flip(it, false) }
    }

    private fun toggle(on: Boolean, change: (Boolean) -> Unit): View = switchCtl(on, change).view

    // ---------- screen & edge-to-edge (API 30+ full edge-to-edge; API 26-29 safe system bars) ----------

    private var sv: ScrollView? = null
    private var navHost: FrameLayout? = null
    private var navBarView: View? = null
    private var shownKey = -1
    private var insetTop = 0
    private var insetBottom = 0
    private var imeBottom = 0
    private var sheetContent: View? = null
    private var sheetBasePadB = 0
    private var overContent: View? = null
    private var overBasePadB = 0

    private fun setupEdgeToEdge() {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            @Suppress("DEPRECATION")
            window.statusBarColor = 0
            @Suppress("DEPRECATION")
            window.navigationBarColor = 0
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
    }

    private fun applyScrimInsets(scrim: View?, content: View?, basePadB: Int) {
        if (scrim == null || scrim === addMenu) return
        val ime = imeBottom
        scrim.setPadding(0, insetTop, 0, ime)
        content?.setPadding(
            content.paddingLeft, content.paddingTop, content.paddingRight,
            if (ime > 0) basePadB else basePadB + insetBottom
        )
    }

    private fun applySheetInsets() {
        applyScrimInsets(sheet, sheetContent, sheetBasePadB)
        applyScrimInsets(over, overContent, overBasePadB)
    }

    private fun applyPageBottomInset() {
        val p = sv?.getChildAt(0) ?: return
        p.setPadding(p.paddingLeft, p.paddingTop, p.paddingRight, dp(48) + if (screen != 0) insetBottom else 0)
    }

    // the frame, scroll area and nav slot are built once and stay on screen
    private fun buildFrame() {
        val f = FrameLayout(this).apply { setBackgroundColor(BG) }
        val sb = WinterSnowView(false)
        f.addView(sb, FrameLayout.LayoutParams(MATCH, MATCH))
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        val s = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, insetTop, 0, 0)
            setOnScrollChangeListener { _, _, scrollY, _, _ ->
                val sy = scrollY.toFloat()
                when (activeTheme()) {
                    1 -> {
                        snowBack?.scrollShift = sy
                        snowFront?.scrollShift = sy
                    }
                    2 -> {
                        nyBack?.scrollShift = sy
                        nyFront?.scrollShift = sy
                    }
                    3 -> {
                        hwBack?.scrollShift = sy
                        hwFront?.scrollShift = sy
                    }
                    4 -> {
                        valBack?.scrollShift = sy
                        valFront?.scrollShift = sy
                    }
                    5 -> {
                        sakBack?.scrollShift = sy
                        sakFront?.scrollShift = sy
                    }
                    6 -> {
                        perBack?.scrollShift = sy
                    }
                }
            }
        }
        val nav = FrameLayout(this).apply { clipChildren = false }
        col.addView(s, lp(MATCH, 0, 1f))
        col.addView(nav, lp(MATCH, WRAP))
        f.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
        sv = s
        navHost = nav
        frame = f
        buildFab(f, nav)
        val sf = WinterSnowView(true)
        f.addView(sf, FrameLayout.LayoutParams(MATCH, MATCH))
        val sfx = SuccessCheckView()
        f.addView(sfx, FrameLayout.LayoutParams(dp(168), dp(168), Gravity.CENTER).apply { bottomMargin = dp(24) })
        snowBack = sb
        snowFront = sf
        successFx = sfx
        updateWinterChrome()
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            f.setOnApplyWindowInsetsListener { _, insets ->
                val sys = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
                )
                val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
                val sysChanged = sys.top != insetTop || sys.bottom != insetBottom
                val imeChanged = ime.bottom != imeBottom
                insetTop = sys.top
                insetBottom = sys.bottom
                imeBottom = ime.bottom
                if (sysChanged) {
                    s.setPadding(0, insetTop, 0, 0)
                    navBarView?.setPadding(0, 0, 0, insetBottom)
                    applyPageBottomInset()
                    winterSky?.invalidateSelf()
                    nySky?.invalidateSelf()
                    hwSky?.invalidateSelf()
                    valSky?.invalidateSelf()
                    sakSky?.invalidateSelf()
                    perSky?.invalidateSelf()
                }
                if (sysChanged || imeChanged) {
                    applySheetInsets()
                }
                android.view.WindowInsets.CONSUMED
            }
        }
        setContentView(f)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
            f.requestApplyInsets()
        }
    }

    // only the content is rebuilt, so the scroll position stays where it was
    private fun render() {
        if (sheet != null) closeSheet()
        openSwipeHolder = null
        closeOpenSwipe = null
        homeTotalTv = null
        homeActiveBalTv = null
        homeHistHost = null
        homeMonthUi.clear()
        val s = sv ?: return
        s.removeAllViews()
        val v = when (screen) {
            1 -> buildSettings()
            2 -> buildBackup()
            3 -> buildCatOrder()
            4 -> buildReports()
            5 -> buildThemes()
            else -> if (tab == 0) buildTemplates() else buildAccounts()
        }
        s.addView(v)
        // the bottom nav belongs to the main screen only, Settings pages are full screen
        navHost?.visibility = if (screen == 0) View.VISIBLE else View.GONE
        fab?.visibility = if (screen == 0 && !edit) View.VISIBLE else View.GONE
        val key = if (screen == 0) tab else 10 + screen
        if (shownKey != key) {          // screen changed: start at the top, refresh the nav
            s.scrollTo(0, 0)
            if (screen == 0) {
                navHost?.removeAllViews()
                navHost?.addView(buildNav())
            }
            shownKey = key
        }
        when (enter) {
            1, 2 -> cascadeIn(v)
            3 -> fadeIn(v)
        }
        enter = 0
    }

    // page content drops in below the header, one block after the other; the arrow in the header stays put
    private fun cascadeIn(v: View) {
        val g = v as? ViewGroup ?: return
        for (i in 0 until g.childCount) {
            val first = g.getChildAt(i)
            // first row is the header: only its text column moves, the icon does not
            val t = if (i == 0 && first is ViewGroup && first.childCount > 0) first.getChildAt(0) else first
            t.alpha = 0f
            t.translationY = -dp(10).toFloat()
            t.animate().alpha(1f).translationY(0f)
                .setStartDelay(Math.min(i, 4) * 10L)
                .setDuration(135L).setInterpolator(ease).start()
        }
    }

    private fun fadeIn(v: View) {
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(100L).setInterpolator(ease).start()
    }

    private fun buildNav(): View {
        val animate = navAnim
        navAnim = false
        val th = activeTheme()
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        when (th) {
            1 -> wrap.addView(NavSnowDriftView(), lp(MATCH, dp(11)))
            2 -> wrap.addView(NavNewYearTrimView(), lp(MATCH, dp(5)))
            3 -> wrap.addView(NavHalloweenMistView(), lp(MATCH, dp(8)))
            4 -> wrap.addView(NavValentineTrimView(), lp(MATCH, dp(6)))
            5 -> wrap.addView(NavSakuraDriftView(), lp(MATCH, dp(6)))
            6 -> wrap.addView(NavPerseidHorizonView(), lp(MATCH, dp(6)))
            else -> wrap.addView(View(this).apply { setBackgroundColor(BORDER) }, lp(MATCH, dp(1)))
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, insetBottom)
            when (th) {
                1 -> background = LayerDrawable(
                    arrayOf(
                        GradientDrawable().apply { setColor(wNavBg()) },
                        WinterOverlayDrawable(0f, topOnly = false, frostAlpha = 0.50f, drawRim = false)
                    )
                )
                2 -> background = LayerDrawable(
                    arrayOf(
                        GradientDrawable().apply { setColor(wNavBg()) },
                        NewYearOverlayDrawable(0f, topOnly = false, glintAlpha = 0.46f, drawRim = false)
                    )
                )
                3 -> background = LayerDrawable(
                    arrayOf(
                        GradientDrawable().apply { setColor(wNavBg()) },
                        HalloweenOverlayDrawable(0f, topOnly = false, webAlpha = 0.44f, drawRim = false)
                    )
                )
                4 -> background = LayerDrawable(
                    arrayOf(
                        GradientDrawable().apply { setColor(wNavBg()) },
                        ValentineOverlayDrawable(0f, topOnly = false, filAlpha = 0.46f, drawRim = false)
                    )
                )
                5 -> background = LayerDrawable(
                    arrayOf(
                        GradientDrawable().apply { setColor(wNavBg()) },
                        SakuraOverlayDrawable(0f, topOnly = false, branchAlpha = 0.46f, drawRim = false)
                    )
                )
                6 -> background = LayerDrawable(
                    arrayOf(
                        GradientDrawable().apply { setColor(wNavBg()) },
                        PerseidOverlayDrawable(0f, topOnly = false, glowAlpha = 0.46f, drawRim = false)
                    )
                )
                else -> setBackgroundColor(BG)
            }
        }
        navBarView = bar
        fun item(idx: Int, icon: Int, label: String) {
            val sel = tab == idx
            val c = if (sel) ACCENT else SUB
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(6))
                setOnClickListener {
                    if (tab != idx) {
                        tab = idx
                        navAnim = true
                        render()
                    }
                }
            }
            // soft pill behind the icon + label of the selected tab
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(22), dp(5), dp(22), dp(5))
            }
            if (sel) {
                val bg = GradientDrawable().apply {
                    setColor(PILL)
                    cornerRadius = dp(16).toFloat()
                }
                pill.background = bg
                if (animate) {
                    bg.alpha = 0
                    ValueAnimator.ofInt(0, 255).apply {
                        duration = DUR
                        interpolator = ease
                        addUpdateListener { bg.alpha = it.animatedValue as Int }
                        start()
                    }
                }
            }
            pill.addView(ImageView(this).apply {
                setImageResource(icon)
                setColorFilter(c)
            }, lp(dp(24), dp(24)))
            pill.addView(tv(label, 11f, c, sel).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, 0)
            }, lp(WRAP, WRAP))
            cell.addView(pill, lp(WRAP, WRAP))
            bar.addView(cell, lp(0, WRAP, 1f))
        }
        item(0, R.drawable.ic_home, "Templates")
        bar.addView(View(this), lp(dp(76), dp(1)))
        item(1, R.drawable.ic_accounts, "Accounts")
        wrap.addView(bar)
        return wrap
    }

    private fun chartIcon(tint: Int): View = object : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.FILL
        }
        private val r1 = RectF()
        private val r2 = RectF()
        private val r3 = RectF()
        private var rad = 0f

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val bw = w * 0.21f
            val gap = (w - bw * 3f) / 4f
            val bot = h * 0.86f
            val span = h * 0.72f
            rad = bw * 0.45f
            r1.set(gap, bot - span * 0.50f, gap + bw, bot)
            r2.set(gap * 2f + bw, bot - span * 0.96f, gap * 2f + bw * 2f, bot)
            r3.set(gap * 3f + bw * 2f, bot - span * 0.70f, gap * 3f + bw * 3f, bot)
        }

        override fun onDraw(c: Canvas) {
            c.drawRoundRect(r1, rad, rad, p)
            c.drawRoundRect(r2, rad, rad, p)
            c.drawRoundRect(r3, rad, rad, p)
        }
    }

    // header row shared by the main screen and the Settings page, so the icon sits in exactly the same spot:
    // the arrow points down on the main screen and up while Settings is open, and turns when the page changes
    private fun topRow(root: LinearLayout, col: View, settingsOpen: Boolean) {
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(col, lp(0, WRAP, 1f))
        if (edit && !settingsOpen) {
            top.addView(tv("Done", 15f, ACCENT, true).apply {
                setPadding(dp(12), dp(10), dp(4), dp(10))
                setOnClickListener { edit = false; render() }
            })
        } else {
            if (!settingsOpen) {
                val repBtn = FrameLayout(this).apply {
                    setOnClickListener {
                        screen = 4
                        enter = 3
                        render()
                    }
                }
                repBtn.addView(
                    chartIcon(MENU_ICON).apply { alpha = 0.8f },
                    FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
                )
                pressFx(repBtn, 0.88f)
                top.addView(repBtn, lp(dp(44), dp(48)))
            }
            val btn = FrameLayout(this).apply {
                setOnClickListener {
                    if (settingsOpen) {
                        screen = 0
                        enter = 2
                    } else {
                        screen = 1
                        enter = 1
                    }
                    render()
                }
            }
            val to = if (settingsOpen) 180f else 0f
            val from = when (enter) {
                1 -> 0f
                2 -> 180f
                else -> to
            }
            val ic = ImageView(this).apply {
                setImageResource(R.drawable.ic_chevron_down)
                setColorFilter(MENU_ICON)
                alpha = 0.8f
                rotation = from
            }
            if (from != to) ic.post { ic.animate().rotation(to).setDuration(150L).setInterpolator(easeIO).start() }
            btn.addView(ic, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
            pressFx(btn, 0.88f)
            top.addView(btn, lp(dp(48), dp(48)).apply { setMargins(0, 0, -dp(8), 0) })
        }
        root.addView(top)
    }

    private fun header(root: LinearLayout, total: Double, hint: String): TextView {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val th = activeTheme()
        if (th != 0) {
            val lr = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            lr.addView(tv("Total Balance", 15f, SUB))
            val ico = when (th) {
                1 -> snowflakeIcon(0xCCBEE0FF.toInt())
                2 -> sparkleIcon(0xDCFDE68A.toInt())
                3 -> pumpkinIcon(0xE8FB923C.toInt())
                4 -> heartIcon(0xECFB7185.toInt())
                5 -> sakuraIcon(0xECFFB7C5.toInt())
                else -> meteorIcon(0xEC5EEAD4.toInt())
            }
            lr.addView(ico, lp(dp(13), dp(13)).apply { setMargins(dp(6), dp(1), 0, 0) })
            col.addView(lr)
        } else {
            col.addView(tv("Total Balance", 15f, SUB))
        }
        val balTv = tv(fmt(total), 46f, if (total < 0) DANGER else TEXT, true).apply { letterSpacing = -0.03f }
        fitText(balTv, 46f, 22f, screenW() - dp(36) - (if (edit) dp(68) else dp(90)) - dp(8))
        col.addView(balTv)
        topRow(root, col, false)
        if (edit) root.addView(tv(hint, 12f, SUB).apply { setPadding(dp(2), dp(6), 0, 0) })
        if (cfgCorrupt) root.addView(corruptBanner(), lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })
        return balTv
    }

    // Shown only when stored settings couldn't be parsed: lets the user restore a backup or reset without risking data loss
    private fun corruptBanner(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = box(if (isWinter()) 0xFF1F141A.toInt() else 0xFF1D1214.toInt(), DANGER)
        }
        card.addView(tv("Couldn't read settings", 15f, DANGER, true))
        card.addView(
            tv("Saving is paused so your stored data isn't overwritten. You can restore a backup or reset.", 12.5f, TEXT)
                .apply { setPadding(0, dp(4), 0, dp(10)) }
        )
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val imp = tv("Import backup", 13f, BG, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = tap(ACCENT)
            setOnClickListener { startImport() }
        }
        pressFx(imp, 0.96f)
        val rst = tv("Reset", 13f, DANGER, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = tap(KEY)
            setOnClickListener { askReset() }
        }
        pressFx(rst, 0.96f)
        btns.addView(imp, lp(0, WRAP, 1.3f).apply { setMargins(0, 0, dp(8), 0) })
        btns.addView(rst, lp(0, WRAP, 1f))
        card.addView(btns, lp(MATCH, WRAP))
        return card
    }

    // ---------- drag to reorder (edit mode) ----------
    // Long-press a template card, drag it over another card and release to move it there.
    @SuppressLint("ClickableViewAccessibility")
    private fun dragSort(card: View, from: Int, cards: List<View>, amp: Float, move: (Int, Int) -> Unit) {
        val s = sv ?: return
        var dragging = false
        var curX = 0f
        var curY = 0f
        var startX = 0f
        var startY = 0f
        var startScroll = 0
        var target = from
        var speed = 0
        var ticking = false

        // translation is kept in content space, so the card stays under the finger while auto-scrolling
        fun follow() {
            card.translationX = curX - startX
            card.translationY = (curY - startY) + (s.scrollY - startScroll)
        }

        fun hit(): Int {
            val cx = card.left + card.width / 2f + card.translationX
            val cy = card.top + card.height / 2f + card.translationY
            for (i in cards.indices) {
                val v = cards[i]
                if (cx >= v.left && cx <= v.right && cy >= v.top && cy <= v.bottom) return i
            }
            return target
        }

        fun mark(i: Int, on: Boolean) {
            if (i == from) return
            val sc = if (on) 0.94f else 1f
            cards[i].animate().alpha(if (on) 0.55f else 1f).scaleX(sc).scaleY(sc)
                .setDuration(DUR).setInterpolator(ease).start()
        }

        fun update() {
            follow()
            val t = hit()
            if (t != target) {
                mark(target, false)
                target = t
                mark(target, true)
            }
        }

        val tick = object : Runnable {
            override fun run() {
                if (!dragging || speed == 0) { ticking = false; return }
                s.scrollBy(0, speed)
                update()
                card.postOnAnimation(this)
            }
        }

        // finger near the top/bottom edge of the scroll area -> scroll
        fun edges() {
            val loc = IntArray(2)
            s.getLocationOnScreen(loc)
            val zone = dp(90)
            speed = when {
                curY < loc[1] + zone -> -dp(6)
                curY > loc[1] + s.height - zone -> dp(6)
                else -> 0
            }
            if (speed != 0 && !ticking) {
                ticking = true
                card.postOnAnimation(tick)
            }
        }

        fun finish(commit: Boolean) {
            mark(target, false)
            val t = if (commit) target else from
            if (t != from) {
                val tc = cards[t]
                card.animate()
                    .translationX((tc.left - card.left).toFloat())
                    .translationY((tc.top - card.top).toFloat())
                    .scaleX(1f).scaleY(1f)
                    .setDuration(DUR).setInterpolator(ease)
                    .withEndAction {
                        move(from, t)
                        render()
                    }.start()
            } else {
                card.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(DUR).setInterpolator(ease)
                    .withEndAction { card.translationZ = 0f; jiggle(card, amp) }
                    .start()
            }
        }

        card.isHapticFeedbackEnabled = false   // we use our own Vibration setting (buzz)
        card.setOnLongClickListener {
            dragging = true
            swArmed = false                    // a horizontal drag must not switch tabs
            startX = curX
            startY = curY
            startScroll = s.scrollY
            target = from
            card.parent?.requestDisallowInterceptTouchEvent(true)
            (card.parent as? ViewGroup)?.let { g ->
                g.clipChildren = false
                (g.parent as? ViewGroup)?.clipChildren = false
            }
            card.translationZ = dp(12).toFloat()
            stopJiggle(card)   // the lifted card holds still
            card.animate().rotation(0f).scaleX(1.06f).scaleY(1.06f).setDuration(DUR).setInterpolator(ease).start()
            buzz()
            true
        }

        card.setOnTouchListener { v, e ->
            curX = e.rawX
            curY = e.rawY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(DOWN_DUR).setInterpolator(ease).start()
                MotionEvent.ACTION_MOVE ->
                    if (dragging) { update(); edges() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    if (dragging) {
                        dragging = false
                        speed = 0
                        finish(e.actionMasked == MotionEvent.ACTION_UP)
                    } else {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(DUR).setInterpolator(ease).start()
                    }
            }
            false
        }
    }

    // Live references on Templates tab for <1ms surgical updates without rebuilding the template grid
    private var homeTotalTv: TextView? = null
    private var homeActiveBalTv: TextView? = null
    private var homeHistHost: LinearLayout? = null
    private val homeMonthUi = HashMap<Int, MonthUi>()

    private fun fastUpdateTemplatesUi(tx: Tx) {
        val totTv = homeTotalTv
        val histHost = homeHistHost
        if (screen != 0 || tab != 0 || edit || totTv == null || histHost == null) {
            render()
            return
        }
        closeOpenSwipe?.invoke()
        val bals = balMap()
        val tot = totalOf(bals)
        totTv.text = fmt(tot)
        totTv.setTextColor(if (tot < 0) DANGER else TEXT)
        fitText(totTv, 46f, 22f, screenW() - dp(36) - dp(44) - dp(8))

        val cur = activeAcc()
        val curBal = bals[cur.id] ?: 0.0
        homeActiveBalTv?.let {
            it.text = fmt(curBal)
            it.setTextColor(if (curBal < 0) DANGER else TEXT)
        }

        val mKey = monthKeyOf(tx.t)
        val mu = homeMonthUi[mKey]
        val mg = ensureHistory()[mKey]
        if (mu != null && mg != null) {
            mu.header.subTv.text = cnt(mg.totalCount, "transaction")
            mu.header.expTv.text = fmt(mg.tot.exp)
            mu.header.expTv.setTextColor(if (mg.tot.exp == 0.0) SUB else DANGER)
            mu.header.incTv.text = fmt(mg.tot.inc)
            mu.header.incTv.setTextColor(if (mg.tot.inc == 0.0) SUB else ACCENT)
            if (mu.body.visibility == View.VISIBLE) {
                val pos = mg.list.indexOfFirst { it.id == tx.id }.let { if (it >= 0) it else 0 }
                val lim = shown[mKey] ?: PAGE
                if (pos < lim) {
                    val insertAt = Math.min(pos, mu.rowsBox.childCount)
                    mu.rowsBox.addView(
                        txRow(tx, txDateFmt()),
                        insertAt,
                        lp(MATCH, WRAP).apply { setMargins(mu.indent - dp(1), dp(4), -dp(1), 0) }
                    )
                    while (mu.rowsBox.childCount > lim) {
                        mu.rowsBox.removeViewAt(mu.rowsBox.childCount - 1)
                    }
                }
                mu.refreshFooter()
            }
            newTxId = null
        } else {
            histHost.removeAllViews()
            homeMonthUi.clear()
            buildHistory(histHost)
        }
    }

    // ---------- Templates tab ----------
    private fun buildTemplates(): View {
        val bals = balMap()
        val root = page()
        homeTotalTv = header(root, totalOf(bals), "Tap a template to edit it · hold and drag to reorder")

        // which account new entries go to
        val cur = activeAcc()
        val curBal = bals[cur.id] ?: 0.0
        val ac = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = withWinterOverlay(tap(wCard(), BORDER), frostAlpha = 0.94f, drawRim = true)
            setOnClickListener { openAccountPicker() }
        }
        val acl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        acl.addView(tv("Active account", 11f, SUB))
        acl.addView(tv(cur.name, 15f, TEXT, true, user = true))
        ac.addView(acl, lp(0, WRAP, 1f))
        val acBalTv = tv(fmt(curBal), 15f, if (curBal < 0) DANGER else TEXT, true)
        homeActiveBalTv = acBalTv
        ac.addView(acBalTv)
        ac.addView(tv("  ›", 18f, SUB))
        if (isWinter()) {
            // Antigravity-style sculpted snow drift sitting right on top of the Active Account box
            val acHost = FrameLayout(this).apply { clipChildren = false }
            acHost.addView(ac, FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(5) })
            acHost.addView(SnowCapView(11, insetDp = 9, maxHDp = 5.4f), FrameLayout.LayoutParams(MATCH, dp(9), Gravity.TOP))
            pressFx(ac, 0.98f, acHost)
            root.addView(acHost, lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })
        } else {
            pressFx(ac, 0.98f)
            root.addView(ac, lp(MATCH, WRAP).apply { setMargins(0, dp(14), 0, 0) })
        }

        // templates
        root.addView(section("Templates"))
        val grid = GridLayout(this).apply {
            columnCount = 2
            clipChildren = false
            clipToPadding = false
        }
        fun cell(v: View) {
            val p = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f))
            p.width = 0
            p.setMargins(dp(4), dp(4), dp(4), dp(4))
            grid.addView(v, p)
        }
        // Adaptive template card sizing so Recent Activity stays visible below:
        // 1-2 templates: full size | 3-4: compact | 5-6+ (capped): extra compact
        val tplTier = when {
            tpls.size <= 2 -> 0
            tpls.size <= 4 -> 1
            else -> 2
        }
        val tplPadV = when (tplTier) { 0 -> 36; 1 -> 18; else -> 11 }
        val tplLblSp = when (tplTier) { 0 -> 20f; 1 -> 17f; else -> 15f }
        val tplAmtSp = when (tplTier) { 0 -> 18f; 1 -> 15.5f; else -> 14f }
        val tplAmtTop = when (tplTier) { 0 -> 4; 1 -> 2; else -> 1 }
        val tplBoundSp = if (tplTier == 2) 11f else 12f
        val tplBoundTop = when (tplTier) { 0 -> 6; 1 -> 3; else -> 2 }

        val cards = ArrayList<View>()
        tpls.forEachIndexed { idx, t ->
            val bmp = t.img?.let { loadBmp(it) }
            val styled = bmp != null || t.color != 0
            val light = bmp == null && t.color != 0 && isLight(t.color)
            val tc = if (light) BG else if (styled) WHITE else TEXT
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(tplPadV), dp(8), dp(tplPadV))
                val baseBg = when {
                    bmp != null -> imgBg(bmp)
                    t.color != 0 -> fancy(t.color)
                    else -> glass()
                }
                val fAlpha = when {
                    light -> 0.40f
                    bmp != null -> 0.56f
                    t.color != 0 -> 0.64f
                    else -> 0.88f
                }
                background = withWinterOverlay(baseBg, frostAlpha = fAlpha, drawRim = true)
                if (bmp != null) {
                    clipToOutline = true
                    outlineProvider = roundOutline
                }
                setOnClickListener {
                    if (edit) {
                        openTplEditor(idx)
                    } else if (t.ask != 0) {
                        openAskAmount(t)
                    } else {
                        val now = System.currentTimeMillis()
                        // same template again = likely double tap (250 ms), another template = 100 ms
                        val gap = if (idx == lastTapIdx) 250 else 100
                        if (now - lastTap < gap) return@setOnClickListener
                        lastTap = now
                        lastTapIdx = idx
                        if (addTx(t.label, t.amt, accOf(t.acc)?.id ?: active, -1, t.cat, tpl = t.id)) {
                            buzz()
                            val added = lastAddedTx
                            if (added != null) fastUpdateTemplatesUi(added) else render()
                            playSuccess(ACCENT, closeAfter = autoClose)
                        }
                    }
                }
            }
            // edit mode: the card sits inside a holder; the holder wobbles, drags and carries the red cross
            val win = isWinter()
            val item: View = if (edit) {
                c.isClickable = false
                val h = FrameLayout(this).apply { clipChildren = false }
                h.addView(c, FrameLayout.LayoutParams(MATCH, WRAP).apply { if (win) topMargin = dp(3) })
                if (win) h.addView(SnowCapView(idx * 17 + 5, insetDp = 10, maxHDp = 4.2f), FrameLayout.LayoutParams(MATCH, dp(7), Gravity.TOP))
                var removing = false
                val doRemove = {
                    if (!removing) {
                        removing = true
                        h.isClickable = false
                        stopJiggle(h)
                        h.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f)
                            .setDuration(DUR).setInterpolator(easeOut)
                            .withEndAction { deleteTpl(t) }.start()
                    }
                }
                h.addView(
                    delBadge {
                        if (removing) return@delBadge
                        requestDeleteTpl(t, doRemove)
                    },
                    FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END)
                )
                h.setOnClickListener { if (!removing) openTplEditor(idx) }
                cards.add(h)
                dragSort(h, idx, cards, 1.4f) { f, to ->
                    val m = tpls.removeAt(f)
                    tpls.add(to, m)
                    lastTapIdx = -1
                    saveCfg()
                }
                jiggle(h, 1.4f)
                h
            } else if (win) {
                val h = FrameLayout(this).apply { clipChildren = false }
                h.addView(c, FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(3) })
                h.addView(SnowCapView(idx * 17 + 5, insetDp = 10, maxHDp = 4.2f), FrameLayout.LayoutParams(MATCH, dp(7), Gravity.TOP))
                cards.add(h)
                pressFx(c, 0.96f, h)
                c.isHapticFeedbackEnabled = false
                c.setOnLongClickListener {
                    buzz()
                    openTplEditor(idx)
                    true
                }
                h
            } else {
                cards.add(c)
                pressFx(c, 0.96f)
                c.isHapticFeedbackEnabled = false   // sistemin titreşimi yerine kendi Vibration ayarımız çalışsın
                c.setOnLongClickListener {
                    buzz()
                    openTplEditor(idx)
                    true
                }
                c
            }
            c.addView(tv(t.label, tplLblSp, tc, true, user = true).apply { gravity = Gravity.CENTER })
            val amtCol = when {
                t.ask != 0 -> if (light) (if (t.ask == 1) 0xFFC62828.toInt() else 0xFF0B7A55.toInt()) else if (t.ask == 1) DANGER else ACCENT
                t.amt == 0.0 -> if (light) 0xAA121613.toInt() else if (styled) WHITE_SUB else SUB   // dimmer than the name
                light -> if (t.amt < 0) 0xFFC62828.toInt() else 0xFF0B7A55.toInt() // deeper tones on light cards
                t.amt < 0 -> DANGER
                else -> ACCENT
            }
            val cardInnerW = (screenW() - dp(36) - dp(16)) / 2 - dp(16)
            val amtTv = tv(if (t.ask == 1) money("-", "?") else if (t.ask == 2) money("+", "?") else sgn(t.amt), tplAmtSp, amtCol, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(tplAmtTop), 0, 0)
            }
            fitText(amtTv, tplAmtSp, 11f, cardInnerW)
            c.addView(amtTv)
            val bound = if (t.acc >= 0) accOf(t.acc) else null
            if (bound != null) c.addView(tv(bound.name, tplBoundSp, if (light) 0xAA121613.toInt() else if (styled) WHITE_SUB else SUB, false, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(tplBoundTop), 0, 0)
            })
            cell(item)
        }

        // even count: slim full-width bar under the grid
        // odd count: square card that fills the empty slot on the bottom right
        val odd = tpls.size % 2 == 1
        val add = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            if (odd) setPadding(dp(8), dp(tplPadV), dp(8), dp(tplPadV))
            else setPadding(dp(8), dp(if (tplTier == 2) 9 else 11), dp(8), dp(if (tplTier == 2) 9 else 11))
            background = tap(wDashedFill(), wGhost())
            setOnClickListener { openTplEditor(-1) }
        }
        pressFx(add, if (odd) 0.96f else 0.98f)
        val ap: GridLayout.LayoutParams
        if (odd) {
            val plusSp = when (tplTier) { 0 -> 30f; 1 -> 24f; else -> 20f }
            val addLblSp = if (tplTier == 2) 12.5f else 14f
            add.addView(tv("+", plusSp, SUB, true).apply { gravity = Gravity.CENTER })
            add.addView(tv("New Template", addLblSp, SUB, true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(if (tplTier == 2) 1 else 2), 0, 0)
            })
            // row weight = 1f -> the card stretches to the same height as the template card on its left
            ap = GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED, 1f),
                GridLayout.spec(GridLayout.UNDEFINED, 1, 1f)
            )
        } else {
            add.addView(tv("+ New Template", 14f, SUB, true).apply { gravity = Gravity.CENTER })
            ap = GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED),
                GridLayout.spec(GridLayout.UNDEFINED, 2, 1f)
            )
        }
        ap.width = 0
        ap.setMargins(dp(4), dp(if (odd && isWinter()) 7 else 4), dp(4), dp(4))
        grid.addView(add, ap)
        root.addView(grid)

        val histHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        homeHistHost = histHost
        buildHistory(histHost)
        root.addView(histHost, lp(MATCH, WRAP))

        return root
    }

    // ---------- history: months and years ----------

    private class Tot(var exp: Double = 0.0, var inc: Double = 0.0)
    private class FolderUi(val view: View, val subTv: TextView, val expTv: TextView, val incTv: TextView, val chevIv: ImageView)
    private class MonthUi(
        val key: Int, val indent: Int, val header: FolderUi,
        val body: LinearLayout, val rowsBox: LinearLayout, val footerBox: LinearLayout,
        val refreshFooter: () -> Unit
    )

    // folder key -> opened (true) or closed (false) by the user; lives until the app is closed
    private val fold = HashMap<String, Boolean>()
    private val shown = HashMap<Int, Int>()   // month key -> how many rows are visible
    private var foldAnim: String? = null   // folder whose arrow should turn on the next render
    private val PAGE = 15

    private fun ensureHistory(): LinkedHashMap<Int, MonthGroup> {
        if (!allTxLoaded) cachedMonths?.let { return it }
        if (!histDirty) cachedMonths?.let { return it }
        val months = LinkedHashMap<Int, MonthGroup>()
        if (txs.isNotEmpty()) {
            val sorted = ArrayList(txs)
            sorted.sortByDescending { it.t }
            for (x in sorted) {
                calCache.timeInMillis = x.t
                val y = calCache.get(Calendar.YEAR)
                val k = y * 12 + calCache.get(Calendar.MONTH)
                val mg = months.getOrPut(k) { MonthGroup(k, y, ArrayList(), Tot(), 0, x.t) }
                mg.list.add(x)
                mg.totalCount++
                if (x.to < 0 && accOf(x.acc)?.sav != true) {
                    if (x.amt < 0) mg.tot.exp -= x.amt else mg.tot.inc += x.amt
                }
            }
            for (mg in months.values) {
                mg.tot.exp = r2(mg.tot.exp)
                mg.tot.inc = r2(mg.tot.inc)
            }
        }
        cachedMonths = months
        histDirty = false
        return months
    }

    private fun sumLine(label: String, v: Double, color: Int): Pair<View, TextView> {
        val l = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        l.addView(tv(label, 11f, SUB).apply { setPadding(0, 0, dp(6), 0) })
        val valTv = tv(fmt(v), 13f, if (v == 0.0) SUB else color, true)
        l.addView(valTv)
        return Pair(l, valTv)
    }

    // a month or year row: title + count on the left, Expenses / Incomes on the right, arrow at the end
    private fun folderRow(fk: String, title: String, sub: String, tot: Tot, open: Boolean, onClick: () -> Unit): FolderUi {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(11), dp(13), dp(11))
            background = withWinterOverlay(tap(wFolder(), BORDER), frostAlpha = 0.44f, drawRim = true)
            setOnClickListener { onClick() }
        }
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        l.addView(tv(title, 15.5f, TEXT, true))
        val subTv = tv(sub, 12f, SUB)
        l.addView(subTv)
        r.addView(l, lp(0, WRAP, 1f))
        val s = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        val (expRow, expTv) = sumLine("Expenses", tot.exp, DANGER)
        val (incRow, incTv) = sumLine("Incomes", tot.inc, ACCENT)
        s.addView(expRow)
        s.addView(incRow)
        r.addView(s, lp(WRAP, WRAP))

        // the arrow of the folder that was just tapped starts from its old direction and turns
        val to = if (open) 180f else 0f
        val from = if (foldAnim == fk) (if (open) 0f else 180f) else to
        val ic = chev(SUB, from)
        if (from != to) ic.post { ic.animate().rotation(to).setDuration(220L).setInterpolator(easeIO).start() }
        r.addView(ic, lp(dp(20), dp(20)).apply { setMargins(dp(8), 0, 0, 0) })

        pressFx(r, 0.98f)
        return FolderUi(r, subTv, expTv, incTv, ic)
    }

    // small canvas-drawn icons for swiped transaction row actions (0 = undo arrow, 1 = trash can; precomputed path, 0 alloc onDraw)
    private fun rowActionIcon(kind: Int, tint: Int): View = object : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = resources.displayMetrics.density * 1.9f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            path.reset()
            if (w <= 0 || h <= 0) return
            val cx = w / 2f
            val cy = h / 2f
            val u = w * 0.34f
            if (kind == 0) {
                // curved undo arrow pointing left
                path.moveTo(cx - u, cy - 0.25f * u)
                path.lineTo(cx + 0.15f * u, cy - 0.25f * u)
                path.quadTo(cx + 1.05f * u, cy - 0.25f * u, cx + 1.05f * u, cy + 0.35f * u)
                path.quadTo(cx + 1.05f * u, cy + 0.85f * u, cx + 0.2f * u, cy + 0.85f * u)
                path.moveTo(cx - 0.45f * u, cy - 0.8f * u)
                path.lineTo(cx - u, cy - 0.25f * u)
                path.lineTo(cx - 0.45f * u, cy + 0.3f * u)
            } else {
                // minimalist trash can
                path.moveTo(cx - 0.35f * u, cy - 0.9f * u)
                path.lineTo(cx + 0.35f * u, cy - 0.9f * u)
                path.moveTo(cx - 0.9f * u, cy - 0.55f * u)
                path.lineTo(cx + 0.9f * u, cy - 0.55f * u)
                path.moveTo(cx - 0.65f * u, cy - 0.55f * u)
                path.lineTo(cx - 0.5f * u, cy + 0.9f * u)
                path.lineTo(cx + 0.5f * u, cy + 0.9f * u)
                path.lineTo(cx + 0.65f * u, cy - 0.55f * u)
                path.moveTo(cx - 0.2f * u, cy - 0.15f * u)
                path.lineTo(cx - 0.16f * u, cy + 0.5f * u)
                path.moveTo(cx + 0.2f * u, cy - 0.15f * u)
                path.lineTo(cx + 0.16f * u, cy + 0.5f * u)
            }
        }

        override fun onDraw(c: Canvas) = c.drawPath(path, p)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun txRow(tx: Tx, df: SimpleDateFormat): View {
        val btnW = dp(50)
        val revealW = btnW * 2
        val revealF = revealW.toFloat()

        val holder = FrameLayout(this).apply {
            background = txBox(wTxCard())
            clipToOutline = true
            outlineProvider = txOutline
        }

        val padH = dp(13)
        val padV = dp(8)
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padH, padV, padH, padV)
            background = txBox(wTxCard())
        }

        val xfer = tx.to >= 0
        // quick-add entries can have an empty note: the title then falls back to Income / Expense / Transfer
        val cn = catName(tx.cat)
        // title: the note, else the category, else what kind of entry it is
        val title = when {
            tx.label.isNotEmpty() -> tx.label
            cn != null -> cn
            xfer -> s("Transfer")
            tx.amt < 0 -> s("Expense")
            tx.amt > 0 -> s("Income")
            else -> s("Transaction")
        }
        val tag = if (tx.label.isNotEmpty() && cn != null) cn + " · " else ""
        val from = accOf(tx.acc)?.name ?: ""
        val place = if (xfer) from + " → " + (accOf(tx.to)?.name ?: "") else from
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(tv(title, 14.5f, TEXT, false, user = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        info.addView(tv(tag + place + " · " + df.format(Date(tx.t)), 11.5f, SUB, false, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        r.addView(info, lp(0, WRAP, 1f))
        val amtTv = tv(
            if (xfer) xferText(tx) else sgnA(accOf(tx.acc), tx.amt), 14.5f,
            if (xfer) PURPLE else if (tx.amt == 0.0) SUB else if (tx.amt < 0) DANGER else ACCENT, true
        ).apply {
            maxLines = 1
            setPadding(dp(8), 0, 0, 0)
        }
        r.addView(amtTv)
        holder.addView(r, FrameLayout.LayoutParams(MATCH, WRAP))

        // Right-side compact drawer is built lazily on first horizontal swipe (saves 7 views per unswiped row)
        // and slides on GPU while the amount translates left and `info` clips via clipBounds (0 layout passes)
        var actions: LinearLayout? = null
        val infoClip = Rect()
        var infoClipActive = false

        fun actionBtn(kind: Int, label: String, bgColor: Int, onClick: () -> Unit): LinearLayout {
            val b = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundColor(bgColor)
                setOnClickListener { onClick() }
            }
            b.addView(rowActionIcon(kind, WHITE), lp(dp(16), dp(16)))
            b.addView(tv(label, 10f, WHITE, true).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10f)
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, 0)
            }, lp(WRAP, WRAP))
            pressFx(b, 0.9f)
            return b
        }

        var busy = false
        var cardX = 0f          // physical horizontal shift of the whole card (always springs back to 0)
        var cardVel = 0f
        var curOpen = 0f        // 0 = drawer closed, revealF = drawer open
        var openVel = 0f
        var openTarget = 0f
        var spRunning = false
        var spLastMs = 0L

        lateinit var ensureActions: () -> LinearLayout

        fun applyVisuals(cx: Float, op: Float) {
            cardX = cx
            curOpen = op
            holder.translationX = cx
            val clampedOp = op.coerceIn(0f, revealF)
            if (clampedOp <= 0.5f) {
                if (amtTv.translationX != 0f) amtTv.translationX = 0f
                if (infoClipActive) {
                    infoClipActive = false
                    info.clipBounds = null
                }
                actions?.let { if (it.visibility != View.INVISIBLE) it.visibility = View.INVISIBLE }
                return
            }
            amtTv.translationX = -clampedOp
            val iw = info.width
            val ih = info.height
            if (iw > 0 && ih > 0) {
                val clipRight = (iw - Math.round(clampedOp)).coerceAtLeast(0)
                if (!infoClipActive || infoClip.right != clipRight || infoClip.bottom != ih) {
                    infoClip.set(0, 0, clipRight, ih)
                    info.clipBounds = infoClip
                    infoClipActive = true
                }
            }
            val act = ensureActions()
            if (act.visibility != View.VISIBLE) act.visibility = View.VISIBLE
            act.translationX = revealF - clampedOp
        }

        val spTick = object : Runnable {
            override fun run() {
                if (!spRunning) return
                val now = SystemClock.uptimeMillis()
                val totalDt = ((now - spLastMs) / 1000f).coerceIn(0.001f, 0.032f)
                spLastMs = now
                val steps = if (totalDt > 0.010f) 2 else 1
                val dt = totalDt / steps
                var cx = cardX
                var cv = cardVel
                var ox = curOpen
                var ov = openVel
                // Card always springs back to 0 (WhatsApp bounce-back); drawer snaps fast to openTarget
                val kCard = 620f
                val dCard = 40f
                val kOpen = 780f
                val dOpen = 54f
                for (i in 0 until steps) {
                    val ac = -kCard * cx - dCard * cv
                    cv += ac * dt
                    cx += cv * dt

                    val ao = -kOpen * (ox - openTarget) - dOpen * ov
                    ov += ao * dt
                    ox += ov * dt
                    if (ox < 0f) { ox = 0f; ov = 0f }
                    if (ox > revealF) { ox = revealF; ov = 0f }
                }
                cardVel = cv
                openVel = ov
                val cardDone = Math.abs(cx) < 0.35f && Math.abs(cv) < 12f
                val openDone = Math.abs(ox - openTarget) < 0.35f && Math.abs(ov) < 12f
                if (cardDone && openDone) {
                    spRunning = false
                    cardVel = 0f
                    openVel = 0f
                    applyVisuals(0f, openTarget)
                } else {
                    applyVisuals(if (cardDone) 0f else cx, if (openDone) openTarget else ox)
                    r.postOnAnimation(this)
                }
            }
        }

        fun stopSpring() {
            if (spRunning) {
                spRunning = false
                r.removeCallbacks(spTick)
            }
        }

        fun startSpring(targetOpen: Float, initCardVel: Float, initOpenVel: Float) {
            stopSpring()
            openTarget = targetOpen
            val maxV = dp(2400).toFloat()
            cardVel = initCardVel.coerceIn(-maxV, maxV)
            openVel = initOpenVel.coerceIn(-maxV, maxV)
            spLastMs = SystemClock.uptimeMillis()
            spRunning = true
            r.postOnAnimation(spTick)
        }

        fun closeRow(initCardVel: Float = 0f, initOpenVel: Float = 0f) {
            if (openSwipeHolder === holder) {
                openSwipeHolder = null
                closeOpenSwipe = null
            }
            startSpring(0f, initCardVel, initOpenVel)
        }

        ensureActions = {
            actions ?: LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                visibility = View.INVISIBLE
                translationX = revealF
                val undoBtn = actionBtn(0, "Undo", 0xFF2B2B32.toInt()) {
                    if (busy) return@actionBtn
                    busy = true
                    stopSpring()
                    if (openSwipeHolder === holder) {
                        openSwipeHolder = null
                        closeOpenSwipe = null
                    }
                    holder.animate().alpha(0f).translationX(dp(40).toFloat()).setDuration(UNDO_DUR).setInterpolator(easeOut)
                        .withEndAction { undo(tx) }
                        .start()
                }
                val delBtn = actionBtn(1, "Delete", DANGER) {
                    if (busy) return@actionBtn
                    closeRow()
                    requestDeleteTx(tx)
                }
                addView(undoBtn, lp(btnW, MATCH))
                addView(delBtn, lp(btnW, MATCH))
                holder.addView(this, FrameLayout.LayoutParams(revealW, MATCH, Gravity.END))
                actions = this
            }
        }

        // WhatsApp-style swipe: card physically slides left with elastic feel + haptic tick at latch,
        // then springs right back to its original place on release while the compact buttons snap open
        val slop = dp(6).toFloat()
        val latchDrag = dp(24).toFloat()     // raw thumb movement needed to latch (~3 mm)
        val maxCardPull = dp(18).toFloat()   // stays cleanly inside the 18dp screen margin (never clipped)
        val flickVel = dp(180).toFloat()
        var downX = 0f
        var downY = 0f
        var dragStartX = 0f
        var startWasOpen = false
        var latched = false
        var dragging = false
        var lockedOut = false
        var longFired = false
        var vt: VelocityTracker? = null

        fun addRawMovement(e: MotionEvent) {
            val copy = MotionEvent.obtain(e)
            copy.setLocation(e.rawX, e.rawY)
            vt?.addMovement(copy)
            copy.recycle()
        }

        fun dropVt() {
            vt?.recycle()
            vt = null
        }

        val pressRun = Runnable {
            if (!dragging && !lockedOut && curOpen == 0f) {
                r.animate().scaleX(0.98f).scaleY(0.98f).setDuration(DOWN_DUR).setInterpolator(ease).start()
            }
        }
        val longRun = Runnable {
            if (!dragging && !lockedOut && curOpen == 0f) {
                longFired = true
                r.animate().scaleX(1f).scaleY(1f).setDuration(DUR).setInterpolator(ease).start()
                buzz()
                openTxEditor(tx)
            }
        }

        r.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                stopSpring()
                dropVt()
                v.removeCallbacks(pressRun)
                v.removeCallbacks(longRun)
            }
        })

        r.setOnTouchListener { v, e ->
            if (busy) return@setOnTouchListener true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    stopSpring()
                    dropVt()
                    vt = VelocityTracker.obtain()
                    addRawMovement(e)
                    downX = e.rawX
                    downY = e.rawY
                    startWasOpen = curOpen > dp(8)
                    latched = startWasOpen
                    dragging = false
                    lockedOut = false
                    longFired = false
                    if (openSwipeHolder != null && openSwipeHolder !== holder) closeOpenSwipe?.invoke()
                    if (startWasOpen || curOpen > 0f) {
                        swArmed = false
                    } else {
                        v.postDelayed(pressRun, 110L)
                        v.postDelayed(longRun, 450L)
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    addRawMovement(e)
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && !lockedOut) {
                        if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.1f) {
                            lockedOut = true
                            v.removeCallbacks(pressRun)
                            v.removeCallbacks(longRun)
                            if (v.scaleX != 1f) v.animate().scaleX(1f).scaleY(1f).setDuration(DUR).setInterpolator(ease).start()
                            if (curOpen > 0f) closeRow()
                            return@setOnTouchListener false
                        } else if (Math.abs(dx) > slop && Math.abs(dx) >= Math.abs(dy)) {
                            if (dx < 0f || startWasOpen) {
                                dragging = true
                                ensureActions()
                                dragStartX = e.rawX
                                v.removeCallbacks(pressRun)
                                v.removeCallbacks(longRun)
                                if (v.scaleX != 1f) v.animate().scaleX(1f).scaleY(1f).setDuration(60L).start()
                                swArmed = false
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            } else {
                                lockedOut = true
                                v.removeCallbacks(pressRun)
                                v.removeCallbacks(longRun)
                                if (v.scaleX != 1f) v.animate().scaleX(1f).scaleY(1f).setDuration(DUR).setInterpolator(ease).start()
                                return@setOnTouchListener false
                            }
                        }
                    }
                    if (dragging) {
                        val delta = e.rawX - dragStartX   // negative = pulling left, positive = pushing right
                        if (!startWasOpen) {
                            val pull = (-delta).coerceAtLeast(0f)
                            // Smooth WhatsApp rubber-band shift inside the 18dp margin (card left edge stays fully visible)
                            val nextCardX = -(pull * maxCardPull) / (pull + dp(16))
                            // Drawer peeks smoothly as you pull
                            val nextOpen = ((pull / (latchDrag * 1.8f)).coerceIn(0f, 1f)) * revealF
                            if (!latched && pull >= latchDrag) {
                                latched = true
                                tick()
                            } else if (latched && pull < latchDrag * 0.65f) {
                                latched = false
                            }
                            applyVisuals(nextCardX, nextOpen)
                        } else {
                            // Already open: swiping right nudges card gently right and slides drawer closed
                            val push = delta.coerceAtLeast(0f)
                            val pull = (-delta).coerceAtLeast(0f)
                            val nextCardX = if (push > 0f) {
                                (push * dp(16)) / (push + dp(20))
                            } else {
                                -(pull * dp(14)) / (pull + dp(24))
                            }
                            val nextOpen = (revealF - push * 1.4f).coerceIn(0f, revealF)
                            applyVisuals(nextCardX, nextOpen)
                        }
                        return@setOnTouchListener true
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(pressRun)
                    v.removeCallbacks(longRun)
                    if (v.scaleX != 1f) v.animate().scaleX(1f).scaleY(1f).setDuration(DUR).setInterpolator(ease).start()
                    var vx = 0f
                    if (e.actionMasked == MotionEvent.ACTION_UP) {
                        addRawMovement(e)
                        vt?.computeCurrentVelocity(1000)
                        vx = vt?.xVelocity ?: 0f
                    }
                    dropVt()
                    if (dragging) {
                        dragging = false
                        swArmed = false
                        val pull = (dragStartX - e.rawX).coerceAtLeast(0f)
                        val push = (e.rawX - dragStartX).coerceAtLeast(0f)
                        val open = if (e.actionMasked != MotionEvent.ACTION_UP) {
                            startWasOpen
                        } else if (!startWasOpen) {
                            vx < -flickVel || pull >= latchDrag
                        } else {
                            !(vx > flickVel || push >= latchDrag)
                        }
                        // Give the card a subtle physical velocity impulse on quick flicks, then spring back to 0
                        val kickVel = (vx * 0.22f).coerceIn(-dp(700).toFloat(), dp(700).toFloat())
                        if (open) {
                            if (!startWasOpen && !latched) tick()
                            openSwipeHolder = holder
                            closeOpenSwipe = { closeRow() }
                            startSpring(revealF, kickVel, Math.max(0f, -vx * 1.2f))
                        } else {
                            closeRow(kickVel, Math.min(0f, -vx * 1.2f))
                        }
                        true
                    } else if (!lockedOut && !longFired && e.actionMasked == MotionEvent.ACTION_UP && startWasOpen) {
                        closeRow()
                        true
                    } else {
                        if (cardX != 0f || (curOpen > 0f && !startWasOpen)) closeRow()
                        false
                    }
                }
                else -> false
            }
        }

        // only the row that was just added fades in; the rest stay still
        if (tx.id == newTxId) {
            holder.alpha = 0f
            holder.translationY = -dp(8).toFloat()
            holder.post { holder.animate().alpha(1f).translationY(0f).setDuration(DUR).setInterpolator(ease).start() }
        }
        return holder
    }

    private fun buildHistory(root: LinearLayout) {
        root.addView(section("Recent Activity"))
        val months = ensureHistory()
        if (months.isEmpty()) {
            root.addView(tv("No transactions yet", 14f, SUB))
            newTxId = null
            foldAnim = null
            return
        }
        if (edit) root.addView(tv("Hold a month to delete it", 12f, SUB).apply { setPadding(dp(2), 0, 0, dp(4)) })
        val df = txDateFmt()
        val mf = monthDateFmt()
        calCache.timeInMillis = System.currentTimeMillis()
        val curYear = calCache.get(Calendar.YEAR)
        val nowKey = curYear * 12 + calCache.get(Calendar.MONTH)

        fun month(host: LinearLayout, key: Int, indent: Int) {
            val mg0 = months[key] ?: return
            val fk = "m$key"
            var isOpen = fold[fk] ?: (key == nowKey)   // the current month starts open, the others closed
            val title = mf.format(Date(mg0.sampleTs))

            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                visibility = if (isOpen) View.VISIBLE else View.GONE
            }
            val rowsBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            val footerBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            body.addView(rowsBox, lp(MATCH, WRAP))
            body.addView(footerBox, lp(MATCH, WRAP))

            var headerUi: FolderUi? = null

            lateinit var refreshFooter: () -> Unit

            fun closeMonthInPlace() {
                closeOpenSwipe?.invoke()
                isOpen = false
                fold[fk] = false
                shown.remove(key)
                rowsBox.removeAllViews()
                footerBox.removeAllViews()
                body.visibility = View.GONE
                headerUi?.chevIv?.animate()?.rotation(0f)?.setDuration(220L)?.setInterpolator(easeIO)?.start()
            }

            fun populateRows() {
                rowsBox.removeAllViews()
                val lim = shown[key] ?: PAGE
                var curMg = ensureHistory()[key] ?: return
                if (!allTxLoaded && curMg.list.size < Math.min(curMg.totalCount, lim)) {
                    ensureAllTxLoaded()
                    curMg = ensureHistory()[key] ?: return
                }
                val count = Math.min(curMg.list.size, lim)
                for (i in 0 until count) {
                    rowsBox.addView(txRow(curMg.list[i], df), lp(MATCH, WRAP).apply { setMargins(indent - dp(1), dp(4), -dp(1), 0) })
                }
                refreshFooter()
            }

            refreshFooter = {
                footerBox.removeAllViews()
                val curMg = ensureHistory()[key]
                val totalCnt = curMg?.totalCount ?: 0
                val lim = shown[key] ?: PAGE
                if (totalCnt > lim) {
                    val more = tv(if (lang == "tr") "Daha fazla göster (${totalCnt - lim} kaldı)" else "Show more (${totalCnt - lim} left)", 13f, SUB, true).apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        background = RippleDrawable(ColorStateList.valueOf(0x26FFFFFF), txBox(KEY), null)
                        setOnClickListener {
                            shown[key] = Int.MAX_VALUE   // show everything in this month in-place
                            var mNow = ensureHistory()[key] ?: return@setOnClickListener
                            if (!allTxLoaded && mNow.list.size < mNow.totalCount) {
                                ensureAllTxLoaded()
                                mNow = ensureHistory()[key] ?: return@setOnClickListener
                            }
                            val start = rowsBox.childCount
                            for (i in start until mNow.list.size) {
                                rowsBox.addView(txRow(mNow.list[i], df), lp(MATCH, WRAP).apply { setMargins(indent - dp(1), dp(4), -dp(1), 0) })
                            }
                            refreshFooter()
                        }
                    }
                    pressFx(more, 0.97f)
                    footerBox.addView(more, lp(MATCH, WRAP).apply { setMargins(indent - dp(1), dp(4), -dp(1), 0) })
                } else if (totalCnt > PAGE) {
                    val less = tv("Show less", 13f, SUB, true).apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        background = RippleDrawable(ColorStateList.valueOf(0x26FFFFFF), txBox(KEY), null)
                        setOnClickListener { closeMonthInPlace() }
                    }
                    pressFx(less, 0.97f)
                    footerBox.addView(less, lp(MATCH, WRAP).apply { setMargins(indent - dp(1), dp(4), -dp(1), 0) })
                }
            }

            val ui = folderRow(fk, title, cnt(mg0.totalCount, "transaction"), mg0.tot, isOpen) {
                if (isOpen) {
                    closeMonthInPlace()
                } else {
                    isOpen = true
                    fold[fk] = true
                    populateRows()
                    body.visibility = View.VISIBLE
                    headerUi?.chevIv?.animate()?.rotation(180f)?.setDuration(220L)?.setInterpolator(easeIO)?.start()
                }
            }
            headerUi = ui
            // Hold any month (in normal or edit mode) to delete everything in it
            val openMonthDel = {
                buzz()
                ensureAllTxLoaded()
                val mNow = ensureHistory()[key]
                if (mNow != null) requestDeleteMonth(key, title, mNow.list)
            }
            ui.view.isHapticFeedbackEnabled = false
            ui.view.setOnLongClickListener {
                openMonthDel()
                true
            }
            val rowItem: View = if (edit) {
                val h = FrameLayout(this).apply { clipChildren = false }
                h.addView(ui.view, FrameLayout.LayoutParams(MATCH, WRAP))
                h.addView(
                    delBadge { openMonthDel() },
                    FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END).apply {
                        topMargin = -dp(11)
                        rightMargin = dp(7)
                    }
                )
                jiggle(h, 0.6f)
                h
            } else {
                ui.view
            }
            // Month card is slightly wider than its child transactions (-6dp vs -1dp into the 18dp page padding)
            host.addView(rowItem, lp(MATCH, WRAP).apply { setMargins(indent - dp(6), dp(if (edit) 9 else 6), -dp(6), 0) })
            host.addView(body, lp(MATCH, WRAP))
            if (isOpen) populateRows()
            homeMonthUi[key] = MonthUi(key, indent, ui, body, rowsBox, footerBox, refreshFooter)
        }

        // this year's months stay on top level, months of earlier years go under a year folder
        val past = LinkedHashMap<Int, ArrayList<Int>>()
        for (k in months.keys) {
            val y = k / 12
            if (y >= curYear) month(root, k, 0) else past.getOrPut(y) { ArrayList() }.add(k)
        }
        for ((y, keys) in past) {
            val yTot = Tot()
            for (k in keys) months[k]?.let {
                yTot.exp += it.tot.exp
                yTot.inc += it.tot.inc
            }
            yTot.exp = r2(yTot.exp)
            yTot.inc = r2(yTot.inc)
            val fk = "y$y"
            var yOpen = fold[fk] ?: false
            val yearBody = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                visibility = if (yOpen) View.VISIBLE else View.GONE
            }
            var yUi: FolderUi? = null
            val ui = folderRow(fk, y.toString(), cnt(keys.size, "month"), yTot, yOpen) {
                if (yOpen) {
                    closeOpenSwipe?.invoke()
                    yOpen = false
                    fold[fk] = false
                    for (k in keys) homeMonthUi.remove(k)
                    yearBody.removeAllViews()
                    yearBody.visibility = View.GONE
                    yUi?.chevIv?.animate()?.rotation(0f)?.setDuration(220L)?.setInterpolator(easeIO)?.start()
                } else {
                    yOpen = true
                    fold[fk] = true
                    yearBody.removeAllViews()
                    for (k in keys) month(yearBody, k, dp(10))
                    yearBody.visibility = View.VISIBLE
                    yUi?.chevIv?.animate()?.rotation(180f)?.setDuration(220L)?.setInterpolator(easeIO)?.start()
                }
            }
            yUi = ui
            root.addView(ui.view, lp(MATCH, WRAP).apply { setMargins(-dp(6), dp(6), -dp(6), 0) })
            root.addView(yearBody, lp(MATCH, WRAP))
            if (yOpen) for (k in keys) month(yearBody, k, dp(10))
        }
        newTxId = null
        foldAnim = null
    }

    // ---------- Accounts tab ----------

    // one account row, used by the Accounts tab and by the account picker:
    // plain card, solid color, or photo with a dark scrim; the active account gets a green outline
    private fun accRow(
        a: Acc, bal: Double, sel: Boolean, plain: Int,
        minH: Int, vp: Int, balSize: Float, showEdit: Boolean
    ): LinearLayout {
        val lk = lookOf(a.color, a.img)
        val bmp = lk.bmp
        val accent = if (lk.light) 0xFF0B7A55.toInt() else ACCENT
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = minH
            setPadding(dp(16), dp(vp), dp(16), dp(vp))
            val plainFill = if (plain == CARD) wCard() else plain
            val baseBg = when {
                bmp != null -> imgBg(bmp, if (sel) ACCENT else 0)
                a.color != 0 -> fancy(a.color, if (sel) ACCENT else 0)
                else -> tap(plainFill, if (sel) ACCENT else BORDER)
            }
            val fAlpha = when {
                lk.light -> 0.36f
                bmp != null -> 0.50f
                a.color != 0 -> 0.58f
                else -> 0.78f
            }
            background = withWinterOverlay(baseBg, frostAlpha = fAlpha, drawRim = !sel)
            if (bmp != null) {
                clipToOutline = true
                outlineProvider = roundOutline
            }
        }
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        l.addView(tv(a.name, 16f, lk.tc, true, user = true))
        if (sel) l.addView(tv("Active", 12f, accent))
        else if (a.tplOnly && !a.sav && !a.pas) l.addView(tv("Hidden", 12f, lk.sub))
        r.addView(l, lp(0, WRAP, 1f))
        val bc = if (bal < 0) (if (lk.light) 0xFFC62828.toInt() else DANGER) else lk.tc
        r.addView(tv(fmtA(a, bal), balSize, bc, true))
        if (showEdit) r.addView(tv("Edit", 13f, accent, true).apply { setPadding(dp(12), 0, 0, 0) })
        return r
    }

    private fun buildAccounts(): View {
        val bals = balMap()
        val root = page()
        header(
            root, totalOf(bals),
            "Tap an account to rename it, set its balance, change its look or delete it · hold and drag to reorder"
        )

        // one list of account rows; dragging only moves a row inside its own group (0 = active, 1 = passive, 2 = savings)
        fun addRows(list: List<Acc>, group: Int) {
            val rows = ArrayList<View>()
            list.forEachIndexed { idx, a ->
                val r = accRow(a, bals[a.id] ?: 0.0, a.id == active, CARD, dp(68), 12, 18f, edit)
                r.setOnClickListener {
                    if (!a.plain) {
                        snack("Can't be the active account")   // hidden, passive and savings accounts can't be the active account
                    } else {
                        active = a.id
                        saveCfg(true)
                        render()
                    }
                }
                val item: View = if (edit) {
                    r.isClickable = false
                    val h = FrameLayout(this)
                    h.addView(r, FrameLayout.LayoutParams(MATCH, WRAP))
                    // the last normal account can't be deleted, so it gets no cross
                    if (canDelete(a)) {
                        h.addView(
                            delBadge { requestDeleteAccount(a) },
                            FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END)
                        )
                    }
                    h.setOnClickListener { openAccEditor(a) }
                    rows.add(h)
                    dragSort(h, idx, rows, 0.6f) { f, to -> moveAcc(group, f, to) }
                    jiggle(h, 0.6f)
                    h
                } else if (isWinter() && a.id == active) {
                    val h = FrameLayout(this).apply { clipChildren = false }
                    h.addView(r, FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
                    h.addView(SnowCapView(a.id * 13 + 3, insetDp = 9, maxHDp = 4.8f), FrameLayout.LayoutParams(MATCH, dp(8), Gravity.TOP))
                    rows.add(h)
                    pressFx(r, 0.98f, h)
                    r.isHapticFeedbackEnabled = false
                    r.setOnLongClickListener {
                        buzz()
                        openAccEditor(a)
                        true
                    }
                    h
                } else {
                    rows.add(r)
                    pressFx(r, 0.98f)
                    r.isHapticFeedbackEnabled = false
                    r.setOnLongClickListener {
                        buzz()
                        openAccEditor(a)
                        true
                    }
                    r
                }
                root.addView(item, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(4)) })
            }
        }

        fun addBtn(label: String, slim: Boolean, onClick: () -> Unit) {
            val b = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                if (!slim) minimumHeight = dp(52)
                setPadding(dp(16), dp(if (slim) 11 else 12), dp(16), dp(if (slim) 11 else 12))
                background = tap(wDashedFill(), wGhost())
                setOnClickListener { onClick() }
            }
            pressFx(b, 0.98f)
            b.addView(tv(label, if (slim) 14f else 14.5f, SUB, true).apply { gravity = Gravity.CENTER })
            root.addView(b, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(4)) })
        }

        val actList = accs.filter { !it.sav && !it.pas }
        root.addView(section("Active Accounts"))
        addRows(actList, 0)
        addBtn("+ New Account", actList.isNotEmpty()) { openNewAccount(0) }

        val pasList = accs.filter { !it.sav && it.pas }
        root.addView(section("Passive Accounts"))
        addRows(pasList, 1)
        addBtn("+ New Passive Account", pasList.isNotEmpty()) { openNewAccount(1) }

        val savList = accs.filter { it.sav }
        root.addView(section("Savings Accounts"))
        addRows(savList, 2)
        addBtn("+ New Savings Account", savList.isNotEmpty()) { openNewAccount(2) }
        return root
    }

    private fun accGroup(a: Acc): Int = if (a.sav) 2 else if (a.pas) 1 else 0

    // moves an account inside its own group (active, passive, or savings)
    private fun moveAcc(group: Int, from: Int, to: Int) {
        val sub = accs.filter { accGroup(it) == group }.toMutableList()
        if (from !in sub.indices || to !in sub.indices) return
        sub.add(to, sub.removeAt(from))
        var n = 0
        for (i in accs.indices) if (accGroup(accs[i]) == group) accs[i] = sub[n++]
        invalidateAccs()
        saveCfg()
    }

    // ---------- Settings pages (full screen) ----------

    // the chevron icon; rotation turns it into a back arrow (90) or a forward arrow (-90)
    private fun chev(color: Int, rot: Float) = ImageView(this).apply {
        setImageResource(R.drawable.ic_chevron_down)
        setColorFilter(color)
        rotation = rot
    }

    // back arrow + title at the top of a full-screen page
    private fun pageTop(root: LinearLayout, title: String, back: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val b = FrameLayout(this).apply { setOnClickListener { back() } }
        b.addView(chev(TEXT, 90f), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        pressFx(b, 0.88f)
        row.addView(b, lp(dp(44), dp(44)).apply { setMargins(-dp(8), 0, dp(4), 0) })
        row.addView(tv(title, 22f, TEXT, true))
        root.addView(row, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(10)) })
    }

    // tappable menu row with a forward arrow
    private fun menuRow(title: String, sub: String?, tint: Int = TEXT, line: Int = BORDER, onClick: () -> Unit): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(16), dp(12), dp(14), dp(12))
            background = withWinterOverlay(tap(wCard(), line), frostAlpha = 0.42f, drawRim = (line == BORDER))
            setOnClickListener { onClick() }
        }
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        l.addView(tv(title, 15f, tint, true))
        if (sub != null) l.addView(tv(sub, 12f, SUB).apply { setPadding(0, dp(2), 0, 0) })
        r.addView(l, lp(0, WRAP, 1f))
        r.addView(chev(if (tint == TEXT) SUB else tint, -90f), lp(dp(20), dp(20)))
        pressFx(r, 0.98f)
        return r
    }
    // ---------- reset ----------

    // two questions in a row; only the second "yes" really erases anything
    private fun askReset() {
        val m1 = if (lang == "tr")
            "Tüm hesapların, şablonların, kategorilerin, işlemlerin ve fotoğrafların silinecek, uygulama ayarları da sıfırlanacak. Verilerine tekrar ihtiyacın olabilirse önce yedek al (İçe ve Dışa Aktar)."
        else
            "All your accounts, templates, categories, transactions and photos will be deleted, and the app settings will be reset. If you might need your data again, make a backup first (Import & Export)."
        openConfirm("Reset my data?", m1, "Continue") {
            val m2 = if (lang == "tr")
                "Telefondaki her şey hemen silinecek. Bu işlem geri alınamaz."
            else
                "Everything on this phone will be erased right now. This can't be undone."
            openConfirm("Are you absolutely sure?", m2, "Reset everything", delaySec = 3) { resetAll() }
        }
    }

    // erases every account, template, category, transaction and photo and puts the app settings back to the defaults
    private fun resetAll() {
        try {
            if (file.exists() && !file.delete()) throw java.io.IOException("can't delete")
            File(filesDir, "transactions.jsonl.tmp").delete()
            File(filesDir, "telefon.jsonl").delete()
            bootFile.delete()
            File(filesDir, "tx_boot.json.tmp").delete()
        } catch (e: Exception) {
            snack("Couldn't reset data")
            return
        }
        imgDir().listFiles()?.forEach { it.delete() }
        bmpCache.clear()
        txs.clear()
        bootDeltas.clear()
        bootMaxAccId = -1
        allTxLoaded = true
        invalidateTx()
        autoClose = false
        vibrate = true
        lang = "tr"
        winterMode = 0
        snowHeavy = false
        cfgCorrupt = false
        getSharedPreferences("cfg", MODE_PRIVATE).edit().remove("cfg_corrupt").apply()
        defaults()
        saveCfg(true)
        updateWinterChrome()
        fold.clear()
        shown.clear()
        lastTapIdx = -1
        newTxId = null
        edit = false
        tab = 0
        screen = 0
        enter = 3
        shownKey = -1      // rebuild the bottom bar too (language went back to Turkish)
        render()
        snack("All data was reset")
    }
    private fun buildSettings(): View {
        val root = page()
        // same two-line header as the main screen, so the arrow stays exactly where it was tapped
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val th = activeTheme()
        if (th != 0) {
            val lr = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            lr.addView(tv("Wallet Fast", 15f, SUB))
            val ico = when (th) {
                1 -> snowflakeIcon(0xCCBEE0FF.toInt())
                2 -> sparkleIcon(0xDCFDE68A.toInt())
                3 -> pumpkinIcon(0xE8FB923C.toInt())
                4 -> heartIcon(0xECFB7185.toInt())
                5 -> sakuraIcon(0xECFFB7C5.toInt())
                else -> meteorIcon(0xEC5EEAD4.toInt())
            }
            lr.addView(ico, lp(dp(13), dp(13)).apply { setMargins(dp(6), dp(1), 0, 0) })
            col.addView(lr)
        } else {
            col.addView(tv("Wallet Fast", 15f, SUB))
        }
        val setTv = tv("Settings", 46f, TEXT, true).apply { letterSpacing = -0.03f }
        fitText(setTv, 46f, 26f, screenW() - dp(36) - dp(44) - dp(8))
        col.addView(setTv)
        topRow(root, col, true)

        // edit mode (reorder / rename / delete) is entered from here
        root.addView(
            menuRow("Edit templates & accounts", "Reorder, rename, change look or delete") {
                edit = true
                screen = 0
                enter = 2
                render()
            },
            lp(MATCH, WRAP).apply { setMargins(0, dp(14), 0, 0) }
        )

        root.addView(
            menuRow("Reorder categories", "Change the order of your categories") { screen = 3; enter = 3; render() },
            lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) }
        )

        fun setting(label: String, on: Boolean, top: Int, change: (Boolean) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = withWinterOverlay(box(wCard(), BORDER), frostAlpha = 0.34f, drawRim = true)
            }
            row.addView(tv(label, 14f, TEXT), lp(0, WRAP, 1f))
            row.addView(toggle(on, change), lp(dp(50), dp(28)))
            root.addView(row, lp(MATCH, WRAP).apply { setMargins(0, dp(top), 0, 0) })
        }
        setting("Save & close app on template tap", autoClose, 16) { autoClose = it; saveCfg() }
        setting("Vibration", vibrate, 8) { vibrate = it; saveCfg(); if (it) buzz() }
        // language: Türkçe / English
        val langRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(10))
            background = withWinterOverlay(box(wCard(), BORDER), frostAlpha = 0.34f, drawRim = true)
        }
        langRow.addView(tv("Language", 14f, TEXT), lp(0, WRAP, 1f))
        val langSeg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = box(BG)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        fun langOpt(code: String, label: String) {
            val on = lang == code
            val o = tv(label, 13f, if (on) BG else SUB, true, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = if (on) box(ACCENT) else null
                setOnClickListener {
                    if (lang != code) {
                        lang = code
                        saveCfg()
                        shownKey = -1      // rebuild the bottom bar too
                        render()
                    }
                }
            }
            pressFx(o, 0.96f)
            langSeg.addView(o)
        }
        langOpt("tr", "Türkçe")
        langOpt("en", "English")
        langRow.addView(langSeg)
        root.addView(langRow, lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) })

        // Themes sub-page (Winter, New Year, Halloween & future themes)
        val themeSub = when (activeTheme()) {
            1 -> {
                val base = s("Winter theme")
                if (snowHeavy) "$base · ${s("Heavy snowfall")}" else base
            }
            2 -> {
                val base = s("New Year theme")
                if (nyBurst) "$base · ${s("Fireworks show")}" else base
            }
            3 -> {
                val base = s("Halloween theme")
                if (hwSpooky) "$base · ${s("Haunted night")}" else base
            }
            4 -> {
                val base = s("Valentine's Day theme")
                if (valPetals) "$base · ${s("Petal shower")}" else base
            }
            5 -> {
                val base = s("Sakura theme")
                if (sakStorm) "$base · ${s("Sakura storm")}" else base
            }
            6 -> {
                val base = s("Perseid Meteor Shower")
                if (perStorm) "$base · ${s("Meteor storm")}" else base
            }
            else -> s("Default")
        }
        root.addView(
            menuRow("Themes", themeSub) { screen = 5; enter = 3; render() },
            lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) }
        )

        root.addView(
            menuRow("Import & Export", "Back up or restore your data") { screen = 2; enter = 3; render() },
            lp(MATCH, WRAP).apply { setMargins(0, dp(28), 0, 0) }
        )

        // Danger zone is always the last item
        root.addView(section("Danger zone").apply { setTextColor(DANGER) })
        root.addView(
            menuRow("Reset my data", "Delete everything and restore the app settings", DANGER, DANGER) { askReset() },
            lp(MATCH, WRAP)
        )
        return root
    }

    // Draggable + tappable 3-stop sliding switch: slot 0 = Left (On), slot 1 = Center (Auto), slot 2 = Right (Off)
    @SuppressLint("ClickableViewAccessibility")
    private fun triSwitchCtl(
        labels: Array<String>,
        initialSlot: Int,
        slotColors: IntArray,
        onChange: (Int) -> Unit
    ): View {
        val pad = dp(3)
        val totalW = dp(156)
        val totalH = dp(34)
        val slotW = (totalW - pad * 2) / 3f
        val thumbW = Math.round(slotW)
        val thumbH = totalH - pad * 2
        val maxX = (totalW - pad * 2 - thumbW).toFloat()

        var curSlot = initialSlot.coerceIn(0, 2)
        val host = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(BG)
                cornerRadius = (totalH * 0.5f)
            }
        }
        val thumbBg = GradientDrawable().apply {
            setColor(slotColors[curSlot])
            cornerRadius = (thumbH * 0.5f)
        }
        val thumb = View(this).apply {
            background = thumbBg
            translationX = curSlot * (maxX * 0.5f)
        }
        host.addView(thumb, FrameLayout.LayoutParams(thumbW, thumbH, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = pad
        })

        val labelRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tvs = ArrayList<TextView>(3)
        for (i in 0..2) {
            val t = tv(labels[i], 11.5f, if (i == curSlot) BG else SUB, true).apply {
                gravity = Gravity.CENTER
            }
            tvs.add(t)
            labelRow.addView(t, lp(0, MATCH, 1f))
        }
        host.addView(labelRow, FrameLayout.LayoutParams(MATCH, MATCH).apply { setMargins(pad, 0, pad, 0) })

        fun paintLabels(slot: Int) {
            for (i in 0..2) {
                val on = i == slot
                val darkText = on && slot != 2
                tvs[i].setTextColor(if (darkText) BG else if (on) TEXT else SUB)
            }
            thumbBg.setColor(slotColors[slot])
        }
        paintLabels(curSlot)

        var committing = false
        fun commitSlot(target: Int, wasDrag: Boolean) {
            if (committing) return
            val s0 = target.coerceIn(0, 2)
            val destX = s0 * (maxX * 0.5f)
            val changed = s0 != curSlot
            curSlot = s0
            paintLabels(s0)
            val dur = if (wasDrag) 80L else 120L
            if (changed) {
                committing = true
                thumb.animate().translationX(destX).setDuration(dur).setInterpolator(ease).withEndAction {
                    committing = false
                    onChange(s0)
                }.start()
            } else {
                thumb.animate().translationX(destX).setDuration(dur).setInterpolator(ease).start()
            }
        }

        var downX = 0f
        var startTx = 0f
        var moved = false
        val slop = ViewConfiguration.get(this).scaledTouchSlop * 0.5f
        host.setOnTouchListener { v, ev ->
            if (committing) return@setOnTouchListener true
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    thumb.animate().cancel()
                    downX = ev.x
                    startTx = thumb.translationX
                    moved = false
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX
                    if (Math.abs(dx) > slop) moved = true
                    if (moved) {
                        val nx = (startTx + dx).coerceIn(0f, maxX)
                        thumb.translationX = nx
                        val preview = Math.round(nx / (maxX * 0.5f)).coerceIn(0, 2)
                        paintLabels(preview)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    val target = if (moved) {
                        Math.round(thumb.translationX / (maxX * 0.5f)).coerceIn(0, 2)
                    } else {
                        ((ev.x - pad) / slotW).toInt().coerceIn(0, 2)
                    }
                    commitSlot(target, moved)
                    true
                }
                else -> false
            }
        }
        return host
    }

    private fun buildThemes(): View {
        val root = page()
        pageTop(root, "Themes") { screen = 1; enter = 3; render() }

        // Winter theme grouped card: 3-stop sliding switch (Left = On, Center = Auto, Right = Off) + Heavy snowfall toggle
        val winCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = withWinterOverlay(box(wCard(), BORDER), frostAlpha = 0.42f, drawRim = true)
        }

        val winRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
        }
        val winCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val winTitle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        winTitle.addView(snowflakeIcon(if (isWinter()) 0xFF9ED4FF.toInt() else SUB), lp(dp(14), dp(14)).apply { setMargins(0, 0, dp(6), 0) })
        winTitle.addView(tv("Winter theme", 15f, TEXT, true))
        winCol.addView(winTitle)
        winCol.addView(tv("Auto Dec 15 – Jan 15", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        winRow.addView(winCol, lp(0, WRAP, 1f))

        // Map winterMode <-> slider slot: Left (0) = On (1), Center (1) = Auto (0), Right (2) = Off (2)
        val initSlot = when (winterMode) {
            1 -> 0
            0 -> 1
            else -> 2
        }
        val slider = triSwitchCtl(
            labels = arrayOf("On", "Auto", "Off"),
            initialSlot = initSlot,
            slotColors = intArrayOf(0xFF38BDF8.toInt(), ACCENT, 0xFF343844.toInt())
        ) { slot ->
            val newMode = when (slot) {
                0 -> 1
                1 -> 0
                else -> 2
            }
            if (winterMode != newMode) {
                winterMode = newMode
                if (newMode == 1) {
                    if (nyMode == 1) nyMode = 0
                    if (hwMode == 1) hwMode = 0
                    if (valMode == 1) valMode = 0
                    if (sakMode == 1) sakMode = 0
                    if (perMode == 1) perMode = 0
                }
                saveCfg()
                updateWinterChrome()
                shownKey = -1
                render()
            }
        }
        winRow.addView(slider, lp(dp(156), dp(34)))
        winCard.addView(winRow, lp(MATCH, WRAP))

        // Subtle divider inside the Winter card
        winCard.addView(
            View(this).apply { setBackgroundColor(0x18FFFFFF) },
            lp(MATCH, dp(1)).apply { setMargins(dp(16), 0, dp(16), 0) }
        )

        // Heavy snowfall ("Sağanak kar") toggle row
        val heavyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            alpha = if (isWinter()) 1f else 0.55f
        }
        val heavyCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heavyCol.addView(tv("Heavy snowfall", 14.5f, TEXT))
        heavyCol.addView(tv("Denser snow & stronger winter wind", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        heavyRow.addView(heavyCol, lp(0, WRAP, 1f))
        heavyRow.addView(
            toggle(snowHeavy) { on ->
                snowHeavy = on
                saveCfg()
                snowBack?.invalidate()
                snowFront?.invalidate()
            },
            lp(dp(50), dp(28))
        )
        winCard.addView(heavyRow, lp(MATCH, WRAP))

        root.addView(winCard, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, 0) })

        // New Year's Eve theme grouped card: 3-stop sliding switch + Fireworks show toggle
        val nyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = withWinterOverlay(box(wCard(), BORDER), frostAlpha = 0.42f, drawRim = true)
        }

        val nyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
        }
        val nyCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nyTitle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nyTitle.addView(sparkleIcon(if (isNewYear()) 0xFFFDE68A.toInt() else SUB), lp(dp(15), dp(15)).apply { setMargins(0, 0, dp(6), 0) })
        nyTitle.addView(tv("New Year theme", 15f, TEXT, true))
        nyCol.addView(nyTitle)
        nyCol.addView(tv("Auto Dec 31 – Jan 1", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        nyRow.addView(nyCol, lp(0, WRAP, 1f))

        val nyInitSlot = when (nyMode) {
            1 -> 0
            0 -> 1
            else -> 2
        }
        val nySlider = triSwitchCtl(
            labels = arrayOf("On", "Auto", "Off"),
            initialSlot = nyInitSlot,
            slotColors = intArrayOf(0xFFF5C451.toInt(), ACCENT, 0xFF343844.toInt())
        ) { slot ->
            val newMode = when (slot) {
                0 -> 1
                1 -> 0
                else -> 2
            }
            if (nyMode != newMode) {
                nyMode = newMode
                if (newMode == 1) {
                    if (winterMode == 1) winterMode = 0
                    if (hwMode == 1) hwMode = 0
                    if (valMode == 1) valMode = 0
                    if (sakMode == 1) sakMode = 0
                    if (perMode == 1) perMode = 0
                }
                saveCfg()
                updateWinterChrome()
                shownKey = -1
                render()
            }
        }
        nyRow.addView(nySlider, lp(dp(156), dp(34)))
        nyCard.addView(nyRow, lp(MATCH, WRAP))

        nyCard.addView(
            View(this).apply { setBackgroundColor(0x18FFFFFF) },
            lp(MATCH, dp(1)).apply { setMargins(dp(16), 0, dp(16), 0) }
        )

        val burstRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            alpha = if (isNewYear()) 1f else 0.55f
        }
        val burstCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        burstCol.addView(tv("Fireworks show", 14.5f, TEXT))
        burstCol.addView(tv("More frequent fireworks & confetti", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        burstRow.addView(burstCol, lp(0, WRAP, 1f))
        burstRow.addView(
            toggle(nyBurst) { on ->
                nyBurst = on
                saveCfg()
                nyBack?.invalidate()
                nyFront?.invalidate()
            },
            lp(dp(50), dp(28))
        )
        nyCard.addView(burstRow, lp(MATCH, WRAP))

        root.addView(nyCard, lp(MATCH, WRAP).apply { setMargins(0, dp(12), 0, 0) })

        // Halloween theme grouped card: 3-stop sliding switch + Haunted night toggle
        val hwCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = withWinterOverlay(box(wCard(), BORDER), frostAlpha = 0.42f, drawRim = true)
        }

        val hwRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
        }
        val hwCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hwTitle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hwTitle.addView(pumpkinIcon(if (isHalloween()) 0xFFFB923C.toInt() else SUB), lp(dp(15), dp(15)).apply { setMargins(0, 0, dp(6), 0) })
        hwTitle.addView(tv("Halloween theme", 15f, TEXT, true))
        hwCol.addView(hwTitle)
        hwCol.addView(tv("Auto Oct 25 – Nov 1", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        hwRow.addView(hwCol, lp(0, WRAP, 1f))

        val hwInitSlot = when (hwMode) {
            1 -> 0
            0 -> 1
            else -> 2
        }
        val hwSlider = triSwitchCtl(
            labels = arrayOf("On", "Auto", "Off"),
            initialSlot = hwInitSlot,
            slotColors = intArrayOf(0xFFF97316.toInt(), ACCENT, 0xFF343844.toInt())
        ) { slot ->
            val newMode = when (slot) {
                0 -> 1
                1 -> 0
                else -> 2
            }
            if (hwMode != newMode) {
                hwMode = newMode
                if (newMode == 1) {
                    if (winterMode == 1) winterMode = 0
                    if (nyMode == 1) nyMode = 0
                    if (valMode == 1) valMode = 0
                    if (sakMode == 1) sakMode = 0
                    if (perMode == 1) perMode = 0
                }
                saveCfg()
                updateWinterChrome()
                shownKey = -1
                render()
            }
        }
        hwRow.addView(hwSlider, lp(dp(156), dp(34)))
        hwCard.addView(hwRow, lp(MATCH, WRAP))

        hwCard.addView(
            View(this).apply { setBackgroundColor(0x18FFFFFF) },
            lp(MATCH, dp(1)).apply { setMargins(dp(16), 0, dp(16), 0) }
        )

        val spookyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            alpha = if (isHalloween()) 1f else 0.55f
        }
        val spookyCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        spookyCol.addView(tv("Haunted night", 14.5f, TEXT))
        spookyCol.addView(tv("More bats, denser mist & embers", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        spookyRow.addView(spookyCol, lp(0, WRAP, 1f))
        spookyRow.addView(
            toggle(hwSpooky) { on ->
                hwSpooky = on
                saveCfg()
                hwBack?.invalidate()
                hwFront?.invalidate()
            },
            lp(dp(50), dp(28))
        )
        hwCard.addView(spookyRow, lp(MATCH, WRAP))

        root.addView(hwCard, lp(MATCH, WRAP).apply { setMargins(0, dp(12), 0, 0) })

        // Valentine's Day theme grouped card: 3-stop sliding switch + Petal shower toggle
        val valCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = withWinterOverlay(box(wCard(), BORDER), frostAlpha = 0.42f, drawRim = true)
        }

        val valRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
        }
        val valCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val valTitle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        valTitle.addView(heartIcon(if (isValentine()) 0xFFFB7185.toInt() else SUB), lp(dp(15), dp(15)).apply { setMargins(0, 0, dp(6), 0) })
        valTitle.addView(tv("Valentine's Day theme", 15f, TEXT, true))
        valCol.addView(valTitle)
        valCol.addView(tv("Auto Feb 13 – Feb 15", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        valRow.addView(valCol, lp(0, WRAP, 1f))

        val valInitSlot = when (valMode) {
            1 -> 0
            0 -> 1
            else -> 2
        }
        val valSlider = triSwitchCtl(
            labels = arrayOf("On", "Auto", "Off"),
            initialSlot = valInitSlot,
            slotColors = intArrayOf(0xFFFB7185.toInt(), ACCENT, 0xFF343844.toInt())
        ) { slot ->
            val newMode = when (slot) {
                0 -> 1
                1 -> 0
                else -> 2
            }
            if (valMode != newMode) {
                valMode = newMode
                if (newMode == 1) {
                    if (winterMode == 1) winterMode = 0
                    if (nyMode == 1) nyMode = 0
                    if (hwMode == 1) hwMode = 0
                    if (sakMode == 1) sakMode = 0
                    if (perMode == 1) perMode = 0
                }
                saveCfg()
                updateWinterChrome()
                shownKey = -1
                render()
            }
        }
        valRow.addView(valSlider, lp(dp(156), dp(34)))
        valCard.addView(valRow, lp(MATCH, WRAP))

        valCard.addView(
            View(this).apply { setBackgroundColor(0x18FFFFFF) },
            lp(MATCH, dp(1)).apply { setMargins(dp(16), 0, dp(16), 0) }
        )

        val petalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            alpha = if (isValentine()) 1f else 0.55f
        }
        val petalCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        petalCol.addView(tv("Petal shower", 14.5f, TEXT))
        petalCol.addView(tv("More falling petals & glowing hearts", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        petalRow.addView(petalCol, lp(0, WRAP, 1f))
        petalRow.addView(
            toggle(valPetals) { on ->
                valPetals = on
                saveCfg()
                valBack?.invalidate()
                valFront?.invalidate()
            },
            lp(dp(50), dp(28))
        )
        valCard.addView(petalRow, lp(MATCH, WRAP))

        root.addView(valCard, lp(MATCH, WRAP).apply { setMargins(0, dp(12), 0, 0) })

        // Sakura theme grouped card: 3-stop sliding switch + Sakura storm toggle
        val sakCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = withWinterOverlay(box(wCard(), BORDER), frostAlpha = 0.42f, drawRim = true)
        }

        val sakRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
        }
        val sakCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sakTitle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sakTitle.addView(sakuraIcon(if (isSakura()) 0xFFFFB7C5.toInt() else SUB), lp(dp(15), dp(15)).apply { setMargins(0, 0, dp(6), 0) })
        sakTitle.addView(tv("Sakura theme", 15f, TEXT, true))
        sakCol.addView(sakTitle)
        sakCol.addView(tv("Auto Mar 25 – Apr 10", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        sakRow.addView(sakCol, lp(0, WRAP, 1f))

        val sakInitSlot = when (sakMode) {
            1 -> 0
            0 -> 1
            else -> 2
        }
        val sakSlider = triSwitchCtl(
            labels = arrayOf("On", "Auto", "Off"),
            initialSlot = sakInitSlot,
            slotColors = intArrayOf(0xFFFFB7C5.toInt(), ACCENT, 0xFF343844.toInt())
        ) { slot ->
            val newMode = when (slot) {
                0 -> 1
                1 -> 0
                else -> 2
            }
            if (sakMode != newMode) {
                sakMode = newMode
                if (newMode == 1) {
                    if (winterMode == 1) winterMode = 0
                    if (nyMode == 1) nyMode = 0
                    if (hwMode == 1) hwMode = 0
                    if (valMode == 1) valMode = 0
                    if (perMode == 1) perMode = 0
                }
                saveCfg()
                updateWinterChrome()
                shownKey = -1
                render()
            }
        }
        sakRow.addView(sakSlider, lp(dp(156), dp(34)))
        sakCard.addView(sakRow, lp(MATCH, WRAP))

        sakCard.addView(
            View(this).apply { setBackgroundColor(0x18FFFFFF) },
            lp(MATCH, dp(1)).apply { setMargins(dp(16), 0, dp(16), 0) }
        )

        val stormRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            alpha = if (isSakura()) 1f else 0.55f
        }
        val stormCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stormCol.addView(tv("Sakura storm", 14.5f, TEXT))
        stormCol.addView(tv("Denser petals & stronger spring breeze", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        stormRow.addView(stormCol, lp(0, WRAP, 1f))
        stormRow.addView(
            toggle(sakStorm) { on ->
                sakStorm = on
                saveCfg()
                sakBack?.invalidate()
                sakFront?.invalidate()
            },
            lp(dp(50), dp(28))
        )
        sakCard.addView(stormRow, lp(MATCH, WRAP))

        root.addView(sakCard, lp(MATCH, WRAP).apply { setMargins(0, dp(12), 0, 0) })

        // Perseid Meteor Shower grouped card: 3-stop sliding switch + Meteor storm toggle
        val perCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = withWinterOverlay(box(wCard(), BORDER), frostAlpha = 0.42f, drawRim = true)
        }

        val perRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
        }
        val perCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val perTitle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        perTitle.addView(meteorIcon(if (isPerseid()) 0xFF5EEAD4.toInt() else SUB), lp(dp(15), dp(15)).apply { setMargins(0, 0, dp(6), 0) })
        perTitle.addView(tv("Perseid Meteor Shower", 15f, TEXT, true))
        perCol.addView(perTitle)
        perCol.addView(tv("Auto Aug 11 – Aug 13", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        perRow.addView(perCol, lp(0, WRAP, 1f))

        val perInitSlot = when (perMode) {
            1 -> 0
            0 -> 1
            else -> 2
        }
        val perSlider = triSwitchCtl(
            labels = arrayOf("On", "Auto", "Off"),
            initialSlot = perInitSlot,
            slotColors = intArrayOf(0xFF2DD4BF.toInt(), ACCENT, 0xFF343844.toInt())
        ) { slot ->
            val newMode = when (slot) {
                0 -> 1
                1 -> 0
                else -> 2
            }
            if (perMode != newMode) {
                perMode = newMode
                if (newMode == 1) {
                    if (winterMode == 1) winterMode = 0
                    if (nyMode == 1) nyMode = 0
                    if (hwMode == 1) hwMode = 0
                    if (valMode == 1) valMode = 0
                    if (sakMode == 1) sakMode = 0
                }
                saveCfg()
                updateWinterChrome()
                shownKey = -1
                render()
            }
        }
        perRow.addView(perSlider, lp(dp(156), dp(34)))
        perCard.addView(perRow, lp(MATCH, WRAP))

        perCard.addView(
            View(this).apply { setBackgroundColor(0x18FFFFFF) },
            lp(MATCH, dp(1)).apply { setMargins(dp(16), 0, dp(16), 0) }
        )

        val perStormRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            alpha = if (isPerseid()) 1f else 0.55f
        }
        val perStormCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        perStormCol.addView(tv("Meteor storm", 14.5f, TEXT))
        perStormCol.addView(tv("Peak-hour meteors & bright fireballs", 11.5f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        perStormRow.addView(perStormCol, lp(0, WRAP, 1f))
        perStormRow.addView(
            toggle(perStorm) { on ->
                perStorm = on
                saveCfg()
                perBack?.invalidate()
            },
            lp(dp(50), dp(28))
        )
        perCard.addView(perStormRow, lp(MATCH, WRAP))

        root.addView(perCard, lp(MATCH, WRAP).apply { setMargins(0, dp(12), 0, 0) })
        return root
    }

    // Settings > Reorder categories: hold a row and drag it
    private fun buildCatOrder(): View {
        val root = page()
        pageTop(root, "Reorder categories") { screen = 1; enter = 3; render() }
        root.addView(
            tv("Hold a category and drag it to move it", 13f, SUB).apply { setPadding(dp(2), 0, dp(2), dp(4)) },
            lp(MATCH, WRAP)
        )
        for (kind in intArrayOf(1, 0)) {
            root.addView(section(if (kind == 1) "Expense" else "Income"))
            val list = cats.filter { it.kind == kind }
            if (list.isEmpty()) {
                root.addView(tv("No categories", 14f, SUB))
                continue
            }
            val rows = ArrayList<View>()
            list.forEachIndexed { idx, c ->
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(52)
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    background = withWinterOverlay(box(wCard()), frostAlpha = 0.30f, drawRim = true)
                }
                r.addView(tv(cn(c), 15f, TEXT, true, true), lp(0, WRAP, 1f))
                val h = FrameLayout(this)
                h.addView(r, FrameLayout.LayoutParams(MATCH, WRAP))
                rows.add(h)
                dragSort(h, idx, rows, 0.6f) { f, to -> moveCat(kind, f, to) }
                jiggle(h, 0.6f)
                root.addView(h, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(4)) })
            }
        }
        return root
    }

    private fun buildBackup(): View {
        val root = page()
        pageTop(root, "Import & Export") { screen = 1; enter = 3; render() }
        root.addView(
            tv(
                "A backup keeps your accounts, templates, transactions and photos in one file. " +
                        "Importing replaces everything that is on this phone right now.",
                13f, SUB
            ).apply { setPadding(dp(2), 0, dp(2), dp(14)) },
            lp(MATCH, WRAP)
        )
        root.addView(menuRow("Export data", "Save a backup file") { startExport() }, lp(MATCH, WRAP))
        root.addView(
            menuRow("Import data", "Restore from a backup file") { startImport() },
            lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) }
        )
        return root
    }

    // ---------- Reports & Statistics ----------

    private val REPORT_PALETTE = intArrayOf(
        0xFFFF6B6B.toInt(), // coral red
        0xFF38BDF8.toInt(), // sky blue
        0xFF4ADE80.toInt(), // emerald
        0xFFFBBF24.toInt(), // amber
        0xFFA78BFA.toInt(), // violet
        0xFFF472B6.toInt(), // pink
        0xFF2DD4BF.toInt(), // teal
        0xFFFB923C.toInt(), // orange
        0xFF818CF8.toInt(), // indigo
        0xFFA3E635.toInt()  // lime
    )
    private val REPORT_MUTED = 0xFF5A6170.toInt()

    private class RepGroup(
        val key: String,
        val label: String,
        val total: Double,
        val pct: Float,
        val color: Int,
        val txs: ArrayList<Tx>,
        val badge: String? = null,
        val isMuted: Boolean = false
    )

    private class RepSlice(val label: String, val amount: Double, val pct: Float, val count: Int, val color: Int, val groupKey: String?)
    private class RepBar(val axisLabel: String, val fullLabel: String, val amount: Double, val count: Int)

    // Folds Turkish and Latin diacritics + case + whitespace into a canonical ASCII key:
    // "Otobüs", "OTOBÜS", "Otobus", "otobüs " -> "otobus"; "İSTANBUL", "Istanbul", "ıstanbul" -> "istanbul"
    private fun normKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val sb = StringBuilder(trimmed.length)
        var prevSpace = false
        for (i in trimmed.indices) {
            val ch = trimmed[i]
            if (ch.isWhitespace()) {
                if (!prevSpace) {
                    sb.append(' ')
                    prevSpace = true
                }
                continue
            }
            prevSpace = false
            when (ch) {
                'İ', 'I', 'ı', 'i' -> sb.append('i')
                'Ğ', 'ğ' -> sb.append('g')
                'Ş', 'ş' -> sb.append('s')
                'Ç', 'ç' -> sb.append('c')
                'Ö', 'ö' -> sb.append('o')
                'Ü', 'ü' -> sb.append('u')
                'ß' -> sb.append("ss")
                'Ø', 'ø' -> sb.append('o')
                'Ł', 'ł' -> sb.append('l')
                'Đ', 'đ' -> sb.append('d')
                'Æ', 'æ' -> sb.append("ae")
                'Œ', 'œ' -> sb.append("oe")
                else -> sb.append(ch)
            }
        }
        val nfd = Normalizer.normalize(sb.toString(), Normalizer.Form.NFD)
        val out = StringBuilder(nfd.length)
        for (i in nfd.indices) {
            val ch = nfd[i]
            if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
                out.append(ch.lowercaseChar())
            }
        }
        return out.toString()
    }

    private fun pickDisplayLabel(counts: Map<String, Int>, latest: Map<String, Long>): String {
        var best = ""
        var bestCnt = -1
        var bestRich = -1
        var bestTs = -1L
        for ((lbl, c) in counts) {
            var rich = 0
            for (i in lbl.indices) if (lbl[i].code > 127) rich++
            val ts = latest[lbl] ?: 0L
            if (c > bestCnt || (c == bestCnt && (rich > bestRich || (rich == bestRich && ts > bestTs)))) {
                best = lbl
                bestCnt = c
                bestRich = rich
                bestTs = ts
            }
        }
        return best
    }

    private fun fmtPct(p: Float): String {
        val v = Math.round(p * 10f) / 10f
        val s0 = if (v >= 10f || v == Math.floor(v.toDouble()).toFloat()) "${Math.round(v)}" else String.format(loc(), "%.1f", v)
        return if (lang == "tr") "%$s0" else "$s0%"
    }

    private fun shortMonthName(month0: Int): String {
        val tr = arrayOf("Oca", "Şub", "Mar", "Nis", "May", "Haz", "Tem", "Ağu", "Eyl", "Eki", "Kas", "Ara")
        val en = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        val idx = month0.coerceIn(0, 11)
        return if (lang == "tr") tr[idx] else en[idx]
    }

    private fun reportColorFor(tpl: Tpl?, idx: Int): Int {
        if (tpl != null && tpl.color != 0) {
            val c = tpl.color
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            if (lum in 65..220) return c
        }
        return REPORT_PALETTE[idx % REPORT_PALETTE.size]
    }

    private inner class ReportDonutView : View(this@MainActivity) {
        private var slices: List<RepSlice> = emptyList()
        private var defTitle = ""
        private var defAmt = ""
        private var defSub = ""
        var selectedIdx = -1
            private set
        var onSelect: ((Int) -> Unit)? = null

        private val trackP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x22FFFFFF
        }
        private val arcP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.BUTT
        }
        private val titleP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SUB
            typeface = fontReg
            textAlign = Paint.Align.CENTER
        }
        private val amtP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT
            typeface = fontBold
            textAlign = Paint.Align.CENTER
        }
        private val subP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SUB
            typeface = fontReg
            textAlign = Paint.Align.CENTER
        }
        private val oval = RectF()
        private val selOval = RectF()
        private var cx = 0f
        private var cy = 0f
        private var radius = 0f
        private var strokeW = 0f

        fun setData(list: List<RepSlice>, title: String, amt: String, sub: String) {
            slices = list
            defTitle = title
            defAmt = amt
            defSub = sub
            if (selectedIdx >= list.size) selectedIdx = -1
            invalidate()
        }

        fun selectIndex(idx: Int) {
            selectedIdx = if (idx in slices.indices) idx else -1
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            cx = w * 0.5f
            cy = h * 0.5f
            strokeW = dp(20).toFloat()
            val pad = strokeW * 0.72f + dp(6)
            radius = (Math.min(w, h) * 0.5f - pad).coerceAtLeast(dp(36).toFloat())
            oval.set(cx - radius, cy - radius, cx + radius, cy + radius)
            val r2 = radius + dp(2).toFloat()
            selOval.set(cx - r2, cy - r2, cx + r2, cy + r2)
            trackP.strokeWidth = strokeW
        }

        override fun onDraw(c: Canvas) {
            if (radius <= 0f) return
            c.drawArc(oval, 0f, 360f, false, trackP)
            if (slices.isNotEmpty()) {
                val gap = if (slices.size > 1) 2.2f else 0f
                var start = -90f
                for (i in slices.indices) {
                    val sl = slices[i]
                    val rawSweep = sl.pct * 3.6f
                    val sweep = (rawSweep - gap).coerceAtLeast(if (rawSweep > 0.4f) 1.0f else 0f)
                    val isSel = i == selectedIdx
                    arcP.color = sl.color
                    arcP.alpha = if (selectedIdx < 0 || isSel) 255 else 95
                    arcP.strokeWidth = if (isSel) strokeW + dp(5) else strokeW
                    c.drawArc(if (isSel) selOval else oval, start + gap * 0.5f, sweep, false, arcP)
                    start += rawSweep
                }
            }
            val sel = slices.getOrNull(selectedIdx)
            val maxTextW = radius * 1.48f
            val topTxt = sel?.label ?: defTitle
            val midTxt = if (sel != null) fmt(sel.amount) else defAmt
            val botTxt = if (sel != null) "${fmtPct(sel.pct)} · ${cnt(sel.count, "transaction")}" else defSub

            titleP.textSize = dp(12).toFloat()
            val topClip = clipPaintText(topTxt, titleP, maxTextW)
            titleP.color = if (sel != null) sel.color else SUB
            c.drawText(topClip, cx, cy - dp(16), titleP)

            var amtSz = dp(22).toFloat()
            val minAmtSz = dp(13).toFloat()
            amtP.textSize = amtSz
            while (amtSz > minAmtSz && amtP.measureText(midTxt) > maxTextW) {
                amtSz -= dp(1).toFloat()
                amtP.textSize = amtSz
            }
            c.drawText(midTxt, cx, cy + dp(7), amtP)

            subP.textSize = dp(11).toFloat()
            val botClip = clipPaintText(botTxt, subP, maxTextW)
            c.drawText(botClip, cx, cy + dp(25), subP)
        }

        private fun clipPaintText(text: String, p: Paint, maxW: Float): String {
            if (p.measureText(text) <= maxW) return text
            var end = text.length
            while (end > 1 && p.measureText(text, 0, end) + p.measureText("…") > maxW) end--
            return text.substring(0, end) + "…"
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_UP && slices.isNotEmpty()) {
                val dx = ev.x - cx
                val dy = ev.y - cy
                val dist = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (dist < radius - strokeW * 0.9f) {
                    if (selectedIdx >= 0) {
                        selectedIdx = -1
                        invalidate()
                        onSelect?.invoke(-1)
                    }
                    return true
                }
                if (dist <= radius + strokeW * 1.1f) {
                    var deg = Math.toDegrees(Math.atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f
                    if (deg < 0f) deg += 360f
                    var acc = 0f
                    for (i in slices.indices) {
                        val sw = slices[i].pct * 3.6f
                        if (deg >= acc && deg <= acc + sw) {
                            selectedIdx = if (selectedIdx == i) -1 else i
                            invalidate()
                            onSelect?.invoke(selectedIdx)
                            return true
                        }
                        acc += sw
                    }
                }
            }
            return ev.actionMasked == MotionEvent.ACTION_DOWN || super.onTouchEvent(ev)
        }
    }

    private inner class ReportTrendView : View(this@MainActivity) {
        private var bars: List<RepBar> = emptyList()
        private var barColor = DANGER
        private var avgVal = 0.0
        private var maxVal = 0.0
        var selectedIdx = -1
            private set
        var onSelect: ((Int) -> Unit)? = null

        private val barP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val avgP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x55FFFFFF
            strokeWidth = dp(1).toFloat()
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(dp(4).toFloat(), dp(4).toFloat()), 0f)
        }
        private val baseP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x26FFFFFF
            strokeWidth = dp(1).toFloat()
        }
        private val lblP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SUB
            typeface = fontReg
            textSize = dp(10).toFloat()
            textAlign = Paint.Align.CENTER
        }
        private val barRect = RectF()

        fun setData(list: List<RepBar>, color: Int, avg: Double) {
            bars = list
            barColor = color
            avgVal = avg
            maxVal = 0.0
            for (b in list) if (b.amount > maxVal) maxVal = b.amount
            selectedIdx = -1
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            val n = bars.size
            if (n == 0) return
            val padL = dp(6).toFloat()
            val padR = dp(6).toFloat()
            val padT = dp(12).toFloat()
            val padB = dp(22).toFloat()
            val chartW = (width - padL - padR).coerceAtLeast(1f)
            val chartH = (height - padT - padB).coerceAtLeast(1f)
            val baseY = padT + chartH

            c.drawLine(padL, baseY, padL + chartW, baseY, baseP)

            if (maxVal > 0.0 && avgVal > 0.0) {
                val avgY = (baseY - (avgVal / maxVal).toFloat() * chartH).coerceIn(padT, baseY)
                c.drawLine(padL, avgY, padL + chartW, avgY, avgP)
            }

            val step = chartW / n
            val bw = (step * 0.62f).coerceIn(dp(3).toFloat(), dp(22).toFloat())
            val rad = (bw * 0.35f).coerceAtMost(dp(5).toFloat())
            val labelEvery = when {
                n <= 12 -> 1
                n <= 20 -> 3
                else -> 5
            }

            for (i in 0 until n) {
                val b = bars[i]
                val cx = padL + step * (i + 0.5f)
                val h = if (maxVal > 0.0 && b.amount > 0.0)
                    ((b.amount / maxVal).toFloat() * chartH).coerceAtLeast(dp(3).toFloat())
                else 0f
                val isSel = i == selectedIdx
                val isPeak = maxVal > 0.0 && b.amount == maxVal
                if (h > 0f) {
                    barP.color = barColor
                    barP.alpha = when {
                        selectedIdx >= 0 -> if (isSel) 255 else 85
                        isPeak -> 255
                        else -> 195
                    }
                    barRect.set(cx - bw * 0.5f, baseY - h, cx + bw * 0.5f, baseY)
                    c.drawRoundRect(barRect, rad, rad, barP)
                } else {
                    barP.color = 0x22FFFFFF
                    barRect.set(cx - bw * 0.5f, baseY - dp(2), cx + bw * 0.5f, baseY)
                    c.drawRoundRect(barRect, rad, rad, barP)
                }
                if (b.axisLabel.isNotEmpty() && (i == 0 || i == n - 1 || i % labelEvery == 0)) {
                    lblP.color = if (isSel) TEXT else SUB
                    lblP.typeface = if (isSel) fontBold else fontReg
                    c.drawText(b.axisLabel, cx, baseY + dp(15), lblP)
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_UP && bars.isNotEmpty()) {
                val padL = dp(6).toFloat()
                val chartW = (width - padL * 2f).coerceAtLeast(1f)
                val idx = (((ev.x - padL) / chartW) * bars.size).toInt().coerceIn(0, bars.size - 1)
                selectedIdx = if (selectedIdx == idx) -1 else idx
                invalidate()
                onSelect?.invoke(selectedIdx)
                return true
            }
            return ev.actionMasked == MotionEvent.ACTION_DOWN || super.onTouchEvent(ev)
        }
    }

    private inner class ReportStripView : View(this@MainActivity) {
        private var slices: List<RepSlice> = emptyList()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        init {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, v.height * 0.5f)
                }
            }
        }

        fun setSlices(list: List<RepSlice>) {
            slices = list
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            if (width <= 0 || height <= 0) return
            p.color = 0x22FFFFFF
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            if (slices.isEmpty()) return
            val gap = if (slices.size > 1) dp(2).toFloat() else 0f
            var x = 0f
            for (i in slices.indices) {
                val sl = slices[i]
                val w = (sl.pct / 100f) * width
                if (w <= 0.5f) continue
                p.color = sl.color
                val right = if (i == slices.lastIndex) width.toFloat() else (x + w - gap).coerceAtLeast(x + 1f)
                c.drawRect(x, 0f, right, height.toFloat(), p)
                x += w
            }
        }
    }

    private fun openReportPeriodPicker(
        isYear: Boolean,
        keys: List<Int>,
        selected: Int,
        totals: Map<Int, Tot>,
        onPick: (Int) -> Unit
    ) {
        val f = frame ?: return
        if (sheet != null) return
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { closeSheet() }
        }
        val sh = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(20))
            background = sheetBg()
            isClickable = true
        }
        sh.addView(
            View(this).apply { background = box(BORDER) },
            lp(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(12)) }
        )
        sh.addView(
            tv(if (isYear) "Select year" else "Select month", 18f, TEXT, true).apply { setPadding(dp(2), 0, 0, dp(8)) }
        )
        val mf = monthDateFmt()
        val cal = Calendar.getInstance()
        for (k in keys.asReversed()) {
            val title = if (isYear) {
                k.toString()
            } else {
                cal.set(k / 12, k % 12, 1, 12, 0, 0)
                mf.format(cal.time)
            }
            val tot = totals[k] ?: Tot()
            val sel = k == selected
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = withWinterOverlay(
                    tap(if (sel) wFolder() else BG, if (sel) ACCENT else BORDER),
                    frostAlpha = if (sel) 0.40f else 0.20f,
                    drawRim = !sel
                )
                setOnClickListener {
                    closeSheet()
                    onPick(k)
                }
            }
            r.addView(tv(title, 15.5f, if (sel) ACCENT else TEXT, true, true), lp(0, WRAP, 1f))
            val sums = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            if (tot.exp > 0.0 || tot.inc == 0.0) {
                sums.addView(tv("-${fmt(tot.exp)}", 13f, if (tot.exp > 0.0) DANGER else SUB, true, true))
            }
            if (tot.inc > 0.0) {
                sums.addView(tv("+${fmt(tot.inc)}", 12.5f, ACCENT, true, true))
            }
            r.addView(sums, lp(WRAP, WRAP))
            pressFx(r, 0.98f)
            sh.addView(r, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(4)) })
        }
        val scroller = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(sh)
        }
        scrim.addView(scroller, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        f.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        sheet = scrim
        sheetContent = sh
        sheetBasePadB = dp(20)
        applySheetInsets()
    }

    private fun buildReports(): View {
        ensureAllTxLoaded()
        val root = page()
        pageTop(root, "Reports") { screen = 0; enter = 3; render() }

        val cal = Calendar.getInstance()
        val nowYear = cal.get(Calendar.YEAR)
        val nowMonth = cal.get(Calendar.MONTH)
        val nowKey = nowYear * 12 + nowMonth

        // Collect all non-transfer, non-savings transactions once for fast in-place period/tab switches
        val validTxs = ArrayList<Tx>(txs.size)
        val monthTots = HashMap<Int, Tot>()
        val yearTots = HashMap<Int, Tot>()
        val monthSet = HashSet<Int>()
        val yearSet = HashSet<Int>()
        monthSet.add(nowKey)
        yearSet.add(nowYear)
        for (x in txs) {
            if (x.to >= 0) continue
            if (accOf(x.acc)?.sav == true) continue
            validTxs.add(x)
            cal.timeInMillis = x.t
            val y = cal.get(Calendar.YEAR)
            val mk = y * 12 + cal.get(Calendar.MONTH)
            monthSet.add(mk)
            yearSet.add(y)
            val mt = monthTots.getOrPut(mk) { Tot() }
            val yt = yearTots.getOrPut(y) { Tot() }
            if (x.amt < 0) {
                mt.exp += -x.amt
                yt.exp += -x.amt
            } else {
                mt.inc += x.amt
                yt.inc += x.amt
            }
        }
        for (t in monthTots.values) { t.exp = r2(t.exp); t.inc = r2(t.inc) }
        for (t in yearTots.values) { t.exp = r2(t.exp); t.inc = r2(t.inc) }
        val availMonths = monthSet.sorted()
        val availYears = yearSet.sorted()
        if (repMonthKey !in monthSet) repMonthKey = availMonths.lastOrNull() ?: nowKey
        if (repYear !in yearSet) repYear = availYears.lastOrNull() ?: nowYear

        // Precompute template lookup maps (by id and by normalized name)
        val tplById = HashMap<String, Tpl>(tpls.size * 2)
        val tplByNorm = HashMap<String, Tpl>(tpls.size * 2)
        for (t in tpls) {
            tplById[t.id] = t
            val nk = normKey(t.label)
            if (nk.isNotEmpty() && nk !in tplByNorm) tplByNorm[nk] = t
        }

        val mf = monthDateFmt()
        val df = txDateFmt()

        // Helper for sleek segmented pill bars
        fun segBar(labels: List<String>, activeIdx: () -> Int, onPick: (Int) -> Unit): Pair<LinearLayout, () -> Unit> {
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(4), dp(4), dp(4), dp(4))
                background = withWinterOverlay(box(wCard()), frostAlpha = 0.24f, drawRim = true)
            }
            val btns = ArrayList<TextView>(labels.size)
            for (i in labels.indices) {
                val b = tv(labels[i], 13f, SUB, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(9), dp(6), dp(9))
                    setOnClickListener {
                        if (activeIdx() != i) onPick(i)
                    }
                }
                pressFx(b, 0.96f)
                btns.add(b)
                bar.addView(b, lp(0, WRAP, 1f))
            }
            val sync = {
                val cur = activeIdx()
                for (i in btns.indices) {
                    val on = i == cur
                    btns[i].setTextColor(if (on) TEXT else SUB)
                    btns[i].background = if (on) GradientDrawable().apply {
                        setColor(wPillSel())
                        cornerRadius = dp(12).toFloat()
                    } else null
                }
            }
            sync()
            return Pair(bar, sync)
        }

        val contentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // Period navigator row (<  Aralık 2026 ▾  >)
        val navRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = withWinterOverlay(box(wCard()), frostAlpha = 0.30f, drawRim = true)
        }
        val prevBtn = FrameLayout(this)
        prevBtn.addView(chev(TEXT, 90f), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        pressFx(prevBtn, 0.88f)
        val periodLbl = tv("", 15.5f, TEXT, true, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(4), dp(8))
        }
        val periodDrop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        periodDrop.addView(periodLbl)
        periodDrop.addView(chev(SUB, 0f), lp(dp(16), dp(16)))
        pressFx(periodDrop, 0.96f)
        val nextBtn = FrameLayout(this)
        nextBtn.addView(chev(TEXT, 270f), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        pressFx(nextBtn, 0.88f)
        navRow.addView(prevBtn, lp(dp(40), dp(40)))
        navRow.addView(periodDrop, lp(0, WRAP, 1f))
        navRow.addView(nextBtn, lp(dp(40), dp(40)))

        lateinit var syncPeriodTabs: () -> Unit
        lateinit var refreshReport: () -> Unit

        val (periodTabs, syncPT) = segBar(listOf("Month", "Year", "All"), { repPeriod }) {
            repPeriod = it
            syncPeriodTabs()
            refreshReport()
        }
        syncPeriodTabs = syncPT

        prevBtn.setOnClickListener {
            if (repPeriod == 0) {
                val idx = availMonths.indexOf(repMonthKey)
                if (idx > 0) { repMonthKey = availMonths[idx - 1]; refreshReport() }
            } else if (repPeriod == 1) {
                val idx = availYears.indexOf(repYear)
                if (idx > 0) { repYear = availYears[idx - 1]; refreshReport() }
            }
        }
        nextBtn.setOnClickListener {
            if (repPeriod == 0) {
                val idx = availMonths.indexOf(repMonthKey)
                if (idx in 0 until availMonths.lastIndex) { repMonthKey = availMonths[idx + 1]; refreshReport() }
            } else if (repPeriod == 1) {
                val idx = availYears.indexOf(repYear)
                if (idx in 0 until availYears.lastIndex) { repYear = availYears[idx + 1]; refreshReport() }
            }
        }
        periodDrop.setOnClickListener {
            if (repPeriod == 0) {
                openReportPeriodPicker(false, availMonths, repMonthKey, monthTots) {
                    repMonthKey = it
                    refreshReport()
                }
            } else if (repPeriod == 1) {
                openReportPeriodPicker(true, availYears, repYear, yearTots) {
                    repYear = it
                    refreshReport()
                }
            }
        }

        root.addView(periodTabs, lp(MATCH, WRAP))
        root.addView(navRow, lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) })
        root.addView(contentBox, lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })

        refreshReport = rep@{
            // Update period navigator bar
            when (repPeriod) {
                0 -> {
                    navRow.visibility = View.VISIBLE
                    cal.set(repMonthKey / 12, repMonthKey % 12, 1, 12, 0, 0)
                    periodLbl.text = mf.format(cal.time)
                    val idx = availMonths.indexOf(repMonthKey)
                    prevBtn.alpha = if (idx > 0) 1f else 0.25f
                    nextBtn.alpha = if (idx in 0 until availMonths.lastIndex) 1f else 0.25f
                }
                1 -> {
                    navRow.visibility = View.VISIBLE
                    periodLbl.text = repYear.toString()
                    val idx = availYears.indexOf(repYear)
                    prevBtn.alpha = if (idx > 0) 1f else 0.25f
                    nextBtn.alpha = if (idx in 0 until availYears.lastIndex) 1f else 0.25f
                }
                else -> navRow.visibility = View.GONE
            }

            contentBox.removeAllViews()

            // Filter transactions in the chosen period
            val periodTxs = ArrayList<Tx>()
            var sumExp = 0.0
            var sumInc = 0.0
            var cntExp = 0
            var cntInc = 0
            for (x in validTxs) {
                val keep = when (repPeriod) {
                    0 -> {
                        cal.timeInMillis = x.t
                        cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH) == repMonthKey
                    }
                    1 -> {
                        cal.timeInMillis = x.t
                        cal.get(Calendar.YEAR) == repYear
                    }
                    else -> true
                }
                if (!keep) continue
                periodTxs.add(x)
                if (x.amt < 0) {
                    sumExp += -x.amt
                    cntExp++
                } else {
                    sumInc += x.amt
                    cntInc++
                }
            }
            sumExp = r2(sumExp)
            sumInc = r2(sumInc)
            val net = r2(sumInc - sumExp)

            // 1. Hero Summary Card (Expense / Income / Net + ratio bar + Expense/Income focus toggle)
            val sumCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = withWinterOverlay(box(wCard()), frostAlpha = 0.42f, drawRim = true)
            }
            val cols = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val colMaxW = (screenW() - dp(36) - dp(32) - dp(16)) / 3
            fun statCol(lbl: String, v: Double, col: Int, align: Int): LinearLayout {
                val c = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = align
                }
                c.addView(tv(lbl, 11.5f, SUB))
                val vTv = tv(fmt(v), 17f, col, true, true).apply { setPadding(0, dp(3), 0, 0) }
                fitText(vTv, 17f, 11.5f, colMaxW)
                c.addView(vTv)
                return c
            }
            cols.addView(statCol("Expenses", sumExp, if (sumExp > 0) DANGER else SUB, Gravity.START), lp(0, WRAP, 1f))
            cols.addView(statCol("Incomes", sumInc, if (sumInc > 0) ACCENT else SUB, Gravity.CENTER_HORIZONTAL), lp(0, WRAP, 1f))
            cols.addView(
                statCol("Net", net, if (net > 0) ACCENT else if (net < 0) DANGER else SUB, Gravity.END),
                lp(0, WRAP, 1f)
            )
            sumCard.addView(cols, lp(MATCH, WRAP))

            // Dual ratio bar (Expense vs Income)
            val totalFlow = sumExp + sumInc
            if (totalFlow > 0.0) {
                val strip = ReportStripView()
                val expPct = ((sumExp / totalFlow) * 100.0).toFloat()
                val incPct = 100f - expPct
                val ratioSlices = ArrayList<RepSlice>(2)
                if (expPct > 0f) ratioSlices.add(RepSlice("", sumExp, expPct, cntExp, DANGER, null))
                if (incPct > 0f) ratioSlices.add(RepSlice("", sumInc, incPct, cntInc, ACCENT, null))
                strip.setSlices(ratioSlices)
                sumCard.addView(strip, lp(MATCH, dp(6)).apply { setMargins(0, dp(12), 0, 0) })
            }

            // Expense / Income active focus pills
            val kindRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun kindPill(kindVal: Int, lbl: String, count: Int, accent: Int): View {
                val on = repKind == kindVal
                val p = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = GradientDrawable().apply {
                        setColor(if (on) ((accent and 0x00FFFFFF) or 0x26000000) else wPillDim())
                        cornerRadius = dp(11).toFloat()
                        if (on) setStroke(dp(1), accent)
                    }
                    setOnClickListener {
                        if (repKind != kindVal) {
                            repKind = kindVal
                            refreshReport()
                        }
                    }
                }
                p.addView(tv(lbl, 13f, if (on) accent else SUB, true))
                p.addView(tv(" · $count", 12f, if (on) TEXT else SUB, false, true))
                pressFx(p, 0.96f)
                return p
            }
            kindRow.addView(kindPill(1, "Expense", cntExp, DANGER), lp(0, WRAP, 1f).apply { setMargins(0, 0, dp(4), 0) })
            kindRow.addView(kindPill(0, "Income", cntInc, ACCENT), lp(0, WRAP, 1f).apply { setMargins(dp(4), 0, 0, 0) })
            sumCard.addView(kindRow, lp(MATCH, WRAP).apply { setMargins(0, dp(12), 0, 0) })
            contentBox.addView(sumCard, lp(MATCH, WRAP))

            // Transactions for selected kind (Expense or Income)
            val activeTxs = ArrayList<Tx>()
            var activeTotal = 0.0
            for (x in periodTxs) {
                val match = if (repKind == 1) x.amt < 0 else x.amt >= 0
                if (match) {
                    activeTxs.add(x)
                    activeTotal += Math.abs(x.amt)
                }
            }
            activeTotal = r2(activeTotal)
            activeTxs.sortByDescending { it.t }

            if (activeTxs.isEmpty()) {
                val emptyCard = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(20), dp(36), dp(20), dp(36))
                    background = withWinterOverlay(box(wCard()), frostAlpha = 0.28f, drawRim = true)
                }
                emptyCard.addView(tv("No data for this period", 15f, SUB, true))
                contentBox.addView(emptyCard, lp(MATCH, WRAP).apply { setMargins(0, dp(12), 0, 0) })
                return@rep
            }

            // Build breakdown groups based on repBreak (0 = Categories, 1 = Templates, 2 = Names)
            class AccBucket(
                var total: Double = 0.0,
                val list: ArrayList<Tx> = ArrayList(),
                val labelCounts: HashMap<String, Int> = HashMap(),
                val labelLatest: HashMap<String, Long> = HashMap(),
                var liveTpl: Tpl? = null,
                var fixedLabel: String? = null,
                var isDeletedTpl: Boolean = false,
                var isNonTpl: Boolean = false
            )

            val buckets = HashMap<String, AccBucket>()
            for (x in activeTxs) {
                val mag = Math.abs(x.amt)
                when (repBreak) {
                    0 -> { // Categories
                        val cname = catName(x.cat)
                        val key = if (cname != null) "c:${x.cat}" else "c:__none"
                        val b = buckets.getOrPut(key) {
                            AccBucket(
                                fixedLabel = cname ?: s("Uncategorized"),
                                isNonTpl = cname == null
                            )
                        }
                        b.total += mag
                        b.list.add(x)
                    }
                    1 -> { // Templates (smart hybrid: live tpl id survives rename; deleted & ASCII/Turkish variants merge via normKey)
                        val liveById = if (x.tpl.isNotEmpty()) tplById[x.tpl] else null
                        val nk = normKey(x.label)
                        val liveByName = if (liveById == null && nk.isNotEmpty()) tplByNorm[nk] else null
                        val live = liveById ?: liveByName
                        if (live != null) {
                            val key = "t:" + (normKey(live.label).ifEmpty { live.id })
                            val b = buckets.getOrPut(key) { AccBucket(liveTpl = live, fixedLabel = live.label) }
                            if (b.liveTpl == null) { b.liveTpl = live; b.fixedLabel = live.label }
                            b.total += mag
                            b.list.add(x)
                        } else if (x.tpl.isNotEmpty()) {
                            val key = "t:" + (nk.ifEmpty { x.tpl })
                            val b = buckets.getOrPut(key) { AccBucket(isDeletedTpl = true) }
                            b.total += mag
                            b.list.add(x)
                            val clean = x.label.trim().ifEmpty { s("Untitled") }
                            b.labelCounts[clean] = (b.labelCounts[clean] ?: 0) + 1
                            if (x.t > (b.labelLatest[clean] ?: 0L)) b.labelLatest[clean] = x.t
                        } else {
                            val b = buckets.getOrPut("t:__manual") {
                                AccBucket(fixedLabel = s("Non-template"), isNonTpl = true)
                            }
                            b.total += mag
                            b.list.add(x)
                        }
                    }
                    else -> { // Names (all transactions grouped by Turkish + Latin normalized key)
                        val nk = normKey(x.label)
                        val key = if (nk.isNotEmpty()) "n:$nk" else "n:__empty"
                        val b = buckets.getOrPut(key) {
                            AccBucket(
                                liveTpl = if (nk.isNotEmpty()) tplByNorm[nk] else null,
                                fixedLabel = if (nk.isEmpty()) s("Untitled") else null,
                                isNonTpl = nk.isEmpty()
                            )
                        }
                        b.total += mag
                        b.list.add(x)
                        if (nk.isNotEmpty()) {
                            val clean = x.label.trim()
                            b.labelCounts[clean] = (b.labelCounts[clean] ?: 0) + 1
                            if (x.t > (b.labelLatest[clean] ?: 0L)) b.labelLatest[clean] = x.t
                        }
                    }
                }
            }

            // Sort buckets descending by total, keeping muted ("Uncategorized" / "Non-template") at the end if desired
            val sortedEntries = buckets.entries.sortedWith(
                compareBy<Map.Entry<String, AccBucket>> { it.value.isNonTpl }
                    .thenByDescending { it.value.total }
                    .thenByDescending { it.value.list.size }
            )
            val groups = ArrayList<RepGroup>(sortedEntries.size)
            var colorIdx = 0
            for ((k, b) in sortedEntries) {
                val tot = r2(b.total)
                val pct = if (activeTotal > 0.0) ((tot / activeTotal) * 100.0).toFloat() else 0f
                val lbl = when {
                    b.liveTpl != null -> b.liveTpl!!.label
                    b.fixedLabel != null -> b.fixedLabel!!
                    else -> pickDisplayLabel(b.labelCounts, b.labelLatest).ifEmpty { s("Untitled") }
                }
                val col = if (b.isNonTpl) REPORT_MUTED else reportColorFor(b.liveTpl, colorIdx++)
                val badge = if (b.isDeletedTpl && b.liveTpl == null) s("Deleted") else null
                groups.add(RepGroup(k, lbl, tot, pct, col, b.list, badge, b.isNonTpl))
            }

            // Prepare Donut slices (top 7 + merged "Other" if more)
            val slices = ArrayList<RepSlice>()
            val maxSlices = 7
            if (groups.size <= maxSlices) {
                for (g in groups) slices.add(RepSlice(g.label, g.total, g.pct, g.txs.size, g.color, g.key))
            } else {
                for (i in 0 until maxSlices - 1) {
                    val g = groups[i]
                    slices.add(RepSlice(g.label, g.total, g.pct, g.txs.size, g.color, g.key))
                }
                var restAmt = 0.0
                var restCnt = 0
                for (i in (maxSlices - 1) until groups.size) {
                    restAmt += groups[i].total
                    restCnt += groups[i].txs.size
                }
                restAmt = r2(restAmt)
                val restPct = if (activeTotal > 0.0) ((restAmt / activeTotal) * 100.0).toFloat() else 0f
                slices.add(RepSlice(s("Other"), restAmt, restPct, restCnt, REPORT_MUTED, null))
            }

            // 2. Visual Chart Card (Donut | Trend | Insights)
            val chartCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = withWinterOverlay(box(wCard()), frostAlpha = 0.36f, drawRim = true)
            }
            val (chartTabs, _) = segBar(listOf("Donut", "Trend", "Insights"), { repChart }) {
                repChart = it
                refreshReport()
            }
            chartCard.addView(chartTabs, lp(MATCH, WRAP))

            var donutRef: ReportDonutView? = null
            when (repChart) {
                0 -> { // Donut Chart
                    val dv = ReportDonutView()
                    dv.setData(
                        slices,
                        s(if (repKind == 1) "Total expense" else "Total income"),
                        fmt(activeTotal),
                        cnt(activeTxs.size, "transaction")
                    )
                    donutRef = dv
                    chartCard.addView(dv, lp(MATCH, dp(216)).apply { setMargins(0, dp(8), 0, dp(2)) })
                }
                1 -> { // Trend Bar Chart (Daily in Month, Monthly in Year, Yearly/Recent Months in All)
                    val bars = ArrayList<RepBar>()
                    var avgVal = 0.0
                    val kindColor = if (repKind == 1) DANGER else ACCENT
                    when (repPeriod) {
                        0 -> {
                            val y = repMonthKey / 12
                            val m = repMonthKey % 12
                            cal.set(y, m, 1, 12, 0, 0)
                            val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
                            val sums = DoubleArray(maxDay)
                            val cnts = IntArray(maxDay)
                            for (x in activeTxs) {
                                cal.timeInMillis = x.t
                                val d = (cal.get(Calendar.DAY_OF_MONTH) - 1).coerceIn(0, maxDay - 1)
                                sums[d] += Math.abs(x.amt)
                                cnts[d]++
                            }
                            val mShort = shortMonthName(m)
                            for (d in 0 until maxDay) {
                                bars.add(RepBar("${d + 1}", "${d + 1} $mShort", r2(sums[d]), cnts[d]))
                            }
                            val elapsed = if (repMonthKey == nowKey) Calendar.getInstance().get(Calendar.DAY_OF_MONTH).coerceAtLeast(1) else maxDay
                            avgVal = r2(activeTotal / elapsed)
                        }
                        1 -> {
                            val sums = DoubleArray(12)
                            val cnts = IntArray(12)
                            for (x in activeTxs) {
                                cal.timeInMillis = x.t
                                val m = cal.get(Calendar.MONTH).coerceIn(0, 11)
                                sums[m] += Math.abs(x.amt)
                                cnts[m]++
                            }
                            for (m in 0 until 12) {
                                val sn = shortMonthName(m)
                                bars.add(RepBar(sn, "$sn $repYear", r2(sums[m]), cnts[m]))
                            }
                            val elapsed = if (repYear == nowYear) (nowMonth + 1) else 12
                            avgVal = r2(activeTotal / elapsed)
                        }
                        else -> {
                            if (availYears.size >= 2) {
                                val sums = HashMap<Int, Double>()
                                val cnts = HashMap<Int, Int>()
                                for (x in activeTxs) {
                                    cal.timeInMillis = x.t
                                    val y = cal.get(Calendar.YEAR)
                                    sums[y] = (sums[y] ?: 0.0) + Math.abs(x.amt)
                                    cnts[y] = (cnts[y] ?: 0) + 1
                                }
                                for (y in availYears) {
                                    bars.add(RepBar("$y", "$y", r2(sums[y] ?: 0.0), cnts[y] ?: 0))
                                }
                                avgVal = r2(activeTotal / availYears.size.coerceAtLeast(1))
                            } else {
                                val showMonths = availMonths.takeLast(12)
                                val sums = HashMap<Int, Double>()
                                val cnts = HashMap<Int, Int>()
                                for (x in activeTxs) {
                                    cal.timeInMillis = x.t
                                    val mk = cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)
                                    sums[mk] = (sums[mk] ?: 0.0) + Math.abs(x.amt)
                                    cnts[mk] = (cnts[mk] ?: 0) + 1
                                }
                                for (mk in showMonths) {
                                    val sn = shortMonthName(mk % 12)
                                    bars.add(RepBar(sn, "$sn ${mk / 12}", r2(sums[mk] ?: 0.0), cnts[mk] ?: 0))
                                }
                                avgVal = r2(activeTotal / showMonths.size.coerceAtLeast(1))
                            }
                        }
                    }

                    val avgLbl = s(if (repPeriod == 0) "Daily avg" else "Monthly avg")
                    val infoTv = tv("$avgLbl: ${fmt(avgVal)} · ${s("Tap a bar to inspect")}", 12f, SUB, false, true).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, dp(10), 0, dp(4))
                    }
                    val tvChart = ReportTrendView()
                    tvChart.setData(bars, kindColor, avgVal)
                    tvChart.onSelect = { idx ->
                        val b = bars.getOrNull(idx)
                        if (b == null) {
                            infoTv.text = "$avgLbl: ${fmt(avgVal)} · ${s("Tap a bar to inspect")}"
                            infoTv.setTextColor(SUB)
                        } else {
                            infoTv.text = "${b.fullLabel}  ·  ${fmt(b.amount)} (${cnt(b.count, "transaction")})"
                            infoTv.setTextColor(TEXT)
                        }
                    }
                    chartCard.addView(infoTv, lp(MATCH, WRAP))
                    chartCard.addView(tvChart, lp(MATCH, dp(176)).apply { setMargins(0, dp(2), 0, dp(2)) })
                }
                else -> { // Insights View (Stacked Strip + 2x2 Smart Metrics)
                    val strip = ReportStripView()
                    strip.setSlices(slices)
                    chartCard.addView(strip, lp(MATCH, dp(11)).apply { setMargins(0, dp(14), 0, dp(14)) })

                    // Compute key metrics
                    val avgTitle: String
                    val avgAmount: Double
                    when (repPeriod) {
                        0 -> {
                            avgTitle = "Daily avg"
                            val calM = Calendar.getInstance()
                            calM.set(repMonthKey / 12, repMonthKey % 12, 1, 12, 0, 0)
                            val days = if (repMonthKey == nowKey) Calendar.getInstance().get(Calendar.DAY_OF_MONTH).coerceAtLeast(1)
                            else calM.getActualMaximum(Calendar.DAY_OF_MONTH)
                            avgAmount = r2(activeTotal / days)
                        }
                        1 -> {
                            avgTitle = "Monthly avg"
                            val mos = if (repYear == nowYear) (nowMonth + 1) else 12
                            avgAmount = r2(activeTotal / mos)
                        }
                        else -> {
                            avgTitle = "Monthly avg"
                            val mos = availMonths.size.coerceAtLeast(1)
                            avgAmount = r2(activeTotal / mos)
                        }
                    }

                    val biggest = activeTxs.maxByOrNull { Math.abs(it.amt) }
                    val topFreq = groups.filter { !it.isMuted }.maxByOrNull { it.txs.size } ?: groups.firstOrNull()
                    val savRate = if (sumInc > 0.0) (((sumInc - sumExp) / sumInc) * 100.0).toFloat() else null

                    fun metricBox(title: String, value: String, sub: String, valCol: Int = TEXT): LinearLayout {
                        val m = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(12), dp(10), dp(12), dp(10))
                            background = GradientDrawable().apply {
                                setColor(wPillDim())
                                cornerRadius = dp(12).toFloat()
                            }
                        }
                        m.addView(tv(title, 11f, SUB))
                        val vt = tv(value, 15.5f, valCol, true, true).apply {
                            setPadding(0, dp(3), 0, dp(2))
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        }
                        m.addView(vt)
                        m.addView(tv(sub, 11.5f, SUB, false, true).apply {
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        return m
                    }

                    val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    r1.addView(
                        metricBox(avgTitle, fmt(avgAmount), cnt(activeTxs.size, "transaction")),
                        lp(0, WRAP, 1f).apply { setMargins(0, 0, dp(4), 0) }
                    )
                    r1.addView(
                        metricBox(
                            "Highest",
                            biggest?.let { fmt(Math.abs(it.amt)) } ?: "—",
                            biggest?.label?.ifEmpty { s("Untitled") } ?: "—",
                            if (repKind == 1) DANGER else ACCENT
                        ),
                        lp(0, WRAP, 1f).apply { setMargins(dp(4), 0, 0, 0) }
                    )
                    val r2Row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    r2Row.addView(
                        metricBox(
                            "Most frequent",
                            topFreq?.label ?: "—",
                            topFreq?.let { "${cnt(it.txs.size, "transaction")} · ${fmt(it.total)}" } ?: "—"
                        ),
                        lp(0, WRAP, 1f).apply { setMargins(0, 0, dp(4), 0) }
                    )
                    r2Row.addView(
                        metricBox(
                            "Savings rate",
                            if (savRate != null) fmtPct(savRate) else "—",
                            if (savRate != null) "Net ${fmt(net)}" else s("Incomes") + ": ${fmt(0.0)}",
                            if (savRate != null && savRate >= 0f) ACCENT else if (savRate != null) DANGER else SUB
                        ),
                        lp(0, WRAP, 1f).apply { setMargins(dp(4), 0, 0, 0) }
                    )
                    chartCard.addView(r1, lp(MATCH, WRAP))
                    chartCard.addView(r2Row, lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) })
                }
            }
            contentBox.addView(chartCard, lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })

            // 3. Breakdown Section (Categories | Templates | Names)
            val (breakTabs, _) = segBar(listOf("Categories", "Templates", "Names"), { repBreak }) {
                repBreak = it
                refreshReport()
            }
            contentBox.addView(breakTabs, lp(MATCH, WRAP).apply { setMargins(0, dp(14), 0, dp(8)) })

            val listHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            contentBox.addView(listHost, lp(MATCH, WRAP))

            val sliceIdxByKey = HashMap<String, Int>()
            slices.forEachIndexed { idx, sl -> sl.groupKey?.let { sliceIdxByKey[it] = idx } }

            for (g in groups) {
                var open = false
                var shownCnt = 15
                val itemWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(11))
                    background = withWinterOverlay(tap(wCard()), frostAlpha = 0.30f, drawRim = true)
                }

                val topLine = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val dot = View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(g.color)
                    }
                }
                topLine.addView(dot, lp(dp(10), dp(10)).apply { setMargins(0, 0, dp(10), 0) })

                val leftCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val nameRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                nameRow.addView(
                    tv(g.label, 14.5f, if (g.isMuted) SUB else TEXT, true, true).apply {
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    },
                    lp(WRAP, WRAP)
                )
                if (g.badge != null) {
                    nameRow.addView(
                        tv(g.badge, 10f, SUB, true, true).apply {
                            setPadding(dp(6), dp(2), dp(6), dp(2))
                            background = GradientDrawable().apply {
                                setColor(wBadgeBg())
                                cornerRadius = dp(6).toFloat()
                            }
                        },
                        lp(WRAP, WRAP).apply { setMargins(dp(6), 0, 0, 0) }
                    )
                }
                leftCol.addView(nameRow)
                val avgItem = r2(g.total / g.txs.size.coerceAtLeast(1))
                leftCol.addView(
                    tv("${cnt(g.txs.size, "transaction")} · ${s("avg")} ${fmt(avgItem)}", 11.5f, SUB, false, true)
                )
                topLine.addView(leftCol, lp(0, WRAP, 1f).apply { setMargins(0, 0, dp(8), 0) })

                val rightCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.END
                }
                rightCol.addView(tv(fmt(g.total), 14.5f, TEXT, true, true))
                rightCol.addView(tv(fmtPct(g.pct), 11.5f, SUB, false, true))
                topLine.addView(rightCol, lp(WRAP, WRAP))

                val chevIv = chev(SUB, 0f)
                topLine.addView(chevIv, lp(dp(16), dp(16)).apply { setMargins(dp(8), 0, 0, 0) })
                card.addView(topLine, lp(MATCH, WRAP))

                // Crisp proportional progress bar
                val barTrack = FrameLayout(this).apply {
                    background = GradientDrawable().apply {
                        setColor(0x1CFFFFFF)
                        cornerRadius = dp(3).toFloat()
                    }
                }
                val barFill = View(this).apply {
                    background = GradientDrawable().apply {
                        setColor(g.color)
                        cornerRadius = dp(3).toFloat()
                    }
                }
                val frac = (g.pct / 100f).coerceIn(0.015f, 1f)
                barTrack.addView(barFill, FrameLayout.LayoutParams(0, dp(4)))
                barTrack.post {
                    val fw = (barTrack.width * frac).toInt().coerceAtLeast(dp(4))
                    val p0 = barFill.layoutParams
                    if (p0.width != fw) {
                        p0.width = fw
                        barFill.layoutParams = p0
                    }
                }
                card.addView(barTrack, lp(MATCH, dp(4)).apply { setMargins(0, dp(9), 0, 0) })

                val detailBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    setPadding(dp(8), dp(2), dp(2), dp(4))
                }

                fun populateDetails() {
                    detailBox.removeAllViews()
                    val limit = Math.min(shownCnt, g.txs.size)
                    for (i in 0 until limit) {
                        val tx = g.txs[i]
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(12), dp(8), dp(12), dp(8))
                            background = withWinterOverlay(tap(wFolder()), frostAlpha = 0.16f, drawRim = false)
                            setOnClickListener { openTxEditor(tx) }
                        }
                        val tl = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                        val accNm = accOf(tx.acc)?.name ?: ""
                        val dateStr = df.format(Date(tx.t))
                        tl.addView(tv(tx.label.ifEmpty { s("Untitled") }, 13.5f, TEXT, true, true))
                        tl.addView(tv(if (accNm.isNotEmpty()) "$dateStr · $accNm" else dateStr, 11f, SUB, false, true))
                        row.addView(tl, lp(0, WRAP, 1f).apply { setMargins(0, 0, dp(8), 0) })
                        row.addView(
                            tv(fmt(tx.amt), 13.5f, if (tx.amt < 0) DANGER else ACCENT, true, true)
                        )
                        pressFx(row, 0.98f)
                        detailBox.addView(row, lp(MATCH, WRAP).apply { setMargins(0, dp(3), 0, 0) })
                    }
                    val left = g.txs.size - limit
                    if (left > 0) {
                        val moreTxt = if (lang == "tr") "Daha fazla göster ($left kaldı)" else "Show more ($left left)"
                        val moreBtn = tv(moreTxt, 12.5f, ACCENT, true, true).apply {
                            gravity = Gravity.CENTER
                            setPadding(0, dp(9), 0, dp(9))
                            background = tap(wFolder())
                            setOnClickListener {
                                shownCnt = g.txs.size
                                populateDetails()
                            }
                        }
                        pressFx(moreBtn, 0.97f)
                        detailBox.addView(moreBtn, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, 0) })
                    }
                }

                card.setOnClickListener {
                    open = !open
                    if (open) {
                        populateDetails()
                        detailBox.visibility = View.VISIBLE
                        chevIv.animate().rotation(180f).setDuration(180L).setInterpolator(easeIO).start()
                        donutRef?.let { dv ->
                            val si = sliceIdxByKey[g.key] ?: if (slices.size > maxSlices - 1) slices.lastIndex else -1
                            if (si >= 0) dv.selectIndex(si)
                        }
                    } else {
                        detailBox.visibility = View.GONE
                        detailBox.removeAllViews()
                        chevIv.animate().rotation(0f).setDuration(180L).setInterpolator(easeIO).start()
                    }
                }
                pressFx(card, 0.98f)
                itemWrap.addView(card, lp(MATCH, WRAP))
                itemWrap.addView(detailBox, lp(MATCH, WRAP))
                listHost.addView(itemWrap, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(4)) })
            }
        }

        refreshReport()
        return root
    }

    // ---------- backup: export / import ----------
    // File format: one JSON object {app, version, exported, cfg, tx[], images{name: base64}}.
    // Own format on purpose: it keeps templates, account looks and photos, which other apps can't hold.

    private val IMG_NAME = Regex("t_[A-Za-z0-9-]{1,64}\\.jpg")

    private fun cnt(n: Int, w: String) =
        if (lang == "tr") "$n ${s(w)}" else if (n == 1) "1 $w" else "$n ${w}s"

    private fun launchPicker(i: Intent, code: Int) {
        picking = true
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, code)
        } catch (e: Exception) {
            picking = false
            snack("No file manager found")
        }
    }

    private fun startExport() {
        if (cfgCorrupt) {
            snack("Saving is paused until settings are restored")
            return
        }
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "wallet-fast-backup-$date.json")
        }
        launchPicker(i, 78)
    }

    private fun startImport() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        launchPicker(i, 79)
    }

    private fun buildBackupJson(): String {
        ensureAllTxLoaded()
        val o = JSONObject()
            .put("app", "walletfast")
            .put("version", 1)
            .put("exported", System.currentTimeMillis())
            .put("cfg", cfgJson())
        // only live transactions: undone ones and their undo lines are not needed
        val ta = JSONArray()
        for (x in txs) {
            val j = JSONObject().put("id", x.id).put("t", x.t).put("acc", x.acc).put("l", x.label).put("a", x.amt)
            if (x.to >= 0) j.put("to", x.to)
            if (x.cat.isNotEmpty()) j.put("cat", x.cat)
            if (x.tpl.isNotEmpty()) j.put("tpl", x.tpl)
            if (x.amt2 >= 0.0) j.put("a2", x.amt2)
            ta.put(j)
        }
        o.put("tx", ta)
        val used = HashSet<String>()
        accs.forEach { a -> a.img?.let { used.add(it) } }
        tpls.forEach { t -> t.img?.let { used.add(it) } }
        val io = JSONObject()
        for (n in used) {
            val f = File(imgDir(), n)
            if (f.exists()) io.put(n, Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
        }
        o.put("images", io)
        return o.toString()
    }

    private fun writeBackup(uri: Uri) {
        try {
            val bytes = buildBackupJson().toByteArray(Charsets.UTF_8)
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                ?: throw java.io.IOException("no output stream")
            snack("Backup saved")
        } catch (e: Exception) {
            snack("Couldn't save backup")
        }
    }

    // checks the whole file first; throws if anything is wrong, nothing is changed on the phone
    private fun parseBackup(text: String): Backup {
        val o = JSONObject(text)
        if (o.optString("app") != "walletfast") throw IllegalArgumentException("not a Wallet Fast backup")
        if (o.optInt("version", 0) != 1) throw IllegalArgumentException("unknown version")
        val cfg = parseCfg(o.getJSONObject("cfg"))

        val all = HashMap<String, ByteArray>()
        val io = o.optJSONObject("images")
        if (io != null) {
            val keys = io.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (!IMG_NAME.matches(k)) continue          // only our own photo names are accepted
                all[k] = Base64.decode(io.getString(k), Base64.DEFAULT)
            }
        }
        // a look that points to a photo missing from the file falls back to the default look
        val imgs = HashMap<String, ByteArray>()
        for (a in cfg.accs) {
            val n = a.img
            if (n != null) {
                val bytes = all[n]
                if (bytes == null) a.img = null else imgs[n] = bytes
            }
        }
        for (t in cfg.tpls) {
            val n = t.img
            if (n != null) {
                val bytes = all[n]
                if (bytes == null) t.img = null else imgs[n] = bytes
            }
        }

        val ids = HashSet<Int>()
        for (a in cfg.accs) ids.add(a.id)
        val list = ArrayList<Tx>()
        val seen = HashSet<String>()
        val ta = o.optJSONArray("tx") ?: JSONArray()
        for (i in 0 until ta.length()) {
            val x = ta.getJSONObject(i)
            val id = x.getString("id")
            val acc = x.getInt("acc")
            val to = x.optInt("to", -1)
            if (acc !in ids || !seen.add(id)) continue
            if (to >= 0 && (to !in ids || to == acc)) continue     // a transfer needs two different, existing accounts
            list.add(Tx(id, x.getLong("t"), acc, x.getString("l"), x.getDouble("a"), to, x.optString("cat", ""), x.optString("tpl", ""), x.optDouble("a2", -1.0)))
        }
        return Backup(cfg, list, imgs, o.optLong("exported", 0L))
    }

    private fun readBackup(uri: Uri) {
        val b = try {
            val size = try {
                contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            } catch (e: Exception) {
                -1L
            }
            if (size > 64L * 1024L * 1024L) {
                snack("File is too big")
                return
            }
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: throw java.io.IOException("no input stream")
            parseBackup(text)
        } catch (e: Exception) {
            snack("This is not a valid Wallet Fast backup")
            return
        }
        val d = if (b.exported > 0L) SimpleDateFormat("d MMM yyyy", loc()).format(Date(b.exported)) else ""
        val msg = if (lang == "tr") {
            (if (d.isNotEmpty()) "$d tarihli dosyada" else "Dosyada") +
                    " ${cnt(b.cfg.accs.size, "account")}, ${cnt(b.cfg.tpls.size, "template")} " +
                    "ve ${cnt(b.txs.size, "transaction")} var. Şu an telefondaki her şey değiştirilecek. " +
                    "Bu işlem geri alınamaz."
        } else {
            "The file" + (if (d.isNotEmpty()) " from $d" else "") +
                    " has ${cnt(b.cfg.accs.size, "account")}, ${cnt(b.cfg.tpls.size, "template")} " +
                    "and ${cnt(b.txs.size, "transaction")}. Everything that is on this phone now will be " +
                    "replaced. This can't be undone."
        }
        openConfirm("Import this backup?", msg, "Import") { applyBackup(b) }
    }

    private fun applyBackup(b: Backup) {
        try {
            // new transaction file goes to a temp file first, the old one stays until everything worked
            val tmp = File(filesDir, "transactions.jsonl.tmp")
            tmp.bufferedWriter().use { w ->
                for (x in b.txs) {
                    val o = JSONObject().put("k", "tx").put("id", x.id).put("t", x.t).put("acc", x.acc)
                        .put("l", x.label).put("a", x.amt)
                    if (x.to >= 0) o.put("to", x.to)
                    if (x.cat.isNotEmpty()) o.put("cat", x.cat)
                    if (x.tpl.isNotEmpty()) o.put("tpl", x.tpl)
                    if (x.amt2 >= 0.0) o.put("a2", x.amt2)
                    w.write(o.toString())
                    w.newLine()
                }
            }
            for ((name, bytes) in b.images) File(imgDir(), name).writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (e: Exception) {
            snack("Couldn't import")
            return
        }
        cfgCorrupt = false
        getSharedPreferences("cfg", MODE_PRIVATE).edit().remove("cfg_corrupt").apply()
        applyCfg(b.cfg)
        saveCfg(true)
        updateWinterChrome()
        bootFile.delete()
        loadFullTx()
        // photos that nothing uses anymore
        val keep = HashSet<String>()
        accs.forEach { a -> a.img?.let { keep.add(it) } }
        tpls.forEach { t -> t.img?.let { keep.add(it) } }
        imgDir().listFiles()?.forEach { f -> if (f.name !in keep) f.delete() }
        bmpCache.clear()
        fold.clear()
        shown.clear()
        lastTapIdx = -1
        edit = false
        tab = 0
        screen = 0
        shownKey = -1      // rebuild the bottom bar too (backup may be in another language)
        render()
        snack("Data imported")
    }

    // ---------- + button and quick add menu ----------
    private val PURPLE = 0xFFA78BFA.toInt()
    private val FAB_OPEN = 0xFFE4E4E7.toInt()      // the + turns light gray (×) while the menu is open
    private val pop = OvershootInterpolator(1.1f)
    private var fab: View? = null
    private var fabBg: GradientDrawable? = null
    private var addMenu: FrameLayout? = null
    private var menuClosing = false

    private class MenuOpt(val label: String, val color: Int, val kind: Int, val dx: Int, val up: Int, val delay: Long)

    // the round + button: sits on the top edge of the bottom bar, in the gap between the two tabs
    private fun buildFab(f: FrameLayout, nav: View) {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ACCENT)
            setStroke(dp(4), wNavBg())   // dark ring: the button looks cut out of the bar
        }
        val b = object : View(this@MainActivity) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = BG
                style = Paint.Style.STROKE
                strokeWidth = resources.displayMetrics.density * 2.8f
                strokeCap = Paint.Cap.ROUND
            }

            override fun onDraw(c: Canvas) {
                val m = width * 0.34f
                val mid = width / 2f
                c.drawLine(m, mid, width - m, mid, p)
                c.drawLine(mid, m, mid, height - m, p)
            }
        }
        b.background = bg
        b.setOnClickListener { if (addMenu == null) openAddMenu() else closeAddMenu() }
        pressFx(b, 0.92f)
        val lpf = FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        lpf.bottomMargin = dp(32)
        f.addView(b, lpf)
        fab = b
        fabBg = bg
        // keep the middle of the button exactly on the top edge of the bar, whatever the bar's height is
        nav.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val h = bottom - top
            if (h > 0) {
                val m = h - dp(32)
                if (lpf.bottomMargin != m) {
                    lpf.bottomMargin = m
                    b.post { b.layoutParams = lpf }
                }
            }
        }
    }

    // + turns into × (and back); color fades with it
    private fun fabLook(open: Boolean, animate: Boolean) {
        val fb = fab ?: return
        val bg = fabBg ?: return
        val rot = if (open) 45f else 0f
        val to = if (open) FAB_OPEN else ACCENT
        if (!animate) {
            fb.animate().cancel()
            fb.scaleX = 1f
            fb.scaleY = 1f
            fb.rotation = rot
            bg.setColor(to)
            return
        }
        fb.animate().rotation(rot).setDuration(DUR + 60L).setInterpolator(ease).start()
        ValueAnimator.ofObject(ArgbEvaluator(), if (open) ACCENT else FAB_OPEN, to).apply {
            duration = DUR + 60L
            interpolator = ease
            addUpdateListener { bg.setColor(it.animatedValue as Int) }
            start()
        }
    }

    // icons are drawn in code (0 = income: arrow down, 1 = expense: arrow up, 2 = transfer: two arrows; precomputed path, 0 alloc onDraw)
    private fun menuIcon(kind: Int, tint: Int): View = object : View(this@MainActivity) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = resources.displayMetrics.density * 2.6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            path.reset()
            if (w <= 0 || h <= 0) return
            val cx = w / 2f
            val cy = h / 2f
            val u = w * 0.2f
            fun tray() {
                path.moveTo(cx - u, cy + 0.6f * u)
                path.lineTo(cx - u, cy + u)
                path.lineTo(cx + u, cy + u)
                path.lineTo(cx + u, cy + 0.6f * u)
            }
            when (kind) {
                0 -> {
                    path.moveTo(cx, cy - u); path.lineTo(cx, cy + 0.45f * u)
                    path.moveTo(cx - 0.7f * u, cy - 0.25f * u)
                    path.lineTo(cx, cy + 0.45f * u)
                    path.lineTo(cx + 0.7f * u, cy - 0.25f * u)
                    tray()
                }
                1 -> {
                    path.moveTo(cx, cy + 0.2f * u); path.lineTo(cx, cy - u)
                    path.moveTo(cx - 0.7f * u, cy - 0.3f * u)
                    path.lineTo(cx, cy - u)
                    path.lineTo(cx + 0.7f * u, cy - 0.3f * u)
                    tray()
                }
                else -> {
                    path.moveTo(cx - u, cy - 0.5f * u); path.lineTo(cx + u, cy - 0.5f * u)
                    path.moveTo(cx + 0.4f * u, cy - 0.95f * u)
                    path.lineTo(cx + u, cy - 0.5f * u)
                    path.lineTo(cx + 0.4f * u, cy - 0.05f * u)
                    path.moveTo(cx + u, cy + 0.5f * u); path.lineTo(cx - u, cy + 0.5f * u)
                    path.moveTo(cx - 0.4f * u, cy + 0.05f * u)
                    path.lineTo(cx - u, cy + 0.5f * u)
                    path.lineTo(cx - 0.4f * u, cy + 0.95f * u)
                }
            }
        }

        override fun onDraw(c: Canvas) = c.drawPath(path, p)
    }

    private fun openAddMenu() {
        val f = frame ?: return
        val fb = fab ?: return
        if (sheet != null) return

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(wScrim())
            alpha = 0f
            setOnClickListener { closeAddMenu() }
        }
        // goes right under the + button, so the button stays on top and turns into the close button
        f.addView(scrim, f.indexOfChild(fb), FrameLayout.LayoutParams(MATCH, MATCH))
        sheet = scrim
        addMenu = scrim
        onSheetClose = {
            addMenu = null
            menuClosing = false
            fabLook(false, false)
        }

        // height of the middle of the + button above the bottom of the screen
        val mid = (fb.layoutParams as FrameLayout.LayoutParams).bottomMargin + dp(32)
        val opts = listOf(
            MenuOpt("Income", ACCENT, 0, -dp(104), dp(88), 25L),
            MenuOpt("Expense", DANGER, 1, 0, dp(150), 0L),
            MenuOpt("Transfer", PURPLE, 2, dp(104), dp(88), 25L)
        )
        for (o in opts) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                tag = o.up
                // starts hidden and small, exactly behind the + button
                alpha = 0f
                scaleX = 0.4f
                scaleY = 0.4f
                pivotY = dp(30).toFloat()
                translationY = o.up.toFloat()
                setOnClickListener { pickAdd(o.kind) }
            }
            val circle = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(o.color)
                }
            }
            circle.addView(menuIcon(o.kind, BG), FrameLayout.LayoutParams(MATCH, MATCH))
            item.addView(circle, lp(dp(60), dp(60)))
            item.addView(tv(o.label, 13f, TEXT, true).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }, lp(WRAP, dp(28)))
            scrim.addView(
                item,
                FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = mid + o.up - dp(58)
                }
            )
            item.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .translationX(o.dx.toFloat()).translationY(0f)
                .setStartDelay(o.delay).setDuration(180L).setInterpolator(pop).start()
        }
        scrim.animate().alpha(1f).setDuration(DUR).setInterpolator(ease).start()
        fabLook(true, true)
    }

    private fun closeAddMenu() {
        val m = addMenu ?: return
        if (menuClosing) return
        menuClosing = true
        fabLook(false, true)
        for (i in 0 until m.childCount) {
            val item = m.getChildAt(i)
            val up = (item.tag as? Int) ?: 0
            item.animate().alpha(0f).scaleX(0.4f).scaleY(0.4f)
                .translationX(0f).translationY(up.toFloat())
                .setStartDelay(0L).setDuration(DOWN_DUR + 30L).setInterpolator(easeOut).start()
        }
        m.animate().alpha(0f).setDuration(DUR).setInterpolator(ease)
            .withEndAction { if (sheet === m) closeSheet() }
            .start()
    }

    private fun pickAdd(kind: Int) {
        if (menuClosing) return
        buzz()
        // the little menu goes away at once and the form opens right behind it (no waiting for the fade-out)
        addMenu?.animate()?.cancel()
        closeSheet()            // runs onSheetClose: resets addMenu and the + button, removes the menu
        openQuickAdd(kind)      // 0 = Income, 1 = Expense, 2 = Transfer
    }

    // ---------- quick add helpers ----------

    // built-in categories: id -> English name (Turkish comes from the TR map). A transaction stores the id.
    private val EXP_CATS = listOf(
        "e_groc" to "Groceries", "e_food" to "Food & Drink", "e_trans" to "Transport",
        "e_shop" to "Shopping", "e_bills" to "Bills", "e_subs" to "Subscriptions", "e_other" to "Other"
    )
    private val INC_CATS = listOf(
        "i_sal" to "Salary", "i_allow" to "Scholarship / Allowance", "i_extra" to "Extra income",
        "i_inv" to "Investment return", "i_gift" to "Gift", "i_ref" to "Refund", "i_other" to "Other"
    )

    // the built-in categories as normal Cat objects (they are put in front of the user's own ones the first time)
    private fun builtinCats(): List<Cat> {
        val l = ArrayList<Cat>()
        for (p in EXP_CATS) l.add(Cat(p.first, p.second, 1))
        for (p in INC_CATS) l.add(Cat(p.first, p.second, 0))
        return l
    }

    private val BUILTIN_MAP: Map<String, String> by lazy {
        HashMap<String, String>(EXP_CATS.size + INC_CATS.size).apply {
            for (p in EXP_CATS) put(p.first, p.second)
            for (p in INC_CATS) put(p.first, p.second)
        }
    }

    // display name: a built-in category that still has its original name follows the app language
    private fun cn(c: Cat): String = if (BUILTIN_MAP[c.id] == c.name) s(c.name) else c.name

    // moves a category inside its own kind (from / to are positions among the categories of that kind)
    private fun moveCat(kind: Int, from: Int, to: Int) {
        val sub = cats.filter { it.kind == kind }.toMutableList()
        if (from !in sub.indices || to !in sub.indices) return
        sub.add(to, sub.removeAt(from))
        var n = 0
        for (i in cats.indices) if (cats[i].kind == kind) cats[i] = sub[n++]
        invalidateCats()
        saveCfg()
    }

    private fun catDelMsg(c: Cat): String =
        if (lang == "tr")
            "\u201C${cn(c)}\u201D kategorisi silinecek. Bu kategoriyi kullanan şablonlardan kalkar ve geçmiş işlemlerde artık görünmez. Bu işlem geri alınamaz."
        else
            "\u201C${cn(c)}\u201D will be deleted. It is removed from the templates that use it and no longer shows on past transactions. This can't be undone."

    // display name of a category id; null when there is none (empty id, or a category that was deleted)
    private fun catName(id: String): String? {
        if (id.isEmpty()) return null
        if (catDirty || catCacheLang != lang) {
            catNameCache.clear()
            for (c in cats) catNameCache[c.id] = cn(c)
            catCacheLang = lang
            catDirty = false
        }
        return catNameCache[id]
    }

    private fun catsJson(): JSONArray {
        val ca = JSONArray()
        for (c in cats) ca.put(JSONObject().put("id", c.id).put("n", c.name).put("k", c.kind))
        return ca
    }

    private fun chipView(text: String, user: Boolean): TextView {
        val c = tv(text, 12f, SUB, true, user).apply { setPadding(dp(11), dp(7), dp(11), dp(7)) }
        pressFx(c, 0.96f)
        return c
    }

    // small gray label in front of a chip row (at least 60dp, adapts to larger system fonts)
    private fun rowLabel(text: String, top: Int): TextView =
        tv(text, 12f, SUB).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(2), dp(top), dp(4), 0)
        }

    // packs chips into rows that are at most maxW wide (in order). Measures every chip, so measuredWidth is valid afterward.
    private fun packRows(chips: List<View>, maxW: Int): List<List<View>> {
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val gap = dp(6)
        val rows = ArrayList<ArrayList<View>>()
        var cur = ArrayList<View>()
        var w = 0
        for (c in chips) {
            c.measure(spec, spec)
            val cw = c.measuredWidth + gap
            if (cur.isNotEmpty() && w + cw - gap > maxW) {
                rows.add(cur)
                cur = ArrayList()
                w = 0
            }
            cur.add(c)
            w += cw
        }
        if (cur.isNotEmpty()) rows.add(cur)
        return rows
    }

    // chip rows stacked on top of each other
    private fun rowsView(rows: List<List<View>>): LinearLayout {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for ((i, r) in rows.withIndex()) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in r) line.addView(c, lp(WRAP, WRAP).apply { setMargins(0, 0, dp(6), 0) })
            col.addView(line, lp(WRAP, WRAP).apply { setMargins(0, if (i == 0) 0 else dp(6), 0, 0) })
        }
        return col
    }

    // account chips: up to maxRows rows with no scrolling. If they need more than maxRows rows,
    // they are split into maxRows balanced rows that scroll sideways together.
    private fun accRowsView(chips: List<View>, maxW: Int, maxRows: Int = 2): View {
        val rows = packRows(chips, maxW)
        if (rows.size <= maxRows) return rowsView(rows)
        var total = 0
        for (c in chips) total += c.measuredWidth + dp(6)
        val buckets = List(maxRows) { ArrayList<View>() }
        val target = total.toFloat() / maxRows
        var rIdx = 0
        var w = 0
        for (c in chips) {
            if (rIdx < maxRows - 1 && buckets[rIdx].isNotEmpty() && w >= target * (rIdx + 1)) rIdx++
            buckets[rIdx].add(c)
            w += c.measuredWidth + dp(6)
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(rowsView(buckets.filter { it.isNotEmpty() }))
        }
    }

    // ---------- date & time field (date chip + time chip, each opens an in-app panel) ----------
    private class DateField(val view: View, val time: () -> Long, val restyle: () -> Unit, val close: () -> Unit)

    private fun dayStart(t: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = t
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun shiftDay(t: Long, n: Int): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = t
        c.add(Calendar.DAY_OF_MONTH, n)
        return dayStart(c.timeInMillis)
    }

    // vertical wheel: 3 rows visible, the middle one is selected, snaps to the nearest row
    @SuppressLint("ClickableViewAccessibility")
    private fun wheel(count: Int, init: Int, color: Int, onPick: (Int) -> Unit): View {
        val ih = dp(40)
        val sv = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, ih, 0, ih)
        }
        val items = ArrayList<TextView>()
        for (i in 0 until count) {
            val t = tv(String.format(Locale.US, "%02d", i), 22f, SUB, true, true).apply { gravity = Gravity.CENTER }
            items.add(t)
            col.addView(t, lp(MATCH, ih))
        }
        sv.addView(col)
        var cur = init.coerceIn(0, count - 1)
        items.forEachIndexed { i, t ->
            t.setTextColor(if (i == cur) color else SUB)
            t.alpha = if (i == cur) 1f else 0.5f
        }
        fun nearest(): Int = Math.round(sv.scrollY / ih.toFloat()).coerceIn(0, count - 1)
        var last = -1
        val settle = object : Runnable {
            override fun run() {
                val y = sv.scrollY
                if (y == last) {
                    val n = nearest()
                    if (y != n * ih) sv.smoothScrollTo(0, n * ih)
                } else {
                    last = y
                    sv.postDelayed(this, 60)
                }
            }
        }
        sv.setOnScrollChangeListener { _, _, _, _, _ ->
            val n = nearest()
            if (n != cur) {
                val prev = cur
                cur = n
                items[prev].setTextColor(SUB)
                items[prev].alpha = 0.5f
                items[cur].setTextColor(color)
                items[cur].alpha = 1f
                onPick(n)
            }
        }
        sv.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.removeCallbacks(settle)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    last = -1
                    v.postDelayed(settle, 60)
                }
            }
            false
        }
        sv.post { sv.scrollTo(0, cur * ih) }
        return sv
    }

    // onOpen(true) = a panel opened, onOpen(false) = it was closed by the user
    private fun dateField(start: Long, accent: () -> Int, fixed: Boolean = false, lblW: Int = dp(60), onOpen: (Boolean) -> Unit): DateField {
        val today = dayStart(System.currentTimeMillis())
        val yesterday = shiftDay(today, -1)
        val st = Calendar.getInstance().apply { timeInMillis = start }
        var day = dayStart(start)
        var hh = st.get(Calendar.HOUR_OF_DAY)
        var mi = st.get(Calendar.MINUTE)
        var touched = false     // false = nothing was changed, the entry gets the exact time of saving
        var panel = 0           // 0 = closed, 1 = calendar, 2 = time wheels
        val mon = Calendar.getInstance()   // month shown in the calendar

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(rowLabel("Date", 0), lp(lblW, WRAP))
        val cDate = chipView("", true)
        val cTime = chipView("", true)
        row.addView(cDate, lp(WRAP, WRAP).apply { setMargins(0, 0, dp(6), 0) })
        row.addView(cTime, lp(WRAP, WRAP))
        col.addView(row, lp(MATCH, WRAP))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(10), 0, 0)
        }
        col.addView(body, lp(MATCH, WRAP))

        fun dateText(): String {
            if (day == today) return s("Today")
            if (day == yesterday) return s("Yesterday")
            val y1 = Calendar.getInstance().get(Calendar.YEAR)
            val y2 = Calendar.getInstance().apply { timeInMillis = day }.get(Calendar.YEAR)
            return SimpleDateFormat(if (y1 == y2) "d MMM" else "d MMM yyyy", loc()).format(Date(day))
        }

        fun look() {
            val c = accent()
            cDate.text = dateText()
            cTime.text = String.format(Locale.US, "%02d:%02d", hh, mi)
            listOf(cDate, cTime).forEachIndexed { n, ch ->
                val on = panel == n + 1
                ch.setTextColor(if (on) c else TEXT)
                ch.background = box(if (on) BG else KEY, if (on) c else 0)
            }
        }

        fun close() {
            if (panel == 0) return
            panel = 0
            body.visibility = View.GONE
            body.removeAllViews()
            look()
        }

        fun pickDay(t: Long) {
            day = t
            touched = true
            close()
            onOpen(false)
        }

        fun buildCalendar() {
            body.removeAllViews()
            val c = accent()
            val nowC = Calendar.getInstance()
            val nowKey = nowC.get(Calendar.YEAR) * 12 + nowC.get(Calendar.MONTH)
            val key = mon.get(Calendar.YEAR) * 12 + mon.get(Calendar.MONTH)

            // header:  <  October 2026  >
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun arrow(rot: Float, d: Int, ok: Boolean): View {
                val b = FrameLayout(this)
                b.addView(chev(SUB, rot), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
                if (ok) {
                    b.setOnClickListener { mon.add(Calendar.MONTH, d); buildCalendar() }
                    pressFx(b, 0.88f)
                } else {
                    b.alpha = 0.25f
                }
                return b
            }
            head.addView(arrow(90f, -1, true), lp(dp(40), dp(36)))
            head.addView(
                tv(SimpleDateFormat("MMMM yyyy", loc()).format(mon.time), 14f, TEXT, true, true)
                    .apply { gravity = Gravity.CENTER },
                lp(0, WRAP, 1f)
            )
            head.addView(arrow(-90f, 1, key < nowKey), lp(dp(40), dp(36)))
            body.addView(head, lp(MATCH, WRAP))

            // weekday letters (week starts on Monday)
            val wd = if (lang == "tr") arrayOf("Pt", "Sa", "Ça", "Pe", "Cu", "Ct", "Pz")
            else arrayOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")
            val wr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (w in wd) wr.addView(tv(w, 11f, SUB, false, true).apply { gravity = Gravity.CENTER }, lp(0, dp(26), 1f))
            body.addView(wr, lp(MATCH, WRAP))

            // days (future days can't be picked)
            val first = (mon.get(Calendar.DAY_OF_WEEK) + 5) % 7
            val dim = mon.getActualMaximum(Calendar.DAY_OF_MONTH)
            val cc = Calendar.getInstance()
            var d = 1 - first
            while (d <= dim) {
                val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for (i in 0 until 7) {
                    val holder = FrameLayout(this)
                    if (d in 1..dim) {
                        cc.timeInMillis = mon.timeInMillis
                        cc.add(Calendar.DAY_OF_MONTH, d - 1)
                        val t = dayStart(cc.timeInMillis)
                        val on = t == day
                        val future = t > today
                        val cell = tv(d.toString(), 14f, if (on) BG else if (future) BORDER else TEXT, on, true).apply {
                            gravity = Gravity.CENTER
                            if (on) {
                                background = GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(c)
                                }
                            } else if (t == today) {
                                background = GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(0)
                                    setStroke(dp(1), SUB)
                                }
                            }
                        }
                        if (!future) {
                            holder.setOnClickListener { pickDay(t) }
                            pressFx(holder, 0.9f)
                        }
                        holder.addView(cell, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
                    }
                    line.addView(holder, lp(0, dp(38), 1f))
                    d++
                }
                body.addView(line, lp(MATCH, WRAP))
            }
        }

        fun buildTime() {
            body.removeAllViews()
            val c = accent()
            val ih = dp(40)
            val host = FrameLayout(this)
            host.addView(
                View(this).apply { background = box(KEY) },
                FrameLayout.LayoutParams(MATCH, ih, Gravity.CENTER_VERTICAL).apply { setMargins(dp(40), 0, dp(40), 0) }
            )
            val wr = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            wr.addView(wheel(24, hh, c) { hh = it; touched = true; look() }, lp(dp(72), 3 * ih))
            wr.addView(tv(":", 22f, TEXT, true, true).apply { gravity = Gravity.CENTER }, lp(dp(16), 3 * ih))
            wr.addView(wheel(60, mi, c) { mi = it; touched = true; look() }, lp(dp(72), 3 * ih))
            host.addView(wr, FrameLayout.LayoutParams(MATCH, 3 * ih))
            body.addView(host, lp(MATCH, WRAP))
            val done = tv("Done", 14f, BG, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(28), dp(10), dp(28), dp(10))
                background = tap(c)
                setOnClickListener { close(); onOpen(false) }
            }
            pressFx(done, 0.96f)
            body.addView(done, lp(WRAP, WRAP).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, dp(8), 0, 0) })
        }

        fun show(p: Int) {
            val was = panel
            panel = p
            body.visibility = View.VISIBLE
            if (p == 1) {
                mon.timeInMillis = day
                mon.set(Calendar.DAY_OF_MONTH, 1)
                buildCalendar()
            } else {
                buildTime()
            }
            look()
            if (was == 0) onOpen(true)
        }

        fun restyle() {
            look()
            if (panel == 1) buildCalendar() else if (panel == 2) buildTime()
        }

        cDate.setOnClickListener { if (panel == 1) { close(); onOpen(false) } else show(1) }
        cTime.setOnClickListener { if (panel == 2) { close(); onOpen(false) } else show(2) }
        look()

        return DateField(
            col,
            {
                if (!touched) {
                    if (fixed) start else System.currentTimeMillis()
                } else {
                    val ref = if (fixed) st else Calendar.getInstance()   // seconds come from the old entry when editing
                    val c = Calendar.getInstance()
                    c.timeInMillis = day
                    c.set(Calendar.HOUR_OF_DAY, hh)
                    c.set(Calendar.MINUTE, mi)
                    c.set(Calendar.SECOND, ref.get(Calendar.SECOND))
                    c.set(Calendar.MILLISECOND, ref.get(Calendar.MILLISECOND))
                    Math.min(c.timeInMillis, System.currentTimeMillis())   // never in the future
                }
            },
            { restyle() },
            { close() }
        )
    }

    // ---------- quick add: Income / Expense / Transfer ----------
    // One sheet for all three kinds. The number pad is open from the first frame and the account is already
    // the active one, so the usual entry is: type the amount -> Save. Kind, category, account and note are optional extras.
    private fun openQuickAdd(startKind: Int, ed: Tx? = null) {
        val f = frame ?: return
        if (sheet != null) return

        // accounts offered here: template-only ones are left out (unless the entry being edited already uses one)
        val qa = accs.filter { !it.tplOnly || (ed != null && ed.to < 0 && it.id == ed.acc) }
        val qt = accs.toList()   // Transfer: tüm hesaplar

        var kind = startKind                                      // 0 = Income, 1 = Expense, 2 = Transfer
        val buf = StringBuilder(if (ed == null) "" else raw(Math.abs(ed.amt)))
        var acc1 = ed?.acc ?: active                                         // Income / Expense: the account. Transfer: "from"
        var acc2 = if (ed != null && ed.to >= 0) ed.to else (qt.firstOrNull { it.id != acc1 }?.id ?: -1)   // Transfer: "to"
        var padOn = true                                          // true = number pad, false = Android keyboard
        var cat = if (ed != null && ed.cat.isNotEmpty() && catName(ed.cat) != null) ed.cat else ""                                              // chosen category id ("" = none)
        var editing: Cat? = null                                  // own category being renamed / deleted (null = making a new one)

        // width left for chips next to the 60dp label column
        val buf2 = StringBuilder(if (ed != null && ed.to >= 0 && ed.amt2 >= 0.0) raw(ed.amt2) else "")   // Transfer: what arrives (only used when the units differ)
        var curBuf = 1   // which amount the number pad types into

        // true while a Transfer is between accounts that hold different units (e.g. ₺ -> gold)
        fun mixed(): Boolean {
            if (kind != 2) return false
            val a = accOf(acc1) ?: return false
            val b = accOf(acc2) ?: return false
            return unitKey(a) != unitKey(b)
        }

        // label column width: 60dp on normal font scale, grows slightly if large system font needs it
        val lblW = run {
            val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            var w = dp(60)
            for (k in arrayOf("Date", "Category", "Account")) {
                val t = rowLabel(k, 0)
                t.measure(spec, spec)
                if (t.measuredWidth + dp(4) > w) w = t.measuredWidth + dp(4)
            }
            w.coerceAtMost(dp(96))
        }
        val avail = screenW() - dp(36) - lblW - dp(8)

        fun kc(k: Int): Int = when (k) {
            0 -> ACCENT
            1 -> DANGER
            else -> PURPLE
        }

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { closeSheet() }
        }
        val sh = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(16))
            background = sheetBg()
            isClickable = true
            isFocusableInTouchMode = true
        }

        // handle
        sh.addView(
            View(this).apply { background = box(BORDER) },
            lp(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(12)) }
        )

        if (ed != null) sh.addView(tv("Edit Transaction", 18f, TEXT, true).apply { setPadding(dp(2), 0, 0, dp(10)) })

        // kind switch: Income | Expense | Transfer
        val segs = ArrayList<TextView>()
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = box(BG)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val kindNames = arrayOf("Income", "Expense", "Transfer")
        for (k in 0..2) {
            val t = tv(kindNames[k], 14f, SUB, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(10), dp(6), dp(10))
            }
            pressFx(t, 0.96f)
            segs.add(t)
            seg.addView(t, lp(0, WRAP, 1f))
        }
        sh.addView(seg, lp(MATCH, WRAP))

        // date + time, right above the amount (the field itself is created further down, once showPad / toAmount exist)
        val dateHost = LinearLayout(this)
        sh.addView(dateHost, lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })

        // amount
        val amtBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val amtTv = tv("0", 34f, SUB, true)
        amtBox.addView(amtTv, lp(0, WRAP, 1f))
        sh.addView(amtBox, lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })

        // Transfer between different units: second amount box (what arrives)
        val amtLbl1 = tv("Sent", 12f, SUB).apply {
            visibility = View.GONE
            setPadding(0, 0, dp(10), 0)
        }
        amtBox.addView(amtLbl1, 0, lp(WRAP, WRAP))
        val amtBox2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            visibility = View.GONE
        }
        amtBox2.addView(tv("Received", 12f, SUB).apply { setPadding(0, 0, dp(10), 0) }, lp(WRAP, WRAP))
        val amtTv2 = tv("0", 34f, SUB, true)
        amtBox2.addView(amtTv2, lp(0, WRAP, 1f))
        sh.addView(amtBox2, lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) })

        val err = tv("", 12f, DANGER).apply {
            setPadding(dp(2), dp(8), 0, 0)
            visibility = View.GONE
        }
        sh.addView(err)

        // category (Income / Expense): chips wrap onto as many rows as needed + a small inline editor for own categories
        var catChips = ArrayList<TextView>()
        var catIds = ArrayList<String>()
        val catFlow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val catInput = EditText(this).apply {
            hint = s("Category name")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(18))
            textSize = 14f
            typeface = fontReg
            setTextColor(TEXT)
            setHintTextColor(SUB)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = box(BG, BORDER)
        }
        val catDel = tv("Delete", 13f, DANGER, true).apply {
            setPadding(dp(12), dp(10), dp(8), dp(10))
            visibility = View.GONE
        }
        val catOk = tv("Add", 13f, BG, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
        }
        pressFx(catOk, 0.96f)
        val catEdit = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        catEdit.addView(catInput, lp(0, WRAP, 1f))
        catEdit.addView(catOk, lp(WRAP, WRAP).apply { setMargins(dp(4), 0, 0, 0) })
        catEdit.addView(catDel, lp(WRAP, WRAP))
        val catHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        catHost.addView(catFlow, lp(MATCH, WRAP))
        catHost.addView(catEdit, lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) })
        val rowCat = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowCat.addView(rowLabel("Category", 7), lp(lblW, WRAP))
        rowCat.addView(catHost, lp(0, WRAP, 1f))
        sh.addView(rowCat, lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })

        // account: Income / Expense = all chips visible (max 2 rows), Transfer = From / To rows
        val chipsAcc = ArrayList<TextView>()
        for (a in qa) chipsAcc.add(chipView(a.name, true))
        val accView = accRowsView(chipsAcc, avail)
        val hsAcc = accView as? HorizontalScrollView
        val rowAcc = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowAcc.addView(rowLabel("Account", 7), lp(lblW, WRAP))
        rowAcc.addView(accView, lp(0, WRAP, 1f))
        sh.addView(rowAcc, lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })

        // Transfer visual card-to-card flow ([Left Card] ---> [Right Card] + collapsible inline picker tray), built lazily
        val trayChips = ArrayList<TextView>()
        var hsTray: HorizontalScrollView? = null
        var xferBuilt = false
        var xferPickSide = 0   // 0 = closed, 1 = picking left (source), 2 = picking right (destination)
        var xferTray: LinearLayout? = null
        var xferLeftCard: LinearLayout? = null
        var xferRightCard: LinearLayout? = null
        var xferLeftName: TextView? = null
        var xferLeftBal: TextView? = null
        var xferLeftChev: ImageView? = null
        var xferRightName: TextView? = null
        var xferRightBal: TextView? = null
        var xferRightChev: ImageView? = null
        var xferArrowBtn: FrameLayout? = null
        val xferHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            visibility = View.GONE
        }
        sh.addView(xferHost, lp(MATCH, WRAP))

        val hint2 = tv("Transfer needs two accounts", 13f, SUB).apply {
            setPadding(dp(2), dp(14), 0, dp(4))
            visibility = View.GONE
        }
        sh.addView(hint2)

        // note (optional)
        val noteEt = EditText(this).apply {
            hint = s("Note (optional)")
            if (ed != null) setText(ed.label)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(24))
            textSize = 15f
            typeface = fontReg
            setTextColor(TEXT)
            setHintTextColor(SUB)
            setPadding(dp(14), dp(11), dp(14), dp(11))
        }
        sh.addView(noteEt, lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })

        // number pad
        val pad = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val keyViews = ArrayList<Pair<String, TextView>>()
        val keyRows = listOf(
            listOf("7", "8", "9"),
            listOf("4", "5", "6"),
            listOf("1", "2", "3"),
            listOf(".", "0", "←")
        )
        for (rw in keyRows) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in rw) {
                val key = tv(if (k == "." && lang == "tr") "," else k, 22f, TEXT, true, user = true).apply {
                    gravity = Gravity.CENTER
                    background = tap(KEY)
                }
                pressFx(key, 0.94f)
                keyViews.add(Pair(k, key))
                line.addView(key, lp(0, dp(46), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            pad.addView(line)
        }
        sh.addView(pad)

        // buttons
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val cancelBtn = tv("Cancel", 16f, SUB, true).apply {
            gravity = Gravity.CENTER
            background = tap(KEY)
            setOnClickListener { closeSheet() }
        }
        pressFx(cancelBtn, 0.97f)
        btns.addView(cancelBtn, lp(0, dp(52), 1f).apply { setMargins(0, 0, dp(8), 0) })
        val saveBtn = tv("Save", 16f, BG, true).apply { gravity = Gravity.CENTER }
        pressFx(saveBtn, 0.97f)
        btns.addView(saveBtn, lp(0, dp(52), 1.5f))
        sh.addView(btns)

        // ----- behavior (order matters: a local function can only use the ones above it) -----

        fun frames() {
            val c = kc(kind)
            amtBox.background = box(BG, if (padOn && (curBuf == 1 || !mixed())) c else BORDER)
            amtBox2.background = box(BG, if (padOn && curBuf == 2 && mixed()) c else BORDER)
            noteEt.background = box(BG, if (noteEt.hasFocus()) c else BORDER)
            catInput.background = box(BG, if (catInput.hasFocus()) c else BORDER)
        }

        fun showPad(on: Boolean) {
            padOn = on
            pad.visibility = if (on) View.VISIBLE else View.GONE
            frames()
        }

        fun toAmount() {
            hideKb()
            sh.requestFocus()
            showPad(true)
        }

        // date + time: while a panel (calendar / time wheels) is open the number pad steps aside
        val dateF = dateField(ed?.t ?: System.currentTimeMillis(), { kc(kind) }, ed != null, lblW) { opened ->
            if (opened) { hideKb(); sh.requestFocus(); showPad(false) } else toAmount()
        }
        dateHost.addView(dateF.view)

        fun styleChips(chips: List<TextView>, list: List<Acc>, sel: Int, c: Int) {
            chips.forEachIndexed { n, chip ->
                val on = list[n].id == sel
                chip.setTextColor(if (on) c else SUB)
                chip.background = box(if (on) BG else KEY, if (on) c else 0)
            }
        }

        fun styleCats() {
            val c = kc(kind)
            catChips.forEachIndexed { n, chip ->
                val on = catIds[n] == cat
                chip.setTextColor(if (on) c else SUB)
                chip.background = box(if (on) BG else KEY, if (on) c else 0)
            }
        }

        fun closeCatEdit() {
            if (catEdit.visibility != View.VISIBLE) return
            editing = null
            catInput.setText("")
            catEdit.visibility = View.GONE
            toAmount()
        }

        fun openCatEdit(target: Cat?) {
            editing = target
            catInput.setText(target?.let { cn(it) } ?: "")
            catInput.setSelection(catInput.text.length)
            catDel.visibility = if (target != null) View.VISIBLE else View.GONE
            catOk.text = s(if (target != null) "Save" else "Add")
            catEdit.visibility = View.VISIBLE
            catInput.requestFocus()
            catInput.postDelayed({
                getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(catInput, InputMethodManager.SHOW_IMPLICIT)
            }, 120)
        }

        // (re)builds the category chips for the current kind
        fun fillCats() {
            catFlow.removeAllViews()
            if (kind == 2) return
            val chips = ArrayList<TextView>()
            val ids = ArrayList<String>()
            for (c in cats) {
                if (c.kind != kind) continue
                val chip = chipView(cn(c), true)
                chip.isHapticFeedbackEnabled = false
                chip.setOnLongClickListener { buzz(); openCatEdit(c); true }   // hold = rename / delete
                chips.add(chip)
                ids.add(c.id)
            }
            chips.forEachIndexed { n, chip ->
                chip.setOnClickListener {
                    cat = if (cat == ids[n]) "" else ids[n]                       // tap again = no category
                    closeCatEdit()
                    styleCats()
                }
            }
            val plus = chipView("+ New", false)
            plus.background = box(BG, BORDER)
            plus.setOnClickListener {
                if (catEdit.visibility == View.VISIBLE && editing == null) closeCatEdit() else openCatEdit(null)
            }
            catChips = chips
            catIds = ids
            val all = ArrayList<View>(chips)
            all.add(plus)
            catFlow.addView(rowsView(packRows(all, avail)))
            styleCats()
        }

        // creates / renames an own category (or picks the one with the same name) and closes the editor
        fun commitCat() {
            val nm = catInput.text.toString().trim()
            val target = editing
            if (nm.isNotEmpty()) {
                var same: String? = null
                for (c in cats) if (c.kind == kind && c.id != target?.id && cn(c).equals(nm, true)) same = c.id
                if (same != null) {
                    cat = same
                } else if (target != null) {
                    if (nm != cn(target)) { target.name = nm; invalidateCats() }
                    saveCfg()
                } else {
                    val nc = Cat("c_" + UUID.randomUUID().toString().substring(0, 8), nm, kind)
                    cats.add(nc)
                    invalidateCats()
                    saveCfg()
                    cat = nc.id
                }
            }
            closeCatEdit()
            fillCats()
        }

        // only the amount text (called on every key press)
        fun amount() {
            val raw = buf.toString()
            val v = raw.toDoubleOrNull() ?: 0.0
            val sign = if (kind == 2 || v == 0.0) "" else if (kind == 1) "-" else "+"
            amtTv.text = moneyA(accOf(acc1), sign, grp(raw))
            val mx = mixed()
            if (!mx) curBuf = 1
            amtLbl1.visibility = if (mx) View.VISIBLE else View.GONE
            amtBox2.visibility = if (mx) View.VISIBLE else View.GONE
            if (mx) {
                amtTv2.text = moneyA(accOf(acc2), "", grp(buf2.toString()))
                amtTv2.setTextColor(if (buf2.isEmpty()) SUB else kc(kind))
            }
            amtTv.setTextColor(if (buf.isEmpty()) SUB else kc(kind))
            err.visibility = View.GONE
        }

        lateinit var paintFn: () -> Unit

        fun xferArrowView(): View = object : View(this@MainActivity) {
            private val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x24A78BFA
                style = Paint.Style.FILL
            }
            private val rimP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x66A78BFA
                style = Paint.Style.STROKE
                strokeWidth = dp(1).toFloat()
            }
            private val arrowP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = PURPLE
                style = Paint.Style.STROKE
                strokeWidth = 2.3f * resources.displayMetrics.density
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            private val path = Path()
            private var cx = 0f
            private var cy = 0f
            private var rad = 0f

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                val den = resources.displayMetrics.density
                cx = w * 0.5f
                cy = h * 0.5f
                rad = Math.min(w, h) * 0.5f - dp(1)
                path.reset()
                // clean left-to-right shaft + arrowhead
                path.moveTo(cx - 7.5f * den, cy)
                path.lineTo(cx + 6.8f * den, cy)
                path.moveTo(cx + 1.8f * den, cy - 5.0f * den)
                path.lineTo(cx + 7.2f * den, cy)
                path.lineTo(cx + 1.8f * den, cy + 5.0f * den)
            }

            override fun onDraw(c: Canvas) {
                if (rad <= 0f) return
                c.drawCircle(cx, cy, rad, bgP)
                c.drawCircle(cx, cy, rad - dp(1) * 0.5f, rimP)
                c.drawPath(path, arrowP)
            }
        }

        fun closeXferTray() {
            if (xferPickSide == 0) return
            xferPickSide = 0
            xferTray?.visibility = View.GONE
            xferLeftChev?.animate()?.rotation(0f)?.setDuration(150L)?.setInterpolator(easeIO)?.start()
            xferRightChev?.animate()?.rotation(0f)?.setDuration(150L)?.setInterpolator(easeIO)?.start()
        }

        fun styleXferCard(
            card: LinearLayout, nameTv: TextView, balTv: TextView, chevIv: ImageView,
            acc: Acc?, bal: Double, picking: Boolean
        ) {
            val lk = if (acc != null) lookOf(acc.color, acc.img) else Look(null, false, false, TEXT, SUB)
            val bmp = lk.bmp
            val stroke = if (picking) PURPLE else BORDER
            val plainFill = wDarkFill()
            val baseBg = when {
                bmp != null -> imgBg(bmp, if (picking) PURPLE else 0)
                acc != null && acc.color != 0 -> fancy(acc.color, if (picking) PURPLE else 0)
                else -> tap(plainFill, stroke)
            }
            val fAlpha = when {
                lk.light -> 0.28f
                bmp != null -> 0.40f
                acc != null && acc.color != 0 -> 0.46f
                else -> 0.28f
            }
            card.background = withWinterOverlay(baseBg, frostAlpha = fAlpha, drawRim = !picking)
            if (bmp != null) {
                card.clipToOutline = true
                card.outlineProvider = roundOutline
            } else {
                card.clipToOutline = false
            }
            nameTv.text = acc?.name ?: "—"
            nameTv.setTextColor(lk.tc)
            balTv.text = if (acc != null) fmtA(acc, bal) else ""
            balTv.setTextColor(lk.sub)
            val maxW = ((screenW() - dp(36) - dp(46)) / 2 - dp(24)).coerceAtLeast(dp(64))
            fitText(balTv, 12.5f, 10f, maxW)
            chevIv.setColorFilter(lk.sub)
            chevIv.visibility = if (qt.size >= 3) View.VISIBLE else View.GONE
        }

        fun syncXferUi() {
            if (!xferBuilt) return
            val bals = balMap()
            val a1 = accOf(acc1)
            val a2 = accOf(acc2)
            xferLeftCard?.let {
                styleXferCard(it, xferLeftName!!, xferLeftBal!!, xferLeftChev!!, a1, bals[acc1] ?: 0.0, xferPickSide == 1)
            }
            xferRightCard?.let {
                styleXferCard(it, xferRightName!!, xferRightBal!!, xferRightChev!!, a2, bals[acc2] ?: 0.0, xferPickSide == 2)
            }
            xferLeftChev?.animate()?.rotation(if (xferPickSide == 1) 180f else 0f)?.setDuration(150L)?.setInterpolator(easeIO)?.start()
            xferRightChev?.animate()?.rotation(if (xferPickSide == 2) 180f else 0f)?.setDuration(150L)?.setInterpolator(easeIO)?.start()
            val tray = xferTray ?: return
            if (xferPickSide == 0 || qt.size < 3) {
                tray.visibility = View.GONE
            } else {
                tray.visibility = View.VISIBLE
                val selId = if (xferPickSide == 1) acc1 else acc2
                val oppId = if (xferPickSide == 1) acc2 else acc1
                trayChips.forEachIndexed { n, chip ->
                    val id = qt[n].id
                    val on = id == selId
                    val opp = id == oppId
                    chip.setTextColor(if (on) PURPLE else if (opp) 0xFF6B6B73.toInt() else TEXT)
                    chip.background = box(if (on) BG else KEY, if (on) PURPLE else 0)
                    chip.alpha = if (opp) 0.72f else 1f
                }
            }
        }

        fun swapXferAccounts() {
            val tmp = acc1
            acc1 = acc2
            acc2 = tmp
            closeXferTray()
            xferArrowBtn?.let { ab ->
                ab.animate().cancel()
                ab.animate().translationX(dp(5).toFloat()).setDuration(75L).setInterpolator(easeOut).withEndAction {
                    ab.animate().translationX(0f).setDuration(110L).setInterpolator(ease).start()
                }.start()
            }
            paintFn()
        }

        fun ensureXferRows() {
            if (xferBuilt || qt.size < 2) return
            xferBuilt = true

            fun makeCard(side: Int): LinearLayout {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(72)
                    setPadding(dp(13), dp(11), dp(11), dp(11))
                }
                val top = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val nm = tv("", 15f, TEXT, true, true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                val ch = chev(SUB, 0f).apply { alpha = 0.78f }
                top.addView(nm, lp(0, WRAP, 1f).apply { setMargins(0, 0, dp(4), 0) })
                top.addView(ch, lp(dp(14), dp(14)))
                val bl = tv("", 12.5f, SUB, false, true).apply {
                    setPadding(0, dp(3), 0, 0)
                }
                card.addView(top, lp(MATCH, WRAP))
                card.addView(bl, lp(MATCH, WRAP))
                card.setOnClickListener {
                    dateF.close()
                    if (qt.size == 2) {
                        swapXferAccounts()
                    } else {
                        xferPickSide = if (xferPickSide == side) 0 else side
                        syncXferUi()
                        if (xferPickSide != 0) {
                            val selId = if (xferPickSide == 1) acc1 else acc2
                            val h = hsTray
                            val idx = qt.indexOfFirst { it.id == selId }
                            if (h != null && idx >= 0) h.post { h.scrollTo(Math.max(0, trayChips[idx].left - dp(40)), 0) }
                        }
                    }
                }
                pressFx(card, 0.96f)
                if (side == 1) {
                    xferLeftCard = card
                    xferLeftName = nm
                    xferLeftBal = bl
                    xferLeftChev = ch
                } else {
                    xferRightCard = card
                    xferRightName = nm
                    xferRightBal = bl
                    xferRightChev = ch
                }
                return card
            }

            val pairRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
            }
            val leftCard = makeCard(1)
            val rightCard = makeCard(2)

            val arrowBtn = FrameLayout(this).apply {
                setOnClickListener {
                    dateF.close()
                    swapXferAccounts()
                }
            }
            arrowBtn.addView(xferArrowView(), FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            pressFx(arrowBtn, 0.86f)
            xferArrowBtn = arrowBtn

            pairRow.addView(leftCard, lp(0, WRAP, 1f))
            pairRow.addView(arrowBtn, lp(dp(44), dp(48)).apply { setMargins(dp(2), 0, dp(2), 0) })
            pairRow.addView(rightCard, lp(0, WRAP, 1f))
            xferHost.addView(pairRow, lp(MATCH, WRAP).apply { setMargins(0, dp(10), 0, 0) })

            if (qt.size >= 3) {
                for (a in qt) trayChips.add(chipView(a.name, true))
                val trayAvail = screenW() - dp(36) - dp(20)
                val trayView = accRowsView(trayChips, trayAvail, maxRows = 4)
                hsTray = trayView as? HorizontalScrollView
                val tray = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = GradientDrawable().apply {
                        setColor(wDarkFill())
                        cornerRadius = dp(14).toFloat()
                        setStroke(dp(1), 0x44A78BFA)
                    }
                    visibility = View.GONE
                }
                tray.addView(trayView, lp(MATCH, WRAP))
                trayChips.forEachIndexed { n, chip ->
                    chip.setOnClickListener {
                        val id = qt[n].id
                        if (xferPickSide == 1) {
                            if (id == acc2) acc2 = acc1
                            acc1 = id
                        } else if (xferPickSide == 2) {
                            if (id == acc1) acc1 = acc2
                            acc2 = id
                        }
                        xferPickSide = 0
                        paintFn()
                    }
                }
                xferTray = tray
                xferHost.addView(tray, lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) })
            }
        }

        // everything that depends on the kind or on the chosen accounts
        fun paint() {
            val c = kc(kind)
            val two = qt.size >= 2
            // Transfer'den Income/Expense'e geçerken seçili hesap template-only ise normal bir hesaba dön
            if (kind != 2 && qa.none { it.id == acc1 }) acc1 = qa.firstOrNull()?.id ?: acc1
            if (kind == 2 && two && (acc2 == acc1 || accOf(acc2) == null)) {
                acc2 = qt.firstOrNull { it.id != acc1 }?.id ?: -1
            }
            segs.forEachIndexed { k, t ->
                t.setTextColor(if (k == kind) BG else SUB)
                t.background = if (k == kind) box(kc(k)) else null
            }
            rowCat.visibility = if (kind == 2) View.GONE else View.VISIBLE
            rowAcc.visibility = if (kind == 2) View.GONE else View.VISIBLE
            if (kind == 2 && two) {
                ensureXferRows()
                xferHost.visibility = View.VISIBLE
                syncXferUi()
            } else {
                closeXferTray()
                xferHost.visibility = View.GONE
                styleChips(chipsAcc, qa, acc1, c)
            }
            hint2.visibility = if (kind == 2 && !two) View.VISIBLE else View.GONE
            saveBtn.background = tap(c)
            catOk.background = tap(c)
            dateF.restyle()
            frames()
            amount()
        }
        paintFn = { paint() }

        // scroll a sideways-scrolling chip row so the selected account is visible
        fun reveal(hs: HorizontalScrollView?, chips: List<TextView>, list: List<Acc>, sel: Int) {
            val h = hs ?: return
            val n = list.indexOfFirst { it.id == sel }
            if (n < 0) return
            h.post { h.scrollTo(Math.max(0, chips[n].left - dp(40)), 0) }
        }

        fun revealRows() {
            if (kind != 2) {
                reveal(hsAcc, chipsAcc, qa, acc1)
            }
        }

        // ----- listeners -----
        segs.forEachIndexed { k, t ->
            t.setOnClickListener {
                if (kind != k) {
                    closeCatEdit()
                    kind = k
                    cat = ""
                    paint()
                    fillCats()
                    revealRows()
                }
            }
        }
        chipsAcc.forEachIndexed { n, chip ->
            chip.setOnClickListener { acc1 = qa[n].id; paint() }
        }
        for ((k, key) in keyViews) {
            key.setOnClickListener { val two = curBuf == 2 && mixed(); press(if (two) buf2 else buf, k, decOf(if (two) acc2 else acc1)); amount() }
            if (k == "←") key.setOnLongClickListener { (if (curBuf == 2 && mixed()) buf2 else buf).setLength(0); amount(); true }
        }
        noteEt.setOnFocusChangeListener { _, has -> if (has) { dateF.close(); closeXferTray(); syncXferUi(); showPad(false) } else frames() }
        noteEt.setOnEditorActionListener { _, _, _ -> toAmount(); true }
        catInput.setOnFocusChangeListener { _, has -> if (has) showPad(false) else frames() }
        catInput.setOnEditorActionListener { _, _, _ -> commitCat(); true }
        catOk.setOnClickListener { commitCat() }
        val doDelCat: () -> Unit = {
            val target = editing
            if (target != null) {
                cats.remove(target)
                invalidateCats()
                tpls.forEach { if (it.cat == target.id) it.cat = "" }
                if (cat == target.id) cat = ""
                saveCfg()
            }
            closeCatEdit()
            fillCats()
        }
        catDel.setOnClickListener {
            val target = editing
            if (target != null) {
                ensureAllTxLoaded()
                // no transaction uses this category: delete right away, no question
                if (txs.none { it.cat == target.id }) doDelCat()
                else openConfirmOver("Delete category?", catDelMsg(target), "Delete") { doDelCat() }
            }
        }
        amtBox.setOnClickListener { dateF.close(); closeXferTray(); syncXferUi(); curBuf = 1; toAmount() }
        amtBox2.setOnClickListener { dateF.close(); closeXferTray(); syncXferUi(); curBuf = 2; toAmount() }

        saveBtn.setOnClickListener {
            if (catEdit.visibility == View.VISIBLE) commitCat()      // a category typed but not added yet still counts
            val v = rnd(accOf(acc1), buf.toString().toDoubleOrNull() ?: 0.0)        // 0 is allowed on purpose
            val v2 = if (mixed()) rnd(accOf(acc2), buf2.toString().toDoubleOrNull() ?: 0.0) else -1.0        // 0 is allowed on purpose
            if (kind == 2 && (qt.size < 2 || acc1 == acc2 || accOf(acc1) == null || accOf(acc2) == null)) {
                err.text = s("Transfer needs two accounts")
                err.visibility = View.VISIBLE
                return@setOnClickListener
            }
            if (buf.isEmpty() || (mixed() && buf2.isEmpty())) {
                err.text = s("Enter an amount")
                err.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val note = noteEt.text.toString().trim()
            val picked = cat
            val whenMs = dateF.time()
            closeSheet()
            var ok = false
            if (ed == null) {
                ok = when (kind) {
                    0 -> addTx(note, v, acc1, -1, picked, whenMs)
                    1 -> addTx(note, if (v == 0.0) 0.0 else -v, acc1, -1, picked, whenMs)
                    else -> addTx(note, v, acc1, acc2, "", whenMs, amt2 = v2)
                }
            } else {
                val amt = if (kind == 1 && v != 0.0) -v else v
                val nw = Tx(ed.id, whenMs, acc1, note, amt, if (kind == 2) acc2 else -1, if (kind == 2) "" else picked, ed.tpl, if (kind == 2) v2 else -1.0)
                if (updateTx(nw)) {
                    ensureAllTxLoaded()
                    val i = txs.indexOfFirst { it.id == ed.id }
                    if (i >= 0) txs[i] = nw
                    invalidateTx()
                    saveBootCache()
                    ok = true
                } else if (!cfgCorrupt) {
                    snack("Couldn't save entry")
                }
            }
            if (ok) {
                buzz()
                render()
                playSuccess(if (kind == 2) PURPLE else ACCENT, closeAfter = false)
            } else {
                render()
            }
        }

        // ----- show it -----
        val scroller = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(sh)
        }
        scrim.addView(scroller, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        scrim.alpha = 0f
        scroller.translationY = dp(48).toFloat()
        f.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        sheet = scrim
        sheetContent = sh
        sheetBasePadB = dp(16)
        applySheetInsets()
        scrim.animate().alpha(1f).setDuration(DUR).setInterpolator(ease).start()
        scroller.animate().translationY(0f).setDuration(DUR + 60L).setInterpolator(ease).start()

        paint()
        fillCats()
        toAmount()
        revealRows()
    }

    // ---------- account picker ----------
    private fun openAccountPicker() {
        val f = frame ?: return
        if (sheet != null) return

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { closeSheet() }
        }
        val sh = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(20))
            background = sheetBg()
            isClickable = true // taps on the sheet must not close the scrim
        }

        // handle
        sh.addView(
            View(this).apply { background = box(BORDER) },
            lp(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(12)) }
        )

        sh.addView(tv("Select Account", 18f, TEXT, true).apply { setPadding(dp(2), 0, 0, dp(8)) })

        val bals = balMap()
        for (a in accs.filter { it.plain }) {
            val r = accRow(a, bals[a.id] ?: 0.0, a.id == active, BG, dp(64), 10, 17f, false)
            r.setOnClickListener {
                active = a.id
                saveCfg(true)
                render() // render() also closes the sheet, we stay on the Templates screen
            }
            pressFx(r, 0.98f)
            sh.addView(r, lp(MATCH, WRAP).apply { setMargins(0, dp(4), 0, dp(4)) })
        }

        val sv = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(sh)
        }
        scrim.addView(sv, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        f.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        sheet = scrim
        sheetContent = sh
        sheetBasePadB = dp(20)
        applySheetInsets()
    }

    // ---------- confirm sheet ----------
    private fun openConfirm(
        title: String, msg: String, okLabel: String,
        cancelLabel: String = "Cancel", okColor: Int = DANGER, delaySec: Int = 0,
        confirmDelaySec: Int = 0,
        onOk: () -> Unit
    ) {
        val f = frame ?: return
        if (sheet != null) return

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { closeSheet() }
        }
        val sh = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(20))
            background = sheetBg()
            isClickable = true
        }
        sh.addView(
            View(this).apply { background = box(BORDER) },
            lp(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(12)) }
        )
        sh.addView(tv(title, 18f, TEXT, true).apply { setPadding(dp(2), 0, 0, dp(6)) })
        sh.addView(tv(msg, 14f, SUB).apply { setPadding(dp(2), 0, dp(2), dp(14)) })

        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cancelBtn = tv(cancelLabel, 16f, SUB, true).apply {
            gravity = Gravity.CENTER
            background = tap(KEY)
            setOnClickListener { closeSheet() }
        }
        pressFx(cancelBtn, 0.97f)
        btns.addView(cancelBtn, lp(0, dp(52), 1f).apply { setMargins(0, 0, dp(8), 0) })
        val okBtn = tv(okLabel, 16f, BG, true).apply {
            gravity = Gravity.CENTER
            background = tap(okColor)
        }
        fun startCountdown(label: String, secs: Int) {
            var left = secs
            okBtn.isEnabled = false
            okBtn.alpha = 0.4f
            okBtn.text = "$label ($left)"
            val tick = object : Runnable {
                override fun run() {
                    if (sheet !== scrim) return      // the sheet was closed meanwhile
                    left--
                    if (left > 0) {
                        okBtn.text = "$label ($left)"
                        okBtn.postDelayed(this, 1000)
                    } else {
                        okBtn.text = label
                        okBtn.isEnabled = true
                        okBtn.animate().alpha(1f).setDuration(DUR).setInterpolator(ease).start()
                    }
                }
            }
            okBtn.postDelayed(tick, 1000)
        }
        var armed = confirmDelaySec <= 0
        okBtn.setOnClickListener {
            if (!armed) {
                armed = true
                startCountdown(s(okLabel) + "?", confirmDelaySec)
                return@setOnClickListener
            }
            closeSheet()
            onOk()
        }
        pressFx(okBtn, 0.97f)
        btns.addView(okBtn, lp(0, dp(52), 1.5f))
        sh.addView(btns)

        // countdown: the button stays disabled (and shows the seconds left) until the time is up
        if (delaySec > 0) startCountdown(s(okLabel), delaySec)

        val sv = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(sh)
        }
        scrim.addView(sv, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        f.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        sheet = scrim
        sheetContent = sh
        sheetBasePadB = dp(20)
        applySheetInsets()
    }

    // ---------- editors ----------

    private fun openAccEditor(a: Acc) {
        val cur = balOf(a)
        val st = Style(a.color, a.img)
        val origImg = a.img
        val ao = AccOpts(a.tplOnly, a.sav, a.unit, a.pas, a.pas && a.tplOnly)
        // the last normal active account can't be hidden or made passive
        val canOpt = !a.plain || accs.any { it !== a && it.plain }
        openEditor(
            title = if (a.sav) "Edit Savings Account" else if (a.pas) "Edit Passive Account" else "Edit Account",
            nameHint = if (a.sav) "Account name (e.g. Gold, Dollar, Bitcoin)" else if (a.pas) "Account name (e.g. Arcade, Meal card)" else "Account name",
            name = a.name,
            amountLabel = "Current balance",
            amount = cur,
            negLabel = "Negative",
            posLabel = "Positive",
            startOnName = false,
            requireName = false,
            requireAmount = false,
            // the last remaining account can't be deleted
            onDelete = if (canDelete(a)) ({ requestDeleteAccount(a) }) else null,
            style = st,
            defaultNeg = false,
            accOpts = if (canOpt) ao else null
        ) { nm, v, _ ->
            if (nm.isNotEmpty()) a.name = nm
            if (canOpt) {
                a.tplOnly = ao.hide
                if (a.sav) a.unit = ao.unit.trim() else a.pas = ao.pas
            }
            a.open = rnd(a, v - (cur - a.open))
            if (!a.plain && active == a.id) active = (accs.firstOrNull { it.plain } ?: accs[0]).id
            // old photo is no longer used -> free the file
            if (origImg != null && origImg != st.img) deleteImg(origImg)
            a.color = st.color
            a.img = st.img
            invalidateAccs()
            saveCfg()
            render()
        }
    }

    // kind: 0 = active account, 1 = passive account, 2 = savings account
    private fun openNewAccount(kind: Int) {
        val sav = kind == 2
        val pas = kind == 1
        val st = Style(0, null)
        // passive & savings accounts start hidden from Income & Expense (can still be turned off in Options)
        val ao = AccOpts(sav || pas, sav, "", pas, pas)
        openEditor(
            title = when (kind) { 2 -> "New Savings Account"; 1 -> "New Passive Account"; else -> "New Account" },
            nameHint = when (kind) {
                2 -> "Account name (e.g. Gold, Dollar, Bitcoin)"
                1 -> "Account name (e.g. Arcade, Meal card)"
                else -> "Account name"
            },
            name = "",
            amountLabel = "Starting balance",
            amount = null,
            negLabel = "Negative",
            posLabel = "Positive",
            startOnName = true,
            requireName = false,
            requireAmount = false,
            onDelete = null,
            style = st,
            defaultNeg = false,
            accOpts = ao
        ) { nm, v, _ ->
            val id = nid++
            accs.add(
                Acc(
                    id, if (nm.isEmpty()) newAccName(kind) else nm, if (sav) r8(v) else r2(v),
                    st.color, st.img, ao.hide, sav, if (sav) ao.unit.trim() else "", if (sav) false else ao.pas
                )
            )
            invalidateAccs()
            saveCfg()
            render()
        }
    }

    // Template 1, Template 2 ... (skip = index of the template being edited, -1 for new)
    private fun untitled(skip: Int): String {
        val used = tpls.filterIndexed { i, _ -> i != skip }.map { it.label }.toSet()
        val p = s("Template")
        var n = 1
        while ("$p $n" in used) n++
        return "$p $n"
    }

    private fun openTplEditor(idx: Int) {
        val isNew = idx < 0
        val old = if (isNew) null else tpls[idx]
        val oldLabel = old?.label ?: ""   // transactions made with this template carry this name
        val oldCat = old?.cat ?: ""
        val st = if (old == null) Style(0, null) else Style(old.color, old.img)
        val origImg = old?.img
        // [0] = "Ask amount on tap" switch, [1] = Expense (true) / Income (false), filled in when saving
        val askRef = booleanArrayOf(old != null && old.ask != 0, true)
        val catRef = arrayOf(old?.cat ?: "")
        // a special template keeps only a suggested amount (always positive); its sign comes from its kind
        val startAmt: Double? =
            if (old == null) null
            else if (old.ask == 0) old.amt
            else if (old.amt == 0.0) null
            else if (old.ask == 1) -old.amt
            else old.amt
        val oldCatKind = cats.firstOrNull { it.id == oldCat }?.kind
        val defNeg = when {
            old == null -> true
            old.ask != 0 -> old.ask != 2
            oldCatKind != null -> oldCatKind == 1
            else -> true
        }
        openEditor(
            title = if (old == null) "New Template" else "Edit Template",
            nameHint = "Name",
            name = old?.label ?: "",
            amountLabel = "Amount",
            amount = startAmt,
            negLabel = "Expense",
            posLabel = "Income",
            startOnName = isNew,
            requireName = false,
            requireAmount = false,
            onDelete = old?.let { t -> { deleteTpl(t) } },
            delTwoTap = old != null && tplTxCount(old) > 0,
            accSel = if (old == null) -1 else old.acc.let { if (accOf(it) != null) it else -1 },
            style = st,
            defaultNeg = defNeg,
            askRef = askRef,
            catRef = catRef
        ) { nm0, v, a ->
            val nm = if (nm0.isEmpty()) untitled(idx) else nm0
            val ask = if (askRef[0]) (if (askRef[1]) 1 else 2) else 0
            val amt = if (ask != 0) Math.abs(v) else if (v == 0.0) 0.0 else v
            // old photo is no longer used -> free the file
            if (origImg != null && origImg != st.img) deleteImg(origImg)
            if (isNew) {
                tpls.add(Tpl(nm, amt, a, st.color, st.img, ask, catRef[0]))
            } else {
                val e = tpls[idx]
                e.label = nm
                e.amt = amt
                e.acc = a
                e.color = st.color
                e.img = st.img
                e.ask = ask
                e.cat = catRef[0]
            }
            saveCfg()
            render()
            // render() comes first: it closes any open sheet, so the question must open after it
            if (!isNew && catRef[0] != oldCat) tpls.getOrNull(idx)?.let { offerRecat(it, oldLabel, catRef[0]) }
        }
    }

    private fun press(buf: StringBuilder, k: String, dec: Int = 2) {
        when (k) {
            "←" -> if (buf.isNotEmpty()) buf.setLength(buf.length - 1)
            "." -> if (buf.indexOf(".") < 0) {
                if (buf.isEmpty()) buf.append("0")
                buf.append(".")
            }
            else -> {
                val dot = buf.indexOf(".")
                if (dot >= 0) {
                    if (buf.length - dot - 1 >= dec) return
                } else if (buf.length >= 9) return
                if (buf.toString() == "0") buf.setLength(0)
                buf.append(k)
            }
        }
    }

    // ---------- special template: asks for the amount on every tap ----------
    private fun openAskAmount(t: Tpl) {
        val f = frame ?: return
        if (sheet != null) return
        val expense = t.ask == 1
        val accs = this.accs.filter { !it.sav }   // a template can't charge a savings account (hidden accounts are fine)
        val c = if (expense) DANGER else ACCENT
        var accId = accOf(t.acc)?.id ?: activeAcc().id   // starts as the template's account, can be changed in the sheet
        val buf = StringBuilder(if (t.amt > 0.0) raw(t.amt) else "")

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { closeSheet() }
        }
        val sh = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(16))
            background = sheetBg()
            isClickable = true
        }
        sh.addView(
            View(this).apply { background = box(BORDER) },
            lp(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(12)) }
        )
        sh.addView(tv(t.label, 18f, TEXT, true, user = true).apply { setPadding(dp(2), 0, 0, dp(10)) })

        // account: tap a chip to charge another account just for this entry
        if (accs.size > 1) {
            val chips = ArrayList<TextView>()
            val inner = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun styleChips() {
                chips.forEachIndexed { n, chip ->
                    val on = accs[n].id == accId
                    chip.setTextColor(if (on) c else SUB)
                    chip.background = box(if (on) BG else KEY, if (on) c else 0)
                }
            }
            accs.forEach { a ->
                val chip = chipView(a.name, true)
                chip.setOnClickListener { accId = a.id; styleChips() }
                chips.add(chip)
                inner.addView(chip, lp(WRAP, WRAP).apply { setMargins(0, 0, dp(6), 0) })
            }
            val hs = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(inner)
            }
            sh.addView(hs, lp(MATCH, WRAP).apply { setMargins(0, 0, 0, dp(10)) })
            styleChips()
            val sel = accs.indexOfFirst { it.id == accId }
            if (sel > 0) hs.post { hs.scrollTo(Math.max(0, chips[sel].left - dp(40)), 0) }
        } else {
            sh.addView(tv(accs[0].name, 12f, SUB, false, true).apply { setPadding(dp(2), 0, 0, dp(10)) })
        }

        val amtBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = box(BG, c)
        }
        val amtTv = tv("0", 34f, SUB, true)
        amtBox.addView(amtTv, lp(0, WRAP, 1f))
        sh.addView(amtBox, lp(MATCH, WRAP))

        val err = tv("", 12f, DANGER).apply {
            setPadding(dp(2), dp(8), 0, 0)
            visibility = View.GONE
        }
        sh.addView(err)

        fun refresh() {
            val txt = buf.toString()
            val v = txt.toDoubleOrNull() ?: 0.0
            val sign = if (v == 0.0) "" else if (expense) "-" else "+"
            amtTv.text = money(sign, grp(txt))
            amtTv.setTextColor(if (buf.isEmpty()) SUB else c)
            err.visibility = View.GONE
        }

        val pad = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val keyRows = listOf(
            listOf("7", "8", "9"),
            listOf("4", "5", "6"),
            listOf("1", "2", "3"),
            listOf(".", "0", "←")
        )
        for (rw in keyRows) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in rw) {
                val key = tv(if (k == "." && lang == "tr") "," else k, 22f, TEXT, true, user = true).apply {
                    gravity = Gravity.CENTER
                    background = tap(KEY)
                    setOnClickListener { press(buf, k); refresh() }
                    if (k == "←") setOnLongClickListener { buf.setLength(0); refresh(); true }
                }
                pressFx(key, 0.94f)
                line.addView(key, lp(0, dp(50), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            pad.addView(line)
        }
        sh.addView(pad)

        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val cancelBtn = tv("Cancel", 16f, SUB, true).apply {
            gravity = Gravity.CENTER
            background = tap(KEY)
            setOnClickListener { closeSheet() }
        }
        pressFx(cancelBtn, 0.97f)
        btns.addView(cancelBtn, lp(0, dp(52), 1f).apply { setMargins(0, 0, dp(8), 0) })
        val saveBtn = tv("Save", 16f, BG, true).apply {
            gravity = Gravity.CENTER
            background = tap(c)
            setOnClickListener {
                if (buf.isEmpty()) {
                    err.text = s("Enter an amount")
                    err.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                val v = r2(buf.toString().toDoubleOrNull() ?: 0.0)
                closeSheet()
                if (addTx(t.label, if (expense && v != 0.0) -v else v, accId, -1, t.cat, tpl = t.id)) {
                    buzz()
                    render()
                    playSuccess(ACCENT, closeAfter = autoClose)
                }
            }
        }
        pressFx(saveBtn, 0.97f)
        btns.addView(saveBtn, lp(0, dp(52), 1.5f))
        sh.addView(btns)

        val scroller = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(sh)
        }
        scrim.addView(scroller, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        scrim.alpha = 0f
        scroller.translationY = dp(48).toFloat()
        f.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        sheet = scrim
        sheetContent = sh
        sheetBasePadB = dp(16)
        applySheetInsets()
        scrim.animate().alpha(1f).setDuration(DUR).setInterpolator(ease).start()
        scroller.animate().translationY(0f).setDuration(DUR + 60L).setInterpolator(ease).start()
        refresh()
    }

    private var over: View? = null

    private fun closeOver() {
        hideKb()
        over?.let { (it.parent as? ViewGroup)?.removeView(it) }
        over = null
        overContent = null
    }

    // same look as openConfirm, but it opens above a sheet that is already open (the category editor)
    private fun openConfirmOver(title: String, msg: String, okLabel: String, onOk: () -> Unit) {
        val f = frame ?: return
        if (over != null) return
        hideKb()
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { closeOver() }
        }
        val sh = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(20))
            background = sheetBg()
            isClickable = true
        }
        sh.addView(
            View(this).apply { background = box(BORDER) },
            lp(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(12)) }
        )
        sh.addView(tv(title, 18f, TEXT, true).apply { setPadding(dp(2), 0, 0, dp(6)) })
        sh.addView(tv(msg, 14f, SUB).apply { setPadding(dp(2), 0, dp(2), dp(14)) })
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cancelBtn = tv("Cancel", 16f, SUB, true).apply {
            gravity = Gravity.CENTER
            background = tap(KEY)
            setOnClickListener { closeOver() }
        }
        pressFx(cancelBtn, 0.97f)
        btns.addView(cancelBtn, lp(0, dp(52), 1f).apply { setMargins(0, 0, dp(8), 0) })
        val okBtn = tv(okLabel, 16f, BG, true).apply {
            gravity = Gravity.CENTER
            background = tap(DANGER)
            setOnClickListener {
                closeOver()
                onOk()
            }
        }
        pressFx(okBtn, 0.97f)
        btns.addView(okBtn, lp(0, dp(52), 1.5f))
        sh.addView(btns)
        scrim.addView(sh, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        f.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        over = scrim
        overContent = sh
        overBasePadB = dp(20)
        applySheetInsets()
    }
    // small sheet above the template editor: template options (for now only "Ask amount on tap")
    private fun openOptionsOver(askRef: BooleanArray, onChange: () -> Unit) {
        val f = frame ?: return
        if (over != null) return
        hideKb()
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { closeOver() }
        }
        val sh = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(20))
            background = sheetBg()
            isClickable = true
        }
        sh.addView(
            View(this).apply { background = box(BORDER) },
            lp(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(12)) }
        )
        sh.addView(tv("Options", 18f, TEXT, true).apply { setPadding(dp(2), 0, 0, dp(10)) })

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(12), dp(12))
            background = box(BG, BORDER)
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv("Ask amount on tap", 14f, TEXT, true))
        col.addView(tv("Type the price every time, e.g. coffee or cigarettes", 12f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
        row.addView(col, lp(0, WRAP, 1f))
        row.addView(toggle(askRef[0]) { askRef[0] = it; onChange() }, lp(dp(50), dp(28)))
        sh.addView(row, lp(MATCH, WRAP))

        val done = tv("Done", 16f, BG, true).apply {
            gravity = Gravity.CENTER
            background = tap(ACCENT)
            setOnClickListener { closeOver() }
        }
        pressFx(done, 0.97f)
        sh.addView(done, lp(MATCH, dp(52)).apply { setMargins(0, dp(14), 0, 0) })

        scrim.addView(sh, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        f.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        over = scrim
        overContent = sh
        overBasePadB = dp(20)
        applySheetInsets()

        scrim.alpha = 0f
        sh.translationY = dp(40).toFloat()
        scrim.animate().alpha(1f).setDuration(DUR).setInterpolator(ease).start()
        sh.animate().translationY(0f).setDuration(DUR + 60L).setInterpolator(ease).start()
    }
    // small sheet above the account editor: Exclude from Total Balance (non-savings) + Hide from Income & Expense
    private fun openAccOptionsOver(o: AccOpts, onChange: () -> Unit) {
        val f = frame ?: return
        if (over != null) return
        hideKb()
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { closeOver() }
        }
        val sh = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(20))
            background = sheetBg()
            isClickable = true
        }
        sh.addView(
            View(this).apply { background = box(BORDER) },
            lp(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(12)) }
        )
        sh.addView(tv("Options", 18f, TEXT, true).apply { setPadding(dp(2), 0, 0, dp(10)) })

        fun row(title: String, sub: String, sw: View): LinearLayout {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(12), dp(12))
                background = box(BG, BORDER)
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(tv(title, 14f, TEXT, true))
            col.addView(tv(sub, 12f, SUB).apply { setPadding(0, dp(2), dp(8), 0) })
            r.addView(col, lp(0, WRAP, 1f))
            r.addView(sw, lp(dp(50), dp(28)))
            return r
        }

        val hideSw = switchCtl(o.hide) { on ->
            o.hide = on
            o.auto = false
            onChange()
        }
        if (!o.sav) {
            val pasSw = switchCtl(o.pas) { on ->
                o.pas = on
                if (on && !o.hide) {
                    // passive accounts start hidden from Income & Expense automatically (user can still turn off)
                    o.hide = true
                    o.auto = true
                    hideSw.set(true)
                } else if (!on && o.auto) {
                    o.hide = false
                    o.auto = false
                    hideSw.set(false)
                }
                onChange()
            }
            sh.addView(
                row("Passive account", "Excluded from Total Balance (e.g. arcade or meal card)", pasSw.view),
                lp(MATCH, WRAP)
            )
        }
        sh.addView(
            row("Hide from Income & Expense", "Still available in Transfer", hideSw.view),
            lp(MATCH, WRAP).apply { setMargins(0, if (o.sav) 0 else dp(8), 0, 0) }
        )

        val done = tv("Done", 16f, BG, true).apply {
            gravity = Gravity.CENTER
            background = tap(ACCENT)
            setOnClickListener { closeOver() }
        }
        pressFx(done, 0.97f)
        sh.addView(done, lp(MATCH, dp(52)).apply { setMargins(0, dp(14), 0, 0) })

        scrim.addView(sh, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        f.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        over = scrim
        overContent = sh
        overBasePadB = dp(20)
        applySheetInsets()

        scrim.alpha = 0f
        sh.translationY = dp(40).toFloat()
        scrim.animate().alpha(1f).setDuration(DUR).setInterpolator(ease).start()
        sh.animate().translationY(0f).setDuration(DUR + 60L).setInterpolator(ease).start()
    }

    private fun closeSheet() {
        closeOver()
        hideKb()
        onSheetClose?.invoke()
        onSheetClose = null
        sheet?.let { (it.parent as? ViewGroup)?.removeView(it) }
        sheet = null
        sheetContent = null
    }

    // Bottom sheet: name (Android keyboard) + amount (in-app numpad)
    private fun openEditor(
        title: String,
        nameHint: String,
        name: String,
        amountLabel: String,
        amount: Double?,
        negLabel: String,
        posLabel: String,
        startOnName: Boolean,
        requireName: Boolean,
        requireAmount: Boolean,
        onDelete: (() -> Unit)?,
        delTwoTap: Boolean = false,
        accSel: Int? = null,
        style: Style? = null,
        defaultNeg: Boolean = true,
        accOpts: AccOpts? = null,
        askRef: BooleanArray? = null,
        catRef: Array<String>? = null,
        onSave: (String, Double, Int) -> Unit
    ) {
        val f = frame ?: return
        if (sheet != null) return

        var neg = if (amount == null || amount == 0.0) defaultNeg else amount < 0
        val buf = StringBuilder(if (amount == null) "" else raw(Math.abs(amount)))
        var pick = accSel ?: -1   // -1 = follow the active account

        // images picked while this editor is open; the ones that don't end up saved get deleted on close
        var saved = false
        val picked = ArrayList<String>()
        if (style != null) {
            onSheetClose = {
                picked.forEach { if (!(saved && it == style.img)) deleteImg(it) }
            }
        }

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xB3000000.toInt())
            setOnClickListener { closeSheet() }
        }
        val sh = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(16))
            background = sheetBg()
            isClickable = true
            isFocusableInTouchMode = true
        }

        // handle
        sh.addView(
            View(this).apply { background = box(BORDER) },
            lp(dp(40), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(12)) }
        )

        // title row
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(tv(title, 18f, TEXT, true), lp(0, WRAP, 1f))
        if (onDelete != null) {
            val delBtn = tv("Delete", 14f, DANGER, true).apply {
                setPadding(dp(12), dp(8), dp(4), dp(8))
            }
            var armed = !delTwoTap
            delBtn.setOnClickListener {
                if (!armed) {
                    armed = true
                    delBtn.text = s("Delete") + "?"
                    delBtn.setPadding(dp(12), dp(6), dp(12), dp(6))
                    delBtn.background = GradientDrawable().apply {
                        setColor(0x2E991B1B)
                        cornerRadius = dp(12).toFloat()
                    }
                } else {
                    closeSheet()
                    onDelete()
                }
            }
            head.addView(delBtn)
        }
        sh.addView(head)

        // name
        sh.addView(tv("Name", 12f, SUB).apply { setPadding(dp(2), dp(12), 0, dp(4)) })
        val nameEt = EditText(this).apply {
            hint = s(nameHint)
            setText(name)
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_NEXT
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(24))
            textSize = 17f
            typeface = fontReg
            setTextColor(TEXT)
            setHintTextColor(SUB)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        sh.addView(nameEt, lp(MATCH, WRAP))

        // unit (savings accounts only)
        val unitEt: EditText? = if (accOpts != null && accOpts.sav) {
            sh.addView(tv("Unit", 12f, SUB).apply { setPadding(dp(2), dp(12), 0, dp(4)) })
            EditText(this).apply {
                hint = s("Unit (e.g. gram, USD, BTC)")
                setText(accOpts.unit)
                setSelection(text.length)
                inputType = InputType.TYPE_CLASS_TEXT
                imeOptions = EditorInfo.IME_ACTION_NEXT
                filters = arrayOf<InputFilter>(InputFilter.LengthFilter(10))
                textSize = 17f
                typeface = fontReg
                setTextColor(TEXT)
                setHintTextColor(SUB)
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }.also { sh.addView(it, lp(MATCH, WRAP)) }
        } else null

        // amount
        val amtLabelTv = tv(amountLabel, 12f, SUB).apply { setPadding(dp(2), dp(12), 0, dp(4)) }
        if (askRef != null && askRef[0]) amtLabelTv.text = s("Default amount (optional)")
        sh.addView(amtLabelTv)
        val amtBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(8), dp(8))
        }
        val amtTv = tv("0", 26f, SUB, true)
        amtBox.addView(amtTv, lp(0, WRAP, 1f))
        val segNeg = tv(negLabel, 13f, SUB, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val segPos = tv(posLabel, 13f, SUB, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = box(CARD)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        seg.addView(segNeg)
        seg.addView(segPos)
        amtBox.addView(seg)
        sh.addView(amtBox, lp(MATCH, WRAP))

        // account chips: only shown in the template editor (chipIds holds the account id of each chip, -1 = active)
        val chips = ArrayList<TextView>()
        val chipIds = ArrayList<Int>()
        fun styleChips() {
            chips.forEachIndexed { n, c ->
                val on = chipIds[n] == pick
                c.setTextColor(if (on) ACCENT else SUB)
                c.background = box(if (on) BG else KEY, if (on) ACCENT else 0)
            }
        }
        if (accSel != null) {
            sh.addView(tv("Charged from", 12f, SUB).apply { setPadding(dp(2), dp(12), 0, dp(4)) })
            val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val opts = ArrayList<Pair<Int, String>>()
            opts.add(Pair(-1, s("Active account")))
            for (a in accs) if (!a.sav) opts.add(Pair(a.id, a.name))
            for (o in opts) {
                val id = o.first
                val chip = tv(o.second, 13f, SUB, true, user = true).apply {
                    setPadding(dp(14), dp(9), dp(14), dp(9))
                    setOnClickListener { pick = id; styleChips() }
                }
                pressFx(chip, 0.96f)
                chips.add(chip)
                chipIds.add(id)
                chipRow.addView(chip, lp(WRAP, WRAP).apply { setMargins(0, 0, dp(6), 0) })
            }
            val hs = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(chipRow)
            }
            sh.addView(hs, lp(MATCH, WRAP))
            styleChips()
            val sel = chipIds.indexOf(pick)
            if (sel > 0) hs.post { hs.scrollTo(Math.max(0, chips[sel].left - dp(40)), 0) }
        }

        // category (templates only)
        val catFlow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val catInput = EditText(this).apply {
            hint = s("Category name")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf<InputFilter>(InputFilter.LengthFilter(18))
            textSize = 14f
            typeface = fontReg
            setTextColor(TEXT)
            setHintTextColor(SUB)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = box(BG, BORDER)
        }
        val catDel = tv("Delete", 13f, DANGER, true).apply {
            setPadding(dp(12), dp(10), dp(8), dp(10))
            visibility = View.GONE
        }
        val catOk = tv("Add", 13f, BG, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
        }
        pressFx(catOk, 0.96f)
        val catEdit = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        catEdit.addView(catInput, lp(0, WRAP, 1f))
        catEdit.addView(catOk, lp(WRAP, WRAP).apply { setMargins(dp(4), 0, 0, 0) })
        catEdit.addView(catDel, lp(WRAP, WRAP))
        var catCommit: () -> Unit = {}
        var onKind: () -> Unit = {}
        if (catRef != null) {
            sh.addView(tv("Category", 12f, SUB).apply { setPadding(dp(2), dp(12), 0, dp(4)) })
            val catHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            catHost.addView(catFlow, lp(MATCH, WRAP))
            catHost.addView(catEdit, lp(MATCH, WRAP).apply { setMargins(0, dp(8), 0, 0) })
            sh.addView(catHost, lp(MATCH, WRAP))
        }

        // look: card color or photo (templates and accounts). Color and photo exclude each other.
        if (style != null) {
            val dots = ArrayList<Pair<Int, View>>()
            val moreDots = ArrayList<View>()
            val moreH = dp(40) * (MORE.size / 8)
            val startOpen = style.img == null && style.color != 0 && style.color !in POPULAR
            var more = startOpen

            val imgBtn = tv("", 13f, SUB, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), 0, dp(10), 0)
            }

            fun swatchBg(col: Int, on: Boolean): Drawable = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                if (col == 0) intArrayOf(0xFF222226.toInt(), 0xFF141416.toInt())
                else intArrayOf(shade(col, 0.12f), shade(col, -0.16f))
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), if (on) TEXT else if (col == 0) BORDER else 0)
            }

            fun isOn(col: Int) = style.img == null && style.color == col

            fun styleLook() {
                for ((col, dot) in dots) {
                    val on = isOn(col)
                    dot.background = swatchBg(col, on)
                    val sc = if (on) 1.12f else 1f
                    dot.animate().scaleX(sc).scaleY(sc).setStartDelay(0L).setDuration(DUR).setInterpolator(ease).start()
                }
                val has = style.img != null
                imgBtn.text = s(if (has) "Image ✓" else "Image")
                imgBtn.setTextColor(if (has) ACCENT else SUB)
                imgBtn.background = box(if (has) BG else KEY, if (has) ACCENT else 0)
            }

            fun dotCell(col: Int, into: ArrayList<View>?, size: Int): View {
                val dot = tv(if (col == 0) "×" else "", 14f, SUB, true).apply { gravity = Gravity.CENTER }
                dots.add(Pair(col, dot))
                into?.add(dot)
                val holder = FrameLayout(this).apply {
                    addView(dot, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
                    setOnClickListener { style.color = col; style.img = null; styleLook() }
                }
                pressFx(holder, 0.88f)
                return holder
            }

            val lookLbl = tv("Look", 12f, SUB).apply {
                maxLines = 1
                setPadding(dp(2), 0, dp(10), 0)
            }
            imgBtn.maxLines = 1
            // Measure label + longest button state ("Image ✓") so color dots shrink slightly only on narrow/large-font screens
            val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            lookLbl.measure(spec, spec)
            imgBtn.text = s("Image ✓")
            imgBtn.measure(spec, spec)
            val rowW = screenW() - dp(36)
            val slotW = (rowW - lookLbl.measuredWidth - imgBtn.measuredWidth - dp(6)) / 8
            val dotSz = Math.min(dp(24), Math.max(dp(16), slotW - dp(3)))
            val moreDotSz = Math.min(dp(30), Math.max(dp(20), rowW / 8 - dp(4)))

            // (>) button
            val arrow = chev(SUB, if (startOpen) 0f else -90f).apply {
                val ap = if (dotSz < dp(22)) dp(3) else dp(4)
                setPadding(ap, ap, ap, ap)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(KEY) }
            }
            val arrowHolder = FrameLayout(this).apply {
                addView(arrow, FrameLayout.LayoutParams(dotSz, dotSz, Gravity.CENTER))
            }
            pressFx(arrowHolder, 0.88f)

            val lookRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            lookRow.addView(lookLbl, lp(WRAP, WRAP))
            lookRow.addView(imgBtn, lp(WRAP, dp(30)).apply { setMargins(0, 0, dp(6), 0) })
            lookRow.addView(dotCell(0, null, dotSz), lp(0, dp(36), 1f))
            for (c in POPULAR) lookRow.addView(dotCell(c, null, dotSz), lp(0, dp(36), 1f))
            lookRow.addView(arrowHolder, lp(0, dp(36), 1f))
            sh.addView(lookRow, lp(MATCH, WRAP).apply { setMargins(0, dp(12), 0, 0) })

            val morePanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            for (r in 0 until MORE.size / 8) {
                val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for (i in 0 until 8) line.addView(dotCell(MORE[r * 8 + i], moreDots, moreDotSz), lp(0, dp(40), 1f))
                morePanel.addView(line)
            }
            val moreHost = FrameLayout(this).apply { clipChildren = true }
            moreHost.addView(morePanel, FrameLayout.LayoutParams(MATCH, moreH))
            sh.addView(moreHost, lp(MATCH, if (startOpen) moreH else 0))
            if (!startOpen) moreDots.forEach { it.alpha = 0f }

            arrowHolder.setOnClickListener {
                more = !more
                ValueAnimator.ofInt(moreHost.layoutParams.height, if (more) moreH else 0).apply {
                    duration = 260L
                    interpolator = easeIO
                    addUpdateListener {
                        val p = moreHost.layoutParams
                        p.height = it.animatedValue as Int
                        moreHost.layoutParams = p
                    }
                    start()
                }
                arrow.animate().rotation(if (more) 0f else -90f).setDuration(240L).setInterpolator(easeIO).start()
                moreDots.forEachIndexed { i, d ->
                    d.animate().cancel()
                    if (more) {
                        val ts = if (isOn(MORE[i])) 1.12f else 1f
                        d.alpha = 0f
                        d.scaleX = 0.4f
                        d.scaleY = 0.4f
                        d.animate().alpha(1f).scaleX(ts).scaleY(ts)
                            .setStartDelay(60L + i * 14L).setDuration(220L).setInterpolator(pop).start()
                    } else {
                        d.animate().alpha(0f).setStartDelay(0L).setDuration(120L).setInterpolator(ease).start()
                    }
                }
            }

            imgBtn.setOnClickListener {
                pickImage { fileName ->
                    if (fileName != null) {
                        picked.add(fileName)
                        style.img = fileName
                        style.color = 0
                        styleLook()
                    }
                }
            }
            pressFx(imgBtn, 0.96f)
            styleLook()
        }

        // templates only: "Options" button in the header (left of Delete). It holds the "Ask amount on tap" switch.
        if (askRef != null) {
            val optBtn = tv("Options", 14f, SUB, true).apply {
                setPadding(dp(12), dp(8), dp(4), dp(8))
            }
            fun paintOpt() { optBtn.setTextColor(if (askRef[0]) ACCENT else SUB) }
            optBtn.setOnClickListener {
                openOptionsOver(askRef) {
                    amtLabelTv.text = s(if (askRef[0]) "Default amount (optional)" else amountLabel)
                    paintOpt()
                }
            }
            paintOpt()
            head.addView(optBtn, 1)    // title is child 0, so this lands right before Delete
        }

        // accounts only: "Options" button in the header (Exclude from Total Balance, Hide from Income & Expense)
        if (accOpts != null) {
            val optBtn = tv("Options", 14f, SUB, true).apply {
                setPadding(dp(12), dp(8), dp(4), dp(8))
            }
            fun paintOpt() { optBtn.setTextColor(if (accOpts.hide || accOpts.pas) ACCENT else SUB) }
            optBtn.setOnClickListener {
                openAccOptionsOver(accOpts) { paintOpt() }
            }
            paintOpt()
            head.addView(optBtn, 1)    // title is child 0, so this lands right before Delete
        }

        val err = tv("", 12f, DANGER).apply {
            setPadding(dp(2), dp(8), 0, 0)
            visibility = View.GONE
        }
        sh.addView(err)

        // numpad
        val pad = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }

        fun refresh() {
            val v = buf.toString().toDoubleOrNull() ?: 0.0
            val empty = buf.isEmpty()
            val sign = if (neg && v != 0.0) "-" else ""
            amtTv.text = moneyS(accOpts != null && accOpts.sav, accOpts?.unit?.trim() ?: "", sign, grp(buf.toString()))
            amtTv.setTextColor(if (empty) SUB else if (neg) DANGER else ACCENT)
            segNeg.setTextColor(if (neg) BG else SUB)
            segPos.setTextColor(if (!neg) BG else SUB)
            segNeg.background = if (neg) box(DANGER) else null
            segPos.background = if (!neg) box(ACCENT) else null
            err.visibility = View.GONE
        }

        val rows = listOf(
            listOf("7", "8", "9"),
            listOf("4", "5", "6"),
            listOf("1", "2", "3"),
            listOf(".", "0", "←")
        )
        for (rw in rows) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in rw) {
                val key = tv(if (k == "." && lang == "tr") "," else k, 22f, TEXT, true, user = true).apply {
                    gravity = Gravity.CENTER
                    background = tap(KEY)
                    setOnClickListener { press(buf, k, if (accOpts != null && accOpts.sav) 8 else 2); refresh() }
                    if (k == "←") setOnLongClickListener { buf.setLength(0); refresh(); true }
                }
                pressFx(key, 0.94f)
                line.addView(key, lp(0, dp(50), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
            }
            pad.addView(line)
        }
        sh.addView(pad)

        // buttons
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val cancelBtn = tv("Cancel", 16f, SUB, true).apply {
            gravity = Gravity.CENTER
            background = tap(KEY)
            setOnClickListener { closeSheet() }
        }
        pressFx(cancelBtn, 0.97f)
        btns.addView(cancelBtn, lp(0, dp(52), 1f).apply { setMargins(0, 0, dp(8), 0) })
        val saveBtn = tv("Save", 16f, BG, true).apply {
            gravity = Gravity.CENTER
            background = tap(ACCENT)
            setOnClickListener {
                if (catRef != null && catEdit.visibility == View.VISIBLE) catCommit()
                val nm = nameEt.text.toString().trim()
                val v = buf.toString().toDoubleOrNull() ?: 0.0
                val msg = when {
                    requireName && nm.isEmpty() -> "Enter a name"
                    requireAmount && v == 0.0 -> "Enter an amount"
                    else -> null
                }
                if (msg != null) {
                    err.text = s(msg)
                    err.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                saved = true
                askRef?.let { it[1] = neg }
                unitEt?.let { accOpts?.unit = it.text.toString().trim() }
                closeSheet()
                onSave(nm, if (neg) -v else v, pick)
            }
        }
        pressFx(saveBtn, 0.97f)
        btns.addView(saveBtn, lp(0, dp(52), 1.5f))
        sh.addView(btns)

        // focus handling: name / unit -> Android keyboard, amount -> in-app numpad
        fun frames() {
            val padVis = pad.visibility == View.VISIBLE
            amtBox.background = box(BG, if (padVis) ACCENT else BORDER)
            nameEt.background = box(BG, if (!padVis && nameEt.hasFocus()) ACCENT else BORDER)
    unitEt?.background = box(BG, if (!padVis && unitEt?.hasFocus() == true) ACCENT else BORDER)
        }

        fun showPad(on: Boolean) {
            pad.visibility = if (on) View.VISIBLE else View.GONE
            frames()
        }

        fun toAmount() {
            hideKb()
            sh.requestFocus()
            showPad(true)
        }

        fun toName() {
            showPad(false)
            nameEt.requestFocus()
            nameEt.postDelayed({
                getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(nameEt, InputMethodManager.SHOW_IMPLICIT)
            }, 150)
        }

        val cr = catRef ?: arrayOf("")
        var catChips = ArrayList<TextView>()
        var catIds = ArrayList<String>()
        var catEditing: Cat? = null
        var shownKind = if (neg) 1 else 0
        val availC = (if (f.width > 0) f.width else resources.displayMetrics.widthPixels) - dp(36)
        fun catKind(): Int = if (neg) 1 else 0
        fun catColor(): Int = if (neg) DANGER else ACCENT

        fun styleCats() {
            val c = catColor()
            catChips.forEachIndexed { n, chip ->
                val on = catIds[n] == cr[0]
                chip.setTextColor(if (on) c else SUB)
                chip.background = box(if (on) BG else KEY, if (on) c else 0)
            }
            catOk.background = tap(c)
        }

        fun closeCatEdit() {
            if (catEdit.visibility != View.VISIBLE) return
            catEditing = null
            catInput.setText("")
            catEdit.visibility = View.GONE
            toAmount()
        }

        fun openCatEdit(target: Cat?) {
            catEditing = target
            catInput.setText(target?.let { cn(it) } ?: "")
            catInput.setSelection(catInput.text.length)
            catDel.visibility = if (target != null) View.VISIBLE else View.GONE
            catOk.text = s(if (target != null) "Save" else "Add")
            catEdit.visibility = View.VISIBLE
            catInput.requestFocus()
            catInput.postDelayed({
                getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(catInput, InputMethodManager.SHOW_IMPLICIT)
            }, 120)
        }

        fun fillCats() {
            catFlow.removeAllViews()
            val list = ArrayList<TextView>()
            val ids = ArrayList<String>()
            val k = catKind()
            for (c in cats) {
                if (c.kind != k) continue
                val chip = chipView(cn(c), true)
                chip.isHapticFeedbackEnabled = false
                chip.setOnLongClickListener { buzz(); openCatEdit(c); true }
                list.add(chip)
                ids.add(c.id)
            }
            list.forEachIndexed { n, chip ->
                chip.setOnClickListener {
                    cr[0] = if (cr[0] == ids[n]) "" else ids[n]
                    closeCatEdit()
                    styleCats()
                }
            }
            val plus = chipView("+ New", false)
            plus.background = box(BG, BORDER)
            plus.setOnClickListener {
                if (catEdit.visibility == View.VISIBLE && catEditing == null) closeCatEdit() else openCatEdit(null)
            }
            catChips = list
            catIds = ids
            if (cr[0].isNotEmpty() && cr[0] !in ids) cr[0] = ""
            val all = ArrayList<View>(list)
            all.add(plus)
            catFlow.addView(rowsView(packRows(all, availC)))
            styleCats()
        }

        fun commitCat() {
            val nm = catInput.text.toString().trim()
            val target = catEditing
            val k = catKind()
            if (nm.isNotEmpty()) {
                var same: String? = null
                for (c in cats) if (c.kind == k && c.id != target?.id && cn(c).equals(nm, true)) same = c.id
                if (same != null) {
                    cr[0] = same
                } else if (target != null) {
                    if (nm != cn(target)) { target.name = nm; invalidateCats() }
                    saveCfg()
                } else {
                    val nc = Cat("c_" + UUID.randomUUID().toString().substring(0, 8), nm, k)
                    cats.add(nc)
                    invalidateCats()
                    saveCfg()
                    cr[0] = nc.id
                }
            }
            closeCatEdit()
            fillCats()
        }

        catInput.setOnFocusChangeListener { _, has ->
            if (has) {
                pad.visibility = View.GONE
                amtBox.background = box(BG, BORDER)
                nameEt.background = box(BG, BORDER)
                catInput.background = box(BG, catColor())
            } else {
                catInput.background = box(BG, BORDER)
            }
        }
        catInput.setOnEditorActionListener { _, _, _ -> commitCat(); true }
        catOk.setOnClickListener { commitCat() }
        val doDelCat: () -> Unit = {
            val target = catEditing
            if (target != null) {
                cats.remove(target)
                invalidateCats()
                tpls.forEach { if (it.cat == target.id) it.cat = "" }
                if (cr[0] == target.id) cr[0] = ""
                saveCfg()
            }
            closeCatEdit()
            fillCats()
        }
        catDel.setOnClickListener {
            val target = catEditing
            if (target != null) {
                ensureAllTxLoaded()
                // no transaction uses this category: delete right away, no question
                if (txs.none { it.cat == target.id }) doDelCat()
                else openConfirmOver("Delete category?", catDelMsg(target), "Delete") { doDelCat() }
            }
        }
        catCommit = { commitCat() }
        onKind = {
            if (catKind() != shownKind) {
                shownKind = catKind()
                closeCatEdit()
                cr[0] = ""
                fillCats()
            }
        }
        if (catRef != null) fillCats()

        nameEt.setOnFocusChangeListener { _, has -> if (has) showPad(false) else frames() }
        nameEt.setOnEditorActionListener { _, _, _ ->
            if (unitEt != null) unitEt.requestFocus() else toAmount()
            true
        }
        unitEt?.apply {
            setOnFocusChangeListener { _, has -> if (has) showPad(false) else frames() }
            setOnEditorActionListener { _, _, _ -> toAmount(); true }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(c: CharSequence?, st: Int, n: Int, a: Int) {}
                override fun onTextChanged(c: CharSequence?, st: Int, b: Int, n: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    accOpts?.unit = e?.toString()?.trim() ?: ""
                    refresh()
                }
            })
        }
        amtBox.setOnClickListener { toAmount() }
        segNeg.setOnClickListener { neg = true; refresh(); onKind(); toAmount() }
        segPos.setOnClickListener { neg = false; refresh(); onKind(); toAmount() }

        val sv = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(sh)
        }
        scrim.addView(sv, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        f.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
        sheet = scrim
        sheetContent = sh
        sheetBasePadB = dp(16)
        applySheetInsets()

        refresh()
        if (startOnName) toName() else toAmount()
    }
}