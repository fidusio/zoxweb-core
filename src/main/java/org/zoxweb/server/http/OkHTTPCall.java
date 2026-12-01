/*
 * Copyright (c) 2012-2026 XlogistX.IO Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.zoxweb.server.http;

import okhttp3.*;
import okio.BufferedSink;
import org.zoxweb.server.io.ByteBufferUtil;
import org.zoxweb.server.io.IOUtil;
import org.zoxweb.server.io.UByteArrayInputStream;
import org.zoxweb.server.logging.LogWrapper;
import org.zoxweb.server.net.ssl.SSLCheckDisabler;
import org.zoxweb.server.util.GSONUtil;
import org.zoxweb.shared.http.*;
import org.zoxweb.shared.io.SharedIOUtil;
import org.zoxweb.shared.net.IPAddress;
import org.zoxweb.shared.task.ConsumerCallback;
import org.zoxweb.shared.util.*;

import javax.net.ssl.X509TrustManager;
import java.io.*;
import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HTTP client that executes the call described by an {@link HTTPMessageConfigInterface}
 * on top of OkHttp.
 * <p>
 * The message config is the whole description of the call: URL, URI, method, headers,
 * parameters, content, authorization, proxy, redirect and certificate check. This class
 * turns it into an OkHttp request, executes it and converts the result to an
 * {@link HTTPResponseData}.
 * <p>
 * Ways to execute a call:
 * <ul>
 * <li>{@link #sendRequest()}: synchronous, on the calling thread. The response body is
 * returned in memory, or streamed to an output stream attached to the message config
 * with {@link HTTPMessageConfigInterface#setOutputStream(OutputStream, boolean)}.</li>
 * <li>{@link #asyncRequest(ConsumerCallback)}: asynchronous, the result is delivered to
 * a callback on an OkHttp dispatcher thread; the response body is always in memory.</li>
 * <li>the static {@code send(...)} helpers: one-line synchronous calls that also record
 * the call duration in {@link #OK_HTTP_CALLS} and optionally decode the response body
 * into an object.</li>
 * </ul>
 * <p>
 * How the request is built from the message config:
 * <ul>
 * <li><b>URL</b>: the URL and URI are joined, and every <code>{name}</code> placeholder
 * in the result is replaced by the url encoded value of the parameter of that name.</li>
 * <li><b>Authorization</b>: basic credentials embedded in the URL
 * (<code>user:password@host</code>) take precedence, otherwise the authorization of the
 * message config is used.</li>
 * <li><b>Body</b>:
 * <ul>
 * <li>url encoded content: the parameters are appended to the query string for a GET,
 * and sent as the body for the other methods;</li>
 * <li>multipart form data: one part per parameter, see {@link RBNamedValue} for the
 * file and stream parts;</li>
 * <li>anything else, GET excepted: the content of the message config, read from
 * {@link HTTPMessageConfigInterface#getContentAsIS()}.</li>
 * </ul></li>
 * </ul>
 * <p>
 * Which OkHttp client is used:
 * <ul>
 * <li>the client passed to the constructor or to {@code send(...)}, if not null;</li>
 * <li>otherwise one of two shared clients, with or without certificate check, each
 * with its own connection pool. They are used whenever the message config has no proxy
 * and has redirect enabled; their timeouts are fixed and the timeout of the message
 * config is not applied;</li>
 * <li>otherwise, with a proxy or with redirect disabled, a new client built for this
 * call from the message config, with the OkHttp default connection pool.</li>
 * </ul>
 * An instance is bound to one message config and is meant for one call.
 *
 * @see HTTPMessageConfigInterface
 * @see HTTPResponseData
 */
public class OkHTTPCall {

    /**
     * Logger of the class, disabled by default.
     */
    public static final LogWrapper log = new LogWrapper(OkHTTPCall.class).setEnabled(false);

