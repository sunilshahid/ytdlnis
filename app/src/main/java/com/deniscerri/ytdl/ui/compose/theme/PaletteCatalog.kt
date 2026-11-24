package com.deniscerri.ytdl.ui.compose.theme

import androidx.annotation.StringRes
import com.deniscerri.ytdl.R

data class PaletteEntry(
    val id: String,
    @param:StringRes val nameRes: Int,
    val seed: Int,
    val variant: PaletteVariant = PaletteVariant.EXPRESSIVE,
)

object PaletteCatalog {
    val entries: List<PaletteEntry> = listOf(
        PaletteEntry("blue", R.string.palette_orion, 0xFF0058CB.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("mint", R.string.palette_mint, 0xFF00A86B.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("ember", R.string.palette_ember, 0xFFE53935.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("amber", R.string.palette_amber, 0xFFFF8F00.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("cyber", R.string.palette_cyber, 0xFF00ACC1.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("midnight", R.string.palette_midnight, 0xFF3949AB.toInt(), PaletteVariant.FIDELITY),
        PaletteEntry("lime", R.string.palette_lime, 0xFF7CB342.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("cocoa", R.string.palette_cocoa, 0xFF795548.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("red", R.string.red, 0xFFD32F2F.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("green", R.string.green, 0xFF2E7D32.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("purple", R.string.purple, 0xFF8E24AA.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("yellow", R.string.yellow, 0xFFFBC02D.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("orange", R.string.orange, 0xFFF4511E.toInt(), PaletteVariant.EXPRESSIVE),
        PaletteEntry("monochrome", R.string.monochrome, 0xFF5F5F5F.toInt(), PaletteVariant.NEUTRAL),
    )

    fun byId(id: String): PaletteEntry =
        entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: entries.first()
}
