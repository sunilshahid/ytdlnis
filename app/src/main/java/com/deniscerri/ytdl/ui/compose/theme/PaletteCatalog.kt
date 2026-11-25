package com.deniscerri.ytdl.ui.compose.theme

import androidx.annotation.StringRes
import com.deniscerri.ytdl.R

data class PaletteEntry(
    val id: String,
    @param:StringRes val nameRes: Int,
    val seed: Int,
    val variant: PaletteVariant = PaletteVariant.TONAL_SPOT,
)

object PaletteCatalog {
    val entries: List<PaletteEntry> = listOf(
        PaletteEntry("blue", R.string.palette_orion, 0xFF0058CB.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("mint", R.string.palette_mint, 0xFF00A86B.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("ember", R.string.palette_ember, 0xFFE53935.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("amber", R.string.palette_amber, 0xFFFF8F00.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("cyber", R.string.palette_cyber, 0xFF00ACC1.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("midnight", R.string.palette_midnight, 0xFF3949AB.toInt(), PaletteVariant.FIDELITY),
        PaletteEntry("lime", R.string.palette_lime, 0xFF7CB342.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("cocoa", R.string.palette_cocoa, 0xFF795548.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("red", R.string.red, 0xFFD32F2F.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("green", R.string.green, 0xFF2E7D32.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("purple", R.string.purple, 0xFF8E24AA.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("yellow", R.string.yellow, 0xFFFBC02D.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("orange", R.string.orange, 0xFFF4511E.toInt(), PaletteVariant.TONAL_SPOT),
        PaletteEntry("monochrome", R.string.monochrome, 0xFF5F5F5F.toInt(), PaletteVariant.NEUTRAL),
    )

    fun byId(id: String): PaletteEntry =
        entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: entries.first()
}
