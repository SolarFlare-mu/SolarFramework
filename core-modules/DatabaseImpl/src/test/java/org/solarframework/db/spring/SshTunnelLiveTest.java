package org.solarframework.db.spring;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.Socket;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Needs a real SSH server: run with -Plive and -Dssh.host=... -Dssh.user=... -Dssh.key=... -Dssh.target=jdbc:mariadb://localhost:3306/db (the server must already be in known_hosts). */
class SshTunnelLiveTest {

    @Test
    void theTunnelReachesTheDatabaseAndOpensAgainAfterItDrops() throws Exception {
        String host = System.getProperty("ssh.host"), user = System.getProperty("ssh.user"), key = System.getProperty("ssh.key"), target = System.getProperty("ssh.target");
        Assumptions.assumeTrue(host != null && user != null && key != null && target != null, "no SSH server given");
        try (SshTunnel tunnel = new SshTunnel(host, 22, user, key)) {
            assertTrue(greeting(tunnel.through(target)).length() > 4, "the database's own greeting came through the tunnel");
            tunnel.close();
            assertTrue(greeting(tunnel.through(target)).length() > 4, "and again once the tunnel was closed under it");
        }
    }

    private static String greeting(String throughUrl) throws Exception { // MariaDB and MySQL speak first, so a plain socket can read it
        URI address = URI.create(throughUrl.substring("jdbc:".length()));
        try (Socket socket = new Socket(address.getHost(), address.getPort())) {
            socket.setSoTimeout(10_000);
            InputStream in = socket.getInputStream();
            byte[] buffer = new byte[64];
            return new String(buffer, 0, Math.max(0, in.read(buffer)), java.nio.charset.StandardCharsets.ISO_8859_1);
        }
    }
}
