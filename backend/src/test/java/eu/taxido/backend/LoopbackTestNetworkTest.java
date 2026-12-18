package eu.taxido.backend;

import java.net.InetSocketAddress;
import java.net.Socket;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoopbackTestNetworkTest {
    @Test void externalSocketIsRejectedBeforeConnection() throws Exception {
        try (var socket = new Socket()) {
            assertThatThrownBy(() -> socket.connect(new InetSocketAddress("192.0.2.1", 443), 100))
                    .isInstanceOf(SecurityException.class);
        }
    }
}
