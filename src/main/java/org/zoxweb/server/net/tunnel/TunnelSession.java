package org.zoxweb.server.net.tunnel;

import org.zoxweb.server.io.ByteBufferUtil;
import org.zoxweb.server.io.UByteArrayOutputStream;
import org.zoxweb.server.logging.LogWrapper;
import org.zoxweb.server.net.BaseChannelOutputStream;
import org.zoxweb.server.net.BaseSessionCallback;
import org.zoxweb.server.net.NIOSocket;
import org.zoxweb.server.net.NetUtil;
import org.zoxweb.server.net.ProtocolHandler;
import org.zoxweb.server.net.SelectorController;
import org.zoxweb.server.net.common.SKHandler;
import org.zoxweb.server.net.common.TCPSessionCallback;
import org.zoxweb.server.net.ssl.SSLConfigInt;
import org.zoxweb.server.net.ssl.SSLContextInfo;
import org.zoxweb.server.net.ssl.SSLSessionConfig;
import org.zoxweb.shared.io.SharedIOUtil;
import org.zoxweb.shared.net.IPAddress;
import org.zoxweb.shared.security.SecConst;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.channels.Channel;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.security.GeneralSecurityException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One tunnel: the server (accepted) connection, the remote (dialed) connection, and the relay
 * between them. Either connection is plain or TLS independently.
 * <p>
 * The session is a session callback, not a protocol handler. It is the attachment of both
 * selection keys, so every read event of both connections arrives in
 * {@link #accept(SelectionKey)}, and the key tells which side it comes from:
 * <ul>
 * <li>server key: the session reads the server connection itself — a read loop for a plain
 * connection, the driver's {@code publish} call for a TLS one — and the bytes arrive in
 * {@link #accept(ByteBuffer)};</li>
 * <li>remote key: the session calls its inner {@link TCPSessionCallback}, which is the remote
 * connection; the stock code reads it, TLS included.</li>
 * </ul>
 * Lifecycle:
 * <ol>
 * <li>The server connection is established by its handler. The handler asks a
 * {@link TunnelInterceptor}, which creates the session on it.</li>
 * <li>{@link #start()} connects the remote through
 * {@code NIOSocket.addClientSocket(remote, timeout, true)}, the synchronous connect, and makes
 * the session the attachment of both keys. A plain remote is ready when that returns. A TLS
 * remote finishes its handshake afterwards, over read events.</li>
 * <li>Server bytes that arrive before the remote is ready are held in a
 * {@link UByteArrayOutputStream} and written to the remote first when it becomes ready. From
 * then on buffers are relayed directly, each direction under its own lock.</li>
 * <li>The end of either connection ends the tunnel: a clean end closes both after the data
 * already read is written, an error closes both at once. There is no half-close.</li>
 * </ol>
 * Close rule: a connection is closed by the worker that is reading it, or when no worker is
 * reading it — closing a TLS connection returns its buffers to the pool, which must not happen
 * under a worker that is still using them.
 */
public class TunnelSession
        extends BaseSessionCallback<Object>
        implements SKHandler {

    public static final LogWrapper log = new LogWrapper(TunnelSession.class).setEnabled(false);

    /**
     * The two connections of a tunnel.
     */
    public enum Side {
        /** the accepted connection */
        SERVER,
        /** the dialed connection */
        REMOTE
    }

    /** remote TCP connect timeout in seconds when none is given */
    public static final int DEFAULT_CONNECT_TIMEOUT = 5;

    /**
     * The remote connection: a stock {@link TCPSessionCallback}. It connects, runs the TLS
     * client handshake and reads; its bytes and its "ready" signal go to the session.
     */
    private final class Remote
            extends TCPSessionCallback {

        Remote(InetSocketAddress address) {
            super((String) null);
            setRemoteAddress(address);
            // write-mode buffers on the plain path too, same as the TLS path
            implWillFlipBuffer = true;
        }

        Remote(SSLContextInfo sslContextInfo) {
            super(sslContextInfo, null);
            implWillFlipBuffer = true;
        }

        // every remote event goes through the session, whichever object is the key's attachment
        @Override
        public void accept(SelectionKey key) {
            TunnelSession.this.accept(key);
        }

        void read(SelectionKey key) {
            super.accept(key);
        }

        @Override
        public void accept(ByteBuffer byteBuffer) {
            fromRemote(byteBuffer);
        }

        @Override
        protected void connectedFinished() {
            remoteIsReady();
        }

        @Override
        protected void sslUpgraded(SSLConfigInt sslConfig) {
            remoteIsReady();
        }

        @Override
        public void exception(Throwable e) {
            ended(Side.REMOTE, e != null ? e : new IOException("remote connection failure"));
        }

        @Override
        public void close() {
            ended(Side.REMOTE, null);
        }

        void closeTransport() {
            try {
                super.close();
            } catch (IOException e) {
                // one-shot close, nothing to recover
            }
        }
    }

    /**
     * The close rule for one connection: it is closed at once if no worker is reading it,
     * otherwise by that worker when it leaves {@link #accept(SelectionKey)}.
     */
    private final class Guard {
        private final Side side;
        private boolean inside = false;
        private boolean closeRequested = false;
        private boolean graceful = true;
        private boolean done = false;

        Guard(Side side) {
            this.side = side;
        }

        synchronized boolean enter() {
            if (closeRequested)
                return false;
            inside = true;
            return true;
        }

        void exit() {
            boolean close;
            boolean mode;
            synchronized (this) {
                inside = false;
                close = closeRequested && !done;
                if (close)
                    done = true;
                mode = graceful;
            }
            if (close)
                closeSide(side, mode);
        }

        void requestClose(boolean graceful) {
            boolean close;
            synchronized (this) {
                if (closeRequested)
                    return;
                closeRequested = true;
                this.graceful = graceful;
                close = !inside;
                if (close)
                    done = true;
            }
            if (close)
                closeSide(side, graceful);
        }
    }

    private final NIOSocket nioSocket;
    private final TunnelConnection connection;
    private final InetSocketAddress target;
    private final SSLContextInfo remoteSSLContext;
    private final int connectTimeoutInSec;

    // the server connection
    private final ProtocolHandler serverHandler;
    private final SocketChannel serverChannel;
    private final SSLConfigInt serverSSL;
    private volatile SelectionKey serverKey = null;
    private volatile ByteBuffer serverBuffer = null;

    // the remote connection
    private volatile Remote remote = null;
    private volatile SelectionKey remoteKey = null;

    // one lock per relay direction
    private final ReentrantLock toRemoteLock = new ReentrantLock();
    private final ReentrantLock toServerLock = new ReentrantLock();

    private final Guard serverGuard = new Guard(Side.SERVER);
    private final Guard remoteGuard = new Guard(Side.REMOTE);

    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean closing = new AtomicBoolean(false);
    private volatile boolean remoteReady = false;
    private volatile boolean closed = false;

    // server bytes that arrived before the remote was ready; guarded by toRemoteLock
    private UByteArrayOutputStream held = null;
    // the server connection ended cleanly while bytes were still held; guarded by toRemoteLock
    private boolean endAfterReady = false;

    private TunnelSession(NIOSocket nioSocket, TunnelConnection connection, ProtocolHandler serverHandler,
                          BaseChannelOutputStream serverOutputStream, SocketChannel serverChannel, SSLConfigInt serverSSL,
                          InetSocketAddress clientAddress, InetSocketAddress target, SSLContextInfo remoteSSLContext,
                          int connectTimeoutInSec) throws IOException {
        if (nioSocket == null || target == null)
            throw new NullPointerException("null nioSocket or target");
        if (serverHandler == null || serverOutputStream == null)
            throw new IOException("connection not established: no protocol handler or no output stream yet");
        if (remoteSSLContext != null && !remoteSSLContext.isClient())
            throw new IllegalArgumentException("remote SSLContextInfo is not client mode");
        this.nioSocket = nioSocket;
        this.connection = connection;
        this.serverHandler = serverHandler;
        this.serverChannel = serverChannel;
        this.serverSSL = serverSSL;
        this.target = target;
        this.remoteSSLContext = remoteSSLContext;
        this.connectTimeoutInSec = connectTimeoutInSec;

        setOutputStream(serverOutputStream);
        setProtocolHandler(serverHandler);
        setRemoteAddress(clientAddress);
        setConfig(serverSSL != null ? serverSSL : serverOutputStream);
    }

    /**
     * Create a tunnel session on an established incoming connection.
     *
     * @param nioSocket           the engine the remote connection is added to
     * @param connection          the established incoming connection, as handed to the
     *                            {@link TunnelInterceptor}
     * @param target              the remote address
     * @param remoteSSLContext    client-mode context for a TLS remote, null for a plain one;
     *                            build it once and reuse it across sessions
     * @param connectTimeoutInSec remote TCP connect timeout
     * @throws IOException if the connection's output stream can't be obtained
     */
    public TunnelSession(NIOSocket nioSocket, TunnelConnection connection, InetSocketAddress target,
                         SSLContextInfo remoteSSLContext, int connectTimeoutInSec) throws IOException {
        this(nioSocket, connection, connection.getProtocolHandler(), connection.getOutputStream(), connection.getChannel(),
                connection.getSSLConfig(), connection.getClientAddress(), target, remoteSSLContext, connectTimeoutInSec);
    }

    /**
     * Create a tunnel session on an established incoming connection, with the default connect
     * timeout. For a TLS remote this builds a client TLS context for this one session; when many
     * sessions go to the same remote, build one {@link SSLContextInfo} and use the other
     * constructor.
     *
     * @param nioSocket            the engine the remote connection is added to
     * @param connection           the established incoming connection
     * @param remote               the remote {@code host:port}
     * @param remoteSSL            true to connect to the remote over TLS
     * @param remoteCertValidation true to validate the remote's certificate against the JVM
     *                             trust store; ignored when {@code remoteSSL} is false
     * @throws IOException              if the connection's output stream can't be obtained
     * @throws GeneralSecurityException if the client TLS context can't be created
     */
    public TunnelSession(NIOSocket nioSocket, TunnelConnection connection, IPAddress remote, boolean remoteSSL,
                         boolean remoteCertValidation)
            throws IOException, GeneralSecurityException {
        this(nioSocket, connection,
                new InetSocketAddress(remote.getInetAddress(), remote.getPort()),
                remoteSSL ? new SSLContextInfo(new InetSocketAddress(remote.getInetAddress(), remote.getPort()), remoteCertValidation) : null,
                DEFAULT_CONNECT_TIMEOUT);
    }

    /**
     * Convert an existing connection to a tunnel, from its own session: the connection was
     * accepted and established by any other code, on a normal handler.
     * <pre>{@code
     * // inside the connection's session, when it decides to tunnel
     * tunnel = new TunnelSession(nioSocket, this, remote, remoteSSLContext, TunnelSession.DEFAULT_CONNECT_TIMEOUT);
     * tunnel.start();                  // connects the remote; closes everything on failure
     * tunnel.accept(byteBuffer);       // bytes this session already holds for the remote, if any
     * }</pre>
     * The connection's session must already have its output stream and its protocol handler,
     * which is the case from its first {@code accept(ByteBuffer)}.
     * <p>
     * On a TLS connection the tunnel session takes the selection key: from the next read event
     * on, events go to the tunnel session and the connection's session is no longer called. On
     * a plain connection of a normal handler the channel is not reachable, so the key stays
     * with the handler and the connection's session keeps passing everything on:
     * {@code accept(b) -> tunnel.accept(b)}, {@code close() -> tunnel.close()},
     * {@code exception(e) -> tunnel.exception(e)}. Passing on in both cases is always correct.
     *
     * @param nioSocket           the engine the remote connection is added to
     * @param connectionSession   the established connection's session
     * @param target              the remote address
     * @param remoteSSLContext    client-mode context for a TLS remote, null for a plain one;
     *                            build it once and reuse it across sessions
     * @param connectTimeoutInSec remote TCP connect timeout
     * @throws IOException if the connection is not established yet
     */
    public TunnelSession(NIOSocket nioSocket, BaseSessionCallback<?> connectionSession, InetSocketAddress target,
                         SSLContextInfo remoteSSLContext, int connectTimeoutInSec) throws IOException {
        this(nioSocket, null, connectionSession.getProtocolHandler(), connectionSession.getOutputStream(),
                channelOf(connectionSession), sslOf(connectionSession), connectionSession.getRemoteAddress(),
                target, remoteSSLContext, connectTimeoutInSec);
    }

    /**
     * Convert an existing connection to a tunnel, with the default connect timeout. See
     * {@link #TunnelSession(NIOSocket, BaseSessionCallback, InetSocketAddress, SSLContextInfo, int)}. For a
     * TLS remote this builds a client TLS context for this one session.
     *
     * @param nioSocket            the engine the remote connection is added to
     * @param connectionSession    the established connection's session
     * @param remote               the remote {@code host:port}
     * @param remoteSSL            true to connect to the remote over TLS
     * @param remoteCertValidation true to validate the remote's certificate against the JVM
     *                             trust store; ignored when {@code remoteSSL} is false
     * @throws IOException              if the connection is not established yet
     * @throws GeneralSecurityException if the client TLS context can't be created
     */
    public TunnelSession(NIOSocket nioSocket, BaseSessionCallback<?> connectionSession, IPAddress remote, boolean remoteSSL,
                         boolean remoteCertValidation)
            throws IOException, GeneralSecurityException {
        this(nioSocket, connectionSession,
                new InetSocketAddress(remote.getInetAddress(), remote.getPort()),
                remoteSSL ? new SSLContextInfo(new InetSocketAddress(remote.getInetAddress(), remote.getPort()), remoteCertValidation) : null,
                DEFAULT_CONNECT_TIMEOUT);
    }

    private static SSLConfigInt sslOf(BaseSessionCallback<?> connectionSession) {
        Object config = connectionSession.getConfig();
        return config instanceof SSLConfigInt ? (SSLConfigInt) config : null;
    }

    private static SocketChannel channelOf(BaseSessionCallback<?> connectionSession) {
        Object config = connectionSession.getConfig();
        if (config instanceof SSLSessionConfig)
            return ((SSLSessionConfig) config).sslChannel;
        Channel channel = connectionSession.getChannel();
        return channel instanceof SocketChannel ? (SocketChannel) channel : null;
    }

    /**
     * @return the incoming connection this session was created on by an interceptor, null for a
     * session created from a connection's own session
     */
    public TunnelConnection getConnection() {
        return connection;
    }

    /**
     * The server connection is established: connect the remote and take both selection keys.
     * The TCP connect is synchronous, so a remote that can't be reached closes the tunnel here.
     * A TLS remote finishes its handshake later, over read events; nothing waits for it. Runs
     * once.
     */
    public void start() {
        if (!started.compareAndSet(false, true))
            return;

        try {
            if (NetUtil.checkSecurityStatus(serverHandler.getOutgoingInetFilterRulesManager(), target, null) != SecConst.SecAction.ALLOW)
                throw new IOException("outgoing connection denied: " + target);

            Remote r = remoteSSLContext != null ? new Remote(remoteSSLContext) : new Remote(target);
            remote = r;
            if (closing.get())
                throw new IOException("tunnel closed before the remote connection");

            // NIOSocket opens the channel, connects it (blocking this worker at most the connect
            // timeout), registers it and calls r.connected(key), all on this worker. A failed
            // connect is thrown here. A plain remote is ready when this returns; a TLS remote
            // has sent its first handshake record.
            SelectionKey key = nioSocket.addClientSocket(r, connectTimeoutInSec, true);
            remoteKey = key;
            key.attach(this);

            if (closing.get()) {
                // the remote failed during its setup and the tunnel is already closed
                r.closeTransport();
                return;
            }

            takeServerKey();
        } catch (Exception e) {
            ended(Side.REMOTE, e);
        }
    }

    /**
     * Make this session the attachment of the server connection's selection key, so the server
     * connection's read events arrive in {@link #accept(SelectionKey)}.
     */
    private void takeServerKey() throws IOException {
        SocketChannel channel = serverChannel;
        if (channel == null)
            return; // not reachable: the connection's own session passes the bytes on
        if (serverSSL != null && serverSSL.getSSLConnectionHelper() == null)
            return; // no driver to call: the connection's own session passes the bytes on

        SelectorController selectorController = serverHandler.getSelectorController();
        SelectionKey key = selectorController.channelSelectionKey(channel);
        if (key != null) {
            // already registered by its handler: this worker is inside that key's event
            key.attach(this);
            serverKey = key;
        } else {
            try {
                serverKey = selectorController.register(channel, SelectionKey.OP_READ, this, false);
            } catch (ClosedChannelException e) {
                // the remote ended right after it was connected and closed the tunnel
            }
        }
    }

    /**
     * The worker of the server connection is inside an event of that connection that does not
     * come through {@link #accept(SelectionKey)}: the event in which the tunnel was created.
     */
    void enterServer() {
        serverGuard.enter();
    }

    /**
     * End of the event announced by {@link #enterServer()}.
     */
    void exitServer() {
        serverGuard.exit();
    }

    /**
     * A read event of one of the two connections. The key tells which.
     */
    @Override
    public void accept(SelectionKey key) {
        boolean server = key.channel() == serverChannel;
        Guard guard = server ? serverGuard : remoteGuard;
        if (!guard.enter())
            return;
        try {
            if (server)
                readServer();
            else
                readRemote(key);
        } finally {
            guard.exit();
        }
    }

    @Override
    public int interestOps() {
        return SelectionKey.OP_READ;
    }

    /**
     * Read the server connection: what its handler's {@code accept(SelectionKey)} does.
     */
    @SuppressWarnings("unchecked")
    private void readServer() {
        // a handler created with its idle timer on keeps it for its whole life
        serverHandler.updateUsage();
        try {
            if (serverSSL != null) {
                // the stock driver reads and decrypts; the bytes arrive in accept(ByteBuffer)
                serverSSL.getSSLConnectionHelper().publish(serverSSL.getHandshakeStatus(),
                        (BaseSessionCallback<SSLConfigInt>) (BaseSessionCallback<?>) this);
                // on a clean end the driver closes only the TLS config
                if (serverSSL.isClosed() || !serverChannel.isOpen())
                    ended(Side.SERVER, null);
            } else {
                ByteBuffer buffer = serverBuffer;
                if (buffer == null)
                    buffer = serverBuffer = ByteBufferUtil.allocateByteBuffer(ByteBufferUtil.BufferType.HEAP, SharedIOUtil.K_4);
                int read;
                do {
                    ((Buffer) buffer).clear();
                    read = serverChannel.isConnected() ? serverChannel.read(buffer) : -1;
                    if (read > 0)
                        accept(buffer);
                }
                while (read > 0 && !closed);

                if (read == -1)
                    ended(Side.SERVER, null);
            }
        } catch (Exception e) {
            ended(Side.SERVER, e);
        }
    }

    /**
     * Read the remote connection: the stock {@link TCPSessionCallback} code.
     */
    private void readRemote(SelectionKey key) {
        Remote r = remote;
        if (r == null)
            return;
        r.read(key);
        // on a TLS end of stream the driver closes only the TLS config
        Channel channel = r.getChannel();
        if (channel != null && !channel.isOpen())
            ended(Side.REMOTE, null);
    }

    /**
     * Server to remote: bytes read (and decrypted, on a TLS connection) from the server
     * connection. Written to the remote, or held until the remote is ready.
     *
     * @param byteBuffer write-mode buffer, fully consumed on return
     */
    @Override
    public void accept(ByteBuffer byteBuffer) {
        Throwable failure = null;
        toRemoteLock.lock();
        try {
            if (closed) {
                ((Buffer) byteBuffer).clear();
            } else if (remoteReady) {
                remote.getOutputStream().write(byteBuffer, true);
            } else {
                if (held == null)
                    held = new UByteArrayOutputStream();
                ByteBufferUtil.write(byteBuffer, held, true);
                ((Buffer) byteBuffer).clear();
            }
        } catch (Exception e) {
            failure = e;
            ((Buffer) byteBuffer).clear();
        } finally {
            toRemoteLock.unlock();
        }

        if (failure != null)
            ended(Side.REMOTE, failure);
    }

    /**
     * The remote is usable: connected and, if TLS, handshaken. The held server bytes are
     * written first, then the relay is direct.
     */
    private void remoteIsReady() {
        Throwable failure = null;
        boolean end = false;
        toRemoteLock.lock();
        try {
            if (!closed) {
                UByteArrayOutputStream h = held;
                held = null;
                if (h != null && h.size() > 0)
                    remote.getOutputStream().write(h, true);
                remoteReady = true;
                end = endAfterReady;
            }
        } catch (Exception e) {
            failure = e;
        } finally {
            toRemoteLock.unlock();
        }

        if (failure != null)
            ended(Side.REMOTE, failure);
        else if (end)
            // the server connection ended while its bytes were held: they are delivered now
            shutdown(true);
    }

    /**
     * The server connection ended cleanly. If bytes it sent are still held because the remote
     * is not ready, the tunnel stays up until they are written to the remote.
     *
     * @return true if the close is postponed until the remote is ready
     */
    private boolean endAfterHeldIsWritten() {
        toRemoteLock.lock();
        try {
            if (remoteReady || remote == null || closing.get() || held == null || held.size() == 0)
                return false;
            endAfterReady = true;
        } finally {
            toRemoteLock.unlock();
        }
        // nothing more to read from the server connection
        SelectionKey key = serverKey;
        if (key != null)
            serverHandler.getSelectorController().cancelSelectionKey(key);
        return true;
    }

    /**
     * Remote to server: bytes read (and decrypted, on a TLS remote) from the remote connection.
     *
     * @param byteBuffer write-mode buffer, fully consumed on return
     */
    private void fromRemote(ByteBuffer byteBuffer) {
        Throwable failure = null;
        toServerLock.lock();
        try {
            if (closed)
                ((Buffer) byteBuffer).clear();
            else
                getOutputStream().write(byteBuffer, true);
        } catch (Exception e) {
            failure = e;
            ((Buffer) byteBuffer).clear();
        } finally {
            toServerLock.unlock();
        }

        if (failure != null)
            ended(Side.SERVER, failure);
    }

    /**
     * One of the two connections ended. The single teardown entry point.
     *
     * @param side  the connection that ended
     * @param cause null for a clean end (end of stream): both connections are closed after the
     *              data already read is written; non null for an error: both are closed at once
     */
    public void ended(Side side, Throwable cause) {
        if (log.isEnabled()) log.getLogger().info(side + " ended, cause: " + cause);
        if (side == Side.SERVER && cause == null && endAfterHeldIsWritten())
            return;
        shutdown(cause == null);
    }

    private void shutdown(boolean graceful) {
        if (!closing.compareAndSet(false, true))
            return;

        // from here on both relay directions drop what they read; a write already in progress
        // completes, because each connection's close takes the lock of the direction writing
        // into it
        closed = true;

        // Raw channel close, returns no buffer to the pool. On an error it breaks I/O in
        // progress on both connections; a remote that is not ready yet is always stopped.
        Remote r = remote;
        if (r != null && (!graceful || !remoteReady))
            SharedIOUtil.close((Channel) r.getChannel());
        if (!graceful)
            SharedIOUtil.close(serverChannel);

        remoteGuard.requestClose(graceful);
        serverGuard.requestClose(graceful);

        if (log.isEnabled()) log.getLogger().info("tunnel closing, graceful: " + graceful + " target: " + target);
    }

    private void closeSide(Side side, boolean graceful) {
        if (side == Side.SERVER)
            closeServer(graceful);
        else
            closeRemote(graceful);
    }

    private void closeServer(boolean graceful) {
        toServerLock.lock();
        try {
            if (serverSSL != null) {
                if (!graceful)
                    serverSSL.forceCloseEnabled(true);
            } else if (graceful) {
                shutdownOutput(serverChannel);
            }
            // the handler closes the channel or the TLS config, and its callback
            SharedIOUtil.close(serverHandler);

            ByteBuffer buffer = serverBuffer;
            serverBuffer = null;
            if (buffer != null)
                ByteBufferUtil.cache(buffer);
        } finally {
            toServerLock.unlock();
        }
    }

    private void closeRemote(boolean graceful) {
        toRemoteLock.lock();
        try {
            held = null;
            Remote r = remote;
            if (r == null)
                return;
            SSLConfigInt sslConfig = r.getConfig();
            if (sslConfig != null) {
                if (!graceful)
                    sslConfig.forceCloseEnabled(true);
                SharedIOUtil.close(sslConfig);
            } else if (graceful) {
                Channel channel = r.getChannel();
                if (channel instanceof SocketChannel)
                    shutdownOutput((SocketChannel) channel);
            }
            r.closeTransport();
        } finally {
            toRemoteLock.unlock();
        }
    }

    private static void shutdownOutput(SocketChannel channel) {
        try {
            if (channel != null && channel.isConnected())
                channel.shutdownOutput();
        } catch (Exception e) {
            // the peer is already gone, nothing left to flush
        }
    }

    /**
     * Failure reported by the server connection's transport.
     */
    @Override
    public void exception(Throwable e) {
        ended(Side.SERVER, e != null ? e : new IOException("server connection failure"));
    }

    /**
     * The server connection closed.
     */
    @Override
    public void close() {
        ended(Side.SERVER, null);
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    /**
     * @return true once the remote connection is usable: connected and, if TLS, handshaken
     */
    public boolean isRemoteReady() {
        return remoteReady;
    }

    /**
     * @return the remote address
     */
    public InetSocketAddress getTarget() {
        return target;
    }
}