    /**
     * Request body of one multipart form data part whose value is a {@link File} or an
     * {@link InputStream}, typically a file upload.
     * <p>
     * The part is described by a {@link NamedValue}: its value is the file or the
     * stream, and its properties supply the media type
     * ({@link HTTPConst.CNP#MEDIA_TYPE}), the file name ({@link HTTPConst.CNP#FILENAME})
     * and the content length ({@link HTTPConst.CNP#CONTENT_LENGTH}), which must be set
     * unless the transfer is chunked. A value of any other type produces an empty part.
     * <p>
     * The stream, opened here for a file or supplied by the caller, is closed once the
     * part has been written.
     */
    static class RBNamedValue
            extends RequestBody {

        private final NamedValue<?> namedValue;
        private final boolean isTransferChunked;

        RBNamedValue(NamedValue<?> nvc, boolean isTransferChunked) {
            this.namedValue = nvc;
            this.isTransferChunked = isTransferChunked;
        }

        /**
         * @return the media type from the part properties, null if not set
         */
        @Override
        public MediaType contentType() {
            HTTPMediaType mt = namedValue.getProperties().getValue(HTTPConst.CNP.MEDIA_TYPE);
            return mt != null ? MediaType.parse(mt.getValue()) : null;
        }

        /**
         * @return the content length from the part properties, -1 if the transfer is chunked
         */
        @Override
        public long contentLength() {
            if (isTransferChunked) {
                return -1;
            }
            return namedValue.getProperties().getValue(HTTPConst.CNP.CONTENT_LENGTH);
        }

        /**
         * Copy the file or the stream of the part to the connection, then close it.
         *
         * @param bufferedSink to write to the connection stream
         * @throws IOException in case of error
         */
        @Override
        public void writeTo(BufferedSink bufferedSink) throws IOException {
            InputStream is = null;
            long totalRead = 0;
            byte[] buffer = null;
            try {
                if (log.isEnabled()) log.getLogger().info("namedvalue " + namedValue);
                if (namedValue.getValue() != null) {
                    if (namedValue.getValue() instanceof File) {
                        is = new FileInputStream((File) namedValue.getValue());
                    } else if (namedValue.getValue() instanceof InputStream) {
                        is = (InputStream) namedValue.getValue();
                    }

                    if (is != null) {
                        buffer = ByteBufferUtil.allocateByteArray(SharedIOUtil.K_8);

                        int bytesRead;
                        while ((bytesRead = is.read(buffer)) != -1) {
                            bufferedSink.write(buffer, 0, bytesRead);
                            totalRead += bytesRead;
                        }
                    }
                }
            } finally {
                ByteBufferUtil.cache(buffer);
                SharedIOUtil.close(is);
                if (log.isEnabled())
                    log.getLogger().info("TotalRead :" + totalRead + " content-length: " + contentLength());
            }
        }
    }

    /**
     * Request body read from an {@link InputStream}: the content of the message config,
     * the url encoded parameters, or a JSON multipart part.
     * <p>
     * Unless the transfer is chunked, the content length is taken from
     * {@link InputStream#available()}, so the stream must report its full remaining
     * size, and the stream is closed once the body has been written. With a chunked
     * transfer the length is not announced and the stream is left open here; it is
     * closed at the end of {@link OkHTTPCall#sendRequest()}.
     */
    static class RBBinaryContent
            extends RequestBody {

        private final MediaType mediaType;
        private final InputStream contentAsIS;
        private final boolean isTransferChunked;

        /**
         * A JSON body, the serialized form of the map.
         *
         * @param nvgm to send as application/json
         */
        RBBinaryContent(NVGenericMap nvgm) {
            this(MediaType.parse(HTTPMediaType.APPLICATION_JSON.getValue()),
                    new UByteArrayInputStream(SUS.getBytes(GSONUtil.toJSONDefault(nvgm))),
                    false);
        }

        /**
         * A text body, sent as UTF-8.
         *
         * @param mediaType of the body, null to rely on the Content-Type header of the request
         * @param content   the text, null or empty for an empty body
         */
        RBBinaryContent(MediaType mediaType, String content) {
            this(mediaType,
                    SUS.isNotEmpty(content) ? new UByteArrayInputStream(SUS.getBytes(content)) : new ByteArrayInputStream(Const.EMPTY_BYTE_ARRAY),
                    false);
        }

        /**
         * A body read from a stream.
         *
         * @param mediaType         of the body, null to rely on the Content-Type header of the request
         * @param contentAsIS       the stream to send
         * @param isTransferChunked true if the body is sent chunked, without a content length
         */
        RBBinaryContent(MediaType mediaType, InputStream contentAsIS, boolean isTransferChunked) {
            this.mediaType = mediaType;
            this.contentAsIS = contentAsIS;
            this.isTransferChunked = isTransferChunked;

        }

        /**
         * @return the content type
         */

        @Override
        public MediaType contentType() {
            return mediaType;
        }

        /**
         * @return the bytes available in the stream, -1 if the transfer is chunked
         * @throws IOException if the stream size can't be read
         */
        @Override
        public long contentLength() throws IOException {
            if (isTransferChunked)
                return -1;
            if (contentAsIS != null)
                return contentAsIS.available();

            return super.contentLength();
        }

        /**
         * Copy the stream to the connection, and close it unless the transfer is chunked.
         *
         * @param bufferedSink to write to the connection stream
         * @throws IOException in case of error
         */
        @Override
        public void writeTo(BufferedSink bufferedSink)
                throws IOException {

            byte[] buffer = ByteBufferUtil.allocateByteArray(SharedIOUtil.K_8); // 8KB buffer
            int bytesRead;
            try {
                while ((bytesRead = contentAsIS.read(buffer)) != -1) {
                    bufferedSink.write(buffer, 0, bytesRead);
                }
            } finally {
                ByteBufferUtil.cache(buffer);
                if (!isTransferChunked)
                    SharedIOUtil.close(contentAsIS);
            }

            if (log.isEnabled()) log.getLogger().info("Finished");

        }
    }


