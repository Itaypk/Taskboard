package dev.itayp.tasker.config

import dev.itayp.tasker.crypto.DataEncryptionProperties
import dev.itayp.tasker.service.LocalLoginService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.SpringApplication
import org.springframework.boot.logging.DeferredLogs
import org.springframework.mock.env.MockEnvironment
import java.nio.file.Files
import java.nio.file.Path

class StandaloneEnvironmentPostProcessorTest {

    @TempDir
    lateinit var dataDir: Path

    private val processor = StandaloneEnvironmentPostProcessor(DeferredLogs())

    private fun environment(vararg properties: Pair<String, String>, standalone: Boolean = true) =
        MockEnvironment().apply {
            if (standalone) setActiveProfiles(StandaloneEnvironmentPostProcessor.PROFILE)
            setProperty("tasker.standalone.data-dir", dataDir.toString())
            setProperty("tasker.encryption.kek", "")
            properties.forEach { (key, value) -> setProperty(key, value) }
        }

    private fun process(environment: MockEnvironment) = processor.postProcessEnvironment(environment, SpringApplication())

    @Test
    fun `generates a key and an admin user on first start`() {
        val environment = environment()
        process(environment)

        val kek = environment.getProperty("tasker.encryption.kek")!!
        assertThat(DataEncryptionProperties(kek).kekBytes).hasSize(32)
        assertThat(Files.readString(dataDir.resolve("kek")).trim()).isEqualTo(kek)

        val usersFile = environment.getProperty("tasker.auth.local.users-file")!!
        assertThat(Path.of(usersFile)).isEqualTo(dataDir.resolve("users").toAbsolutePath())
        val users = LocalLoginService.loadUsers(AuthProperties.LocalUsers(usersFile = usersFile))
        assertThat(users.keys).containsExactly("admin")
    }

    @Test
    fun `reuses the key and the users file on later starts`() {
        process(environment())
        val kek = Files.readString(dataDir.resolve("kek"))
        val users = Files.readString(dataDir.resolve("users"))

        val again = environment()
        process(again)

        assertThat(again.getProperty("tasker.encryption.kek")).isEqualTo(kek.trim())
        assertThat(Files.readString(dataDir.resolve("users"))).isEqualTo(users)
    }

    @Test
    fun `keeps a configured key and configured users`() {
        val kek = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
        val environment = environment("tasker.encryption.kek" to kek, "tasker.auth.local.users" to "alice:hash")
        process(environment)

        assertThat(environment.getProperty("tasker.encryption.kek")).isEqualTo(kek)
        assertThat(environment.getProperty("tasker.auth.local.users-file")).isNull()
        assertThat(dataDir.resolve("kek")).doesNotExist()
        assertThat(dataDir.resolve("users")).doesNotExist()
    }

    @Test
    fun `does nothing outside the standalone profile`() {
        val environment = environment(standalone = false)
        process(environment)

        assertThat(environment.getProperty("tasker.encryption.kek")).isEmpty()
        assertThat(dataDir.resolve("kek")).doesNotExist()
    }
}
