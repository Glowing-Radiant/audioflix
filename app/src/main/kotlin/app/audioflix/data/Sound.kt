package app.audioflix.data

/** Where the sound is going. Each has its own sound settings, used automatically. */
enum class SoundOutput(val label: String) {
  SPEAKER("Phone speaker"),
  HEADPHONES("Headphones"),
}

/**
 * The equalizer's bands, from low to high. Peaks in the middle, shelves at the ends, so the Bass
 * band lifts everything below it and Treble everything above it.
 */
enum class EqBand(val label: String, val hz: Float) {
  BASS("Bass", 100f),
  LOW_MIDDLE("Low middle", 300f),
  MIDDLE("Middle", 1_000f),
  VOICE("Voice", 3_000f),
  TREBLE("Treble", 8_000f),
  ;

  /** "Voice, 3 kilohertz", for screen readers. */
  val spokenLabel: String
    get() = if (hz >= 1_000f) "$label, ${spokenNumber(hz / 1_000f)} kilohertz" else "$label, ${hz.toInt()} hertz"

  /** "3 kHz" or "100 Hz". */
  val shortFrequency: String
    get() = if (hz >= 1_000f) "${spokenNumber(hz / 1_000f)} kHz" else "${hz.toInt()} Hz"

  companion object {
    const val MIN_DB = -12
    const val MAX_DB = 12
  }
}

private fun spokenNumber(value: Float) = if (value % 1f == 0f) value.toInt().toString() else value.toString()

/** What the equalizer does: a gain per [EqBand], and optionally cutting bass below [highPassHz]. */
data class EqCurve(val gainsDb: List<Int>, val highPassHz: Float? = null) {
  init {
    require(gainsDb.size == EqBand.entries.size)
  }

  val isFlat: Boolean get() = highPassHz == null && gainsDb.all { it == 0 }

  companion object {
    val FLAT = EqCurve(List(EqBand.entries.size) { 0 })
  }
}

/** Bass below this is cut on the phone speaker, which can't play it and only buzzes or distorts. */
const val SPEAKER_HIGH_PASS_HZ = 150f

/** The equalizer's presets; each output offers the ones listed in [forOutput]. */
enum class SoundPreset(val label: String, val description: String, private val curve: EqCurve?) {
  OFF("Off", "The sound as it was recorded.", EqCurve.FLAT),
  SPEAKER_CLEAR_VOICES(
    "Clearer voices",
    "Cuts deep bass the speaker can't play, so it stays clean when loud, and lifts the range where speech is easiest to follow.",
    EqCurve(listOf(0, -2, 0, 5, 2), highPassHz = 180f),
  ),
  SPEAKER_FULLER(
    "Fuller sound",
    "Cuts deep bass the speaker can't play, and warms the low middle so soundtracks and music sound less thin.",
    EqCurve(listOf(0, 3, 0, 2, 1), highPassHz = SPEAKER_HIGH_PASS_HZ),
  ),
  HEADPHONES_CLEAR_VOICES(
    "Clearer voices",
    "Lifts speech and lowers rumble a little.",
    EqCurve(listOf(-2, -2, 1, 4, 1)),
  ),
  HEADPHONES_WARM(
    "Warm and relaxed",
    "A little more bass and softer treble, for long listening without tiring your ears.",
    EqCurve(listOf(3, 1, 0, -1, -3)),
  ),
  HEADPHONES_CINEMA(
    "Cinema",
    "Deeper bass and a little more sparkle, for film soundtracks.",
    EqCurve(listOf(6, 1, -1, 1, 2)),
  ),
  CUSTOM("Custom", "Your own setting for each band.", null),
  ;

  /** This preset's curve; null for [CUSTOM], whose curve is in the profile. */
  fun curveOrNull(): EqCurve? = curve

  companion object {
    fun forOutput(output: SoundOutput): List<SoundPreset> = when (output) {
      SoundOutput.SPEAKER -> listOf(OFF, SPEAKER_CLEAR_VOICES, SPEAKER_FULLER, CUSTOM)
      SoundOutput.HEADPHONES -> listOf(OFF, HEADPHONES_CLEAR_VOICES, HEADPHONES_WARM, HEADPHONES_CINEMA, CUSTOM)
    }
  }
}

