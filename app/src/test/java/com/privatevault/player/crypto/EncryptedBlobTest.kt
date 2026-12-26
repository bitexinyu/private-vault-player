package com.privatevault.player.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID

class EncryptedBlobTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val masterKey = ByteArray(32) { (it * 3 + 1).toByte() }
    private val fileId = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
    private val salt = ByteArray(16) { (it + 10).toByte() }
    private val chunkSize = 1024

    private fun writeBlob(
        file: File,
        plaintext: ByteArray,
        chunkSize: Int = this.chunkSize,
        master: ByteArray = masterKey,
        id: UUID = fileId,
        type: BlobType = BlobType.MEDIA,
    ) {
        val header = BlobHeader.create(type, id.toBytes(), salt, plaintext.size.toLong(), chunkSize)
        EncryptedBlobWriter(file, header, master).use { writer ->
            var offset = 0
            while (offset < plaintext.size) {
                val length = minOf(chunkSize, plaintext.size - offset)
                writer.writeNextChunk(plaintext.copyOfRange(offset, offset + length))
                offset += length
            }
            writer.finish()
        }
    }

    private fun sample(size: Int): ByteArray = ByteArray(size) { ((it * 31 + 7) and 0xff).toByte() }

    private fun open(file: File, master: ByteArray = masterKey, id: UUID = fileId, type: BlobType = BlobType.MEDIA): EncryptedBlobReader =
        EncryptedBlobReader.open(file, id, type, master)

    @Test
    fun defaultChunkSize_isOneMiB() {
        assertEquals(1_048_576, BlobHeader.DEFAULT_CHUNK_SIZE)
        assertEquals(64, BlobHeader.HEADER_SIZE)
        assertEquals(28, BlobHeader.NONCE_BYTES + BlobHeader.TAG_BYTES)
    }

    @Test
    fun roundTrip_andRandomReadsAcrossChunkBoundaries() {
        val plaintext = sample(3 * chunkSize + 123)
        val file = temporaryFolder.newFile("media.pvb")
        writeBlob(file, plaintext)

        open(file).use { reader ->
            assertEquals(plaintext.size.toLong(), reader.plaintextSize)
            assertEquals(4, reader.header.chunkCount)
            assertEquals(chunkSize, reader.header.chunkSize)
            assertEquals(BlobHeader.HEADER_SIZE + plaintext.size + 4 * 28L, file.length())
            assertEquals(BlobType.MEDIA, reader.header.type)
            assertArrayEquals(fileId.toBytes(), reader.header.fileId)

            // 顺序读取完整明文
            val whole = ByteArray(plaintext.size)
            var copied = 0
            while (copied < whole.size) {
                val count = reader.readAt(copied.toLong(), whole, copied, minOf(777, whole.size - copied))
                assertTrue(count > 0)
                copied += count
            }
            assertArrayEquals(plaintext, whole)

            // 随机读取：只读取覆盖到的分块并跨块拼接
            val ranges = listOf(
                0 to 1,
                0 to chunkSize,
                chunkSize - 10 to 25,
                chunkSize to chunkSize,
                2 * chunkSize + 500 to 500,
                plaintext.size - 100 to 100,
                plaintext.size - 1 to 1,
            )
            for ((position, length) in ranges) {
                val out = ByteArray(length)
                val count = reader.readAt(position.toLong(), out, 0, length)
                assertEquals(length, count)
                assertArrayEquals(plaintext.copyOfRange(position, position + length), out)
            }
            assertEquals(0, reader.readAt(0, ByteArray(0), 0, 0))
            assertEquals(-1, reader.readAt(plaintext.size.toLong(), ByteArray(8), 0, 8))
            assertEquals(-1, reader.readAt(plaintext.size + 100L, ByteArray(8), 0, 8))
        }
    }

    @Test
    fun exactMultipleOfChunkSize_andSingleByteFile() {
        val exact = sample(2 * chunkSize)
        val fileExact = temporaryFolder.newFile("exact.pvb")
        writeBlob(fileExact, exact)
        open(fileExact).use { reader ->
            assertEquals(2, reader.header.chunkCount)
            assertEquals(chunkSize, reader.header.chunkPlaintextLength(1))
            val tail = ByteArray(chunkSize)
            assertEquals(chunkSize, reader.readAt(chunkSize.toLong(), tail, 0, chunkSize))
            assertArrayEquals(exact.copyOfRange(chunkSize, 2 * chunkSize), tail)
        }

        val tiny = byteArrayOf(42)
        val fileTiny = temporaryFolder.newFile("tiny.pvb")
        writeBlob(fileTiny, tiny)
        open(fileTiny).use { reader ->
            assertEquals(1, reader.header.chunkCount)
            val out = ByteArray(1)
            assertEquals(1, reader.readAt(0, out, 0, 1))
            assertArrayEquals(tiny, out)
        }
    }

    @Test
    fun wrongMasterKey_failsAuthenticationWhenReading() {
        val plaintext = sample(2 * chunkSize + 5)
        val file = temporaryFolder.newFile("wrong-key.pvb")
        writeBlob(file, plaintext)
        val wrongKey = masterKey.copyOf().also { it[0] = (it[0] + 1).toByte() }
        open(file, master = wrongKey).use { reader ->
            assertThrows(BlobIntegrityException::class.java) { reader.readAt(0, ByteArray(10), 0, 10) }
        }
    }

    @Test
    fun wrongFileIdOrWrongType_isRejectedAtOpen() {
        val file = temporaryFolder.newFile("identity.pvb")
        writeBlob(file, sample(chunkSize + 1))
        val otherId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        assertThrows(BlobFormatException::class.java) { open(file, id = otherId) }.also { }
        try {
            EncryptedBlobReader.open(file, fileId, BlobType.THUMBNAIL, masterKey)
            throw AssertionError("expected BlobFormatException")
        } catch (_: BlobFormatException) {
            // expected
        }
    }

    @Test
    fun singleBitFlipInCiphertextNonceOrTag_isDetected() {
        val plaintext = sample(2 * chunkSize + 10)
        val source = temporaryFolder.newFile("source.pvb")
        writeBlob(source, plaintext)
        val original = source.readBytes()

        // 翻转第 1 块密文中的 1 个 bit
        val cipherOffset = BlobHeader.HEADER_SIZE + 28 + 12 + 100
        assertTamperFails(original, cipherOffset, 0x01)
        // 翻转第 1 块的 nonce
        val nonceOffset = BlobHeader.HEADER_SIZE + 28
        assertTamperFails(original, nonceOffset, 0x80)
        // 翻转第 1 块的 tag 最后 1 字节
        val tagOffset = BlobHeader.HEADER_SIZE + 28 + 12 + chunkSize + 15
        assertTamperFails(original, tagOffset, 0x01)
        // 翻转第 1 块 AAD 所绑定的块序号（被篡改的块 0 读取时认证失败）
        assertTamperFails(original, BlobHeader.HEADER_SIZE + 12 + 5, 0x01)
    }

    private fun assertTamperFails(original: ByteArray, index: Int, mask: Int) {
        val tampered = original.copyOf()
        tampered[index] = (tampered[index].toInt() xor mask).toByte()
        val file = temporaryFolder.newFile("tampered-${index}.pvb")
        FileOutputStream(file).use { it.write(tampered) }
        try {
            open(file).use { reader ->
                assertThrows(BlobIntegrityException::class.java) {
                    val out = ByteArray(2 * chunkSize)
                    reader.readAt(0, out, 0, out.size)
                }
            }
        } catch (_: BlobFormatException) {
            // 某些篡改（例如破坏文件头字段）会在更早的解析阶段被拒绝，同样属于预期失败。
        }
    }

    @Test
    fun reorderingChunks_isDetected() {
        val plaintext = sample(2 * chunkSize)
        val source = temporaryFolder.newFile("order-src.pvb")
        writeBlob(source, plaintext)
        val bytes = source.readBytes()
        val recordSize = 12 + chunkSize + 16
        val firstStart = BlobHeader.HEADER_SIZE
        val secondStart = firstStart + recordSize
        val first = bytes.copyOfRange(firstStart, firstStart + recordSize)
        val second = bytes.copyOfRange(secondStart, secondStart + recordSize)
        System.arraycopy(second, 0, bytes, firstStart, recordSize)
        System.arraycopy(first, 0, bytes, secondStart, recordSize)
        val swapped = temporaryFolder.newFile("swapped.pvb")
        FileOutputStream(swapped).use { it.write(bytes) }

        open(swapped).use { reader ->
            assertThrows(BlobIntegrityException::class.java) {
                reader.readAt(0, ByteArray(chunkSize), 0, chunkSize)
            }
        }
    }

    @Test
    fun truncationAndTrailingGarbage_areRejectedAtOpen() {
        val source = temporaryFolder.newFile("length-src.pvb")
        writeBlob(source, sample(2 * chunkSize + 300))
        val bytes = source.readBytes()

        val truncated = temporaryFolder.newFile("truncated.pvb")
        FileOutputStream(truncated).use { it.write(bytes.copyOf(bytes.size - 1)) }
        assertThrows(BlobFormatException::class.java) { open(truncated) }

        val extended = temporaryFolder.newFile("extended.pvb")
        FileOutputStream(extended).use { it.write(bytes + byteArrayOf(0)) }
        assertThrows(BlobFormatException::class.java) { open(extended) }
    }

    @Test
    fun headerFieldTampering_isRejectedOrFailsAuthentication() {
        val source = temporaryFolder.newFile("header-src.pvb")
        writeBlob(source, sample(chunkSize + 100))
        val bytes = source.readBytes()

        // 修改 chunkSize 字段（偏移 40..43）：文件头解析仍自洽，但 AAD 绑定头全文，读取时必须认证失败。
        val chunkSizeTampered = bytes.copyOf()
        chunkSizeTampered[43] = (chunkSizeTampered[43].toInt() xor 0x02).toByte()
        val file1 = temporaryFolder.newFile("bad-chunk-size.pvb")
        FileOutputStream(file1).use { it.write(chunkSizeTampered) }
        open(file1).use { reader ->
            assertThrows(BlobIntegrityException::class.java) {
                reader.readAt(0, ByteArray(16), 0, 16)
            }
        }

        // 修改文件头 salt（偏移 24..39）：AAD 和派生密钥同时失效，读取时认证失败。
        val saltTampered = bytes.copyOf()
        saltTampered[24] = (saltTampered[24].toInt() xor 0x01).toByte()
        val file2 = temporaryFolder.newFile("bad-salt.pvb")
        FileOutputStream(file2).use { it.write(saltTampered) }
        open(file2).use { reader ->
            assertThrows(BlobIntegrityException::class.java) {
                reader.readAt(0, ByteArray(16), 0, 16)
            }
        }

        // 修改 magic：解析直接失败。
        val magicTampered = bytes.copyOf()
        magicTampered[0] = (magicTampered[0].toInt() xor 0x01).toByte()
        val file3 = temporaryFolder.newFile("bad-magic.pvb")
        FileOutputStream(file3).use { it.write(magicTampered) }
        assertThrows(BlobFormatException::class.java) { open(file3) }
    }

    @Test
    fun freshSaltAndNonce_makeCiphertextDifferentEachTime() {
        val plaintext = sample(2 * chunkSize)
        val first = temporaryFolder.newFile("fresh-1.pvb")
        val second = temporaryFolder.newFile("fresh-2.pvb")
        writeBlob(first, plaintext)
        writeBlob(second, plaintext)
        val a = first.readBytes()
        val b = second.readBytes()
        assertFalse(a.contentEquals(b))
        // 文件头中除 fileId/salt 外结构一致；密文区必须不同。
        assertFalse(
            a.copyOfRange(BlobHeader.HEADER_SIZE, a.size)
                .contentEquals(b.copyOfRange(BlobHeader.HEADER_SIZE, b.size)),
        )
    }

    @Test
    fun writerRejectsWrongChunkLengthOrEarlyFinish() {
        val file = temporaryFolder.newFile("bad-write.pvb")
        val header = BlobHeader.create(BlobType.MEDIA, fileId.toBytes(), salt, (2 * chunkSize).toLong(), chunkSize)
        EncryptedBlobWriter(file, header, masterKey).use { writer ->
            assertThrows(BlobFormatException::class.java) {
                writer.writeNextChunk(ByteArray(chunkSize - 1))
            }
            writer.writeNextChunk(ByteArray(chunkSize))
            assertThrows(BlobFormatException::class.java) {
                writer.finish()
            }
            writer.writeNextChunk(ByteArray(chunkSize))
            writer.finish()
        }
        open(file).use { reader ->
            val out = ByteArray(2 * chunkSize)
            assertEquals(2 * chunkSize, reader.readAt(0, out, 0, out.size))
        }
    }

    @Test
    fun openMissingFile_throwsFormatException() {
        val missing = File(temporaryFolder.root, "missing.pvb")
        assertThrows(BlobFormatException::class.java) { open(missing) }
    }

    @Test
    fun tamperedCiphertextStillReportedAsIOExceptionSubtype() {
        // 保持对调用方的异常契约：格式错误与完整性错误都是 IOException 子类。
        assertTrue(IOException::class.java.isAssignableFrom(BlobFormatException::class.java))
        assertTrue(IOException::class.java.isAssignableFrom(BlobIntegrityException::class.java))
        assertTrue(IOException::class.java.isAssignableFrom(BlobTooLargeException::class.java))
    }
}
