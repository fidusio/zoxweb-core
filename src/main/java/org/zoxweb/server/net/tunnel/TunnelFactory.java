package org.zoxweb.server.net.tunnel;

import org.zoxweb.server.net.BaseChannelOutputStream;
import org.zoxweb.server.net.BaseSessionCallback;
import org.zoxweb.server.net.NIOSocket;
import org.zoxweb.server.net.ProtocolFactoryBase;
import org.zoxweb.server.net.ProtocolHandler;
import org.zoxweb.server.net.ssl.SSLContextInfo;
import org.zoxweb.server.net.ssl.SSLSessionConfig;
import org.zoxweb.shared.data.GenConfig;
import org.zoxweb.shared.net.IPAddress;
import org.zoxweb.shared.util.InstanceFactory;
import org.zoxweb.shared.util.NVGenericMap;
import org.zoxweb.shared.util.SUS;

import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;

/**
 * Factory of incoming connections that can become tunnels. Every accepted connection is a
 * {@link TunnelPlainHandler} or a {@link TunnelSSLHandler}; when it is established its
 * {@link TunnelInterceptor} decides whether it becomes a {@link TunnelSession} or gets regular
 * processing.
 * <p>
 * Two ways to use it:
 * <ul>
 * <li><b>Fixed remote</b> — every connection is a tunnel to one backend, each side plain or TLS:
 * <pre>
 *   server       remote
 *   plain        plain        port forwarding
 *   TLS          plain        TLS termination
 *   plain        TLS          TLS origination
 *   TLS          TLS          TLS re-encryption
 * </pre>
 * <pre>{@code
 * engine.addServerSocket(8443, 256,
 *     new TunnelFactory(new IPAddress("backend:443"), serverTLS, true, true));
 * }</pre></li>
 * <li><b>Programmatic</b> — your interceptor decides per connection; the others go to a regular
 * callback (an HTTP session, for example):
 * <pre>{@code
 * TunnelInterceptor interceptor = connection ->
 *     "backend.zoxweb.com".equals(connection.getSNIHostName())
 *         ? new TunnelSession(connection, new IPAddress("10.0.0.5:8443"), true, true)
 *         : null;
 * engine.addServerSocket(443, 256, new TunnelFactory(serverTLS, interceptor, MyHTTPSession::new));
 * }</pre></li>
 * </ul>
 * The factory is only a convenience: the two handlers and the session are public and can be
 * created by any {@code ProtocolFactory}.
 * <p>
 * JSON ({@code NIOConfig}) properties, fixed-remote mode: {@code remote_host},
 * {@code ssl_engine}, {@code remote_ssl}, {@code remote_cert_validation}, {@code timeout},
 * {@code connect_timeout}.
 */
