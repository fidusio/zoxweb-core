package org.zoxweb.server.net.ssl;


import org.zoxweb.server.io.ByteBufferUtil;
import org.zoxweb.server.logging.LogWrapper;
import org.zoxweb.server.net.BaseChannelOutputStream;
import org.zoxweb.server.net.SelectorController;
import org.zoxweb.server.io.IOBuffers;
import org.zoxweb.shared.io.SharedIOUtil;
import org.zoxweb.shared.net.IPAddress;
import org.zoxweb.shared.util.SUS;

import javax.net.ssl.*;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.nio.channels.SocketChannel;
import java.util.concurrent.atomic.AtomicBoolean;


public class SSLSessionConfig
        implements SSLConfigInt {
    public final static LogWrapper log = new LogWrapper(SSLSessionConfig.class.getName()).setEnabled(false);


    private volatile IOBuffers sslIOBuffers = null;


    // Incoming encrypted data
    //volatile ByteBuffer inSSLNetData = null;
    // Outgoing encrypted data
    //public volatile ByteBuffer outSSLNetData = null;
    // Decrypted data application data
    private volatile ByteBuffer inDecryptionBuffer = null;
    // the encrypted channel
    public volatile SocketChannel sslChannel = null;
    public volatile BaseChannelOutputStream sslOutputStream = null;
    /**
     * Reference to the selector controller, kept solely so {@link #close()} can call
     * {@code cancelSelectionKey(sslChannel)} / {@code cancelSelectionKey(remoteChannel)}.
     *
     * @deprecated Redundant and scheduled for removal. Per the NIO contract, closing a
     * {@code SelectableChannel} already cancels every key registered for it, and calling
     * {@code cancel()} on an already-cancelled key is a documented no-op. In {@link #close()}
     * the channels are closed <em>before</em> these calls, so the explicit cancellation does
     * nothing. The only residual effect is the {@code selector.wakeup()} performed inside
     * {@code SelectorController.cancelSelectionKey(...)}, which forces the selector to flush
     * its cancelled-key set promptly instead of on the next natural select cycle.
     *
     * <p>Impact of the planned removal (field + both {@code cancelSelectionKey} calls):</p>
     * <ul>
     *   <li><b>No correctness or fd-leak impact</b> — {@code channel.close()} releases the
     *       OS file descriptor immediately and cancels the keys regardless of the selector.</li>
     *   <li><b>Only observable effect</b> — on an otherwise idle selector, the dead
     *       {@link java.nio.channels.SelectionKey} objects may linger in {@code selector.keys()}
     *       until the next select wakeup. If prompt reaping is still wanted, route a single
     *       {@code wakeup()} through {@link #sslConnectionHelper} &rarr; the handler's
     *       {@code getSelectorController()} instead of holding this per-session field.</li>
     *   <li><b>Removes</b> the cross-thread visibility concern that currently forces this
     *       field to be {@code volatile} (written on the setup thread, read from {@link #close()}
     *       on worker / idle-timeout-scheduler threads with no other happens-before edge).</li>
     * </ul>
     *
     * Marking it {@code @Deprecated} now so all use sites
     * ({@code SSLNIOSocketHandler} writes, {@link #close()} reads) raise a compiler warning
     * and the removal can be done deliberately in a future change.
     */
    @Deprecated
    volatile SelectorController selectorController = null;

    volatile SocketChannel remoteChannel = null;
    volatile ByteBuffer inRemoteData = null;
    public volatile SSLConnectionHelper<SSLConfigInt> sslConnectionHelper = null;
    volatile boolean forcedClose = false;
    volatile IPAddress remoteConnection = null;
    private volatile String sniHostName = null;


    // used for remote connection creation only
    private final boolean clientMode;
    final SSLEngine sslEngine; // the crypto engine


    private final AtomicBoolean isClosed = new AtomicBoolean(false);
    private final AtomicBoolean hasBegan = new AtomicBoolean(false);

    public SSLSessionConfig(SSLContextInfo sslContext) {
        SUS.checkIfNulls("sslContext null", sslContext);
        this.clientMode = sslContext.isClient();
        this.sslEngine = sslContext.newInstance();
    }

    public SSLConnectionHelper<SSLConfigInt> getSSLConnectionHelper() {
        return sslConnectionHelper;
    }
    public void setSSLConnectionHelper(SSLConnectionHelper<SSLConfigInt> sslConnectionHelper){
        this.sslConnectionHelper = sslConnectionHelper;
    }

    public void forceCloseEnabled(boolean force) {
        this.forcedClose = force;
    }

    @Override
    public void close() {


        if (!isClosed.getAndSet(true)) {
            if (sslEngine != null) {

                try {
                    sslEngine.closeOutbound();
                    while (!forcedClose && hasBegan.get() && !sslEngine.isOutboundDone() && sslChannel.isOpen()) {
                        SSLEngineResult.HandshakeStatus hs = getHandshakeStatus();
                        switch (hs) {
                            case NEED_WRAP:
                            case NEED_UNWRAP:
                                sslConnectionHelper.publish(hs, null);
                                break;
                            default:
                                SharedIOUtil.close(sslChannel);
                        }
                    }

                } catch (Exception e) {
                    e.printStackTrace();
                }
            }


            SharedIOUtil.close(sslChannel);
            SharedIOUtil.close(remoteChannel);
            if (selectorController != null) {
                selectorController.cancelSelectionKey(sslChannel);
                selectorController.cancelSelectionKey(remoteChannel);
            }
            SharedIOUtil.close((AutoCloseable) sslConnectionHelper);
            // The net out-buffer is shared with writer threads: every TLS write wraps into it
            // under the output stream's monitor. Recycle the pair under that same monitor, so a
            // write another thread has in flight is over before its buffer goes back to the
            // pool — otherwise that thread keeps moving the position of a buffer the next
            // session already owns. The wait is bounded: the channel is closed above, so the
            // in-flight channel write fails at once; and a write arriving later is refused by
            // the closed check in CommonChannelOutputStream.write.
            BaseChannelOutputStream writeMonitor = sslOutputStream;
            if (writeMonitor != null) {
                synchronized (writeMonitor) {
                    SharedIOUtil.close(sslIOBuffers);
                }
            } else {
                SharedIOUtil.close(sslIOBuffers);
            }
            ByteBufferUtil.cache(inDecryptionBuffer, inRemoteData);
            SharedIOUtil.close(sslOutputStream);

            if (log.isEnabled()) log.getLogger().info("SSLSessionConfig-CLOSED " + Thread.currentThread() + " " +
                    sslChannel);// + " Address: " + connectionRemoteAddress);
//            TaskUtil.getDefaultTaskScheduler().queue(Const.TimeInMillis.SECOND.MILLIS, ()->
//                log.getLogger().info(SSLStateMachine.rates()));
        }


    }


    public boolean isClientMode() {
        return clientMode;
    }


    public boolean isClosed() {
        return isClosed.get();
    }


    public String getSNIHostName() {
        if (sniHostName == null) {
            synchronized (this) {
                if (sniHostName == null) {
                    SSLSession session = sslEngine.getSession();
                    if (session instanceof ExtendedSSLSession) {
                        ExtendedSSLSession extSession = (ExtendedSSLSession) session;
                        for (SNIServerName serverName : extSession.getRequestedServerNames()) {
                            if (serverName instanceof SNIHostName) {
                                sniHostName = ((SNIHostName) serverName).getAsciiName();
                            }
                        }
                    }
                }
            }
        }
        return sniHostName;
    }



    public IOBuffers beginHandshake(IOBuffers ioBuffers) throws SSLException {
        if (!hasBegan.get()) {
            if (!hasBegan.getAndSet(true)) {
                this.sslIOBuffers = ioBuffers != null ? ioBuffers : new IOBuffers();
                // set the ssl engine mode client or sever
                sslEngine.setUseClientMode(clientMode);
                if (sslIOBuffers.getInBuffer() == null || sslIOBuffers.getInBuffer().capacity() < getPacketBufferSize()) {
                    sslIOBuffers.setInBuffer(ByteBufferUtil.allocateByteBuffer(ByteBufferUtil.BufferType.HEAP, getPacketBufferSize()));
                }

                if (sslIOBuffers.getOutBuffer() == null || sslIOBuffers.getOutBuffer().capacity() < getPacketBufferSize()) {
                    sslIOBuffers.setOutBuffer(ByteBufferUtil.allocateByteBuffer(ByteBufferUtil.BufferType.HEAP, getPacketBufferSize()));
                }

                inDecryptionBuffer = ByteBufferUtil.allocateByteBuffer(ByteBufferUtil.BufferType.HEAP, getApplicationBufferSize());
                // start the handshake
                sslEngine.beginHandshake();
            }
        }
        return sslIOBuffers;
    }



    @Override
    public SSLEngine getSSLEngine() {
        return sslEngine;
    }

    @Override
    public ByteChannel getChannel() {
        return sslChannel;
    }



    @Override
    public IOBuffers getSSLIOBuffers() {
        return sslIOBuffers;
    }

    @Override
    public ByteBuffer getInDecryptedBuffer() {
        return inDecryptionBuffer;
    }
}
