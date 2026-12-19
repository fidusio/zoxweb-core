package org.zoxweb.server.net.tunnel;

import org.zoxweb.server.net.BaseChannelOutputStream;
import org.zoxweb.server.net.BaseSessionCallback;
import org.zoxweb.server.net.NIOSocketHandler;
import org.zoxweb.server.net.ProtocolHandler;
import org.zoxweb.server.net.common.CommonChannelOutputStream;
import org.zoxweb.server.net.ssl.SSLConfigInt;
import org.zoxweb.shared.util.SUS;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.channels.spi.AbstractSelectableChannel;

/**
 * A plain incoming connection that can be turned into a tunnel when it is established.
 * <p>
 * A plain connection is established at accept, so the {@link TunnelInterceptor} is asked in the
 * connection setup, before any data is read:
 * <ul>
 * <li>it returns a {@link TunnelSession}: the session becomes this handler's callback, connects
 * its remote and registers the channel with itself as the selection key's attachment. This
 * handler's {@code accept(SelectionKey)} is then never called: the session reads the
 * connection;</li>
 * <li>it returns null: regular processing, exactly the stock {@link NIOSocketHandler} with the
 * regular callback.</li>
 * </ul>
 * The setup connects the remote, which blocks, so the factory creating this handler must report
 * {@code isComplexSetup() == true}: the engine then runs the setup on a worker.
 */
public class TunnelPlainHandler
        extends NIOSocketHandler
        implements TunnelConnection {

    private final BaseSessionCallback<BaseChannelOutputStream> regular;
    private final TunnelInterceptor interceptor;
    private volatile CommonChannelOutputStream outputStream = null;

    /**
     * @param regular     the callback for regular processing, null if every connection is tunnelled
     * @param interceptor decides tunnel or regular when the connection is established
     * @param timeout     true to enable the idle timer of the connection
     */
    public TunnelPlainHandler(BaseSessionCallback<BaseChannelOutputStream> regular, TunnelInterceptor interceptor, boolean timeout) {
        super(regular, timeout);
        SUS.checkIfNulls("null interceptor", interceptor);
        this.regular = regular;
        this.interceptor = interceptor;
    }

    @Override
    public String getName() {
        return "TunnelPlainHandler";
    }

    @Override
    public void setupConnection(AbstractSelectableChannel asc, boolean isBlocking) throws IOException {
        phSChannel = (SocketChannel) asc;

        TunnelSession session;
        try {
            session = interceptor.intercept(this);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("connection refused by the interceptor", e);
        }

        if (session == null) {
            // regular processing: exactly the stock handler
            if (regular == null)
                throw new IOException("no regular processing for a connection the interceptor did not tunnel");
            super.setupConnection(asc, isBlocking);
            return;
        }

        if (session.getConnection() != this)
            throw new IOException("the tunnel session was created on another connection");

        // the session is this handler's callback; it connects its remote, then registers the
        // channel with itself as the key's attachment
        sessionCallback = session;
        session.start();
    }

    @Override
    public boolean isTLS() {
        return false;
    }

    @Override
    public String getSNIHostName() {
        return null;
    }

    @Override
    public InetSocketAddress getClientAddress() {
        try {
            SocketChannel channel = phSChannel;
            return channel != null ? (InetSocketAddress) channel.getRemoteAddress() : null;
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public int getLocalPort() {
        SocketChannel channel = phSChannel;
        return channel != null ? channel.socket().getLocalPort() : -1;
    }

    @Override
    public synchronized BaseChannelOutputStream getOutputStream() throws IOException {
        if (outputStream == null)
            outputStream = new CommonChannelOutputStream(this, phSChannel);
        return outputStream;
    }

    @Override
    public ProtocolHandler getProtocolHandler() {
        return this;
    }

    @Override
    public SocketChannel getChannel() {
        return phSChannel;
    }

    @Override
    public SSLConfigInt getSSLConfig() {
        return null;
    }
}
