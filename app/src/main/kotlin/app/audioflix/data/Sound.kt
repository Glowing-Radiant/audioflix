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

/**
 * Bass below this is cut on the phone speaker, which can't play it and only buzzes or distorts.
 * Every preset but Off does this on the speaker.
 */
const val SPEAKER_HIGH_PASS_HZ = 150f

/** The equalizer's presets, the same for the phone speaker and headphones. */
enum class SoundPreset(val label: String, val description: String, private val curve: EqCurve?) {
  OFF("Off", "The sound as it was recorded.", EqCurve.FLAT),
  CLEAR_VOICES("Clearer voices", "Lifts the range where speech is easiest to follow, and lowers rumble.", EqCurve(listOf(-2, -2, 0, 4, 2))),
  WARM("Warm", "Fuller low notes and softer treble, for long listening without tiring your ears.", EqCurve(listOf(2, 2, 0, -1, -3))),
  CINEMA("Cinema", "Deeper bass and a little more sparkle, for film soundtracks.", EqCurve(listOf(6, 1, -1, 1, 2))),
  CUSTOM("Custom", "Your own setting for each band.", null),
  ;

  /** This preset's curve; null for [CUSTOM], whose curve is in the profile. */
  fun curveOrNull(): EqCurve? = curve
}

/** Volume leveling: quiet sounds such as dialogue come up, loud ones such as explosions come down. */
enum class Leveling(val label: String, val description: String) {
  OFF("Off", "Volume as it was recorded."),
  GENTLE("Gentle", "Evens out the biggest jumps in volume."),
  STRONG("Strong", "Keeps everything at a similar volume, for quiet places or noisy ones."),
}

/**
 * One output's sound: its preset, its own custom setting, and volume leveling. [onSpeaker] isn't
 * saved: it's set for the phone speaker's profile, whose presets also cut deep bass.
 */
data class SoundProfile(
  val preset: SoundPreset = SoundPreset.OFF,
  val customGainsDb: List<Int> = EqCurve.FLAT.gainsDb,
  val leveling: Leveling = Leveling.OFF,
  val onSpeaker: Boolean = false,
) {
  val curve: EqCurve
    get() {
      val gains = preset.curveOrNull()?.gainsDb ?: customGainsDb
      val cutsBass = onSpeaker && preset != SoundPreset.OFF
      return EqCurve(gains, SPEAKER_HIGH_PASS_HZ.takeIf { cutsBass })
    }

  /** Whether the sound is changed at all. */
  val isOff: Boolean get() = curve.isFlat && leveling == Leveling.OFF

  /** Switches to [preset]; choosing Custom starts from the curve in use, so it can be adjusted from there. */
  fun choose(preset: SoundPreset): SoundProfile {
    if (preset != SoundPreset.CUSTOM || this.preset == SoundPreset.CUSTOM) return copy(preset = preset)
    return copy(preset = preset, customGainsDb = curve.gainsDb)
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
    SoundOutput.SPEAKER -> speaker.copy(onSpeaker = true)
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
