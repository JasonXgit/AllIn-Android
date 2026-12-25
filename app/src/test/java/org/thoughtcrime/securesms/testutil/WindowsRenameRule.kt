package org.thoughtcrime.securesms.testutil

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.junit.rules.ExternalResource
import org.thoughtcrime.securesms.database.AttachmentTable

/**
 * AllIn: only for running the tests on Windows. [AttachmentTable] renames a finished download onto an empty file it made before. Android and Linux
 * replace that file, but on Windows File.renameTo refuses a name that is taken. So there the empty file is removed first; nothing else changes.
 */
class WindowsRenameRule : ExternalResource() {

  private val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows")

  override fun before() {
    if (isWindows) {
      mockkObject(AttachmentTable.Companion)
      every { AttachmentTable.newDataFile(any()) } answers { callOriginal().also { it.delete() } }
    }
  }

  override fun after() {
    if (isWindows) {
      unmockkObject(AttachmentTable.Companion)
    }
  }
}
