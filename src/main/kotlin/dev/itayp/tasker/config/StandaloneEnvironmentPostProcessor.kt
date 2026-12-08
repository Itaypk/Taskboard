package dev.itayp.tasker.config

import org.apache.commons.logging.Log
import org.springframework.boot.EnvironmentPostProcessor
import org.springframework.boot.SpringApplication
import org.springframework.boot.logging.DeferredLogFactory
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.Profiles
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64

/**
 * Fills in the two settings the `standalone` profile can't default in YAML, so a bare
 * `java -jar … --spring.profiles.active=standalone` gets a usable, private instance:
 *
 * - **The data encryption key**, unless `TASKER_DATA_KEK` is set: read from `<data-dir>/kek`, or
 *   generated there on first start. Never the checked-in dev key, which would encrypt real data
 *   under a public key.
 * - **A sign-in user**, unless local users are configured: `<data-dir>/users`, an htpasswd-style
 *   file that on first start holds one `admin` user with a random password, logged once. Deleting
 *   the file and restarting issues a new password for the same account (identities are keyed by
 *   username).
 *
 * Runs before the configuration properties are bound, hence an [EnvironmentPostProcessor] rather
 * than a bean; registered in `META-INF/spring.factories`. Logging isn't set up yet at this point, so
 * messages go through the [DeferredLogFactory] and appear once it is.
 */
class StandaloneEnvironmentPostProcessor(logFactory: DeferredLogFactory) : EnvironmentPostProcessor {

    private val log: Log = logFactory.getLog(StandaloneEnvironmentPostProcessor::class.java)

    override fun postProcessEnvironment(environment: ConfigurableEnvironment, application: SpringApplication) {
        if (!environment.acceptsProfiles(Profiles.of(PROFILE))) return

        val dataDir = Path.of(environment.getRequiredProperty("tasker.standalone.data-dir")).toAbsolutePath().normalize()
        Files.createDirectories(dataDir)

        val generated = mutableMapOf<String, Any>()
        if (environment.getProperty("tasker.encryption.kek").isNullOrBlank()) {
            generated["tasker.encryption.kek"] = readOrCreateKek(dataDir.resolve(KEK_FILE))
        }
        val hasLocalUsers = !environment.getProperty("tasker.auth.local.users").isNullOrBlank() ||
            !environment.getProperty("tasker.auth.local.users-file").isNullOrBlank()
        if (!hasLocalUsers) {
            generated["tasker.auth.local.users-file"] = createUsersFileIfMissing(dataDir.resolve(USERS_FILE)).toString()
        }
        if (generated.isNotEmpty()) {
            // First, so these win over the profile's blank defaults; they're only added where nothing was set.
            environment.propertySources.addFirst(MapPropertySource(PROPERTY_SOURCE, generated))
        }
        log.info("Standalone mode: data in $dataDir")
    }

    private fun readOrCreateKek(file: Path): String {
        if (Files.exists(file)) return Files.readString(file).trim()
        val key = Base64.getEncoder().encodeToString(ByteArray(32).also(random::nextBytes))
        writePrivately(file, key + "\n")
        log.warn(
            "Generated the data encryption key at $file. Back it up, separately from the database: " +
                "without it, the encrypted data can't be read by anyone, including you.",
        )
        return key
    }

    private fun createUsersFileIfMissing(file: Path): Path {
        if (Files.exists(file)) return file
        val password = randomPassword()
        val hash = BCryptPasswordEncoder(12).encode(password)
        writePrivately(
            file,
            """
            |# Sign-in users for this instance, one `username:bcrypt-hash` per line (`htpasswd -nbB name password`).
            |# Restart after editing. Delete this file and restart to get a new password for $DEFAULT_USER.
            |$DEFAULT_USER:$hash
            |
            """.trimMargin(),
        )
        log.warn(
            "Created a sign-in user for this instance. Username: $DEFAULT_USER, password: $password " +
                "(shown only this once; delete $file and restart for a new one).",
        )
        return file
    }

    private fun randomPassword(): String =
        (1..PASSWORD_LENGTH).map { PASSWORD_ALPHABET[random.nextInt(PASSWORD_ALPHABET.length)] }.joinToString("")

    /** Owner-only where the file system supports it (both files are credentials). */
    private fun writePrivately(file: Path, content: String) {
        if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else {
            Files.createFile(file)
        }
        Files.writeString(file, content)
    }

    companion object {
        const val PROFILE = "standalone"
        const val KEK_FILE = "kek"
        const val USERS_FILE = "users"
        const val DEFAULT_USER = "admin"
        private const val PROPERTY_SOURCE = "standaloneGenerated"
        private const val PASSWORD_LENGTH = 20

        // No look-alikes (0/O, 1/l/I), so the password survives being copied by eye.
        private const val PASSWORD_ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val random = SecureRandom()
    }
}
