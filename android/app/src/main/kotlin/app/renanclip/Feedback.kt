package app.renanclip

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.min

internal enum class Outcome { SENT, SAVED, ERROR }

internal class SendResult(val outcome: Outcome, val title: String, val sub: String)

/** Ícone animado: arco girando (enviando) que fecha o anel e desenha ✓, ! ou ✕. Só Canvas, sem bibliotecas. */
internal class StatusView(ctx: Context, private val pal: Pal) : View(ctx) {
    private val stroke = Ui.dp(ctx, 3).toFloat()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = stroke }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val box = RectF()
    private val seg = Path()
    private val full = Path()

    private var outcome: Outcome? = null
    private var spin = 0f
    private var endSpin = 0f
    private var p = 0f
    private val spinner = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 900; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { spin = it.animatedValue as Float; invalidate() }
    }

    private fun colorFor(o: Outcome?) = when (o) {
        Outcome.SENT -> pal.accent
        Outcome.SAVED -> if (pal.dark) 0xFFFFC857.toInt() else 0xFFB26A00.toInt()
        Outcome.ERROR -> pal.danger
        null -> pal.accent
    }

    fun loading() { outcome = null; p = 0f; spinner.start() }

    fun done(o: Outcome) {
        endSpin = spin; outcome = o; spinner.cancel()
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 560; interpolator = LinearInterpolator()
            addUpdateListener { p = it.animatedValue as Float; invalidate() }
            start()
        }
        scaleX = 0.82f; scaleY = 0.82f
        animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(OvershootInterpolator(2.4f)).start()
        if (o == Outcome.ERROR) ObjectAnimator.ofFloat(this, TRANSLATION_X, 0f, -9f, 9f, -6f, 6f, -2f, 0f).setDuration(340).start()
        if (Build.VERSION.SDK_INT >= 30) performHapticFeedback(if (o == Outcome.ERROR) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.CONFIRM)
        else performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun sweepAt(a: Float) = 90f + 120f * (0.5f + 0.5f * kotlin.math.sin(Math.toRadians(a * 2.0)).toFloat())

    private fun ease(t: Float) = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it * it }

    override fun onDraw(c: Canvas) {
        val r = min(width, height) / 2f - stroke
        val cx = width / 2f; val cy = height / 2f
        box.set(cx - r, cy - r, cx + r, cy + r)
        val col = colorFor(outcome)
        paint.color = col
        if (outcome == null) {
            paint.alpha = 46; c.drawOval(box, paint)
            paint.alpha = 255
            c.drawArc(box, spin - 90f, sweepAt(spin), false, paint)
            return
        }
        val ring = ease(p / 0.45f)
        val s0 = endSpin - 90f
        val target = s0 + (((-90f - s0) % 360f) + 360f) % 360f
        val sweep0 = sweepAt(endSpin)
        paint.alpha = 255
        c.drawArc(box, s0 + ring * (target - s0), sweep0 + (360f - sweep0) * ring, false, paint)
        fill.color = col; fill.alpha = (ring * 36).toInt()
        c.drawCircle(cx, cy, r, fill)
        val m = ease((p - 0.35f) / 0.65f)
        if (m <= 0f) return
        val w = r * 2f; val x0 = cx - r; val y0 = cy - r
        when (outcome) {
            Outcome.SENT -> trim(c, m) { moveTo(x0 + w * 0.30f, y0 + w * 0.52f); lineTo(x0 + w * 0.44f, y0 + w * 0.66f); lineTo(x0 + w * 0.72f, y0 + w * 0.36f) }
            Outcome.ERROR -> {
                trim(c, min(1f, m * 2f)) { moveTo(x0 + w * 0.34f, y0 + w * 0.34f); lineTo(x0 + w * 0.66f, y0 + w * 0.66f) }
                if (m > 0.5f) trim(c, (m - 0.5f) * 2f) { moveTo(x0 + w * 0.66f, y0 + w * 0.34f); lineTo(x0 + w * 0.34f, y0 + w * 0.66f) }
            }
            else -> {
                trim(c, min(1f, m * 1.4f)) { moveTo(cx, y0 + w * 0.28f); lineTo(cx, y0 + w * 0.56f) }
                if (m > 0.7f) { fill.alpha = 255; c.drawCircle(cx, y0 + w * 0.72f, stroke * 0.62f * ease((m - 0.7f) / 0.3f), fill) }
            }
        }
    }

    private inline fun trim(c: Canvas, t: Float, build: Path.() -> Unit) {
        full.reset(); full.build()
        seg.reset()
        PathMeasure(full, false).let { it.getSegment(0f, it.length * t.coerceIn(0f, 1f), seg, true) }
        c.drawPath(seg, paint)
    }

    override fun onDetachedFromWindow() { spinner.cancel(); super.onDetachedFromWindow() }
}

