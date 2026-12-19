package org.zoxweb.server.net.tunnel;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.zoxweb.server.net.BaseChannelOutputStream;
import org.zoxweb.server.net.BaseSessionCallback;
import org.zoxweb.server.net.NIOSocket;
import org.zoxweb.server.net.NIOSocketHandlerFactory;
import org.zoxweb.server.net.TunnelUtil;
import org.zoxweb.server.net.ssl.SSLCheckDisabler;
import org.zoxweb.server.net.ssl.SSLContextInfo;
import org.zoxweb.server.net.ssl.SSLNIOSocketHandlerFactory;
import org.zoxweb.server.net.ssl.SSLSessionConfig;
import org.zoxweb.server.security.SecUtil;
import org.zoxweb.server.task.TaskUtil;
import org.zoxweb.shared.crypto.CryptoConst;
import org.zoxweb.shared.io.SharedIOUtil;
import org.zoxweb.shared.net.IPAddress;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.ServerSocketChannel;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The universal tunnel end to end on the loopback, all four leg combinations. The tunnel runs on
 * the NIO engine; clients and backends are plain blocking sockets (java.net / JSSE) so the test
 * exercises the tunnel alone.
 */
public class TunnelTest {

    private static final int WAIT_MILLIS = 15000;
    private static final int PAYLOAD_SIZE = 256 * 1024;
    private static final String KEYSTORE = "src/test/resources/test.zoxweb.org.jks";
    private static final String KEYSTORE_PASSWORD = "password";
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

    // {server leg TLS, remote leg TLS}
    private static final boolean[][] MODES = {{false, false}, {true, false}, {false, true}, {true, true}};

    private static NIOSocket nioSocket;
    private static SSLContext serverSSLContext;
    private static SSLContext trustAllContext;
    private static final List<SelectionKey> tunnelKeys = new ArrayList<>();


    interface ConnectionHandler {
        void handle(Socket socket) throws Exception;
    }

    /**
     * Blocking backend, plain or TLS, one thread per connection.
     */
    static class Backend implements Closeable {
        final ServerSocket serverSocket;
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        Backend(boolean tls, ConnectionHandler handler) throws IOException {
            serverSocket = tls ? serverSSLContext.getServerSocketFactory().createServerSocket(0, 16, LOOPBACK)
                    : new ServerSocket(0, 16, LOOPBACK);
            Thread acceptor = new Thread(() -> {
                while (!serverSocket.isClosed()) {
                    try {
                        Socket socket = serverSocket.accept();
                        Thread worker = new Thread(() -> {
                            try {
                                socket.setSoTimeout(WAIT_MILLIS);
                                handler.handle(socket);
                            } catch (Throwable e) {
                                failure.compareAndSet(null, e);
                            } finally {
                                SharedIOUtil.close(socket);
                            }
                        }, "tunnel-test-backend-worker");
                        worker.setDaemon(true);
                        worker.start();
                    } catch (IOException e) {
                        // server socket closed
                    }
                }
            }, "tunnel-test-backend");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        @Override
        public void close() {
            SharedIOUtil.close(serverSocket);
        }
    }


    @BeforeAll
    public static void setup() throws Exception {
        nioSocket = new NIOSocket(TaskUtil.defaultTaskProcessor(), TaskUtil.defaultTaskScheduler());
        serverSSLContext = SecUtil.initSSLContext(KEYSTORE, CryptoConst.KSType.PKCS12.getName(),
                KEYSTORE_PASSWORD.toCharArray(), null, null, null);
        trustAllContext = SSLContext.getInstance("TLS");
        trustAllContext.init(null, SSLCheckDisabler.SINGLETON.getTrustManagers(), new SecureRandom());
    }

    @AfterAll
    public static void tearDown() {
        for (SelectionKey key : tunnelKeys)
            SharedIOUtil.close(key.channel());
        SharedIOUtil.close(nioSocket);
    }


    private static String mode(boolean[] m) {
        return (m[0] ? "TLS" : "plain") + "<->" + (m[1] ? "TLS" : "plain");
    }