    /**
     * Counter of the calls made through the static {@code send(...)} helpers and of
     * their durations. A call is registered when a response was received, successful or
     * not; a call that failed without a response is not counted.
     */
    public final static RateCounter OK_HTTP_CALLS = new RateCounter("ok-http-calls", "This counter is used the send static functions it capture the whole call duration including parameter formatting, call, result decoding.");

    /**
     * Global switch of the network part of {@link #sendRequest()}, true by default.
     * When set to false, {@link #sendRequest()} returns null without building or
     * sending anything. It exists to measure the cost of the call path without a
     * server; it is not meant to be turned off in normal operation.
     */
    public final static AtomicBoolean ENABLE_HTTP = new AtomicBoolean(true);
    private final HTTPMessageConfigInterface hmci;


    // shared client with certificate check: redirect on, no proxy, 40 seconds timeouts,
    // pool of 20 idle connections kept alive 20 seconds
    private static final OkHttpClient sslEnabledClient = createOkHttpBuilder(null, true, null, HTTPMessageConfigInterface.DEFAULT_TIMEOUT_60_SECOND, true, 20, HTTPMessageConfigInterface.DEFAULT_TIMEOUT_20_SECOND).build();
    // shared client without certificate check: redirect on, no proxy, 20 seconds timeouts,
    // pool of 20 idle connections kept alive 20 seconds
    private static final OkHttpClient sslDisabledClient = createOkHttpBuilder(null, true, null, HTTPMessageConfigInterface.DEFAULT_TIMEOUT_20_SECOND, false, 20, HTTPMessageConfigInterface.DEFAULT_TIMEOUT_20_SECOND).build();

    private final OkHttpClient okHttpClient;

    /**
     * Create a pre-configured OkHttp client builder. The caller can adjust it further
     * before calling {@code build()}, and pass the resulting client to the constructor
     * or to the {@code send(...)} helpers to reuse it across calls.
     *
     * @param executorService  the executor of the asynchronous calls, null for the OkHttp default
     * @param enableRedirect   true to follow redirects, http and https alike
     * @param proxy            the proxy to go through, null for a direct connection
     * @param timeoutInSecond  the connect, read and write timeout, in seconds, 0 for no timeout
     * @param enableSSLCheck   false to accept any server certificate and host name,
     *                         for self-signed servers; true for the standard validation
     * @param connectionPool   the maximum number of idle connections to keep,
     *                         0 or less for the OkHttp default pool
     * @param kaTimeoutSecond  how long an idle connection is kept alive, in seconds;
     *                         used only if connectionPool is greater than 0
     * @return the builder
     */
    public static OkHttpClient.Builder createOkHttpBuilder(ExecutorService executorService,
                                                           boolean enableRedirect,
                                                           IPAddress proxy,
                                                           long timeoutInSecond,
                                                           boolean enableSSLCheck,
                                                           int connectionPool,
                                                           long kaTimeoutSecond) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder();
        if (!enableSSLCheck) {
            builder.sslSocketFactory(SSLCheckDisabler.SINGLETON.getSSLFactory(), (X509TrustManager) SSLCheckDisabler.SINGLETON.getTrustManagers()[0]);
            builder.hostnameVerifier(SSLCheckDisabler.SINGLETON.getHostnameVerifier());
        }

