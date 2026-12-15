// The live state built from settings: open sinks with their filters. Replaced as a
// whole on every change, so loggers never see half-applied settings.
package dev.t342.tracemark

internal class ActiveSink(val key: String, val entry: SinkEntry, val sink: Sink, val filter: Filter)

internal class LiveConfig(
    val version: Int,
    val settings: TracemarkSettings,
    val context: InstallContext,
    val sinks: List<ActiveSink>,
    val spanEvents: SpanEvents,
    val stopTicker: (() -> Unit)?,
) {
    val rootPackages: List<String> = settings.rootPackages.toList()
    val hasSpanRules: Boolean = sinks.any { it.filter.hasSpanRules }
    val captureLocation: Boolean = sinks.any { it.entry.spec.wantsLocation }

    /** True if some span rule names [spanName], so the span must exist even when its level is off. */
    fun spanRuleCouldEnable(spanName: String): Boolean =
        hasSpanRules && sinks.any { s -> s.filter.rules.any { it.span?.name == spanName && it.level != Level.Off } }

    fun sink(key: String): Sink? = sinks.firstOrNull { it.key == key }?.sink

    companion object {
        /**
         * Builds a runtime from [settings]. With [reuse], sinks from [old] whose entry did not change are kept open.
         * Returns it with the sinks that are no longer used, which the caller closes after the swap.
         */
        fun build(settings: TracemarkSettings, old: LiveConfig?, platformContext: Any?, version: Int, reuse: Boolean = true): Pair<LiveConfig, List<Sink>> {
            val context = InstallContext(settings.appName ?: defaultAppName(), platformContext)
            val envErrors = applyEnvironment(settings)
            val kept = mutableSetOf<Sink>()
            val sinks = settings.sinks.map { (key, entry) ->
                val previous = old?.takeIf { reuse }?.sinks?.firstOrNull { it.key == key && it.entry.spec == entry.spec && it.entry.async == entry.async && it.entry.queueCapacity == entry.queueCapacity }
                val sink = previous?.sink ?: entry.spec.create(context).let { if (entry.async) platformAsync(it, entry.queueCapacity) else it }
                kept += sink
                ActiveSink(key, entry, sink, Filter(entry.level ?: settings.level, entry.rules + settings.rules))
            }
            old?.stopTicker?.invoke()
            val ticker = settings.metricsSummaryEvery?.inWholeMilliseconds?.takeIf { it > 0 }?.let { startTicker(it, ::logMetricsSummary) }
            val runtime = LiveConfig(version, settings, context, sinks, settings.spanEvents, ticker)
            val retired = old?.sinks?.map { it.sink }?.filter { it !in kept }.orEmpty()
            envErrors.forEach { pendingWarnings += it }
            return runtime to retired
        }

        /** Warnings found while building, logged once the new runtime is live. */
        val pendingWarnings = mutableListOf<String>()

        private fun applyEnvironment(settings: TracemarkSettings): List<String> {
            val variable = settings.environmentVariable ?: return emptyList()
            val text = environmentValue(variable) ?: return emptyList()
            val parsed = RuleText.parse(text)
            parsed.level?.let { settings.level = it }
            RulesBuilder(settings.rules).apply { parsed.rules.forEach { r -> if (r.span == null) r.target!! at r.level else span(r.span.name, *r.span.fields.toTypedArray(), target = r.target) at r.level } }
            return parsed.errors.map { "$variable: $it" }
        }

        private fun logMetricsSummary() {
            val snapshot = Metrics.snapshot()
            if (snapshot.isEmpty()) return
            internalLog.info("metrics", *snapshot.map { it.name to summaryValue(it) }.toTypedArray())
        }

        private fun summaryValue(m: MetricSnapshot): Any = when (m) {
            is MetricSnapshot.CounterValue -> m.value
            is MetricSnapshot.GaugeValue -> m.value
            is MetricSnapshot.HistogramValue -> m.toString().substringAfter(m.name)
        }

        val internalLog = logger("tracemark")
    }
}