    /**
     * Starts a tunnel on an ephemeral port to the backend port.
     *
     * @return the tunnel's listening port
     */
    private static int startTunnel(boolean serverTLS, boolean remoteTLS, int backendPort) throws Exception {
        TunnelFactory factory = new TunnelFactory(
                new IPAddress(LOOPBACK.getHostAddress(), backendPort),
                serverTLS ? new SSLContextInfo(serverSSLContext) : null,
                remoteTLS,
                false) // self-signed test certificate on the backend
                .setNIOSocket(nioSocket);
        SelectionKey key = nioSocket.addServerSocket(new InetSocketAddress(LOOPBACK, 0), 16, factory);
        tunnelKeys.add(key);
        return ((ServerSocketChannel) key.channel()).socket().getLocalPort();
    }

    private static Socket connect(boolean tls, int port) throws IOException {
        Socket socket;
        if (tls) {
            socket = trustAllContext.getSocketFactory().createSocket(LOOPBACK, port);
            socket.setSoTimeout(WAIT_MILLIS);
            ((SSLSocket) socket).startHandshake();
        } else {
            socket = new Socket(LOOPBACK, port);
            socket.setSoTimeout(WAIT_MILLIS);
        }
        return socket;
    }

    private static byte[] payload(long seed) {
        byte[] ret = new byte[PAYLOAD_SIZE];
        new Random(seed).nextBytes(ret);
        return ret;
    }

    private static byte[] readFully(InputStream is, int length) throws IOException {
        byte[] ret = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = is.read(ret, offset, length - offset);
            if (read == -1)
                throw new IOException("end of stream after " + offset + " of " + length + " bytes");
            offset += read;
        }
        return ret;
    }

    private static byte[] readToEnd(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        // a TLS leg must end with close_notify: the JSSE client then reports -1, otherwise it throws
        while ((read = is.read(buffer)) != -1)
            baos.write(buffer, 0, read);
        return baos.toByteArray();
    }

