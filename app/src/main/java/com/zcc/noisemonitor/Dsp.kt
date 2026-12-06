package com.zcc.noisemonitor

import kotlin.math.*

internal fun db(power: Double) = (10 * log10(power.coerceAtLeast(1e-14))).toFloat()
internal fun median(xs: List<Float>): Float {
    val s = xs.sorted()
    return (s[s.size / 2] + s[(s.size - 1) / 2]) / 2
}
internal data class Frame(val hz: Float, val raw: Float, val band: Float, val adjacent: Float,
    val p50: Float, val p150: Float, val p200: Float, val wide: Float, val shape: Float,
    val bins: FloatArray, val clipped: Boolean, val features:Features?=null)
internal data class Reading(val hz: Float, val raw: Float, val filtered: Float, val band: Float,
    val adjacent: Float, val prominence: Float, val p50: Float, val p150: Float, val p200: Float,
    val wide: Float, val flags: String, val sustained: Boolean, val bins: FloatArray)

internal data class Features(val lowPrefix:FloatArray,val high:FloatArray,val tracked:Float,val trackHz:Float,
    val secondary:Float,val bands:FloatArray,val peaks:List<Pair<Float,Float>>,val impulse:Float)
internal class Analyzer(val rate: Int, val n: Int = 32768, val extended:Boolean=false) {
    val hop = if(extended) rate/10 else n/4
    val step = rate.toDouble() / n
    val first = ceil(50 / step).toInt()
    val last = floor(500 / step).toInt()
    private val ring = ShortArray(n)
    private val rev = IntArray(n) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(n)) }
    private val w = DoubleArray(n) { .5 - .5 * cos(2 * PI * it / n) }
    private val coherent = w.sum()
    private val energy = w.sumOf { it * it } * n
    private val ct = DoubleArray(n / 2) { cos(2 * PI * it / n) }
    private val st = DoubleArray(n / 2) { -sin(2 * PI * it / n) }
    private val re = DoubleArray(n)
    private val im = DoubleArray(n)
    private val p = DoubleArray(n / 2)
    private var index = 0
    private var pending = n
    private var impulse=0
    fun reset() { index = 0; pending = n; impulse=0 }
    fun feed(input: ShortArray, size: Int, emit: (Frame) -> Unit) {
        for (j in 0 until size) {
            ring[index] = input[j]
            impulse=max(impulse,abs(input[j].toInt()))
            index = (index + 1) and (n - 1)
            if (--pending == 0) { emit(transform()); pending = hop; impulse=0 }
        }
    }
    private fun transform(): Frame {
        val mean = ring.sum() / n.toDouble()
        var ss = 0.0
        var clipped = 0
        for (i in 0 until n) {
            val pcm = ring[(index + i) and (n - 1)].toInt()
            if (abs(pcm) >= 32760) clipped++
            val v = (pcm - mean) / 32768.0
            ss += v * v
            re[rev[i]] = v * w[i]
        }
        im.fill(0.0)
        var m = 2
        while (m <= n) {
            val h = m / 2
            for (base in 0 until n step m) for (j in 0 until h) {
                val t = j * (n / m)
                val a = base + j
                val b = a + h
                val x = ct[t] * re[b] - st[t] * im[b]
                val y = st[t] * re[b] + ct[t] * im[b]
                re[b] = re[a] - x; im[b] = im[a] - y
                re[a] += x; im[a] += y
            }
            m *= 2
        }
        for (k in 1..(if(extended) floor(5000/step).toInt()+1 else last+4)) p[k] = re[k]*re[k] + im[k]*im[k]
        fun sum(a: Double, b: Double): Double =
            (ceil(a/step).toInt()..floor(b/step).toInt()).sumOf { p[it] }
        val lo = ceil(90/step).toInt()
        val hi = floor(110/step).toInt()
        fun peakAt(k:Int):Pair<Float,Float> {
            val l = ln(p[k-1].coerceAtLeast(1e-40))
            val c = ln(p[k].coerceAtLeast(1e-40))
            val r = ln(p[k+1].coerceAtLeast(1e-40))
            val d = if(l-2*c+r < -1e-8) (.5*(l-r)/(l-2*c+r)).coerceIn(-.5,.5) else 0.0
            return ((k+d)*step).toFloat() to db(4*exp(c-.25*(l-r)*d)/(coherent*coherent))
        }
        val peak=peakAt((lo..hi).maxBy { p[it] })
        val adjacent = sum(72.0,87.0) + sum(113.0,128.0)
        val neighborBins = (floor(87/step)-ceil(72/step)+1)+(floor(128/step)-ceil(113/step)+1)
        val band = sum(90.0,110.0)
        fun bd(v: Double) = db(4*v/energy)
        fun bin(k:Int)=db(4*p[k]/(coherent*coherent))
        val ex=if(extended) {
            val bottom=ceil(20/step).toInt()
            val end=floor(5000/step).toInt()
            val rank=ArrayList<Int>(8)
            for(k in bottom..end) if(p[k]>p[k-1] && p[k]>p[k+1] && (rank.size<8 || p[k]>p[rank.last()])) {
                val slot=rank.indexOfFirst{p[k]>p[it]}.let{if(it<0) rank.size else it}
                rank.add(slot,k); if(rank.size>8) rank.removeAt(8)
            }
            val best=rank.map(::peakAt)
            val target=peakAt((ceil(98.5/step).toInt()..floor(101.5/step).toInt()).maxBy { p[it] })
            val other=peakAt((ceil(95.5/step).toInt()..floor(97.5/step).toInt()).maxBy { p[it] })
            Features(FloatArray(first-bottom){bin(bottom+it)},
                FloatArray(90){ i ->
                    val a=max(last+1,ceil((500+50*i)/step).toInt())
                    val b=min(end,if(i==89) end else ceil((550+50*i)/step).toInt()-1)
                    db(4*(a..b).sumOf{p[it]}/energy)
                },target.second,target.first,other.second,
                FloatArray(7){i-> val hz=if(i<4) (i+1)*50.0 else (i-1)*100.0; bd(sum(hz-4,hz+4))},
                best,db((impulse/32768.0).pow(2)))
        } else null
        return Frame(peak.first.coerceIn(90f,110f),peak.second,
            bd(band), bd(adjacent/neighborBins*energy/(coherent*coherent)), bd(sum(46.0,54.0)),
            bd(sum(146.0,154.0)), bd(sum(196.0,204.0)), db(2*ss/n),
            db((band+1e-18)/(sum(50.0,500.0)+1e-18)),
            FloatArray(last-first+1) { db(4*p[first+it]/(coherent*coherent)) }, clipped > 0, ex)
    }
}
internal class Robust {
    private val history = ArrayDeque<Frame>()
    private var run = 0
    private var lastHz: Float? = null
    fun reset() { history.clear(); run = 0; lastHz = null }
    fun second(frames: List<Frame>): Reading {
        require(frames.isNotEmpty())
        fun md(f: (Frame) -> Float) = median(frames.map(f))
        val hz = md { it.hz }
        val raw = md { it.raw }
        val near = md { it.adjacent }
        val wide = md { it.wide }
        val shape = md { it.shape }
        val flags = mutableListOf<String>()
        val bwJump = history.size >= 3 && (maxOf(wide, frames.maxOf { it.wide }) >
            median(history.map { it.wide }) + 11) && wide - raw > 5
        if (bwJump) flags += "broadband_jump"
        val drift = frames.maxOf { it.hz } - frames.minOf { it.hz } > 3 ||
            (lastHz?.let { abs(it-hz) > 3 } ?: false)
        val narrow = raw >= -105 && raw - near >= 9 && shape >= -9
        if (drift && narrow) flags += "frequency_drift"
        if (history.size >= 3 && abs(shape - median(history.map { it.shape })) > 10 && !narrow && bwJump)
            flags += "spectral_change"
        if (frames.any { it.clipped }) flags += "clipping"
        if (!narrow) flags += "not_distinct"
        if (narrow && !drift && !bwJump && "clipping" !in flags) run++ else run = 0
        lastHz = hz
        history.addLast(frames[frames.size/2].copy(hz=hz, raw=raw, wide=wide, shape=shape))
        if (history.size > 5) history.removeFirst()
        return Reading(hz, raw, median(history.map { it.raw }), md { it.band }, near, raw-near,
            md { it.p50 }, md { it.p150 }, md { it.p200 }, wide, flags.joinToString("|"), run >= 4,
            FloatArray(frames.first().bins.size) { i -> md { it.bins[i] } })
    }
}
