package app.nivra.notes.security

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.junit.Assert.assertEquals
import org.junit.Test

class Argon2idKnownAnswerTest {
    @Test
    fun rfc9106Argon2idVectorMatches() {
        val password = ByteArray(32) { 0x01 }
        val salt = ByteArray(16) { 0x02 }
        val secret = ByteArray(8) { 0x03 }
        val additional = ByteArray(12) { 0x04 }
        val output = ByteArray(32)
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(3)
            .withMemoryAsKB(32)
            .withParallelism(4)
            .withSalt(salt)
            .withSecret(secret)
            .withAdditional(additional)
            .build()
        try {
            Argon2BytesGenerator().apply { init(params) }.generateBytes(password, output)
            assertEquals(
                "0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659",
                output.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            )
        } finally {
            params.clear()
            password.fill(0); salt.fill(0); secret.fill(0); additional.fill(0); output.fill(0)
        }
    }
}