public class TunnelFactory
        extends ProtocolFactoryBase<ProtocolHandler> {

    /** backend host:port */
    public static final String REMOTE_HOST = "remote_host";
    /** server TLS context; when present the server connection is TLS */
    public static final String SSL_ENGINE = "ssl_engine";
    /** true to dial the backend over TLS, default false */
    public static final String REMOTE_SSL = "remote_ssl";
    /** validate the backend certificate, default true */
    public static final String REMOTE_CERT_VALIDATION = "remote_cert_validation";
    /** idle circuit breaker ({@link org.zoxweb.server.net.IOTimeout}) on the server connection, default false */
    public static final String TIMEOUT = "timeout";
    /** backend connect timeout in seconds, default 5 */
    public static final String CONNECT_TIMEOUT = "connect_timeout";

    /**
     * The tunnel-specific scalar properties a bootstrap copies to the factory before
     * {@link #init()}.
     */
    public static final String[] CONFIG_PROPERTIES = {REMOTE_SSL, REMOTE_CERT_VALIDATION, TIMEOUT, CONNECT_TIMEOUT};

    public static final int DEFAULT_CONNECT_TIMEOUT = TunnelSession.DEFAULT_CONNECT_TIMEOUT;


    private volatile SSLContextInfo serverSSLContext;
    private volatile boolean timeout = false;

    // programmatic mode
    private volatile TunnelInterceptor interceptor;
    private volatile InstanceFactory.Creator<? extends BaseSessionCallback<?>> regularCreator;

    // fixed-remote mode
    private volatile InetSocketAddress remoteAddress;
    private volatile SSLContextInfo remoteSSLContext;
    private volatile int connectTimeout = DEFAULT_CONNECT_TIMEOUT;


    private volatile NIOSocket nioSocket;

    /**
     * For the JSON bootstrap: configured through the properties and {@link #init()}.
     */
    public TunnelFactory() {
    }

    /**
     * Fixed remote: every connection is a tunnel to {@code remoteAddress}.
     *
     * @param remoteAddress        the backend
     * @param serverSSLContext     server-mode context for a TLS server connection, null for a
     *                             plain one
     * @param remoteSSL            true to dial the backend over TLS
     * @param remoteCertValidation validate the backend certificate against the JVM trust store;
     *                             ignored when {@code remoteSSL} is false
     * @throws GeneralSecurityException if the client TLS context can't be created
     */
    public TunnelFactory(IPAddress remoteAddress, SSLContextInfo serverSSLContext,
                         boolean remoteSSL, boolean remoteCertValidation) throws GeneralSecurityException {
        SUS.checkIfNulls("null remote address", remoteAddress);
        this.remoteAddress = new InetSocketAddress(remoteAddress.getInetAddress(), remoteAddress.getPort());
        setServerSSLContext(serverSSLContext);
        if (remoteSSL)
            this.remoteSSLContext = new SSLContextInfo(this.remoteAddress, remoteCertValidation);
    }

    /**
     * Fixed remote over TLS, with a caller-built client context (own trust material, provider,
     * groups).
     *
     * @param serverSSLContext server-mode context for a TLS server connection, null for a plain
     *                         one
     * @param remoteSSLContext client-mode context, carries the backend address
     */
    public TunnelFactory(SSLContextInfo serverSSLContext, SSLContextInfo remoteSSLContext) {
        SUS.checkIfNulls("null remote ssl context", remoteSSLContext);
        if (!remoteSSLContext.isClient())
            throw new IllegalArgumentException("remote SSLContextInfo is not client mode");
        this.remoteAddress = remoteSSLContext.getClientAddress();
        this.remoteSSLContext = remoteSSLContext;
        setServerSSLContext(serverSSLContext);
    }

    /**
     * Programmatic: the interceptor decides, per established connection, tunnel or regular.
     *
     * @param serverSSLContext server-mode context for a TLS server connection, null for a plain
     *                         one
     * @param interceptor      decides tunnel or regular when a connection is established
     * @param regularCreator   creates the regular callback of each connection
     *                         ({@code BaseSessionCallback<SSLSessionConfig>} on a TLS port,
     *                         {@code BaseSessionCallback<BaseChannelOutputStream>} on a plain
     *                         one); null if the interceptor tunnels every connection
     */
    public TunnelFactory(SSLContextInfo serverSSLContext, TunnelInterceptor interceptor,
                         InstanceFactory.Creator<? extends BaseSessionCallback<?>> regularCreator) {
        SUS.checkIfNulls("null interceptor", interceptor);
        this.interceptor = interceptor;
        this.regularCreator = regularCreator;
        setServerSSLContext(serverSSLContext);
    }


    /**
     * The fixed-remote interceptor: always a tunnel to the configured backend.
     */
    private TunnelSession fixedRemote(TunnelConnection connection) throws Exception {
        InetSocketAddress remote = remoteAddress;
        if (remote == null)
            throw new IllegalStateException("tunnel factory not configured: remote address missing");
        NIOSocket nios = nioSocket;
        if (nios == null)
            throw new IllegalStateException("tunnel factory not configured: NIOSocket missing, call setNIOSocket");
        return new TunnelSession(nios, connection, remote, remoteSSLContext, connectTimeout);
    }

    @Override
    @SuppressWarnings("unchecked")
    public ProtocolHandler newInstance() {
        TunnelInterceptor ic = interceptor != null ? interceptor : this::fixedRemote;
        InstanceFactory.Creator<? extends BaseSessionCallback<?>> creator = regularCreator;
        BaseSessionCallback<?> regular = creator != null ? creator.newInstance() : null;

        if (serverSSLContext != null)
            return new TunnelSSLHandler(serverSSLContext, (BaseSessionCallback<SSLSessionConfig>) regular, ic, timeout);

        return new TunnelPlainHandler((BaseSessionCallback<BaseChannelOutputStream>) regular, ic, timeout);
    }

    @Override
    public String getName() {
        return "TunnelFactory";
    }

    /**
     * A plain connection is established at accept, so its interceptor — and the blocking remote
     * connect of a tunnel — runs inside its setup: that setup must run on a worker and never on
     * the selector thread. A TLS connection's setup is allocation only; its interceptor runs
     * later, on the worker that completes the client handshake.
     */
    @Override
    public boolean isComplexSetup() {
        return serverSSLContext == null;
    }

    /**
     * Configure the fixed-remote mode from the properties (JSON bootstrap).
     */
    @Override
    public void init() {
        NVGenericMap props = getProperties();

        Object remoteHost = props.getValue(REMOTE_HOST);
        if (remoteHost != null) {
            IPAddress ipAddress = new IPAddress(remoteHost.toString());
            remoteAddress = new InetSocketAddress(ipAddress.getInetAddress(), ipAddress.getPort());
        }

        Object sslEngine = props.getValue(SSL_ENGINE);
        if (sslEngine instanceof GenConfig)
            setServerSSLContext((SSLContextInfo) ((GenConfig) sslEngine).attachment());

        timeout = toBoolean(props.getValue(TIMEOUT), false);
        setConnectTimeout(toInt(props.getValue(CONNECT_TIMEOUT), DEFAULT_CONNECT_TIMEOUT));

        if (toBoolean(props.getValue(REMOTE_SSL), false)) {
            if (remoteAddress == null)
                throw new IllegalStateException(REMOTE_HOST + " missing");
            try {
                remoteSSLContext = new SSLContextInfo(remoteAddress, toBoolean(props.getValue(REMOTE_CERT_VALIDATION), true));
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("remote TLS context creation failed", e);
            }
        } else {
            remoteSSLContext = null;
        }
    }

    private static boolean toBoolean(Object value, boolean defaultValue) {
        if (value instanceof Boolean)
            return (Boolean) value;
        return value != null ? Boolean.parseBoolean(value.toString().trim()) : defaultValue;
    }

    private static int toInt(Object value, int defaultValue) {
        if (value instanceof Number)
            return ((Number) value).intValue();
        return value != null ? Integer.parseInt(value.toString().trim()) : defaultValue;
    }


    /**
     * @return the engine remote connections are added to, null if not set
     */
    public NIOSocket getNIOSocket() {
        return nioSocket;
    }

    /**
     * Set the engine remote connections are added to. Required for a fixed remote; an
     * interceptor creates its sessions itself and passes its own.
     *
     * @param nioSocket the engine, normally the one this factory's port is added to
     * @return this
     */
    public TunnelFactory setNIOSocket(NIOSocket nioSocket) {
        this.nioSocket = nioSocket;
        return this;
    }

    public TunnelInterceptor getInterceptor() {
        return interceptor;
    }

    public InetSocketAddress getRemoteAddress() {
        return remoteAddress;
    }

    public SSLContextInfo getServerSSLContext() {
        return serverSSLContext;
    }

    public TunnelFactory setServerSSLContext(SSLContextInfo serverSSLContext) {
        if (serverSSLContext != null && serverSSLContext.isClient())
            throw new IllegalArgumentException("server SSLContextInfo is client mode");
        this.serverSSLContext = serverSSLContext;
        return this;
    }

    public SSLContextInfo getRemoteSSLContext() {
        return remoteSSLContext;
    }

    /**
     * @return true if the server connection's idle circuit breaker
     * ({@link org.zoxweb.server.net.IOTimeout}) is on
     */
    public boolean isTimeout() {
        return timeout;
    }

    /**
     * @param timeout true to close a connection with no traffic in either direction for
     *                {@link ProtocolHandler#SESSION_TIMEOUT}
     * @return this
     */
    public TunnelFactory setTimeout(boolean timeout) {
        this.timeout = timeout;
        return this;
    }

    public int getConnectTimeout() {
        return connectTimeout;
    }

    /**
     * @param connectTimeoutInSec backend connect timeout in seconds (fixed-remote mode), at
     *                            least 1
     * @return this
     */
    public TunnelFactory setConnectTimeout(int connectTimeoutInSec) {
        if (connectTimeoutInSec < 1)
            throw new IllegalArgumentException("connect timeout must be greater than zero " + connectTimeoutInSec);
        this.connectTimeout = connectTimeoutInSec;
        return this;
    }
}
