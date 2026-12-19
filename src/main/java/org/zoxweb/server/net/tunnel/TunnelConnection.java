package org.zoxweb.server.net.tunnel;

import org.zoxweb.server.net.BaseChannelOutputStream;
import org.zoxweb.server.net.ProtocolHandler;
import org.zoxweb.server.net.ssl.SSLConfigInt;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.SocketChannel;

/**
 * An established incoming connection that a {@link TunnelSession} can be created on: what a
 * {@link TunnelInterceptor} looks at to decide, and what the session needs to take over.
 * <p>
 * Implemented by {@link TunnelPlainHandler} and {@link TunnelSSLHandler}.
 */
public interface TunnelConnection {

    /**
     * @return true if the incoming connection is TLS
     */
    boolean isTLS();

    /**
     * @return the domain name the client asked for in its TLS handshake (SNI), null on a plain
     * connection or if the client sent none
     */
    String getSNIHostName();

    /**
     * @return the client's address, null if it can't be read
     */
    InetSocketAddress getClientAddress();

    /**
     * @return the local port the client connected to
     */
    int getLocalPort();

    /**
     * @return the stream that writes to the client, plain or encrypting on its own
     * @throws IOException if the stream can't be created
     */
    BaseChannelOutputStream getOutputStream() throws IOException;

    /**
     * @return the connection's protocol handler
     */
    ProtocolHandler getProtocolHandler();

    /**
     * @return the connection's channel
     */
    SocketChannel getChannel();

    /**
     * @return the connection's TLS configuration, null on a plain connection
     */
    SSLConfigInt getSSLConfig();
}
