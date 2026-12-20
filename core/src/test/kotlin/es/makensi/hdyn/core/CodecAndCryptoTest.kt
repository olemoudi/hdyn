package es.makensi.hdyn.core

import es.makensi.hdyn.core.crypto.BackupCrypto
import es.makensi.hdyn.core.crypto.NotABackupException
import es.makensi.hdyn.core.crypto.WrongPassphraseException
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.store.BackupPayload
import es.makensi.hdyn.core.store.KnowledgeCodec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate
import java.time.ZoneId

class CodecAndCryptoTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val knowledge: Knowledge by lazy {
        val (inputs, _) = Simulator.generate(LocalDate.of(2026, 3, 2), 28, zone)
        Simulator.run(inputs, zone).first
    }

    @Test
    fun `knowledge round-trips through the file format`() {
        val back = KnowledgeCodec.decode(KnowledgeCodec.encode(knowledge))
        assertEquals(knowledge, back)
    }

    @Test
    fun `a year of commuting stays a small file`() {
        val bytes = KnowledgeCodec.encode(knowledge)
        val perTrip = bytes.size.toDouble() / knowledge.trips.size
        // ~500 trips a year: must stay well under a megabyte.
        assertTrue(perTrip * 500 < 400_000, "per trip ${perTrip.toInt()} B")
    }

    @Test
    fun `a backup opens only with its passphrase`() {
        val payload = BackupPayload(createdAt = 1, appVersion = "t", knowledge = knowledge)
        val sealed = BackupCrypto.seal(payload.encode(), "correct horse ñ", iterations = 1_000)
        assertTrue(BackupCrypto.isBackup(sealed))
        val opened = BackupPayload.decode(BackupCrypto.open(sealed, "correct horse ñ", iterations = 1_000))
        assertEquals(knowledge, opened.knowledge)
        assertThrows<WrongPassphraseException> { BackupCrypto.open(sealed, "wrong", iterations = 1_000) }
        val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertThrows<WrongPassphraseException> { BackupCrypto.open(tampered, "correct horse ñ", iterations = 1_000) }
        assertThrows<NotABackupException> { BackupCrypto.open("hello world, not a backup".toByteArray(), "x") }
    }

    @Test
    fun `two backups of the same data never look alike`() {
        val a = BackupCrypto.seal(byteArrayOf(1, 2, 3), "p", iterations = 1_000)
        val b = BackupCrypto.seal(byteArrayOf(1, 2, 3), "p", iterations = 1_000)
        assertFalse(a.contentEquals(b))
    }
}
