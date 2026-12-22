package app.openhikes.wear.ui

/**
 * OpenHikes's outdoor-legible pine palette as ARGB, every role of the watch's screens and of its
 * tile when the watch has no dynamic colors: [OpenHikesWatchTheme] and `PineTileColorScheme` draw
 * from it alone, so no role falls back to Material's default purple-grey.
 *
 * Its tertiary and neutrals are a copy of the phone's dark fallback scheme
 * (`OpenHikesDarkColorScheme` in `:core:designsystem`, which the watch does not depend on), mapped
 * onto Wear Material 3's roles:
 * - Tertiary, its container and their contents are the phone's values. The pine primary and moss
 *   secondary are the watch's own: the phone's accents are the teal of its buttons.
 * - Each *Dim* role is tone 70 of the same palette in Material's HCT, beside its role's tone 80.
 * - The surfaces and outlines are the phone's neutral palette (hue 160, chroma 6, and chroma 8 for
 *   the variants, which give the phone's dark surfaces back to within one step of 8-bit rounding)
 *   at the tones Wear Material 3 gives each role on a watch's black: containers 15, 20 and 30, text
 *   on them 95 and 80, outlines 60 and 40. The phone's own containers, tones 4 to 22 for a dark
 *   grey ground, would all but vanish on black; its on-surface-variant (80) and outline (60) are
 *   the same colors here.
 * - Background is the watch's true black and on-background white, and the error roles are Wear
 *   Material 3's own baseline error, as the phone keeps Material's: written out here so the tile,
 *   whose library has defaults of its own, draws the same colors as the screens.
 *
 * Text on each container keeps WCAG AA, and the outline stands out from black
 * (`PineWatchColorSchemeTest`).
 */
internal object PineWatchPalette {
    const val PRIMARY = 0xFF8BD5A5.toInt()
    const val PRIMARY_DIM = 0xFF71B98B.toInt()
    const val PRIMARY_CONTAINER = 0xFF00522C.toInt()
    const val ON_PRIMARY = 0xFF00391D.toInt()
    const val ON_PRIMARY_CONTAINER = 0xFFA7F2C0.toInt()
    const val SECONDARY = 0xFFB2CCB8.toInt()
    const val SECONDARY_DIM = 0xFF97B29E.toInt()
    const val SECONDARY_CONTAINER = 0xFF344C3C.toInt()
    const val ON_SECONDARY = 0xFF1D3527.toInt()
    const val ON_SECONDARY_CONTAINER = 0xFFCDE9D4.toInt()
    const val TERTIARY = 0xFFFFB690.toInt()
    const val TERTIARY_DIM = 0xFFF5925B.toInt()
    const val TERTIARY_CONTAINER = 0xFF783100.toInt()
    const val ON_TERTIARY = 0xFF552100.toInt()
    const val ON_TERTIARY_CONTAINER = 0xFFFFDBCA.toInt()
    const val SURFACE_CONTAINER_LOW = 0xFF222723.toInt()
    const val SURFACE_CONTAINER = 0xFF2C322D.toInt()
    const val SURFACE_CONTAINER_HIGH = 0xFF434843.toInt()
    const val ON_SURFACE = 0xFFEDF2EB.toInt()
    const val ON_SURFACE_VARIANT = 0xFFC0C9C0.toInt()
    const val OUTLINE = 0xFF8A938B.toInt()
    const val OUTLINE_VARIANT = 0xFF586059.toInt()
    const val BACKGROUND = 0xFF000000.toInt()
    const val ON_BACKGROUND = 0xFFFFFFFF.toInt()
    const val ERROR = 0xFFF2B8B5.toInt()
    const val ERROR_DIM = 0xFFEC928E.toInt()
    const val ERROR_CONTAINER = 0xFF8C1D18.toInt()
    const val ON_ERROR = 0xFF410E0B.toInt()
    const val ON_ERROR_CONTAINER = 0xFFFCEEEE.toInt()
}
