package app.audioflix.net

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * One web page kept on disk, so a page that changes slowly is requested at most once every
 * [maxAgeMs]. The page is kept as the site sent it rather than parsed, so an app update that reads
 * it better applies to the saved copy too.
 */
class PageCache(
  private val file: File,
  private val maxAgeMs: Long,
  private val now: () -> Long = System::currentTimeMillis,
) {
  /**
   * What [parse] makes of the saved page, or of a new one from [fetch] once the saved one is too
   * old. [parse] returns null for a page without the expected content; such a page is never saved.
   * When a new page can't be had, the old one is used however old it is.
   */
  suspend fun <T : Any> get(fetch: suspend () -> String, parse: (String) -> T?): T? {
    if (isFresh()) read()?.let(parse)?.let { return it }
    val page = try {
      fetch()
    } catch (e: IOException) {
      return read()?.let(parse) ?: throw e
    }
    val parsed = parse(page) ?: return read()?.let(parse)
    save(page)
    return parsed
  }

  // A page from the future means the clock was changed, so its age can't be trusted.
  private fun isFresh(): Boolean = file.isFile && now() - file.lastModified() in 0 until maxAgeMs

  private fun read(): String? = runCatching { file.readText() }.getOrNull()

  // Written aside and renamed, so a write cut short never leaves half a page. Failing to save only
  // means asking the site again next time.
  private fun save(page: String) {
    runCatching {
      file.parentFile?.mkdirs()
      val tmp = File(file.parentFile, file.name + ".tmp")
      tmp.writeText(page)
      tmp.setLastModified(now())
      Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
  }
}
