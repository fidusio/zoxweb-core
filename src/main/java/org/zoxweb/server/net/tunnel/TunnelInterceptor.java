package org.zoxweb.server.net.tunnel;

/**
 * The interception point of an incoming connection: called once, when the connection is
 * established — at accept for a plain connection, when the handshake is done for a TLS one —
 * and before any of its data is processed.
 * <p>
 * It decides what the connection becomes:
 * <ul>
 * <li>return a {@link TunnelSession} created on the connection: the session establishes its
 * remote connection and takes over; the connection's regular processing never sees it;</li>
 * <li>return {@code null}: the connection gets its regular processing.</li>
 * </ul>
 * <pre>{@code
 * TunnelInterceptor interceptor = connection -> {
 *     if ("backend.zoxweb.com".equals(connection.getSNIHostName()))
 *         return new TunnelSession(connection, new IPAddress("10.0.0.5:8443"), true, true);
 *     return null; // regular processing
 * };
 * }</pre>
 * How the remote is chosen (configuration, filters, the requested domain, the client address,
 * the local port) is entirely the interceptor's business.
 */
public interface TunnelInterceptor {

    /**
     * @param connection the established incoming connection
     * @return a tunnel session created on {@code connection}, or null for regular processing
     * @throws Exception to refuse the connection: it is closed
     */
    TunnelSession intercept(TunnelConnection connection) throws Exception;
}