        // Optionally configure timeouts
        builder.connectTimeout(timeoutInSecond, TimeUnit.SECONDS);
        builder.readTimeout(timeoutInSecond, TimeUnit.SECONDS);
        builder.writeTimeout(timeoutInSecond, TimeUnit.SECONDS);
        //builder.protocols(Arrays.asList(Protocol.HTTP_1_1));

        // allow redirect
        builder.followRedirects(enableRedirect).followSslRedirects(enableRedirect);
        if (proxy != null)
            builder.setProxy$okhttp(IOUtil.toProxy(proxy));

        if (connectionPool > 0)
            builder.connectionPool(new ConnectionPool(connectionPool, kaTimeoutSecond, TimeUnit.SECONDS));
        if (executorService != null)
            builder.dispatcher(new Dispatcher(executorService));


        return builder;
    }


    /**
     * Create a call that uses a client chosen from the message config, see
     * {@link #OkHTTPCall(OkHttpClient, HTTPMessageConfigInterface)}.
     *
     * @param hmci the description of the call
     * @throws NullPointerException if hmci is null
     */
    public OkHTTPCall(HTTPMessageConfigInterface hmci) {
        this(null, hmci);
    }

    /**
     * Create a call.
     * <p>
     * If the client is null it is chosen from the message config:
     * <ul>
     * <li>no proxy and redirect enabled: one of the two shared clients, picked by
     * {@link HTTPMessageConfigInterface#isSecureCheckEnabled()}. Their timeouts are
     * fixed, 40 seconds with the certificate check and 20 seconds without, and the
     * timeout of the message config is not applied;</li>
     * <li>a proxy, or redirect disabled: a new client built for this call with the
     * proxy, redirect, certificate check and timeout, in seconds, of the message
     * config; a config timeout of 0 is replaced by 20 seconds.</li>
     * </ul>
     * A client passed explicitly is used as is: its own proxy, redirect, certificate
     * check and timeouts apply, the ones of the message config are ignored.
     *
     * @param client the OkHttp client to use, null to choose one from the message config
     * @param hmci   the description of the call
     * @throws NullPointerException if hmci is null
     */
    public OkHTTPCall(OkHttpClient client, HTTPMessageConfigInterface hmci) {
        SUS.checkIfNulls("HTTPMessageConfigInterface can't be null", hmci);
        this.hmci = hmci;
        if (client == null) {
            if (hmci.getProxyAddress() != null || !hmci.isRedirectEnabled()) {
                long timeout = hmci.getTimeout();
                // the config timeout is in seconds, 0 means not set
                if (timeout == 0)
                    timeout = HTTPMessageConfigInterface.DEFAULT_TIMEOUT_20_SECOND;
                okHttpClient = createOkHttpBuilder(null, hmci.isRedirectEnabled(), hmci.getProxyAddress(), timeout, hmci.isSecureCheckEnabled(), 0, 0).build();
            } else
                okHttpClient = hmci.isSecureCheckEnabled() ? sslEnabledClient : sslDisabledClient;
        } else
            okHttpClient = client;
    }


    /**
     * Build the OkHttp request from the message config: headers, URL, authorization
     * and body, as described in the class documentation.
     *
     * @return the request ready to be executed
     * @throws IOException if the URL is malformed or the content can't be read
     */
    private Request buildRequest() throws IOException {
        // check the HTTPMethod first
        // based on the content type build the rest of the body
        // check if application/x-www-form-urlencoded,  multipart/form-data
        // check the authorization check if the URL has a basic client, or set via hmci
        // create the request body
        // invoke the okHttClient
        // convert the response to HTTPResponseData
        // build the request body
        Request.Builder requestBuilder = new Request.Builder();

        // set the headers
        for (GetNameValue<String> gnv : hmci.getHeaders().asArrayValuesString().values()) {
            requestBuilder.addHeader(gnv.getName(), gnv.getValue());
        }

        String fullURL = HTTPUtil.formatURI(SUS.concat(hmci.getURL(), hmci.getURI(), "/"), hmci.getParameters());
        String urlEncodedParameter = null;
        // set the url
        // if method is get and hmci.isURLEncodingEnabled() merge uri + encoded parameters
        if (hmci.isContentURLEncoded()) {
            urlEncodedParameter = SUS.trimOrNull(HTTPEncoder.URL_ENCODED.format(hmci.getParameters().asArrayValuesString().values()));
            if (hmci.getMethod() == HTTPMethod.GET && urlEncodedParameter != null) {
                if (fullURL.indexOf('?') == -1)
                    fullURL += "?" + urlEncodedParameter;
                else if (fullURL.endsWith("&"))
                    fullURL += urlEncodedParameter;
                else
                    fullURL += "&" + urlEncodedParameter;

            }
        }


        URL url = new URL(fullURL);
        requestBuilder.url(url);

        /////// set the authorization
        GetNameValue<String> authorizationHeader = HTTPAuthScheme.BASIC.toHTTPHeader(url.getUserInfo());

        if (authorizationHeader == null && hmci.getAuthorization() != null) {
            authorizationHeader = hmci.getAuthorization().toHTTPHeader();
        }

        if (authorizationHeader != null) {
            requestBuilder.header(authorizationHeader.getName(), authorizationHeader.getValue());
        }
        // end of authorization;

        // create the request body from hmci
        RequestBody requestBody = null;
        if (SUS.isNotEmpty(urlEncodedParameter) && hmci.isContentURLEncoded() && hmci.getMethod() != HTTPMethod.GET) {
            requestBody = new RBBinaryContent(null, urlEncodedParameter);
        } else if (hmci.isContentMultipartFormData()) {
            MultipartBody.Builder mbBuilder = new MultipartBody.Builder().setType(MultipartBody.FORM);

            for (GetNameValue<?> gnv : hmci.getParameters().values()) {
                if (gnv instanceof NamedValue) {
                    mbBuilder.addFormDataPart(gnv.getName(),
                            ((NamedValue<?>) gnv).getProperties().getValue(HTTPConst.CNP.FILENAME),
                            new RBNamedValue((NamedValue<?>) gnv, hmci.isTransferChunked()));
                } else if (SUS.isPrimitiveGNV(gnv)) {
                    mbBuilder.addFormDataPart(gnv.getName(), "" + gnv.getValue());
                } else if (gnv instanceof NVGenericMap) {
                    mbBuilder.addFormDataPart(gnv.getName(), gnv.getName(), new RBBinaryContent((NVGenericMap) gnv));
                }
            }

            requestBody = mbBuilder.build();
        } else if (hmci.getMethod() != HTTPMethod.GET) {
            requestBody = new RBBinaryContent(null, hmci.getContentAsIS(), hmci.isTransferChunked());
        }

        requestBuilder.method(hmci.getMethod().getName(), requestBody);
        Request request = requestBuilder.build();
        if (log.isEnabled()) log.getLogger().info("request headers: " + request.headers().toMultimap());

        return request;
    }


    /**
     * Execute the HTTP call asynchronously. The request is built on the calling
     * thread, then queued; this method returns without waiting for the response.
     * <p>
     * The outcome is delivered to the callback on an OkHttp dispatcher thread:
     * <ul>
     * <li>{@code accept} with an {@link HTTPResponseData} when a response was received;</li>
     * <li>{@code exception} with an {@link HTTPCallException} holding the response data
     * when the status is not successful and
     * {@link HTTPMessageConfigInterface#isHTTPErrorAsException()} is true;</li>
     * <li>{@code exception} with the {@link IOException} when the call failed without
     * a response.</li>
     * </ul>
     * The response body is always read in memory: the output stream and the progress
     * monitor of the message config are used by {@link #sendRequest()} only.
     *
     * @param callableConsumer the callback that receives the response or the failure
     * @throws IOException          if the request can't be built
     * @throws NullPointerException if callableConsumer is null
     */
    public void asyncRequest(ConsumerCallback<HTTPResponse> callableConsumer)
            throws IOException {
        SUS.checkIfNulls("CallableConsumer can't be null", callableConsumer);
        Request request = buildRequest();
        long ts = System.currentTimeMillis();

        okHttpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                callableConsumer.exception(e);
            }


            @Override
            public void onResponse(Call call, Response response)
                    throws IOException {
                ResponseBody responseBody = null;
                Map<String, List<String>> respHeaders = null;
                byte[] responseContent = null;
                HTTPResponseData hrd = null;
                try {
                    if (log.isEnabled()) log.getLogger().info("response: " + response);

                    responseBody = response.body();
                    respHeaders = response.headers().toMultimap();
                    responseContent = responseBody.bytes();

                    hrd = new HTTPResponseData(response.code(), respHeaders, responseContent, System.currentTimeMillis() - ts);
                    if (!response.isSuccessful() && hmci.isHTTPErrorAsException()) {
                        callableConsumer.exception(new HTTPCallException(response.message(), hrd));
                    } else {
                        callableConsumer.accept(hrd);
                    }
                } finally {
                    SharedIOUtil.close(response);
                }

            }
        });

    }

    /**
     * Execute the HTTP call described by the message config, synchronously on the
     * calling thread, and return the response.
     * <p>
     * The response body is delivered in one of two ways:
     * <ul>
     * <li><b>In memory</b>, the default: the whole body is read into a byte array
     * and returned in the {@link HTTPResponseData}.</li>
     * <li><b>Streamed</b>: if an output stream was attached to the message config with
     * {@link HTTPMessageConfigInterface#setOutputStream(OutputStream, boolean)} and the
     * response status is successful (2xx), the body is copied to that stream in 8K
     * chunks and never held in memory; the returned {@link HTTPResponseData} then
     * carries the status, the headers and the duration with an empty content.
     * If a {@link ProgressMonitor} was attached with
     * {@link HTTPMessageConfigInterface#setProgressMonitor(ProgressMonitor)}, it is
     * notified after each chunk with the total number of bytes written so far, a
     * running sum and not the size of the chunk, and the response content length,
     * -1 if the server does not announce it.</li>
     * </ul>
     * An unsuccessful response is always read in memory, even when an output stream
     * is attached, so the error body is available to the caller and nothing is
     * written to the stream. In that case, if
     * {@link HTTPMessageConfigInterface#isHTTPErrorAsException()} is true an
     * {@link HTTPCallException} holding the response data is thrown, otherwise the
     * response data is returned as is.
     * <p>
     * On every outcome, success, http error or io failure, the response and the
     * request content stream of the message config are closed, and the attached
     * output stream is closed too if it was set with auto close.
     * <p>
     * The reported duration is measured from the start of this method to the end of
     * the body transfer, request formatting included.
     *
     * @return the response data, or null if http calls are disabled by {@link #ENABLE_HTTP}
     * @throws HTTPCallException if the response status is not successful and the
     *                           message config has http error as exception enabled
     * @throws IOException       in case of connection, read or write error
     */
    public HTTPResponseData sendRequest() throws IOException {
        if (!ENABLE_HTTP.get())
            return null;

        long ts = System.currentTimeMillis();

        Request request = buildRequest();
        ResponseBody responseBody = null;
        Map<String, List<String>> respHeaders = null;
        byte[] responseContent = null;
        HTTPResponseData hrd = null;
        Response response = null;
        NamedValue<OutputStream> nvOutputStream = hmci.attachment().getNV(HTTPMessageConfigInterface.OUTPUT_TAG);
        NamedValue<ProgressMonitor<Long>> nvProgressMonitor = hmci.attachment().getNV(HTTPMessageConfigInterface.MONITOR_TAG);
        try {
            response = okHttpClient.newCall(request).execute();
            if (log.isEnabled()) log.getLogger().info("response: " + response);
            responseBody = response.body();
            respHeaders = response.headers().toMultimap();

            if (nvOutputStream != null && response.isSuccessful()) {
                // stream the body to the caller output stream instead of holding it in memory
                OutputStream os = nvOutputStream.getValue();
                ProgressMonitor<Long> monitor = nvProgressMonitor != null ? nvProgressMonitor.getValue() : null;
                long total = responseBody.contentLength(); // -1 when the server does not announce it
                byte[] buffer = ByteBufferUtil.allocateByteArray(SharedIOUtil.K_8);
                try {
                    InputStream is = responseBody.byteStream();
                    long totalRead = 0;
                    int read;
                    while ((read = is.read(buffer)) != -1) {
                        os.write(buffer, 0, read);
                        // ProgressMonitor contract: the running sum since the start, not the chunk size
                        if (monitor != null && read > 0) {
                            totalRead += read;
                            monitor.update(totalRead, total);
                        }
                    }
                    os.flush();
                } finally {
                    ByteBufferUtil.cache(buffer);
                }

                // the body went to the stream, the response data carries status, headers and duration only
                hrd = new HTTPResponseData(response.code(), respHeaders, Const.EMPTY_BYTE_ARRAY, System.currentTimeMillis() - ts);
            } else {
                responseContent = responseBody.bytes();

                hrd = new HTTPResponseData(response.code(), respHeaders, responseContent, System.currentTimeMillis() - ts);
                if (!response.isSuccessful() && hmci.isHTTPErrorAsException()) {
                    throw new HTTPCallException(response.message(), hrd);
                }
            }
        } finally {
            SharedIOUtil.close(response, hmci.getContentAsISIfAvailable());
            // auto close applies on every outcome: success, http error or io failure
            if (nvOutputStream != null
                    && nvOutputStream.getProperties().getValue(HTTPMessageConfigInterface.AUTO_CLOSE, Boolean.FALSE))
                SharedIOUtil.close(nvOutputStream.getValue());
        }


        return hrd;
    }


    /**
     * Execute a call synchronously with a client chosen from the message config.
     * Shortcut of {@link #send(OkHttpClient, HTTPMessageConfigInterface)} with a null client.
     *
     * @param hmci the description of the call
     * @return the response data
     * @throws IOException in case of error, see {@link #sendRequest()}
     */
    public static HTTPResponseData send(HTTPMessageConfigInterface hmci)
            throws IOException {
        return send(null, hmci);
    }

    /**
     * Execute a call synchronously with a client chosen from the message config and
     * decode the JSON response body into an object. Shortcut of
     * {@link #send(OkHttpClient, HTTPMessageConfigInterface, Class)} with a null client.
     *
     * @param hmci  the description of the call
     * @param clazz the type to decode the response body into
     * @param <O>   the type of the decoded object
     * @return the status, headers, duration and decoded body of the response
     * @throws IOException in case of error, see {@link #sendRequest()}
     */
    public static <O> HTTPAPIResult<O> send(HTTPMessageConfigInterface hmci, Class<?> clazz)
            throws IOException {
        return send(null, hmci, clazz);
    }

    /**
     * Execute a call synchronously: create an {@link OkHTTPCall}, run
     * {@link #sendRequest()} and register the duration of the call in
     * {@link #OK_HTTP_CALLS}, for a successful response and for an
     * {@link HTTPCallException} alike.
     *
     * @param okHttpClient the OkHttp client to use, null to choose one from the message config
     * @param hmci         the description of the call
     * @return the response data
     * @throws IOException in case of error, see {@link #sendRequest()}
     */
    public static HTTPResponseData send(OkHttpClient okHttpClient, HTTPMessageConfigInterface hmci)
            throws IOException {
        HTTPResponseData ret;
        try {
            ret = new OkHTTPCall(okHttpClient, hmci).sendRequest();
        } catch (HTTPCallException e) {
            OK_HTTP_CALLS.register(e.getResponseData().getDuration());
            throw e;
        }
        OK_HTTP_CALLS.register(ret.getDuration());
        return ret;
    }

    /**
     * Execute a call synchronously and decode the JSON response body into an object.
     * If clazz is null or the response has no body, the result carries the raw bytes
     * of the body instead.
     *
     * @param okHttpClient the OkHttp client to use, null to choose one from the message config
     * @param hmci         the description of the call
     * @param clazz        the type to decode the response body into
     * @param <O>          the type of the decoded object
     * @return the status, headers, duration and decoded body of the response
     * @throws IOException in case of error, see {@link #sendRequest()}
     */
    public static <O> HTTPAPIResult<O> send(OkHttpClient okHttpClient, HTTPMessageConfigInterface hmci, Class<?> clazz)
            throws IOException {

        HTTPResponseData hrd = send(okHttpClient, hmci);
        HTTPAPIResult<O> ret = HTTPUtil.toHTTPResponseObject(hrd, clazz);
        return ret;
    }

    /**
     * Execute a call synchronously and convert the response with a caller supplied
     * decoder, for a body that is not plain JSON or needs the status and headers to
     * be interpreted.
     *
     * @param okHttpClient the OkHttp client to use, null to choose one from the message config
     * @param hmci         the description of the call
     * @param decoder      converts the response data into the result object
     * @param <O>          the type of the decoded object
     * @return the status, headers, duration and decoded body of the response
     * @throws IOException in case of error, see {@link #sendRequest()}
     */
    public static <O> HTTPAPIResult<O> send(OkHttpClient okHttpClient, HTTPMessageConfigInterface hmci, DataDecoder<HTTPResponseData, O> decoder)
            throws IOException {
        HTTPResponseData hrd = send(okHttpClient, hmci);
        O result = decoder.decode(hrd);
        HTTPAPIResult<O> ret = new HTTPAPIResult<O>(hrd.getStatus(), hrd.getHeaders(), result, hrd.getDuration());
        return ret;
    }
}