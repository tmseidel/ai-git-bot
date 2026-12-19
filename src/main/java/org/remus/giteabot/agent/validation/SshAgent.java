package org.remus.giteabot.agent.validation;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.util.ProcessSupport;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * A private {@code ssh-agent} that holds one SSH private key in memory for the duration of a
 * single remote Git command, so the key never has to be written to a file.
 * <p>
 * The agent listens on a socket in its own owner-only temporary directory, which keeps the
 * socket path short whatever the workspace root is. The key is handed to {@code ssh-add} on
 * standard input. Only public data is written next to the socket: the key's public half, so
 * that {@code ssh -i <public key> -o IdentitiesOnly=yes} offers exactly this key, and the
 * pinned {@code known_hosts}. {@link #close()} stops the agent, which discards the key, and
 * removes the directory. Should the JVM die before it can, the agent still drops the key once
 * its lifetime is over.
 */
@Slf4j
final class SshAgent implements AutoCloseable {

    /** {@code sun_path} holds 108 bytes on Linux and 104 on macOS, including the terminator. */
    private static final int MAX_SOCKET_PATH_BYTES = 103;
    private static final long START_TIMEOUT_MILLIS = 5_000;
    private static final int SSH_ADD_TIMEOUT_SECONDS = 15;
    private static final int MAX_OUTPUT_BYTES = 64 * 1024;
    private static final String SOCKET_NAME = "ssh-agent.sock";

    /**
     * Added to a command's budget for the key's lifetime: it covers listing the key and writing
     * the public files, which happen after the key is loaded but before the command starts.
     */
    static final int KEY_LIFETIME_MARGIN_SECONDS = 60;

    private final Process agent;
    private final Path directory;

    private SshAgent(Process agent, Path directory) {
        this.agent = agent;
        this.directory = directory;
    }

    /**
     * Starts an agent in a new owner-only temporary directory, loads {@code privateKey} into it
     * and writes {@code knownHosts} next to its socket.
     *
     * @param privateKey the private key, in any format {@code ssh-add} reads
     * @param knownHosts the {@code known_hosts} entries to pin
     * @param lifetimeSeconds how long the agent may hold the key, at least the command's budget
     * @throws IOException if the agent cannot be started or does not accept the key; no agent
     *                     process is left running
     */
    static SshAgent start(String privateKey, String knownHosts, int lifetimeSeconds) throws IOException {
        Path directory = Files.createTempDirectory("ssh-agent-").toAbsolutePath().normalize();
        Process agent;
        try {
            Workspace.restrictToOwner(directory);
            agent = startAgent(directory.resolve(SOCKET_NAME), lifetimeSeconds);
        } catch (IOException | RuntimeException e) {
            delete(directory);
            throw e;
        }
        SshAgent sshAgent = new SshAgent(agent, directory);
        try {
            sshAgent.awaitSocket();
            sshAgent.addKey(privateKey);
            sshAgent.writePublicKey();
            Files.writeString(sshAgent.knownHostsFile(), knownHosts);
            return sshAgent;
        } catch (IOException | RuntimeException e) {
            sshAgent.close();
            throw e;
        }
    }

    /** The agent's socket, for {@code ssh -o IdentityAgent=...}. */
    Path socket() {
        return directory.resolve(SOCKET_NAME);
    }

    /** The public half of the loaded key, for {@code ssh -i ... -o IdentitiesOnly=yes}. */
    Path publicKeyFile() {
        return directory.resolve("ssh-key.pub");
    }

    /** The agent's process id. */
    long pid() {
        return agent.pid();
    }

    /** The pinned host keys, for {@code ssh -o UserKnownHostsFile=...}. */
    Path knownHostsFile() {
        return directory.resolve("known_hosts");
    }

    /** Stops the agent, discarding the key, and removes its directory. */
    @Override
    public void close() {
        agent.destroy();
        try {
            if (!agent.waitFor(5, TimeUnit.SECONDS)) {
                agent.destroyForcibly();
                agent.waitFor(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            agent.destroyForcibly();
            Thread.currentThread().interrupt();
        }
        if (agent.isAlive()) {
            log.warn("ssh-agent {} did not stop", agent.pid());
        }
        delete(socket(), publicKeyFile(), knownHostsFile(), directory);
    }

    private static Process startAgent(Path socket, int lifetimeSeconds) throws IOException {
        if (socket.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SOCKET_PATH_BYTES) {
            throw new IOException("""
                    The SSH agent socket path %s is too long for a Unix socket; \
                    set java.io.tmpdir to a shorter directory""".formatted(socket));
        }
        ProcessBuilder agentBuilder = new ProcessBuilder("ssh-agent", "-D",
                "-t", String.valueOf(lifetimeSeconds), "-a", socket.toString());
        ProcessSupport.scrubEnvironment(agentBuilder);
        agentBuilder.redirectErrorStream(true);
        agentBuilder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        return agentBuilder.start();
    }

    /** Deletes {@code paths} in order, logging rather than failing on any that cannot be removed. */
    private static void delete(Path... paths) {
        for (Path path : paths) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException e) {
                log.warn("Failed to delete {}: {}", path, e.getMessage());
            }
        }
    }

    private void awaitSocket() throws IOException {
        long deadline = System.currentTimeMillis() + START_TIMEOUT_MILLIS;
        while (!Files.exists(socket())) {
            if (!agent.isAlive()) {
                throw new IOException("ssh-agent exited with code " + agent.exitValue());
            }
            if (System.currentTimeMillis() > deadline) {
                throw new IOException("ssh-agent did not open its socket in time");
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while starting ssh-agent", e);
            }
        }
    }

    private void addKey(String privateKey) throws IOException {
        sshAdd(privateKey, "rejected the SSH private key (it must be a valid key without a passphrase)",
                "ssh-add", "-q", "-");
    }

    private void writePublicKey() throws IOException {
        String publicKey = sshAdd("", "could not list the loaded key", "ssh-add", "-L");
        if (publicKey.isEmpty()) {
            throw new IOException("ssh-add could not list the loaded key");
        }
        Files.writeString(publicKeyFile(), publicKey + "\n");
    }

    /**
     * Runs {@code ssh-add} against this agent, writing {@code input} to its standard input.
     * Returns the stripped output when the command succeeds.
     */
    private String sshAdd(String input, String failure, String... command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command);
        ProcessSupport.scrubEnvironment(builder);
        builder.environment().put("SSH_AUTH_SOCK", socket().toString());
        // Never wait for a passphrase: the key is either usable as given or rejected. "never"
        // would only skip askpass and still prompt on a controlling terminal; a forced askpass
        // that always fails makes a passphrase-protected key fail at once.
        builder.environment().put("SSH_ASKPASS_REQUIRE", "force");
        builder.environment().put("SSH_ASKPASS", "false");
        builder.redirectErrorStream(true);
        Process process = builder.start();
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(input.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            process.destroyForcibly();
            throw e;
        }
        ProcessSupport.CommandResult result;
        try {
            result = ProcessSupport.waitFor(process, SSH_ADD_TIMEOUT_SECONDS, TimeUnit.SECONDS, MAX_OUTPUT_BYTES);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while running ssh-add", e);
        }
        String output = result.output().strip();
        if (!result.finished() || result.exitCode() != 0) {
            throw new IOException("ssh-add " + failure + ": " + output);
        }
        return output;
    }
}
