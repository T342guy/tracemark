// Counters, gauges and histograms: numbers to watch over time, exported through OTLP,
// included in dumps, and optionally logged as a periodic summary.
package dev.t342.tracemark

/** A named number. Get one from [Metrics]; the same name always gives the same metric. */
sealed class Metric(val name: String, val description: String, val unit: String) {
    internal abstract fun snapshot(): MetricSnapshot
}

/** A count that only goes up, such as bundles verified. */
class Counter internal constructor(name: String, description: String, unit: String) : Metric(name, description, unit) {
    private val cell = AtomicCell(0)
    internal val startEpochMillis = epochMillis()

    fun inc(by: Long = 1) {
        if (by > 0) cell.addAndGet(by)
    }

    val value: Long get() = cell.get()
    override fun snapshot() = MetricSnapshot.CounterValue(name, description, unit, value, startEpochMillis)
}

/** A value that goes up and down, such as queue depth. */
class Gauge internal constructor(name: String, description: String, unit: String) : Metric(name, description, unit) {
    private val bits = AtomicCell(0.0.toRawBits())

    fun set(value: Double) = bits.set(value.toRawBits())
    fun set(value: Long) = set(value.toDouble())
    fun add(delta: Double) {
        while (true) {
            val old = bits.get()
            if (bits.compareAndSet(old, (Double.fromBits(old) + delta).toRawBits())) return
        }
    }

    val value: Double get() = Double.fromBits(bits.get())
    override fun snapshot() = MetricSnapshot.GaugeValue(name, description, unit, value)
}

/** A distribution of values, such as how long verification takes. Keeps counts per bucket, not the values. */
class Histogram internal constructor(name: String, description: String, unit: String, val bounds: List<Double>) :
    Metric(name, description, unit) {
    private val lock = Lock()
    private val counts = LongArray(bounds.size + 1)
    private var count = 0L
    private var sum = 0.0
    private var min = Double.POSITIVE_INFINITY
    private var max = Double.NEGATIVE_INFINITY
    internal val startEpochMillis = epochMillis()

    fun record(value: Double) = lock.withLock {
        var i = 0
        while (i < bounds.size && value > bounds[i]) i++
        counts[i]++
        count++
        sum += value
        if (value < min) min = value
        if (value > max) max = value
    }

    /** Runs [block] and records how long it took, in milliseconds. */
    inline fun <R> time(block: () -> R): R {
        val start = nanoTime()
        try {
            return block()
        } finally {
            record((nanoTime() - start) / 1_000_000.0)
        }
    }

    @PublishedApi internal fun nanoTime(): Long = monotonicNanos()

    override fun snapshot() = lock.withLock {
        MetricSnapshot.HistogramValue(name, description, unit, count, sum, if (count == 0L) 0.0 else min, if (count == 0L) 0.0 else max, bounds, counts.toList(), startEpochMillis)
    }
}

/** A metric's values at one moment. */
sealed class MetricSnapshot(val name: String, val description: String, val unit: String) {
    class CounterValue(name: String, description: String, unit: String, val value: Long, val startEpochMillis: Long) :
        MetricSnapshot(name, description, unit) {
        override fun toString() = "$name=$value"
    }

    class GaugeValue(name: String, description: String, unit: String, val value: Double) : MetricSnapshot(name, description, unit) {
        override fun toString() = "$name=$value"
    }

    class HistogramValue(
        name: String, description: String, unit: String,
        val count: Long, val sum: Double, val min: Double, val max: Double,
        val bounds: List<Double>, val bucketCounts: List<Long>, val startEpochMillis: Long,
    ) : MetricSnapshot(name, description, unit) {
        val mean: Double get() = if (count == 0L) 0.0 else sum / count
        override fun toString() = "$name{count=$count mean=${round2(mean)} min=${round2(min)} max=${round2(max)}}"
    }
}

private fun round2(v: Double): String {
    val scaled = kotlin.math.round(v * 100).toLong()
    val sign = if (scaled < 0) "-" else ""
    val abs = kotlin.math.abs(scaled)
    return "$sign${abs / 100}.${TimeText.pad(abs % 100, 2)}"
}

/** The registry of metrics. Values last for the life of the process; [clear] starts over. */
object Metrics {
    /** Bucket bounds suited to durations in milliseconds. */
    val DEFAULT_BOUNDS: List<Double> = listOf(1.0, 5.0, 10.0, 25.0, 50.0, 100.0, 250.0, 500.0, 1_000.0, 2_500.0, 5_000.0, 10_000.0)

    private val lock = Lock()
    private val metrics = LinkedHashMap<String, Metric>()

    fun counter(name: String, description: String = "", unit: String = ""): Counter =
        get(name) { Counter(name, description, unit) }

    fun gauge(name: String, description: String = "", unit: String = ""): Gauge =
        get(name) { Gauge(name, description, unit) }

    fun histogram(name: String, description: String = "", unit: String = "ms", bounds: List<Double> = DEFAULT_BOUNDS): Histogram =
        get(name) { Histogram(name, description, unit, bounds.sorted()) }

    /** Every metric's current values, in the order they were created. */
    fun snapshot(): List<MetricSnapshot> = lock.withLock { metrics.values.toList() }.map { it.snapshot() }

    fun clear() = lock.withLock { metrics.clear() }

    private inline fun <reified M : Metric> get(name: String, create: () -> M): M = lock.withLock {
        val existing = metrics[name]
        if (existing != null) {
            check(existing is M) { "Metric \"$name\" already exists as a ${existing::class.simpleName}" }
            existing
        } else {
            create().also { metrics[name] = it }
        }
    }
}
