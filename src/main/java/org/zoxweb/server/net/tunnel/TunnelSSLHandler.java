package org.zoxweb.server.net.tunnel;

import org.zoxweb.server.net.BaseChannelOutputStream;
import org.zoxweb.server.net.BaseSessionCallback;
import org.zoxweb.server.net.ProtocolHandler;
import org.zoxweb.server.net.ssl.SSLConfigInt;
import org.zoxweb.server.net.ssl.SSLContextInfo;
import org.zoxweb.server.net.ssl.SSLNIOSocketHandler;
import org.zoxweb.server.net.ssl.SSLSessionConfig;
import org.zoxweb.shared.io.SharedIOUtil;
import org.zoxweb.shared.util.SUS;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.nio.channels.spi.AbstractSelectableChannel;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A TLS incoming connection that can be turned into a tunnel when it is established.
 * <p>
 * A TLS connection is established when its handshake is done, so the {@link TunnelInterceptor}
 * is asked then, once: the domain the client asked for is known, and no application data has
 * been processed yet.
 * <ul>
 * <li>it returns a {@link TunnelSession}: the session becomes the selection key's attachment
 * and connects its remote. From the next read event on, this handler's
 * {@code accept(SelectionKey)} is not called: the session reads the connection;</li>
 * <li>it returns null: regular processing by the regular callback, exactly the stock
 * {@link SSLNIOSocketHandler}.</li>
 * </ul>
 * The setup and the client handshake are the stock handler's.
 */
public class TunnelSSLHandler
        extends SSLNIOSocketHandler
        implements TunnelConnection {

    /**
     * The handler's fixed callback: the driver keeps the callback it was given for a whole
     * read event, so the one given before the decision passes everything to the regular
     * callback or to the tunnel session — including data the client sent together with the
     * end of its handshake.
     */
    private static final class Switch
            extends BaseSessionCallback<SSLSessionConfig> {
        private volatile BaseSessionCallback<?> target;

        Switch(BaseSessionCallback<?> target) {
            this.target = target;
        }

        @Override
        public void accept(ByteBuffer byteBuffer) {
            BaseSessionCallback<?> t = target;
            if (t != null)
                t.accept(byteBuffer);
            else
                ((Buffer) byteBuffer).clear();
        }

        @Override
        public void exception(Throwable e) {
            BaseSessionCallback<?> t = target;
            if (t != null)
                t.exception(e);
        }

        @Override
        public void close() {
            SharedIOUtil.close(target);
        }

        @Override
        public boolean isClosed() {
            BaseSessionCallback<?> t = target;
            return t != null && t.isClosed();
        }
    }

    private final BaseSessionCallback<SSLSessionConfig> regular;
    private final TunnelInterceptor interceptor;
    private final Switch callbackSwitch;
    private final AtomicBoolean decided = new AtomicBoolean(false);
    private volatile TunnelSession tunnel = null;

    /**
     * @param sslContextInfo server TLS context
     * @param regular        the callback for regular processing, null if every connection is tunnelled
     * @param interceptor    decides tunnel or regular when the connection is established
     * @param timeout        true to enable the idle timer of the connection
     */
    public TunnelSSLHandler(SSLContextInfo sslContextInfo, BaseSessionCallback<SSLSessionConfig> regular,
                            TunnelInterceptor interceptor, boolean timeout) {
        this(sslContextInfo, regular, interceptor, timeout, new Switch(regular));
    }

    private TunnelSSLHandler(SSLContextInfo sslContextInfo, BaseSessionCallback<SSLSessionConfig> regular,
                             TunnelInterceptor interceptor, boolean timeout, Switch callbackSwitch) {
        super(sslContextInfo, callbackSwitch, true, null, timeout);
        SUS.checkIfNulls("null interceptor", interceptor);
        this.regular = regular;
        this.interceptor = interceptor;
        this.callbackSwitch = callbackSwitch;
    }

    @Override
    public String getName() {
        return "TunnelSSLHandler";
    }

    @Override
    public void setupConnection(AbstractSelectableChannel asc, boolean isBlocking) throws IOException {
        super.setupConnection(asc, isBlocking);
        // give the regular callback what the stock handler gives its callback
        if (regular != null) {
            regular.setConfig((SSLSessionConfig) getConfig());
            regular.setProtocolHandler(this);
            regular.setOutputStream(callbackSwitch.getOutputStream());
            regular.setRemoteAddress(callbackSwitch.getRemoteAddress());
        }
    }

    /**
     * The handshake is done: the connection is established. Ask the interceptor, once.
     */
    @Override
    public void sslHandshakeSuccessful(SSLConfigInt sslConfigInt) throws IOException {
        super.sslHandshakeSuccessful(sslConfigInt);
        if (!decided.compareAndSet(false, true))
            return;

        TunnelSession session;
        try {
            session = interceptor.intercept(this);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("connection refused by the interceptor", e);
        }

        if (session == null) {
            if (regular == null)
                throw new IOException("no regular processing for a connection the interceptor did not tunnel");
            return;
        }

        if (session.getConnection() != this)
            throw new IOException("the tunnel session was created on another connection");

        tunnel = session;
        callbackSwitch.target = session;
        // this worker stays inside this read event until accept(SelectionKey) below returns
        session.enterServer();
        // connects the remote and makes the session the key's attachment
        session.start();
    }

    @Override
    public void accept(SelectionKey key) {
        super.accept(key);
        // Reached with a tunnel only for the read event that created it: after it the session
        // is the key's attachment.
        TunnelSession session = tunnel;
        if (session != null) {
            // on end of stream the driver closes only the TLS config
            if (isClosed())
                session.close();
            session.exitServer();
        }
    }

    @Override
    public boolean isTLS() {
        return true;
    }

    @Override
    public String getSNIHostName() {
        SSLConfigInt config = getConfig();
        return config instanceof SSLSessionConfig ? ((SSLSessionConfig) config).getSNIHostName() : null;
    }

    @Override
    public SocketChannel getChannel() {
        SSLConfigInt config = getConfig();
        return config instanceof SSLSessionConfig ? ((SSLSessionConfig) config).sslChannel : null;
    }

    @Override
    public SSLConfigInt getSSLConfig() {
        return getConfig();
    }

    @Override
    public InetSocketAddress getClientAddress() {
        try {
            SocketChannel channel = getChannel();
            return channel != null ? (InetSocketAddress) channel.getRemoteAddress() : null;
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public int getLocalPort() {
        SocketChannel channel = getChannel();
        return channel != null ? channel.socket().getLocalPort() : -1;
    }

    @Override
    public BaseChannelOutputStream getOutputStream() {
        return callbackSwitch.getOutputStream();
    }

    @Override
    public ProtocolHandler getProtocolHandler() {
        return this;
    }
}