/**
 * Cartão de retorno do envio, preso embaixo da tela: entra deslizando, mostra "Enviando…" com o arco girando
 * e vira ✓ / ! / ✕. Fecha sozinho (ou ao toque) e termina a Activity.
 */
internal class FeedbackCard(private val a: Activity) {
    private val pal = Ui.pal(a)
    private val root = FrameLayout(a)
    private val card = LinearLayout(a)
    private val icon = StatusView(a, pal)
    private val title = Ui.label(a, "Enviando…", 15f, pal.text, true)
    private val sub = Ui.label(a, "Para os seus aparelhos", 12f, pal.sub)
    private companion object { const val SENT_MS = 450L; const val READ_MS = 2800L }
    private var closing = false
    private val closeNow = Runnable { close() }

    init {
        card.apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = Ui.rounded(pal.surface, 22, a, pal.line)
            elevation = Ui.dp(a, 10).toFloat()
            minimumWidth = Ui.dp(a, 250)
            setPadding(Ui.dp(a, 18), Ui.dp(a, 14), Ui.dp(a, 22), Ui.dp(a, 14))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            addView(icon, LinearLayout.LayoutParams(Ui.dp(a, 34), Ui.dp(a, 34)))
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(a, 14), 0, 0, 0)
                addView(title); addView(sub)
            })
        }
        root.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = Ui.dp(a, 72); leftMargin = Ui.dp(a, 16); rightMargin = Ui.dp(a, 16)
        })
        root.setOnClickListener { close() }
        a.setContentView(root)
        card.alpha = 0f
        card.translationY = Ui.dp(a, 28).toFloat()
        card.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(DecelerateInterpolator(1.6f)).start()
        icon.loading()
    }

    /** Pode ser chamado de qualquer thread. Mostra o resultado assim que ele existe (antes esperava 400 ms de "Enviando…"). */
    fun finish(r: SendResult) {
        if (gone()) { Rc.toast(a, "${r.title}. ${r.sub}"); return }
        root.post { show(r) }
    }

    private fun show(r: SendResult) {
        if (gone()) { Rc.toast(a, "${r.title}. ${r.sub}"); return }
        icon.done(r.outcome)
        swap(title, r.title); swap(sub, r.sub)
        card.contentDescription = "${r.title}. ${r.sub}"
        // enviado: só o tempo do ✓ (o cartão inteiro ficava 2,1 s); salvo ou erro: tempo para ler
        root.postDelayed(closeNow, if (r.outcome == Outcome.SENT) SENT_MS else READ_MS)
    }

    /** Cartão já fechado (toque, Voltar): o resultado ainda precisa chegar, então vira toast. */
    private fun gone() = closing || a.isFinishing || a.isDestroyed

    private fun swap(v: TextView, s: String) {
        v.animate().alpha(0f).setDuration(90).withEndAction { v.text = s; v.animate().alpha(1f).setDuration(160).start() }.start()
    }

    fun close() {
        if (closing) return
        closing = true
        root.removeCallbacks(closeNow)
        card.animate().alpha(0f).translationY(Ui.dp(a, 20).toFloat()).setDuration(150).setInterpolator(AccelerateInterpolator())
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(an: Animator) { if (!a.isFinishing) a.finish() }
            }).start()
    }

    fun destroy() { root.removeCallbacks(closeNow) }
}
