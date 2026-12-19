package org.zoxweb.server.net;

import org.zoxweb.server.net.ssl.SSLContextInfo;
import org.zoxweb.server.net.ssl.SSLSessionConfig;
import org.zoxweb.server.net.tunnel.TunnelConnection;
import org.zoxweb.server.net.tunnel.TunnelFactory;
import org.zoxweb.server.net.tunnel.TunnelInterceptor;
import org.zoxweb.server.net.tunnel.TunnelSession;
import org.zoxweb.server.security.SecUtil;
import org.zoxweb.server.task.TaskUtil;
import org.zoxweb.shared.io.SharedIOUtil;
import org.zoxweb.shared.net.IPAddress;
import org.zoxweb.shared.util.InstanceFactory;
import org.zoxweb.shared.util.ParamUtil;
import org.zoxweb.shared.util.SUS;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.security.GeneralSecurityException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Starts tunnels built on {@link TunnelFactory}, to test and use them.
 * <p>
 * Two ways:
 * <ul>
 * <li><b>Fixed remote</b>: one local port, every connection relayed to one remote
 * {@code host:port} — {@link #start(NIOSocket, int, IPAddress, SSLContextInfo, boolean, boolean)}.</li>
 * <li><b>Interceptor</b>: one local port, each connection is looked at when it is established
 * and either tunnelled to a remote or given regular processing —
 * {@link #start(NIOSocket, int, SSLContextInfo, TunnelInterceptor, InstanceFactory.Creator)},
 * with {@link #domainInterceptor(Map, IPAddress, boolean, boolean, boolean)} as a ready
 * interceptor that routes by the domain the client asked for.</li>
 * </ul>
 * From the command line, see {@link #main(String...)}.
 */
public final class TunnelUtil {

    private TunnelUtil() {
    }

    /**
     * Regular processing used by the command line when the interceptor does not tunnel a
     * connection: answers the first data with a small HTTP response that says so, then closes.
     * Readable from a browser, curl or a raw socket.
     *
     * @param <CF> the connection's configuration type (plain or TLS)
     */
    public static class RegularReply<CF>
            extends BaseSessionCallback<CF> {
        @Override
        public void accept(ByteBuffer byteBuffer) {
            ((Buffer) byteBuffer).clear();
            try {
                Object config = getConfig();
                String domain = config instanceof SSLSessionConfig ? ((SSLSessionConfig) config).getSNIHostName() : null;
                String body = "TunnelUtil: regular processing, not tunnelled\r\n"
                        + "domain: " + domain + "\r\n"
                        + "client: " + getRemoteAddress() + "\r\n";
                byte[] content = SUS.getBytes(body);
                get().write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: " + content.length
                        + "\r\nConnection: close\r\n\r\n");
                get().write(content);
            } catch (IOException e) {
                // the client is gone
            }
            SharedIOUtil.close(get());
        }

        @Override
        public void exception(Throwable e) {
        }
    }

    /**
     * Start a tunnel on a local port to one fixed remote.
     *
     * @param nioSocket            the engine that accepts the local connections
     * @param localPort            the local listening port
     * @param remote               the remote {@code host:port} every accepted connection is
     *                             relayed to
     * @param serverSSLContext     server-mode TLS context to accept TLS on the local port, null
     *                             to accept plain connections
     * @param remoteSSL            true to connect to the remote over TLS
     * @param remoteCertValidation true to validate the remote's certificate against the JVM
     *                             trust store; ignored when {@code remoteSSL} is false
     * @return the selection key of the listening socket; close its channel to stop the tunnel
     * @throws IOException              if the local port can't be opened
     * @throws GeneralSecurityException if the client TLS context for the remote can't be created
     */
    public static SelectionKey start(NIOSocket nioSocket, int localPort, IPAddress remote, SSLContextInfo serverSSLContext,
                                     boolean remoteSSL, boolean remoteCertValidation)
            throws IOException, GeneralSecurityException {
        return start(nioSocket, localPort, new TunnelFactory(remote, serverSSLContext, remoteSSL, remoteCertValidation));
    }

    /**
     * Start a local port whose connections are decided by an interceptor: tunnel or regular.
     *
     * @param nioSocket        the engine that accepts the local connections
     * @param localPort        the local listening port
     * @param serverSSLContext server-mode TLS context to accept TLS on the local port, null to
     *                         accept plain connections
     * @param interceptor      called once per established connection; returns a
     *                         {@link TunnelSession} to tunnel it, null for regular processing
     * @param regularCreator   creates the regular callback of each connection, null if the
     *                         interceptor tunnels every connection
     * @return the selection key of the listening socket; close its channel to stop it
     * @throws IOException if the local port can't be opened
     */
    public static SelectionKey start(NIOSocket nioSocket, int localPort, SSLContextInfo serverSSLContext,
                                     TunnelInterceptor interceptor,
                                     InstanceFactory.Creator<? extends BaseSessionCallback<?>> regularCreator)
            throws IOException {
        return start(nioSocket, localPort, new TunnelFactory(serverSSLContext, interceptor, regularCreator));
    }

    /**
     * Start a local port with a prepared factory (custom timeout, connect timeout or client TLS
     * context).
     *
     * @param nioSocket the engine that accepts the local connections
     * @param localPort the local listening port
     * @param factory   the configured tunnel factory
     * @return the selection key of the listening socket; close its channel to stop it
     * @throws IOException if the local port can't be opened
     */
    public static SelectionKey start(NIOSocket nioSocket, int localPort, TunnelFactory factory) throws IOException {
        if (factory.getNIOSocket() == null)
            factory.setNIOSocket(nioSocket);
        return nioSocket.addServerSocket(new InetSocketAddress(localPort), 256, factory);
    }

    /**
     * A ready interceptor that routes by the domain the client asked for in its TLS handshake
     * (SNI).
     * <ul>
     * <li>The domain is in {@code routes}: the connection is tunnelled to that route's remote.</li>
     * <li>It is not, and {@code defaultRemote} is set: the connection is tunnelled to
     * {@code defaultRemote}.</li>
     * <li>Otherwise: null, the connection gets regular processing.</li>
     * </ul>
     * A plain connection has no domain, so only the default applies to it. Domain names are
     * compared without case.
     *
     * @param nioSocket            the engine the remote connections are added to
     * @param routes               domain to remote {@code host:port}
     * @param defaultRemote        the remote for a connection that matches no route, null for
     *                             regular processing
     * @param remoteSSL            true to connect to the remotes over TLS
     * @param remoteCertValidation true to validate the remotes' certificates; ignored when
     *                             {@code remoteSSL} is false
     * @param verbose              true to print each decision
     * @return the interceptor
     * @throws GeneralSecurityException if a client TLS context can't be created
     */
    public static TunnelInterceptor domainInterceptor(final NIOSocket nioSocket, Map<String, IPAddress> routes, IPAddress defaultRemote,
                                                      boolean remoteSSL, boolean remoteCertValidation, boolean verbose)
            throws GeneralSecurityException {
        // one remote address and one client TLS context per route, built once and reused
        final Map<String, InetSocketAddress> addresses = new LinkedHashMap<>();
        final Map<InetSocketAddress, SSLContextInfo> contexts = new LinkedHashMap<>();
        if (routes != null) {
            for (Map.Entry<String, IPAddress> route : routes.entrySet()) {
                InetSocketAddress address = new InetSocketAddress(route.getValue().getInetAddress(), route.getValue().getPort());
                addresses.put(route.getKey().toLowerCase(), address);
                if (remoteSSL)
                    contexts.put(address, new SSLContextInfo(address, remoteCertValidation));
            }
        }
        final InetSocketAddress defaultAddress = defaultRemote != null
                ? new InetSocketAddress(defaultRemote.getInetAddress(), defaultRemote.getPort()) : null;
        if (defaultAddress != null && remoteSSL && !contexts.containsKey(defaultAddress))
            contexts.put(defaultAddress, new SSLContextInfo(defaultAddress, remoteCertValidation));

        return new TunnelInterceptor() {
            @Override
            public TunnelSession intercept(TunnelConnection connection) throws Exception {
                String domain = connection.getSNIHostName();
                InetSocketAddress remote = domain != null ? addresses.get(domain.toLowerCase()) : null;
                if (remote == null)
                    remote = defaultAddress;

                if (verbose)
                    System.out.println("connection from " + connection.getClientAddress()
                            + " domain: " + domain
                            + (remote != null ? " -> tunnel to " + remote : " -> regular processing"));

                return remote != null
                        ? new TunnelSession(nioSocket, connection, remote, contexts.get(remote), TunnelSession.DEFAULT_CONNECT_TIMEOUT)
                        : null;
            }
        };
    }

    private static void usage() {
        System.err.println("usage: TunnelUtil -port <localPort> [-remote <host:port>] [-route <domain>=<host:port>]...");
        System.err.println("         [-keystore <file> -kspassword <password> [-kstype <type, default PKCS12>]]   accept TLS on the local port");
        System.err.println("         [-remoteSSL <true|false>]      connect to the remotes over TLS, default false");
        System.err.println("         [-certValidation <true|false>] with -remoteSSL true: validate the remote certificate, default true");
        System.err.println("         [-timeout <true|false>]        close a connection that is idle for 2.5 minutes, default false");
        System.err.println("         [-connectTimeout <sec>]        remote connect timeout (without -route), default " + TunnelFactory.DEFAULT_CONNECT_TIMEOUT);
        System.err.println("every option takes a value; give -remote, or one or more -route, or both");
        System.err.println();
        System.err.println("fixed remote, every connection is tunnelled to -remote:");
        System.err.println("  plain -> plain : TunnelUtil -port 2222 -remote 10.0.0.5:22");
        System.err.println("  TLS   -> plain : TunnelUtil -port 8443 -remote 10.0.0.5:80 -keystore server.p12 -kspassword secret");
        System.err.println("  plain -> TLS   : TunnelUtil -port 8080 -remote example.com:443 -remoteSSL true");
        System.err.println("  TLS   -> TLS   : TunnelUtil -port 9443 -remote example.com:443 -remoteSSL true -keystore server.p12 -kspassword secret");
        System.err.println();
        System.err.println("interceptor, each connection is decided by the domain the client asked for (needs -keystore):");
        System.err.println("  TunnelUtil -port 8443 -keystore server.p12 -kspassword secret -route backend.zoxweb.com=10.0.0.5:80");
        System.err.println("      backend.zoxweb.com -> tunnel to 10.0.0.5:80; any other domain -> regular processing (a small text reply)");
        System.err.println("  add -remote <host:port> to tunnel the other domains there instead of regular processing");
    }

    /**
     * Command line.
     * <pre>
     * TunnelUtil -port &lt;localPort&gt; [-remote &lt;host:port&gt;] [-route &lt;domain&gt;=&lt;host:port&gt;]...
     *     [-keystore &lt;file&gt; -kspassword &lt;password&gt; [-kstype &lt;type&gt;]]
     *     [-remoteSSL &lt;true|false&gt;] [-certValidation &lt;true|false&gt;]
     *     [-timeout &lt;true|false&gt;] [-connectTimeout &lt;sec&gt;]
     * </pre>
     * Every option takes a value: the argument parser reads the word after an option as its
     * value.
     * <ul>
     * <li>Only {@code -remote}: fixed remote, every connection is tunnelled there.</li>
     * <li>One or more {@code -route}: the interceptor. A TLS connection asking for a routed
     * domain is tunnelled to that route's remote; any other connection is tunnelled to
     * {@code -remote} if given, otherwise it gets regular processing ({@link RegularReply}).
     * Each decision is printed.</li>
     * </ul>
     *
     * @param args see above
     */
    public static void main(String... args) {
        try {
            ParamUtil.ParamMap params = ParamUtil.parse("-", args);
            int localPort = params.intValue("-port");

            String remoteParam = params.stringValue("-remote", true);
            IPAddress remote = remoteParam != null ? new IPAddress(remoteParam) : null;

            Map<String, IPAddress> routes = new LinkedHashMap<>();
            List<String> routeParams = params.lookup("-route");
            if (routeParams != null) {
                for (String route : routeParams) {
                    int index = route != null ? route.indexOf('=') : -1;
                    if (index < 1 || index == route.length() - 1)
                        throw new IllegalArgumentException("invalid -route, expected <domain>=<host:port>: " + route);
                    routes.put(route.substring(0, index).trim(), new IPAddress(route.substring(index + 1).trim()));
                }
            }

            if (remote == null && routes.isEmpty())
                throw new IllegalArgumentException("give -remote, or one or more -route");

            String keystore = params.stringValue("-keystore", true);
            SSLContextInfo serverSSLContext = null;
            if (keystore != null) {
                String ksType = params.stringValue("-kstype", "PKCS12");
                String ksPassword = params.stringValue("-kspassword");
                SSLContext sslContext = SecUtil.initSSLContext(keystore, ksType, ksPassword.toCharArray(), null, null, null);
                serverSSLContext = new SSLContextInfo(sslContext);
            }

            boolean remoteSSL = params.booleanValue("-remoteSSL", true);
            boolean remoteCertValidation = !params.nameExists("-certValidation") || params.booleanValue("-certValidation");
            boolean timeout = params.nameExists("-timeout") && params.booleanValue("-timeout");

            NIOSocket nioSocket = new NIOSocket(TaskUtil.defaultTaskProcessor(), TaskUtil.defaultTaskScheduler());

            TunnelFactory factory;
            if (routes.isEmpty()) {
                // fixed remote
                factory = new TunnelFactory(remote, serverSSLContext, remoteSSL, remoteCertValidation)
                        .setConnectTimeout(params.intValue("-connectTimeout", TunnelFactory.DEFAULT_CONNECT_TIMEOUT));
            } else {
                // interceptor: decided per connection, by the requested domain
                if (serverSSLContext == null)
                    System.out.println("WARNING: -route needs -keystore: a plain connection carries no domain, so no route can match");
                final boolean tls = serverSSLContext != null;
                factory = new TunnelFactory(serverSSLContext,
                        domainInterceptor(nioSocket, routes, remote, remoteSSL, remoteCertValidation, true),
                        new InstanceFactory.Creator<BaseSessionCallback<?>>() {
                            @Override
                            public BaseSessionCallback<?> newInstance() {
                                return tls ? new RegularReply<SSLSessionConfig>() : new RegularReply<BaseChannelOutputStream>();
                            }
                        });
            }
            factory.setTimeout(timeout);

            start(nioSocket, localPort, factory);

            String remoteMode = remoteSSL ? " (TLS)" : " (plain)";
            System.out.println("TunnelUtil started: local port " + localPort + (serverSSLContext != null ? " (TLS)" : " (plain)")
                    + ", idle timeout " + (factory.isTimeout() ? "on" : "off"));
            if (routes.isEmpty()) {
                System.out.println("  every connection -> tunnel to " + remote.getInetAddress() + ":" + remote.getPort() + remoteMode
                        + ", connect timeout " + factory.getConnectTimeout() + "s");
            } else {
                for (Map.Entry<String, IPAddress> route : routes.entrySet())
                    System.out.println("  domain " + route.getKey() + " -> tunnel to "
                            + route.getValue().getInetAddress() + ":" + route.getValue().getPort() + remoteMode);
                System.out.println("  any other connection -> " + (remote != null
                        ? "tunnel to " + remote.getInetAddress() + ":" + remote.getPort() + remoteMode
                        : "regular processing"));
            }
        } catch (Exception e) {
            e.printStackTrace();
            usage();
            TaskUtil.defaultTaskScheduler().close();
            TaskUtil.defaultTaskProcessor().close();
        }
    }
}
