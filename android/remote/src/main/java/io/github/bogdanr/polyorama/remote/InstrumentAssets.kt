package io.github.bogdanr.polyorama.remote

/** Exact local asset paths only. Scheme/host checks remain in the WebView client. */
internal object InstrumentAssets {
    fun allows(path:String,page:String):Boolean {
        if(page !in listOf("instrument","instrument-preview"))return false
        return path=="i18n.json" || path in listOf("$page/index.html","$page/app.js","$page/style.css","$page/flow.js")
    }
}
