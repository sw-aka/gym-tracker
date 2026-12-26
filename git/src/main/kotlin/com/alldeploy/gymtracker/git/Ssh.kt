package com.alldeploy.gymtracker.git

import org.apache.sshd.common.NamedResource
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.common.util.io.PathUtils
import org.apache.sshd.common.util.security.SecurityUtils
import org.eclipse.jgit.api.TransportConfigCallback
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.SshTransport
import org.eclipse.jgit.transport.Transport
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.sshd.ServerKeyDatabase
import org.eclipse.jgit.transport.sshd.SshdSessionFactory
import org.eclipse.jgit.transport.sshd.SshdSessionFactoryBuilder
import org.eclipse.jgit.util.FS
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.URISyntaxException
import java.security.KeyPair
import java.security.PublicKey

/** The app's SSH identity: one ed25519 key pair. */
object SshKeys {
    private const val NAME = "gym-tracker"

    fun generate(): KeyPair = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256)

    /** OpenSSH private key format. The caller must encrypt this before storing it. */
    fun encodePrivate(kp: KeyPair): ByteArray {
        val out = ByteArrayOutputStream()
        OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(kp, NAME, null, out)
        return out.toByteArray()
    }

    fun decodePrivate(bytes: ByteArray): KeyPair =
        ByteArrayInputStream(bytes).use {
            SecurityUtils.loadKeyPairIdentities(null, NamedResource.ofName(NAME), it, null)
        }.first()

    /** The line to paste into the remote as a deploy key: `ssh-ed25519 AAAA... comment`. */
    fun publicLine(kp: KeyPair, comment: String): String {
        val out = ByteArrayOutputStream()
        OpenSSHKeyPairResourceWriter.INSTANCE.writePublicKey(kp, comment, out)
        return out.toString(Charsets.UTF_8.name()).trim()
    }

    /** `SHA256:...`, the same form `ssh-keygen -l` prints. */
    fun fingerprint(key: PublicKey): String = KeyUtils.getFingerPrint(key)
}

/** Decides whether a server host key is trusted. Called once per connection. */
fun interface HostKeyVerifier {
    fun accept(fingerprint: String): Boolean
}

data class ParsedRemote(val url: String, val host: String, val port: Int)

object RemoteUrls {
    /**
     * Accepts `user@host:path` and `ssh://user@host[:port]/path`. Anything
     * else (https, local paths, text with spaces, an address with a password in it) gives null.
     */
    fun parse(input: String): ParsedRemote? {
        val s = input.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null
        val uri = try {
            URIish(s)
        } catch (e: URISyntaxException) {
            return null
        }
        if (uri.scheme != null && uri.scheme != "ssh") return null
        val host = uri.host
        if (host.isNullOrBlank() || uri.user.isNullOrBlank() || uri.path.isNullOrBlank()) return null
        // It would be stored and shown, and is never used: the app logs in with its key.
        if (uri.pass != null) return null
        return ParsedRemote(s, host, if (uri.port > 0) uri.port else 22)
    }
}

/**
 * Makes JGit talk SSH with the given key pair, held in memory only, and
 * asks [verifier] about every server host key. There is no known_hosts
 * file and no ssh config: an unverified host key always fails.
 *
 * @param home a private folder; MINA sshd and JGit need a "home" and
 *   Android has none.
 */
class SshTransportConfig(
    home: File,
    keyPair: KeyPair,
    private val verifier: HostKeyVerifier,
) : TransportConfigCallback, AutoCloseable {

    private val factory: SshdSessionFactory

    init {
        val sshDir = File(home, ".ssh").apply { mkdirs() }
        PathUtils.setUserHomeFolderResolver { home.toPath() }
        FS.DETECTED.setUserHome(home)
        factory = SshdSessionFactoryBuilder()
            .setHomeDirectory(home)
            .setSshDirectory(sshDir)
            .setPreferredAuthentications("publickey")
            .setDefaultKeysProvider { listOf(keyPair) }
            .setConfigStoreFactory { _, _, _ -> null }
            .setServerKeyDatabase { _, _ -> Database() }
            .build(null)
    }

    override fun configure(transport: Transport) {
        if (transport is SshTransport) transport.sshSessionFactory = factory
    }

    override fun close() = factory.close()

    private inner class Database : ServerKeyDatabase {
        override fun lookup(
            connectAddress: String,
            remoteAddress: InetSocketAddress,
            config: ServerKeyDatabase.Configuration,
        ): List<PublicKey> = emptyList()

        override fun accept(
            connectAddress: String,
            remoteAddress: InetSocketAddress,
            serverKey: PublicKey,
            config: ServerKeyDatabase.Configuration,
            provider: CredentialsProvider?,
        ): Boolean = verifier.accept(SshKeys.fingerprint(serverKey))
    }
}
