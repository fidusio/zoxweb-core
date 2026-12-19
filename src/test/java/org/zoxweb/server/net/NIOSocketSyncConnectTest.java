package org.zoxweb.server.net;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.zoxweb.server.net.common.TCPSessionCallback;
import org.zoxweb.server.net.ssl.SSLConfigInt;
import org.zoxweb.server.task.TaskUtil;
import org.zoxweb.shared.io.SharedIOUtil;
import org.zoxweb.shared.net.IPAddress;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code NIOSocket.addClientSocket(callback, timeout, true)}: the synchronous connect.
 */
public class NIOSocketSyncConnectTest {

    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
    private static NIOSocket nioSocket;

    static class Client extends TCPSessionCallback {
        final AtomicInteger connected = new AtomicInteger();
        final AtomicInteger exceptions = new AtomicInteger();
        volatile Thread connectedThread;

        Client(IPAddress address) {
            super(address);
        }

        @Override
        public void accept(ByteBuffer byteBuffer) {
            byteBuffer.clear();
        }

        @Override
        public void exception(Throwable e) {
            exceptions.incrementAndGet();
        }

        @Override
        protected void connectedFinished() {
            connectedThread = Thread.currentThread();
            connected.incrementAndGet();
        }

        @Override
        protected void sslUpgraded(SSLConfigInt sslConfig) {
        }
    }

    @BeforeAll
    static void start() throws IOException {
        nioSocket = new NIOSocket(TaskUtil.defaultTaskProcessor(), TaskUtil.defaultTaskScheduler());
    }

    @AfterAll
    static void stop() {
        SharedIOUtil.close(nioSocket);
    }

    @Test
    public void connectedOnTheCallingThread() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 4, LOOPBACK)) {
            Client client = new Client(new IPAddress(LOOPBACK.getHostAddress(), server.getLocalPort()));
            SelectionKey key = nioSocket.addClientSocket(client, 5, true);
            try {
                // everything is done when the call returns, on the calling thread
                assertNotNull(key);
                assertEquals(1, client.connected.get(), "connectedFinished() was not called before the return");
                assertEquals(Thread.currentThread(), client.connectedThread, "connected(key) ran on another thread");
                assertTrue(((SocketChannel) client.getChannel()).isConnected());
                assertNotNull(client.getOutputStream());
                assertEquals(0, client.exceptions.get());
                // the selector never used a connect key: the channel is registered for reads
                assertEquals(SelectionKey.OP_READ, key.interestOps());
            } finally {
                SharedIOUtil.close(client);
            }
        }
    }

    @Test
    public void refusedIsThrownAndReportedOnce() throws Exception {
        int port;
        try (ServerSocket server = new ServerSocket(0, 4, LOOPBACK)) {
            port = server.getLocalPort();
        }
        // nothing listens on that port now
        Client client = new Client(new IPAddress(LOOPBACK.getHostAddress(), port));
        assertThrows(IOException.class, () -> nioSocket.addClientSocket(client, 5, true));
        assertEquals(1, client.exceptions.get(), "exception() calls");
        assertEquals(0, client.connected.get());
        assertTrue(!((SocketChannel) client.getChannel()).isOpen(), "channel left open");
    }

    @Test
    public void noAnswerEndsAtTheTimeoutAndIsReportedOnce() {
        // an address that answers nothing: the connect can only end by the timeout, or at once
        // if this machine has no route to it
        Client client = new Client(new IPAddress("10.255.255.1", 81));
        long start = System.currentTimeMillis();
        assertThrows(IOException.class, () -> nioSocket.addClientSocket(client, 1, true));
        long elapsed = System.currentTimeMillis() - start;
        System.out.println("synchronous connect with no answer ended after " + elapsed + " ms");
        assertTrue(elapsed < 4000, "the 1 second connect timeout was not applied: " + elapsed + " ms");
        assertEquals(1, client.exceptions.get(), "exception() calls");
        assertEquals(0, client.connected.get());
    }

    @Test
    public void asynchronousConnectStillWorks() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 4, LOOPBACK)) {
            Client client = new Client(new IPAddress(LOOPBACK.getHostAddress(), server.getLocalPort()));
            nioSocket.addClientSocket(client, 5);
            try {
                long deadline = System.currentTimeMillis() + 5000;
                while (client.connected.get() == 0 && System.currentTimeMillis() < deadline)
                    Thread.sleep(10);
                assertEquals(1, client.connected.get(), "asynchronous connect did not complete");
                assertTrue(client.connectedThread != Thread.currentThread(), "asynchronous connected(key) ran on the calling thread");
            } finally {
                SharedIOUtil.close(client);
            }
        }
    }
}
