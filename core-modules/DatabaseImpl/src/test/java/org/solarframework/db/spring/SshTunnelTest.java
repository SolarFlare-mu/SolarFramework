package org.solarframework.db.spring;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SshTunnelTest { // the address the tunnel stands in for; opening a real tunnel needs a server and is tried by hand

    @Test
    void theHostAndPortAreWhatTheServerMustReachAndTheRestOfTheAddressSurvives() {
        SshTunnel.Target target = SshTunnel.targetOf("jdbc:mariadb://54.37.40.206:3306/maucareers?timezone=+04:00");
        assertEquals("54.37.40.206", target.host());
        assertEquals(3306, target.port());
        assertEquals("jdbc:mariadb://127.0.0.1:40123/maucareers?timezone=+04:00", target.through(40123));
        assertEquals("jdbc:postgresql://127.0.0.1:41000/app", SshTunnel.targetOf("jdbc:postgresql://localhost:5432/app").through(41000));
    }

    @Test
    void anAddressWithNoPortOrNoHostIsRefusedWithAnExample() {
        for (String address : new String[]{"jdbc:mariadb://dbhost/maucareers", "jdbc:sqlite:./x.db", "", null, "mariadb://dbhost:3306/x"}) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> SshTunnel.targetOf(address), String.valueOf(address));
            assertTrue(refused.getMessage().contains("for example jdbc:mariadb://localhost:3306/mydb"));
        }
    }

    @Test
    void aMissingKeyFileIsSaidInPlainWords() {
        SshTunnel tunnel = new SshTunnel("127.0.0.1", 22, "ubuntu", "no/such/key");
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> tunnel.through("jdbc:mariadb://localhost:3306/x"));
        assertTrue(refused.getMessage().contains("SSH key file no/such/key was not found"), refused.getMessage());
    }
}
