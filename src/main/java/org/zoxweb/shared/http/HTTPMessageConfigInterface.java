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
package org.zoxweb.shared.http;

import org.zoxweb.shared.net.IPAddress;
import org.zoxweb.shared.util.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * Interface defining the configuration for an HTTP message.
 * Provides methods for setting and getting HTTP request/response properties
 * including method, URL, headers, parameters, content, and authentication.
 * <p>
 * One object describes either side of an exchange: a request (method, URL, URI,
 * parameters, authorization, proxy, timeout) or a response (status code, reason),
 * with headers and content common to both. The same description is used by the
 * HTTP clients to execute a call and by the HTTP server to expose a parsed
 * incoming message.
 * <p>
 * The message state falls into two groups:
 * <ul>
 * <li>the message meta data (URL, method, headers, parameters, content, ...),
 * which is the serializable description of the message;</li>
 * <li>the runtime objects, which belong to one execution only and are never
 * serialized: the content input stream ({@link #setContentAsIS(InputStream, boolean)})
 * and everything in the {@link #attachment()} map, including the output stream
 * ({@link #setOutputStream(OutputStream, boolean)}) and the progress monitor
 * ({@link #setProgressMonitor(ProgressMonitor)}).</li>
 * </ul>
 * The convenience header accessors (content type, accept, cookie, user agent,
 * content length, transfer encoding) read and write the {@link #getHeaders()} map
 * directly, they hold no state of their own.
 *
 * @author mnael
 * @see HTTPMessageConfig
 */
public interface HTTPMessageConfigInterface
        extends ReferenceID<String>, SetName, SetDescription {
    /**
     * A timeout of 20 seconds, expressed in the unit of {@link #setTimeout(long)}.
     */
    long DEFAULT_TIMEOUT_20_SECOND = 20;
    /**
     * A timeout of 40 seconds, expressed in the unit of {@link #setTimeout(long)}.
     */
    long DEFAULT_TIMEOUT_40_SECOND = 40;

    /**
     * A timeout of 60 seconds, expressed in the unit of {@link #setTimeout(long)}.
     */
    long DEFAULT_TIMEOUT_60_SECOND = 60;

    /**
     * Name under which the output stream is stored in the {@link #attachment()} map,
     * see {@link #setOutputStream(OutputStream, boolean)}.
     */
    String OUTPUT_TAG= "output";
    /**
     * Name of the boolean property, set on the output stream entry, that tells
     * whether the stream is closed once the response body has been written,
     * see {@link #setOutputStream(OutputStream, boolean)}.
     */
    String AUTO_CLOSE = "auto-close";
    /**
     * Name under which the progress monitor is stored in the {@link #attachment()} map,
     * see {@link #setProgressMonitor(ProgressMonitor)}.
     */
    String MONITOR_TAG= "monitor";

    /**
     * @return true if multipart encoding
     */
    boolean isMultiPartEncoding();


    /**
     * Get the message parameters: the query string parameters or the form fields,
     * depending on the method and the content type.
     * The parameters sequence should be preserved during invocation
     *
     * @return http parameters, the live map, never null
     */
    NVGenericMap getParameters();

    /**
     * Set the action parameters list
     *
     * @param params parameters list
     */
    void setParameters(List<GetNameValue<String>> params);

    /**
     * Get the action type
     *
     * @return the method
     */
    HTTPMethod getMethod();

    /**
     * Set the action type
     *
     * @param httpMethod GET, POST ...
     */
    void setMethod(HTTPMethod httpMethod);

    /**
     * Set the action type
     *
     * @param httpMethod GET, POST ...
     */
    void setMethod(String httpMethod);

    /**
     * Get the URI extension
     *
     * @return the uri part
     */
    String getURI();

    /**
     * Set the URI extension
     *
     * @param uri part of the http path
     */
    void setURI(String uri);

    /**
     * Get the URL
     *
     * @return url part
     */
    String getURL();


    /**
     * Set the URL
     *
     * @param url url part of the http path or the full one
     */
    void setURL(String url);



    /**
     * Parse the full address of the message: the URL joined with the URI, exactly
     * one slash is kept at the junction.
     *
     * @return the parsed URL, null if the URL is not set
     */
    URLInfo toURLInfo();

    /**
     * @return the scheme (http, https, ws, wss ...) of the URL
     */
    URIScheme getURIScheme();


    /**
     * @return the header collection, the live map, never null
     */
    NVGenericMap getHeaders();


    /**
     * Set the HTTP headers
     *
     * @param headerParams the headers to add as list, null or empty clears the headers
     */
    void setHeaders(List<GetNameValue<String>> headerParams);

    /**
     * @return the formatting encoder if available
     */
    HTTPEncoder getHTTPParameterFormatter();

    /**
     * Enable url encoding
     *
     * @param value of the HTTPEncoder
     */
    void setHTTPParameterFormatter(HTTPEncoder value);


    /**
     * @return true if url encoding is enabled
     */
    boolean isContentURLEncoded();

    /**
     * @return true of Content-Type  multipart/form-data
     */
    boolean isContentMultipartFormData();

    /**
     * @return true if Transfer-Encoding is of type chunked
     */
    boolean isTransferChunked();

    /**
     *
     * @param enable TRANSFER_CHUNKED
     */
    void setTransferChunked(boolean enable);


    /**
     * Set the request payload or content
     *
     * @param payload as bytes of the http message
     */
    void setContent(byte[] payload);

    /**
     * Set the request payload or content
     *
     * @param payload as string
     */
    void setContent(String payload);


    /**
     * Get the request payload or content
     *
     * @return content
     */
    byte[] getContent();

    /**
     * Get the content as a stream. If a stream was set with
     * {@link #setContentAsIS(InputStream, boolean)} it is returned, otherwise a stream
     * over the byte content is created, empty if there is no content. The same
     * stream instance is returned on every call, it is not rewound.
     *
     * @return the content stream, never null
     */
    InputStream getContentAsIS();

    /**
     * Set the content as a stream, for a payload that should not be held in memory
     * as a byte array. The stream is a runtime object, it is not serialized with
     * the message.
     *
     * @param is                  the content stream, null to clear it
     * @param updateContentLength if true the content length is set to
     *                            {@code is.available()}, which is only correct for
     *                            a stream that reports its full remaining size
     * @throws IOException if the stream size can't be read
     */
    void setContentAsIS(InputStream is, boolean updateContentLength) throws IOException;

    /**
     *
     * @return the input stream if contentAsIS was set otherwise null
     */
    InputStream getContentAsISIfAvailable();
    /**
     * @return the Content-Length header value if set, otherwise the length of the
     * byte content, -1 if neither is available
     */
    int getContentLength();

    /**
     * Set the content length
     *
     * @param length in bytes
     */
    void setContentLength(int length);

    /**
     * @return the multipart boundary
     */
    String getBoundary();

    /**
     * This is an optional parameter that is set by the http call
     * in case of a multipart post
     *
     * @param boundary separator for multipart message
     */
    void setBoundary(String boundary);

    /**
     * @return true if redirect is enabled
     */
    boolean isRedirectEnabled();

    /**
     * If true allow request redirection
     *
     * @param redirectEnabled true
     */
    void setRedirectEnabled(boolean redirectEnabled);


    /**
     * If true ssl check will be enabled, if the connection is a secure connection the remote server certificate will be checked.
     * If false ssl check will be disabled, this mode should be used for a self-signed server certificate connections
     *
     * @return true if enabled, false disabled
     */
    boolean isSecureCheckEnabled();

    /**
     * Set the ssl check status
     *
     * @param sslCheck false ssl check will be disabled, true ssl check will validate the ssl certificate
     */
    void setSecureCheckEnabled(boolean sslCheck);

    /**
     * The connect timeout in seconds before throwing an exception, 0 to disable
     *
     * @return connection timeout in seconds
     */
    long getTimeout();

    /**
     * @return connection timeout is millis
     */
    long getTimeoutInMillis();

    /**
     * Set the connection timeout in seconds
     *
     * @param connectTimeout in seconds
     */
    void setTimeout(long connectTimeout);

    /**
     *
     * @return true if ssl connection
     */
    boolean isSSL();



    /**
     * Get the encoding to be used for the parameter, if null default will be used
     *
     * @return charset
     */
    String getCharset();


    /**
     * Set the charset
     *
     * @param charset the character encoding to use
     */
    void setCharset(String charset);


    /**
     * @return HTTPAuthorization
     */
    HTTPAuthorization getAuthorization();

    /**
     * Set the authorization of the message
     *
     * @param httpAuthentication the authorization (basic, bearer ...), null to clear it
     */
    void setAuthorization(HTTPAuthorization httpAuthentication);

    /**
     * Set the authorization of the message to HTTP basic
     *
     * @param user     the user name
     * @param password the password
     */
    void setBasicAuthorization(String user, String password);

    /**
     * @return the proxy address null if not set
     */
    IPAddress getProxyAddress();

    /**
     * Set the proxy address
     *
     * @param proxyAddress the proxy IP address to use
     */
    void setProxyAddress(IPAddress proxyAddress);

    /**
     * @return the reason phrase of the response status line
     */
    String getReason();

    /**
     * @param reason the reason phrase of the response status line
     */
    void setReason(String reason);

    /**
     * Get the header content type
     *
     * @return content type
     */
    String getContentType();

    /**
     * Set the header content type
     *
     * @param contentType the MIME content type
     */
    void setContentType(String contentType);


    /**
     * Get the header accept
     *
     * @return the Accept header value, null if not set
     */
    String getAccept();

    /**
     * Set the header accept
     *
     * @param accept the acceptable MIME content types
     */
    void setAccept(String... accept);

    /**
     * Set the header accept
     *
     * @param accept the acceptable MIME content types
     */
    void setAccept(GetValue<String>... accept);

    /**
     * Set the header content type
     *
     * @param contentType the MIME content type values
     */
    void setContentType(GetValue<String>... contentType);

    /**
     * Return the Cookie header value
     *
     * @return cookie
     */
    String getCookie();

    /**
     * Set cookie
     *
     * @param cookieValue the cookie header value
     */
    void setCookie(String cookieValue);

    /**
     * Set cookie
     *
     * @param cookieValue the cookie header value
     */
    void setCookie(GetValue<String> cookieValue);

    /**
     * @return HTTPVersion
     */
    HTTPVersion getHTTPVersion();

    /**
     * @param version HTTP version 1.1 or 1.0
     */
    void setHTTPVersion(String version);

    /**
     * @param version HTTP version 1.1 or 1.0
     */
    void setHTTPVersion(HTTPVersion version);

    /**
     * @param status set the status code
     */
    void setHTTPStatusCode(HTTPStatusCode status);

    /**
     * @return the status code of the message
     */
    HTTPStatusCode getHTTPStatusCode();

    /**
     * @return if true is case of HTTP error code and io exception should be thrown
     */
    boolean isHTTPErrorAsException();

    /**
     * @param errorAsException set the status of http error as exception
     */
    void setHTTPErrorAsException(boolean errorAsException);


    /**
     * Lookup http header that has any of the matching values if a header do not exist or no matching values were found in the header values
     * this method will return null
     *
     * @param headerName    to look for
     * @param valuesToMatch to match
     * @return the header if the return conditions where met otherwise null
     */
    GetNameValue<String> lookupMatchingHeader(GetName headerName, String... valuesToMatch);

    /**
     * Lookup http header that has any of the matching values if a header do not exist or no matching values were found in the header values
     * this method will return null
     *
     * @param headerName    to look for
     * @param valuesToMatch to match
     * @return the header if the return conditions where met otherwise null
     */
    GetNameValue<String> lookupMatchingHeader(String headerName, String... valuesToMatch);


    /**
     * Set the user agent of the caller
     *
     * @param userAgent to be set
     */
    void setUserAgent(String... userAgent);

    /**
     * Return the user agent
     *
     * @return user agent
     */
    String getUserAgent();


    /**
     * Set or clear the output stream of this message: the destination the HTTP
     * client executing the call writes the response body to, in place of holding
     * the body in memory. Meant for large responses such as file downloads.
     * <p>
     * The stream is not part of the message meta data: it is kept in the transient
     * {@link #attachment()} map, wrapped in a {@code NamedValue} named
     * {@link #OUTPUT_TAG}, so it is never serialized with the message and at most
     * one stream is attached at a time; setting a new one replaces the previous one.
     * <p>
     * The {@code autoClose} flag travels with the stream, as a boolean property
     * named {@link #AUTO_CLOSE} on that {@code NamedValue}.
     * <p>
     * To retrieve the entry use {@code attachment().getNV(OUTPUT_TAG)}; its value
     * is the stream and its properties hold the {@link #AUTO_CLOSE} flag.
     *
     * @param outputStream the stream to attach, null removes the current one
     * @param autoClose    true if the stream is to be closed once the response body
     *                     has been written, false if the caller keeps ownership and
     *                     closes it; ignored when {@code outputStream} is null
     * @return this message config, for call chaining
     */
    HTTPMessageConfigInterface setOutputStream(OutputStream outputStream, boolean autoClose);

    /**
     * Set or clear the progress monitor of this message: the callback notified
     * while the response body is written to the output stream set with
     * {@link #setOutputStream(OutputStream, boolean)}. The unit is the byte and
     * each notification is the one {@link ProgressMonitor} defines: the total
     * number of bytes written so far, a running sum and not a delta, and the
     * expected total, the response content length, or -1 if the server does not
     * announce it.
     * The monitor is only used when an output stream is attached.
     * <p>
     * Like the output stream, the monitor is kept in the transient
     * {@link #attachment()} map, wrapped in a {@code NamedValue} named
     * {@link #MONITOR_TAG}; it is never serialized with the message and setting a
     * new one replaces the previous one.
     * <p>
     * To retrieve it use {@code attachment().getNV(MONITOR_TAG)}.
     *
     * @param progressMonitor the monitor to attach, null removes the current one
     * @return this message config, for call chaining
     */
    HTTPMessageConfigInterface setProgressMonitor(ProgressMonitor<Long> progressMonitor);

    /**
     * Set a header, replacing any header already set under the same name.
     *
     * @param headerName the header name
     * @param values     the header values
     * @return this message config, for call chaining
     */
    HTTPMessageConfigInterface setHeader(String headerName, String... values);

    /**
     * Set a header, replacing any header already set under the same name.
     *
     * @param headerName the header name, usually an {@link HTTPHeader}
     * @param values     the header values
     * @return this message config, for call chaining
     */
    HTTPMessageConfigInterface setHeader(GetName headerName, String... values);

    /**
     * Set a header, replacing any header already set under the same name.
     *
     * @param headerName the header name
     * @param values     the header values, usually {@link HTTPMediaType} and similar constants
     * @return this message config, for call chaining
     */
    HTTPMessageConfigInterface setHeader(String headerName, GetValue<String>... values);

    /**
     * Set a header, replacing any header already set under the same name.
     *
     * @param headerName the header name, usually an {@link HTTPHeader}
     * @param values     the header values, usually {@link HTTPMediaType} and similar constants
     * @return this message config, for call chaining
     */
    HTTPMessageConfigInterface setHeader(GetName headerName, GetValue<String>... values);

    /**
     * The runtime side map of the message, for objects that accompany one execution
     * but are not part of the message meta data: the output stream, the progress
     * monitor, and on the server side the parsed body parts of an incoming request.
     * It is created on first access and is never serialized with the message.
     *
     * @return the attachment map, the live map, never null
     */
    NVGenericMap attachment();




}
