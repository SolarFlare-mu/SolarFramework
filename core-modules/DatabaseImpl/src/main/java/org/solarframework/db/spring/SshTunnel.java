package org.solarframework.db.spring;

import net.schmizz.sshj.SSHClient;
import net.schmizz.sshj.connection.channel.direct.LocalPortForwarder;
import net.schmizz.sshj.connection.channel.direct.Parameters;
import net.schmizz.sshj.userauth.UserAuthException;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** An SSH tunnel to the server a database sits behind: a port on this machine that leads to the database's own address as that server sees it, so the database's port can stay closed to the internet. */
final class SshTunnel implements AutoCloseable {
    private static final Pattern ADDRESS = Pattern.compile("^(jdbc:[^/]*//)([^/:?]+)(?::(\\d+))?(.*)$");

    /** The part of a JDBC address the tunnel replaces: what comes before the host, the host and port to reach from the server, and what follows. */
    record Target(String prefix, String host, int port, String rest) {
        String through(int localPort) { return prefix + "127.0.0.1:" + localPort + rest; }
    }

    private final String host, user, keyFile;
    private final int port, localPort;
    private Target target;
    private SSHClient client;
    private ServerSocket listener;
    private Thread forwarding;

    SshTunnel(String host, int port, String user, String keyFile) {
        this.host = host.trim();
        this.port = port;
        this.user = user == null ? "" : user.trim();
        this.keyFile = keyFile == null ? "" : keyFile.trim();
        this.localPort = freePort();
    }

    /** The address to open instead of the database's own: the same address with this machine's end of the tunnel as its host. */
    synchronized String through(String jdbcUrl) {
        target = targetOf(jdbcUrl);
        ensureOpen();
        return target.through(localPort);
    }

    static Target targetOf(String jdbcUrl) {
        Matcher address = ADDRESS.matcher(jdbcUrl == null ? "" : jdbcUrl.trim());
        if (!address.matches() || address.group(3) == null)
            throw new IllegalArgumentException("Write the database's address with its host and port, for example jdbc:mariadb://localhost:3306/mydb. With an SSH tunnel it is the address as the SSH server sees it.");
        return new Target(address.group(1), address.group(2), Integer.parseInt(address.group(3)), address.group(4));
    }

    /** Opens the tunnel, or opens it again on the same local port when the connection dropped, so the pool's address never changes. */
    synchronized void ensureOpen() {
        if (client != null && client.isConnected() && client.isAuthenticated() && forwarding != null && forwarding.isAlive()) return;
        close();
        try {
            Path key = keyPath(); // before any connection: a wrong path is the commonest slip
            client = new SSHClient();
            client.loadKnownHosts(); // the server must already be trusted: connect to it once with the ssh command
            client.connect(host, port);
            client.getConnection().getKeepAlive().setKeepAliveInterval(30);
            client.authPublickey(user, client.loadKeys(key.toString()));
            listener = new ServerSocket();
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), localPort));
            LocalPortForwarder forwarder = client.newLocalPortForwarder(new Parameters("127.0.0.1", localPort, target.host(), target.port()), listener);
            forwarding = Thread.ofPlatform().daemon().name("ssh-tunnel-" + host).start(() -> listen(forwarder));
        } catch (UserAuthException e) {
            close();
            throw new IllegalStateException("The SSH server " + host + " refused the key " + keyFile + " for the user " + user + ". Check the user name and that the key's public half is in that user's authorized keys.");
        } catch (IOException e) {
            close();
            throw new IllegalStateException(explain(e));
        }
    }

    private void listen(LocalPortForwarder forwarder) {
        try { forwarder.listen(); } catch (IOException ignored) { } // closed on purpose, or the connection dropped: ensureOpen opens it again
    }

    private Path keyPath() throws IOException {
        Path path = Path.of(keyFile.startsWith("~") ? System.getProperty("user.home") + keyFile.substring(1) : keyFile);
        if (keyFile.isEmpty() || !Files.isRegularFile(path)) throw new IOException("KEY");
        return path;
    }

    /** What went wrong in words the person editing the data source can act on, never the library's own message. */
    private String explain(IOException e) {
        String message = String.valueOf(e.getMessage());
        if (message.equals("KEY")) return "The SSH key file " + (keyFile.isEmpty() ? "was not given" : keyFile + " was not found") + ". Give the path of the private key on this computer.";
        if (message.contains("known_hosts") || message.toLowerCase().contains("host key")) return "The SSH server " + host + " is not yet trusted on this computer. Connect to it once with the ssh command and accept its key, then try again.";
        if (message.toLowerCase().contains("passphrase") || message.toLowerCase().contains("encrypted")) return "The SSH key " + keyFile + " is protected by a passphrase, which is not supported yet. Use a key without one.";
        return "Could not open the SSH tunnel to " + host + ":" + port + ". Check the address, that the server is running, and that this computer may reach its SSH port.";
    }

    private static int freePort() {
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return probe.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException("No free port on this computer for the SSH tunnel.");
        }
    }

    @Override
    public synchronized void close() {
        try { if (listener != null) listener.close(); } catch (IOException ignored) { }
        try { if (client != null) client.close(); } catch (IOException ignored) { }
        listener = null;
        client = null;
        forwarding = null;
    }
}