/** Volume leveling: quiet sounds such as dialogue come up, loud ones such as explosions come down. */
enum class Leveling(val label: String, val description: String) {
  OFF("Off", "Volume as it was recorded."),
  GENTLE("Gentle", "Evens out the biggest jumps in volume."),
  STRONG("Strong", "Keeps everything at a similar volume, for quiet places or noisy ones."),
}

/** One output's sound: its preset, its own custom setting, and volume leveling. */
data class SoundProfile(
  val preset: SoundPreset = SoundPreset.OFF,
  val customGainsDb: List<Int> = EqCurve.FLAT.gainsDb,
  /** Custom only: whether to cut bass below [SPEAKER_HIGH_PASS_HZ]. */
  val customCutsDeepBass: Boolean = false,
  val leveling: Leveling = Leveling.OFF,
) {
  val curve: EqCurve
    get() = preset.curveOrNull() ?: EqCurve(customGainsDb, SPEAKER_HIGH_PASS_HZ.takeIf { customCutsDeepBass })

  /** Whether the sound is changed at all. */
  val isOff: Boolean get() = curve.isFlat && leveling == Leveling.OFF

  /** Switches to [preset]; choosing Custom starts from the curve in use, so it can be adjusted from there. */
  fun choose(preset: SoundPreset): SoundProfile {
    if (preset != SoundPreset.CUSTOM || this.preset == SoundPreset.CUSTOM) return copy(preset = preset)
    val from = curve
    return copy(preset = preset, customGainsDb = from.gainsDb, customCutsDeepBass = from.highPassHz != null)
  }

  fun withGain(band: EqBand, db: Int): SoundProfile = copy(
    customGainsDb = customGainsDb.toMutableList().also { it[band.ordinal] = db.coerceIn(EqBand.MIN_DB, EqBand.MAX_DB) },
  )

  /** One line for summaries: "Clearer voices, gentle volume leveling". */
  val summary: String
    get() = when {
      leveling == Leveling.OFF -> preset.label
      preset == SoundPreset.OFF -> "${leveling.label} volume leveling"
      else -> "${preset.label}, ${leveling.label.lowercase()} volume leveling"
    }

  companion object {
    /** Custom gains as saved: "0,-2,0,5,2". Anything unreadable is flat. */
    fun parseGains(saved: String?): List<Int> {
      val gains = saved?.split(',')?.map { it.trim().toIntOrNull() ?: return EqCurve.FLAT.gainsDb }
      if (gains == null || gains.size != EqBand.entries.size) return EqCurve.FLAT.gainsDb
      return gains.map { it.coerceIn(EqBand.MIN_DB, EqBand.MAX_DB) }
    }

    fun formatGains(gains: List<Int>): String = gains.joinToString(",")
  }
}

/** Sound for each output. */
data class SoundSettings(
  val speaker: SoundProfile = SoundProfile(),
  val headphones: SoundProfile = SoundProfile(),
) {
  operator fun get(output: SoundOutput): SoundProfile = when (output) {
    SoundOutput.SPEAKER -> speaker
    SoundOutput.HEADPHONES -> headphones
  }

  fun with(output: SoundOutput, profile: SoundProfile): SoundSettings = when (output) {
    SoundOutput.SPEAKER -> copy(speaker = profile)
    SoundOutput.HEADPHONES -> copy(headphones = profile)
  }
}

/** "plus 4 decibels", "0 decibels", "minus 2 decibels". */
fun spokenDecibels(db: Int): String = when {
  db > 0 -> "plus $db ${if (db == 1) "decibel" else "decibels"}"
  db < 0 -> "minus ${-db} ${if (db == -1) "decibel" else "decibels"}"
  else -> "0 decibels"
}

/** "+4 dB", "0 dB", "−2 dB". */
fun shortDecibels(db: Int): String = when {
  db > 0 -> "+$db dB"
  db < 0 -> "−${-db} dB"
  else -> "0 dB"
}