    private static final ConnectionHandler ECHO = socket -> {
        InputStream is = socket.getInputStream();
        OutputStream os = socket.getOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = is.read(buffer)) != -1) {
            os.write(buffer, 0, read);
            os.flush();
        }
    };


    @Test
    public void roundTripAllModes() throws Exception {
        for (boolean[] m : MODES) {
            try (Backend backend = new Backend(m[1], ECHO)) {
                int tunnelPort = startTunnel(m[0], m[1], backend.port());
                byte[] sent = payload(1);
                try (Socket client = connect(m[0], tunnelPort)) {
                    AtomicReference<Throwable> writeFailure = new AtomicReference<>();
                    Thread writer = new Thread(() -> {
                        try {
                            client.getOutputStream().write(sent);
                            client.getOutputStream().flush();
                        } catch (Throwable e) {
                            writeFailure.set(e);
                        }
                    });
                    writer.start();

                    byte[] received = readFully(client.getInputStream(), sent.length);
                    writer.join(WAIT_MILLIS);
                    assertNull(writeFailure.get(), mode(m) + " client write");
                    assertArrayEquals(sent, received, mode(m) + " echo must be byte exact");
                }
                assertNull(backend.failure.get(), mode(m) + " backend");
            }
        }
    }

    @Test
    public void serverSpeaksFirst() throws Exception {
        byte[] banner = "220 tunnel-test ready\r\n".getBytes("UTF-8");
        for (boolean[] m : MODES) {
            CountDownLatch done = new CountDownLatch(1);
            try (Backend backend = new Backend(m[1], socket -> {
                socket.getOutputStream().write(banner);
                socket.getOutputStream().flush();
                done.await(WAIT_MILLIS, TimeUnit.MILLISECONDS);
            })) {
                int tunnelPort = startTunnel(m[0], m[1], backend.port());
                try (Socket client = connect(m[0], tunnelPort)) {
                    // the client sends nothing
                    byte[] received = readFully(client.getInputStream(), banner.length);
                    assertArrayEquals(banner, received, mode(m) + " banner");
                } finally {
                    done.countDown();
                }
            }
        }
    }

    @Test
    public void clientWritesThenClosesNoDataLoss() throws Exception {
        for (boolean[] m : MODES) {
            AtomicReference<byte[]> received = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            try (Backend backend = new Backend(m[1], socket -> {
                try {
                    received.set(readToEnd(socket.getInputStream()));
                } finally {
                    done.countDown();
                }
            })) {
                int tunnelPort = startTunnel(m[0], m[1], backend.port());
                byte[] sent = payload(2);
                // write everything and close at once, before the backend connect may have completed
                try (Socket client = connect(m[0], tunnelPort)) {
                    client.getOutputStream().write(sent);
                    client.getOutputStream().flush();
                }

                assertTrue(done.await(WAIT_MILLIS, TimeUnit.MILLISECONDS), mode(m) + " backend must see the end of stream");
                assertNull(backend.failure.get(), mode(m) + " backend");
                assertArrayEquals(sent, received.get(), mode(m) + " every byte must reach the backend before the close");
            }
        }
    }

    @Test
    public void backendWritesThenClosesNoDataLoss() throws Exception {
        for (boolean[] m : MODES) {
            byte[] sent = payload(3);
            try (Backend backend = new Backend(m[1], socket -> {
                socket.getOutputStream().write(sent);
                socket.getOutputStream().flush();
                // handler returns: the backend closes at once
            })) {
                int tunnelPort = startTunnel(m[0], m[1], backend.port());
                try (Socket client = connect(m[0], tunnelPort)) {
                    byte[] received = readToEnd(client.getInputStream());
                    assertArrayEquals(sent, received, mode(m) + " every byte must reach the client before the close");
                }
                assertNull(backend.failure.get(), mode(m) + " backend");
            }
        }
    }

    /**
     * A TLS backend that accepts the TCP connection at once but starts its TLS handshake only
     * when the gate opens: until then the tunnel's remote is connected and not ready, so every
     * byte the client sends has to be held.
     *
     * @param gate     opened by the test to let the backend handshake
     * @param expected number of bytes to read after the handshake
     * @param received what the backend read
     * @param done     counted down when the backend has read everything, or failed
     */
    private static Backend gatedTLSBackend(CountDownLatch gate, int expected, AtomicReference<byte[]> received,
                                           CountDownLatch done) throws IOException {
        return new Backend(false, socket -> {
            try {
                assertTrue(gate.await(WAIT_MILLIS, TimeUnit.MILLISECONDS), "gate never opened");
                SSLSocket tls = (SSLSocket) serverSSLContext.getSocketFactory()
                        .createSocket(socket, LOOPBACK.getHostAddress(), socket.getPort(), true);
                tls.setUseClientMode(false);
                tls.startHandshake();
                received.set(readFully(tls.getInputStream(), expected));
            } finally {
                done.countDown();
            }
        });
    }

    /**
     * Starts a tunnel to a TLS backend through an interceptor that keeps the session it
     * creates, so a test can look at {@link TunnelSession#isRemoteReady()}.
     *
     * @return the tunnel's listening port
     */
    private static int startObservedTunnel(boolean serverTLS, int backendPort, AtomicReference<TunnelSession> session)
            throws Exception {
        IPAddress remote = new IPAddress(LOOPBACK.getHostAddress(), backendPort);
        TunnelInterceptor interceptor = connection -> {
            // remote TLS, no validation: self-signed test certificate on the backend
            TunnelSession ret = new TunnelSession(nioSocket, connection, remote, true, false);
            session.set(ret);
            return ret;
        };
        SelectionKey key = nioSocket.addServerSocket(new InetSocketAddress(LOOPBACK, 0), 16,
                new TunnelFactory(serverTLS ? new SSLContextInfo(serverSSLContext) : null, interceptor,
                        () -> new LocalReply<Object>()));
        tunnelKeys.add(key);
        return ((ServerSocketChannel) key.channel()).socket().getLocalPort();
    }

    private static TunnelSession awaitSession(AtomicReference<TunnelSession> session) throws InterruptedException {
        long end = System.currentTimeMillis() + WAIT_MILLIS;
        while (session.get() == null && System.currentTimeMillis() < end)
            Thread.sleep(5);
        assertNotNull(session.get(), "the interceptor must have created the session");
        return session.get();
    }

    private static void awaitRemoteReady(TunnelSession session, String message) throws InterruptedException {
        long end = System.currentTimeMillis() + WAIT_MILLIS;
        while (!session.isRemoteReady() && System.currentTimeMillis() < end)
            Thread.sleep(5);
        assertTrue(session.isRemoteReady(), message);
    }

    /**
     * The held-data path: the client writes at once, the TLS remote is not ready yet. The bytes
     * sent before the remote handshake finishes must arrive complete, and before the bytes sent
     * after it.
     */
    @Test
    public void clientWritesBeforeTLSRemoteIsReady() throws Exception {
        byte[] early = new byte[4096];
        byte[] late = new byte[4096];
        new Random(4).nextBytes(early);
        new Random(5).nextBytes(late);
        byte[] expected = new byte[early.length + late.length];
        System.arraycopy(early, 0, expected, 0, early.length);
        System.arraycopy(late, 0, expected, early.length, late.length);

        for (boolean serverTLS : new boolean[]{false, true}) {
            String mode = "server leg TLS: " + serverTLS;
            CountDownLatch gate = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<byte[]> received = new AtomicReference<>();
            AtomicReference<TunnelSession> sessionRef = new AtomicReference<>();
            try (Backend backend = gatedTLSBackend(gate, expected.length, received, done)) {
                int tunnelPort = startObservedTunnel(serverTLS, backend.port(), sessionRef);
                try (Socket client = connect(serverTLS, tunnelPort)) {
                    client.getOutputStream().write(early);
                    client.getOutputStream().flush();

                    TunnelSession session = awaitSession(sessionRef);
                    // give the tunnel the time to read the early bytes: they can only be held
                    Thread.sleep(300);
                    assertFalse(session.isRemoteReady(), "the remote can't be ready before the backend handshakes, " + mode);

                    gate.countDown();
                    awaitRemoteReady(session, "the remote must become ready once the backend handshakes, " + mode);

                    // written directly: must come after the held bytes
                    client.getOutputStream().write(late);
                    client.getOutputStream().flush();

                    assertTrue(done.await(WAIT_MILLIS, TimeUnit.MILLISECONDS), "backend must receive everything, " + mode);
                    assertNull(backend.failure.get(), "backend, " + mode);
                    assertArrayEquals(expected, received.get(), "held bytes first, then direct bytes, byte exact, " + mode);
                } finally {
                    gate.countDown();
                }
            }
        }
    }

    /**
     * A large amount of data sent before the TLS remote is ready: far more than the socket
     * buffers on the way can absorb, so the client's write can complete only if the tunnel
     * keeps reading and holding. The held buffer must grow and be flushed completely.
     */
    @Test
    public void largeDataHeldBeforeTLSRemoteIsReady() throws Exception {
        byte[] sent = new byte[4 * 1024 * 1024];
        new Random(6).nextBytes(sent);

        for (boolean serverTLS : new boolean[]{false, true}) {
            String mode = "server leg TLS: " + serverTLS;
            CountDownLatch gate = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<byte[]> received = new AtomicReference<>();
            AtomicReference<TunnelSession> sessionRef = new AtomicReference<>();
            try (Backend backend = gatedTLSBackend(gate, sent.length, received, done)) {
                int tunnelPort = startObservedTunnel(serverTLS, backend.port(), sessionRef);
                try (Socket client = connect(serverTLS, tunnelPort)) {
                    AtomicReference<Throwable> writeFailure = new AtomicReference<>();
                    Thread writer = new Thread(() -> {
                        try {
                            client.getOutputStream().write(sent);
                            client.getOutputStream().flush();
                        } catch (Throwable e) {
                            writeFailure.set(e);
                        }
                    });
                    writer.start();
                    writer.join(WAIT_MILLIS);
                    assertFalse(writer.isAlive(), "the client write must complete while the remote is not ready: the tunnel holds, " + mode);
                    assertNull(writeFailure.get(), "client write, " + mode);

                    TunnelSession session = awaitSession(sessionRef);
                    assertFalse(session.isRemoteReady(), "the remote can't be ready before the backend handshakes, " + mode);

                    gate.countDown();
                    assertTrue(done.await(WAIT_MILLIS, TimeUnit.MILLISECONDS), "backend must receive everything, " + mode);
                    assertNull(backend.failure.get(), "backend, " + mode);
                    assertArrayEquals(sent, received.get(), "everything held must be flushed, byte exact, " + mode);
                } finally {
                    gate.countDown();
                }
            }
        }
    }

    @Test
    public void backendDownClosesClient() throws Exception {
        // a port with nothing listening
        int deadPort;
        try (ServerSocket ss = new ServerSocket(0, 1, LOOPBACK)) {
            deadPort = ss.getLocalPort();
        }

        for (boolean serverTLS : new boolean[]{false, true}) {
            int tunnelPort = startTunnel(serverTLS, false, deadPort);
            long ts = System.currentTimeMillis();
            try (Socket client = connect(serverTLS, tunnelPort)) {
                int read;
                try {
                    read = client.getInputStream().read();
                } catch (IOException e) {
                    // reset is an acceptable way to learn the tunnel is gone
                    read = -1;
                }
                assertEquals(-1, read, "client must be disconnected when the backend is down, server leg TLS: " + serverTLS);
            }
            assertTrue(System.currentTimeMillis() - ts < WAIT_MILLIS, "disconnect must be prompt, server leg TLS: " + serverTLS);
        }
    }

    /**
     * Regular processing for the interception tests: answers "LOCAL:" + what it received.
     */
    public static class LocalReply<CF> extends BaseSessionCallback<CF> {
        @Override
        public void accept(ByteBuffer bb) {
            try {
                bb.flip();
                byte[] data = new byte[bb.remaining()];
                bb.get(data);
                bb.compact();
                get().write("LOCAL:".getBytes("UTF-8"));
                get().write(data);
            } catch (IOException e) {
                SharedIOUtil.close(get());
            }
        }

        @Override
        public void exception(Throwable e) {
        }
    }

    private static String request(Socket client, String text, int replyLength) throws IOException {
        client.getOutputStream().write(text.getBytes("UTF-8"));
        client.getOutputStream().flush();
        return new String(readFully(client.getInputStream(), replyLength), "UTF-8");
    }

    /**
     * Programmatic interception on one TLS port: the interceptor looks at the domain the client
     * asked for (SNI). One domain is tunnelled to the backend, any other gets the regular
     * processing — same port, same certificate, no fixed remote.
     */
    @Test
    public void interceptByDomainOnTLS() throws Exception {
        try (Backend backend = new Backend(false, ECHO)) {
            IPAddress remote = new IPAddress(LOOPBACK.getHostAddress(), backend.port());
            TunnelInterceptor interceptor = connection ->
                    "tunnel.test".equals(connection.getSNIHostName())
                            ? new TunnelSession(nioSocket, connection, remote, false, true)
                            : null;

            SelectionKey key = nioSocket.addServerSocket(new InetSocketAddress(LOOPBACK, 0), 16,
                    new TunnelFactory(new SSLContextInfo(serverSSLContext), interceptor,
                            () -> new LocalReply<SSLSessionConfig>()));
            tunnelKeys.add(key);
            int port = ((ServerSocketChannel) key.channel()).socket().getLocalPort();

            for (int i = 0; i < 3; i++) {
                // tunnelled domain: the backend echoes
                try (Socket client = connectWithSNI(port, "tunnel.test")) {
                    assertEquals("hello\n", request(client, "hello\n", 6), "tunnelled domain must reach the backend");
                }
                // any other domain: regular processing
                try (Socket client = connectWithSNI(port, "local.test")) {
                    assertEquals("LOCAL:hello\n", request(client, "hello\n", 12), "other domain must get regular processing");
                }
            }
        }
    }

    private static Socket connectWithSNI(int port, String domain) throws IOException {
        SSLSocket socket = (SSLSocket) trustAllContext.getSocketFactory().createSocket(LOOPBACK, port);
        socket.setSoTimeout(WAIT_MILLIS);
        SSLParameters parameters = socket.getSSLParameters();
        parameters.setServerNames(Collections.<SNIServerName>singletonList(new SNIHostName(domain)));
        socket.setSSLParameters(parameters);
        socket.startHandshake();
        return socket;
    }

    /**
     * Programmatic interception on a plain port: the interceptor decides per connection.
     */
    @Test
    public void interceptOnPlain() throws Exception {
        try (Backend backend = new Backend(false, ECHO)) {
            IPAddress remote = new IPAddress(LOOPBACK.getHostAddress(), backend.port());
            AtomicBoolean tunnelNext = new AtomicBoolean();
            TunnelInterceptor interceptor = connection ->
                    tunnelNext.get() ? new TunnelSession(nioSocket, connection, remote, false, true) : null;

            SelectionKey key = nioSocket.addServerSocket(new InetSocketAddress(LOOPBACK, 0), 16,
                    new TunnelFactory(null, interceptor, () -> new LocalReply<BaseChannelOutputStream>()));
            tunnelKeys.add(key);
            int port = ((ServerSocketChannel) key.channel()).socket().getLocalPort();

            for (int i = 0; i < 3; i++) {
                tunnelNext.set(true);
                try (Socket client = connect(false, port)) {
                    assertEquals("hello\n", request(client, "hello\n", 6), "tunnelled connection must reach the backend");
                }
                tunnelNext.set(false);
                try (Socket client = connect(false, port)) {
                    assertEquals("LOCAL:hello\n", request(client, "hello\n", 12), "regular connection must get regular processing");
                }
            }
        }
    }

    /**
     * A connection session on a stock handler that converts itself to a tunnel: on its first
     * data it either creates a {@link TunnelSession} on itself and passes everything to it, or
     * does its regular processing ("LOCAL:" + data).
     */
    public static class ConvertingSession<CF> extends BaseSessionCallback<CF> {
        static volatile IPAddress remote;
        static final AtomicBoolean tunnelNext = new AtomicBoolean();

        private boolean decided = false;
        private TunnelSession tunnel = null;

        @Override
        public void accept(ByteBuffer bb) {
            try {
                if (!decided) {
                    decided = true;
                    if (tunnelNext.get()) {
                        tunnel = new TunnelSession(nioSocket, this, remote, false, true);
                        tunnel.start();
                    }
                }

                if (tunnel != null) {
                    tunnel.accept(bb);
                    return;
                }

                bb.flip();
                byte[] data = new byte[bb.remaining()];
                bb.get(data);
                bb.compact();
                get().write("LOCAL:".getBytes("UTF-8"));
                get().write(data);
            } catch (Exception e) {
                bb.clear();
                SharedIOUtil.close(get());
            }
        }

        @Override
        public void exception(Throwable e) {
            if (tunnel != null)
                tunnel.exception(e);
        }

        @Override
        public void close() throws IOException {
            if (tunnel != null)
                tunnel.close();
            else
                super.close();
        }
    }

    /**
     * Converting a connection session to a tunnel on stock handlers, TLS and plain: no tunnel
     * factory, no tunnel handler — the session creates the {@link TunnelSession} on itself.
     */
    @Test
    public void convertSessionToTunnelOnStockHandlers() throws Exception {
        try (Backend backend = new Backend(false, ECHO)) {
            ConvertingSession.remote = new IPAddress(LOOPBACK.getHostAddress(), backend.port());

            SelectionKey tlsKey = nioSocket.addServerSocket(new InetSocketAddress(LOOPBACK, 0), 16,
                    new SSLNIOSocketHandlerFactory(new SSLContextInfo(serverSSLContext), () -> new ConvertingSession<SSLSessionConfig>()));
            SelectionKey plainKey = nioSocket.addServerSocket(new InetSocketAddress(LOOPBACK, 0), 16,
                    new NIOSocketHandlerFactory(() -> new ConvertingSession<BaseChannelOutputStream>()));
            tunnelKeys.add(tlsKey);
            tunnelKeys.add(plainKey);
            int tlsPort = ((ServerSocketChannel) tlsKey.channel()).socket().getLocalPort();
            int plainPort = ((ServerSocketChannel) plainKey.channel()).socket().getLocalPort();

            for (boolean tls : new boolean[]{true, false}) {
                int port = tls ? tlsPort : plainPort;
                for (int i = 0; i < 3; i++) {
                    ConvertingSession.tunnelNext.set(true);
                    try (Socket client = connect(tls, port)) {
                        assertEquals("hello\n", request(client, "hello\n", 6), "converted session must reach the backend, TLS: " + tls);
                        // more data on the same connection keeps going through the tunnel
                        assertEquals("again\n", request(client, "again\n", 6), "second exchange through the tunnel, TLS: " + tls);
                    }
                    ConvertingSession.tunnelNext.set(false);
                    try (Socket client = connect(tls, port)) {
                        assertEquals("LOCAL:hello\n", request(client, "hello\n", 12), "unconverted session keeps regular processing, TLS: " + tls);
                    }
                }

                // a large payload both ways through a converted session
                ConvertingSession.tunnelNext.set(true);
                byte[] sent = payload(7);
                try (Socket client = connect(tls, port)) {
                    Thread writer = new Thread(() -> {
                        try {
                            client.getOutputStream().write(sent);
                            client.getOutputStream().flush();
                        } catch (IOException e) {
                            // the read below fails the test
                        }
                    });
                    writer.start();
                    assertArrayEquals(sent, readFully(client.getInputStream(), sent.length), "large echo through a converted session, TLS: " + tls);
                    writer.join(WAIT_MILLIS);
                }
            }
        }
    }

    /**
     * {@code TunnelUtil.start}: local port to remote host:port, plain to plain.
     */
    @Test
    public void tunnelUtilStart() throws Exception {
        try (Backend backend = new Backend(false, ECHO)) {
            SelectionKey key = TunnelUtil.start(nioSocket, 0, new IPAddress(LOOPBACK.getHostAddress(), backend.port()),
                    null, false, true);
            tunnelKeys.add(key);
            int tunnelPort = ((ServerSocketChannel) key.channel()).socket().getLocalPort();

            byte[] sent = "through TunnelUtil\n".getBytes("UTF-8");
            try (Socket client = connect(false, tunnelPort)) {
                client.getOutputStream().write(sent);
                client.getOutputStream().flush();
                assertArrayEquals(sent, readFully(client.getInputStream(), sent.length));
            }
        }
    }

    /**
     * {@code TunnelUtil.domainInterceptor} with {@code TunnelUtil.RegularReply}, as the command
     * line wires them: a routed domain is tunnelled, another domain gets the regular reply.
     */
    @Test
    public void tunnelUtilDomainInterceptor() throws Exception {
        try (Backend backend = new Backend(false, ECHO)) {
            java.util.Map<String, IPAddress> routes = new java.util.LinkedHashMap<>();
            routes.put("Tunnel.Test", new IPAddress(LOOPBACK.getHostAddress(), backend.port()));

            SelectionKey key = TunnelUtil.start(nioSocket, 0, new SSLContextInfo(serverSSLContext),
                    TunnelUtil.domainInterceptor(nioSocket, routes, null, false, true, false),
                    () -> new TunnelUtil.RegularReply<SSLSessionConfig>());
            tunnelKeys.add(key);
            int port = ((ServerSocketChannel) key.channel()).socket().getLocalPort();

            try (Socket client = connectWithSNI(port, "tunnel.test")) {
                assertEquals("hello\n", request(client, "hello\n", 6), "routed domain must reach the backend");
            }
            try (Socket client = connectWithSNI(port, "other.test")) {
                client.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".getBytes("UTF-8"));
                client.getOutputStream().flush();
                String reply = new String(readToEnd(client.getInputStream()), "UTF-8");
                assertTrue(reply.startsWith("HTTP/1.1 200 OK"), "regular reply: " + reply);
                assertTrue(reply.contains("regular processing"), "regular reply: " + reply);
                assertTrue(reply.contains("domain: other.test"), "regular reply names the domain: " + reply);
            }
        }
    }

    /**
     * Sessions opened and closed back to back, all modes. Guards the teardown: a leg closed
     * while its own worker is still inside it would recycle pooled buffers under that worker and
     * corrupt the next session to allocate them — which only shows when sessions follow each
     * other closely.
     */
    @Test
    public void backToBackSessions() throws Exception {
        for (int i = 0; i < 50; i++) {
            try {
                clientWritesThenClosesNoDataLoss();
                serverSpeaksFirst();
                backendWritesThenClosesNoDataLoss();
                roundTripAllModes();
            } catch (Throwable t) {
                throw new AssertionError("iteration " + i + ": " + t, t);
            }
        }
    }
}
