package com.pedromoviepr.app.ui

import android.content.Context
import android.content.res.Configuration

/**
 * Limita el tamaño de letra del sistema: con la letra muy grande del teléfono las tarjetas
 * se cortan. En Google TV no cambia nada (la escala ahí es 1.0).
 */
fun Context.capFontScale(max: Float = 1.1f): Context {
    val cfg = resources.configuration
    if (cfg.fontScale <= max) return this
    val c = Configuration(cfg)
    c.fontScale = max
    return createConfigurationContext(c)
}
