package com.lanyx.mapper.util

import timber.log.Timber

/**
 * Per-module log tags. Use as: `Timber.tag(Tags.AR).d("…")`.
 *
 * Timber is initialised once in [com.lanyx.mapper.LanyxApp]. On release builds the debug tree is
 * not planted, so verbose/debug calls are no-ops.
 */
object Tags {
    const val APP = "Lanyx/App"
    const val AR = "Lanyx/AR"
    const val GL = "Lanyx/GL"
    const val DETECT = "Lanyx/Detect"
    const val GEO = "Lanyx/Geometry"
    const val MAP = "Lanyx/Map"
    const val PIPE = "Lanyx/Pipeline"
    const val GPS = "Lanyx/GPS"
    const val UI = "Lanyx/UI"
    const val EXPORT = "Lanyx/Export"
    const val CONFIG = "Lanyx/Config"
}
