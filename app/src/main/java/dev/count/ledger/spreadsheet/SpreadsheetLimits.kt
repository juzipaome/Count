package dev.count.ledger.spreadsheet

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

object SpreadsheetLimits {
    const val MAX_FILE_BYTES = 20L * 1024L * 1024L
    const val MAX_UNCOMPRESSED_XML_BYTES = 64L * 1024L * 1024L
    const val MAX_TOTAL_EXTRACTED_CHARS = 16_000_000L
    const val MAX_ROWS = 10_000
    const val MAX_COLUMNS = 100
    const val MAX_CELL_CHARS = 32_768
}

class SpreadsheetFormatException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

internal fun copyStreamBounded(
    input: InputStream,
    dest: File,
    maxBytes: Long = SpreadsheetLimits.MAX_FILE_BYTES,
): Long {
    var total = 0L
    val buffer = ByteArray(16 * 1024)
    dest.outputStream().use { out ->
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw SpreadsheetFormatException("表格文件大小超过上限（最大 ${maxBytes / (1024 * 1024)} MiB）")
            }
            out.write(buffer, 0, read)
        }
    }
    return total
}

internal class BudgetedXmlInputStream(
    delegate: InputStream,
    private val remainingBytes: AtomicLong,
) : FilterInputStream(delegate) {
    override fun read(): Int {
        val b = super.read()
        if (b >= 0) consume(1)
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val count = super.read(b, off, len)
        if (count > 0) consume(count.toLong())
        return count
    }

    private fun consume(delta: Long) {
        val left = remainingBytes.addAndGet(-delta)
        if (left < 0L) {
            throw SpreadsheetFormatException("表格解压后 XML 体积超过上限（最大 ${SpreadsheetLimits.MAX_UNCOMPRESSED_XML_BYTES / (1024 * 1024)} MiB）")
        }
    }
}
