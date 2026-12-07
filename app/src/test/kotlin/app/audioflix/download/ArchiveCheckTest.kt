package app.audioflix.download

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveCheckTest {
  @get:Rule val temp = TemporaryFolder()

  private fun zipOf(vararg names: String): File {
    val file = temp.newFile()
    ZipOutputStream(file.outputStream()).use { zip ->
      for (name in names) {
        zip.putNextEntry(ZipEntry(name))
        if (!name.endsWith("/")) zip.write(ByteArray(10_000) { it.toByte() })
        zip.closeEntry()
      }
    }
    return file
  }

  @Test fun countsAudioFiles() {
    val zip = zipOf("Show/", "Show/Episode 1.mp3", "Show/Episode 2.M4A", "Show/cover.jpg")
    assertEquals(ArchiveCheck.Playable(2), MediaInstaller.inspectArchive(zip))
  }

  @Test fun zipWithoutAudioIsRejected() {
    val zip = zipOf("notes.txt", "cover.jpg")
    assertEquals(ArchiveCheck.NoAudio(2), MediaInstaller.inspectArchive(zip))
  }

  @Test fun macResourceFilesDoNotCountAsAudio() {
    val zip = zipOf("__MACOSX/Show/._Episode 1.mp3", "Show/._Episode 1.mp3")
    assertEquals(ArchiveCheck.NoAudio(0), MediaInstaller.inspectArchive(zip))
  }

  @Test fun otherFilesAreNotZips() {
    val file = temp.newFile().apply { writeText("ID3 this is not a zip") }
    assertEquals(ArchiveCheck.NotAZip, MediaInstaller.inspectArchive(file))
  }

  @Test fun cutShortZipIsNotAZip() {
    val zip = zipOf("Episode 1.mp3")
    val bytes = zip.readBytes()
    zip.writeBytes(bytes.copyOf(bytes.size / 2))
    assertEquals(ArchiveCheck.NotAZip, MediaInstaller.inspectArchive(zip))
  }
}
