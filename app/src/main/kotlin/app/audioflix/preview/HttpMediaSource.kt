package app.audioflix.preview

import android.media.MediaDataSource
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A file on the web, read in byte ranges as the decoder asks for them, so sampling a few stretches
 * of a long title fetches only those stretches. Recently read blocks are kept, since decoders
 * re-read around where they seek.
 */
class HttpMediaSource(private val client: OkHttpClient, private val url: String) : MediaDataSource() {
  private var knownSize = -2L
  private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > MAX_BLOCKS
  }

  @Synchronized
  override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
    if (size == 0) return 0
    val total = getSize()
    if (total in 0..position) return -1
    var copied = 0
    while (copied < size) {
      val at = position + copied
      if (total in 0..at) break
      val index = at / BLOCK_SIZE
      val block = blocks[index] ?: fetch(index).also { blocks[index] = it }
      val within = (at - index * BLOCK_SIZE).toInt()
      if (within >= block.size) break
      val count = minOf(size - copied, block.size - within)
      System.arraycopy(block, within, buffer, offset + copied, count)
      copied += count
      if (block.size < BLOCK_SIZE) break
    }
    return if (copied == 0) -1 else copied
  }

  @Synchronized
  override fun getSize(): Long {
    if (knownSize == -2L) fetch(0).also { blocks[0L] = it }
    return knownSize
  }

  override fun close() {
    synchronized(this) { blocks.clear() }
  }

  private fun fetch(index: Long): ByteArray {
    val start = index * BLOCK_SIZE
    val request = Request.Builder()
      .url(url)
      .header("Range", "bytes=$start-${start + BLOCK_SIZE - 1}")
      .header("Accept", "*/*")
      .build()
    client.newCall(request).execute().use { response ->
      val body = response.body ?: throw IOException("Empty response")
      when (response.code) {
        206 -> {
          if (knownSize == -2L) {
            knownSize = response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1L
          }
          return body.bytes()
        }
        200 -> {
          // The server ignored the range and is sending the whole file: only usable from the start.
          if (start != 0L) throw IOException("The server doesn't allow reading part of the file")
          if (knownSize == -2L) knownSize = body.contentLength()
          val bytes = ByteArray(BLOCK_SIZE)
          var read = 0
          val input = body.byteStream()
          while (read < BLOCK_SIZE) {
            val n = input.read(bytes, read, BLOCK_SIZE - read)
            if (n < 0) break
            read += n
          }
          return bytes.copyOf(read)
        }
        else -> throw IOException("HTTP ${response.code}")
      }
    }
  }

  private companion object {
    const val BLOCK_SIZE = 256 * 1024
    const val MAX_BLOCKS = 24
  }
}
