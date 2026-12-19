package org.zoxweb.server.net.ssl;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.zoxweb.server.net.BaseSessionCallback;
import org.zoxweb.server.net.NIOSocket;
import org.zoxweb.server.security.SecUtil;
import org.zoxweb.server.task.TaskUtil;
import org.zoxweb.shared.crypto.CryptoConst;
import org.zoxweb.shared.io.SharedIOUtil;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.ServerSocketChannel;
import java.security.SecureRandom;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The TLS server stack must end a session with a close_notify alert: a client reading to the end
 * of the stream gets a clean end of stream, not a truncation error.
 * <p>
 * The server answers one request and closes the session gracefully; the client is a blocking
 * JSSE socket that reads until the end. A stack that drops the connection without the alert
 * makes the client's read fail (or, on a lenient client, is indistinguishable from a cut
 * connection).
 */
public class SSLCloseNotifyTest {

    private static final int WAIT_MILLIS = 10000;
    private static final String KEYSTORE = "src/test/resources/test.zoxweb.org.jks";
    private static final String KEYSTORE_PASSWORD = "password";
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static final byte[] REPLY = "the complete reply\n".getBytes();

    private static NIOSocket nioSocket;
    private static SSLContext trustAllContext;
    private static int port;

    /**
     * Answers the first bytes received, then closes the TLS session gracefully.
     */
    public static class ReplyThenClose extends BaseSessionCallback<SSLSessionConfig> {
        @Override
        public void accept(ByteBuffer bb) {
            try {
                bb.clear();
                get().write(REPLY);
            } catch (IOException e) {
                exception(e);
                return;
            }
            SharedIOUtil.close(getConfig());
        }

        @Override
        public void exception(Throwable e) {
            SharedIOUtil.close(getConfig());
        }
    }

    @BeforeAll
    public static void setup() throws Exception {
        nioSocket = new NIOSocket(TaskUtil.defaultTaskProcessor(), TaskUtil.defaultTaskScheduler());
        SSLContextInfo serverCtx = new SSLContextInfo(SecUtil.initSSLContext(
                KEYSTORE, CryptoConst.KSType.PKCS12.getName(), KEYSTORE_PASSWORD.toCharArray(), null, null, null));
        SelectionKey serverKey = nioSocket.addServerSocket(new InetSocketAddress(LOOPBACK, 0), 16,
                new SSLNIOSocketHandlerFactory(serverCtx, ReplyThenClose::new));
        port = ((ServerSocketChannel) serverKey.channel()).socket().getLocalPort();

        trustAllContext = SSLContext.getInstance("TLS");
        trustAllContext.init(null, SSLCheckDisabler.SINGLETON.getTrustManagers(), new SecureRandom());
    }

    @AfterAll
    public static void tearDown() {
        SharedIOUtil.close(nioSocket);
    }

    private static void requestAndReadToEnd(String protocol) throws Exception {
        try (SSLSocket socket = (SSLSocket) trustAllContext.getSocketFactory().createSocket(LOOPBACK, port)) {
            socket.setSoTimeout(WAIT_MILLIS);
            socket.setEnabledProtocols(new String[]{protocol});
            socket.startHandshake();
            assertEquals(protocol, socket.getSession().getProtocol());

            socket.getOutputStream().write('?');
            socket.getOutputStream().flush();

            // read to the end of the stream: must end with -1, which a JSSE client reports only
            // after the server's close_notify; without the alert the read throws
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            InputStream is = socket.getInputStream();
            byte[] buffer = new byte[256];
            int read;
            try {
                while ((read = is.read(buffer)) != -1)
                    received.write(buffer, 0, read);
            } catch (IOException e) {
                fail(protocol + ": the server closed without close_notify, after " + received.size() + " bytes: " + e);
            }

            assertArrayEquals(REPLY, received.toByteArray(), protocol + ": reply");
        }
    }

    @Test
    public void serverCloseSendsCloseNotifyTLS13() throws Exception {
        requestAndReadToEnd("TLSv1.3");
    }

    @Test
    public void serverCloseSendsCloseNotifyTLS12() throws Exception {
        requestAndReadToEnd("TLSv1.2");
    }
}
