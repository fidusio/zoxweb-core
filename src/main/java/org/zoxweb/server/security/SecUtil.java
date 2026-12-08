package org.zoxweb.server.security;

import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider;
import org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider;
import org.zoxweb.server.logging.LogWrapper;
import org.zoxweb.server.util.GSONUtil;
import org.zoxweb.server.util.LockHolder;
import org.zoxweb.server.util.ReflectionUtil;
import org.zoxweb.shared.annotation.SecurityProp;
import org.zoxweb.shared.crypto.CIPassword;
import org.zoxweb.shared.crypto.CredentialHasher;
import org.zoxweb.shared.crypto.CryptoConst;
import org.zoxweb.shared.io.SharedIOUtil;
import org.zoxweb.shared.security.*;
import org.zoxweb.shared.util.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.*;
import java.lang.reflect.Method;
import java.security.*;
import java.security.cert.CertificateEncodingException;
import java.security.cert.X509Certificate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

public final class SecUtil {
    public static final LogWrapper log = new LogWrapper(SecUtil.class).setEnabled(false);
    public static CryptoConst.SecureRandomType SECURE_RANDOM_ALGO = null;
    public static final String BC_PROVIDER = "BC";
    public static final String BC_CKD_PROVIDER = "BCPQC";
    public static final String BC_BCJSSE = "BCJSSE";
    private static final Map<Method, ResourceSecurity> methodResourceSecurityMap = new LinkedHashMap<>();
    private static final Map<String, CredentialHasher<?>> credentialHasherMap = new LinkedHashMap<>();
    private static volatile SecureRandom defaultSecureRandom = null;
    private static volatile int defaultSecureRandomGetCounter = 0;
    private static final AtomicBoolean initialized = new AtomicBoolean(false);
    public static final int RESEED_THRESHOLD = 256;


    public static final LockHolder SEC_LOCK = new LockHolder(new ReentrantLock());

    private SecUtil() {
    }


    public static void loadProviders() {

        if (SecUtil.getProvider(BC_PROVIDER) == null) {
            Provider prov = new BouncyCastleProvider();
            SecUtil.addProviderAt(prov, 1);
//            SecUtil.addProvider(prov);
            checkProviderExists(BC_PROVIDER);
        }

        if (SecUtil.getProvider(BC_BCJSSE) == null) {
            Provider prov = new BouncyCastleJsseProvider();
            SecUtil.addProviderAt(prov, 2);
//            SecUtil.addProvider(prov);
            checkProviderExists(BC_BCJSSE);
            SecTag.REGISTRAR.registerValue(new SecTag(BC_BCJSSE, SecTag.TagID.X509));
            SecTag.REGISTRAR.registerValue(new SecTag(BC_BCJSSE, SecTag.TagID.TLS));
        }
        if (SecUtil.getProvider(BC_CKD_PROVIDER) == null) {
            Provider prov = new BouncyCastlePQCProvider();
            SecUtil.addProvider(prov);
            checkProviderExists(BC_CKD_PROVIDER);
        }
    }


    public static void reloadProviders() {
        boolean stat = SecUtil.removeProvider(BC_CKD_PROVIDER);
        log.getLogger().info("Provider " + BC_CKD_PROVIDER + " removed: " + stat);
        stat = SecUtil.removeProvider(BC_PROVIDER);
        log.getLogger().info("Provider " + BC_PROVIDER + " removed: " + stat);
        stat = SecUtil.removeProvider(BC_BCJSSE);
        log.getLogger().info("Provider " + BC_BCJSSE + " removed: " + stat);

        loadProviders();
    }

    private static void checkProviderExists(String providerName) {
        Provider provider = SecUtil.getProvider(providerName);
        if (provider != null)
            log.getLogger().info("Provider Loaded: " + SUS.toCanonicalID('-', provider.getName(), provider.getVersion(), provider.getInfo()));
        else
            log.getLogger().info("**Warning**: Provider " + providerName + " NOT Loaded ");
    }

    public static void init() {
        if (initialized.compareAndSet(false, true)) {
            java.util.logging.Logger bcLogger = java.util.logging.Logger.getLogger("org.bouncycastle");
            bcLogger.setLevel(java.util.logging.Level.SEVERE);
            bcLogger.setUseParentHandlers(false);  // Prevents parent loggers from handling
            addCredentialHasher(new BCryptPasswordHasher(10));
            addCredentialHasher(new SHAPasswordHasher(8196));
            addCredentialHasher(new ArgonPasswordHasher());
            loadProviders();
            SecTag.REGISTRAR.registerValue(new SecTag(SecTag.SUN_JSSE, SecTag.TagID.X509, "SunX509"));
            SecTag.REGISTRAR.registerValue(new SecTag(SecTag.SUN_JSSE, SecTag.TagID.TLS));
        }
    }

    // DO NOT REMOVE FROM HERE
    static {
        init();
    }

    /**
     * Parses a token into its JWT structure without verifying the signature, the returned JWT
     * is untrusted. Use {@link #decodeJWT(byte[], String)} to obtain a verified JWT.
     */
    public static JWT parseJWT(String token)
            throws InstantiationException, IllegalAccessException, ClassNotFoundException, NullPointerException, IllegalArgumentException {
        SUS.checkIfNulls("Null token", token);
        String[] tokens = token.trim().split("\\.");

        if (tokens.length < 2 || tokens.length > 3) {
            throw new IllegalArgumentException("Invalid token JWT token");
        }

        NVGenericMap nvgmHeader = GSONUtil.fromJSONGenericMap(
                SharedBase64.decodeAsString(SharedBase64.Base64Type.URL, tokens[JWT.JWTField.HEADER.ordinal()]),
                JWTHeader.NVC_JWT_HEADER,
                SharedBase64.Base64Type.URL);//GSONUtil.fromJSON(SharedBase64.decodeAsString(Base64Type.URL,tokens[JWTField.HEADER.ordinal()]), JWTHeader.class);
        NVGenericMap nvgmPayload = GSONUtil.fromJSONGenericMap(
                SharedBase64.decodeAsString(SharedBase64.Base64Type.URL, tokens[JWT.JWTField.PAYLOAD.ordinal()]),
                JWTPayload.NVC_JWT_PAYLOAD, SharedBase64.Base64Type.URL);
        if (nvgmPayload == null) {
            throw new AccessSecurityException("Invalid JWT");
        }
        JWT ret = new JWT();

        //jwtPayload = GSONUtil.fromJSON(SUS.toString(SharedBase64.decode(Base64Type.URL,tokens[JWTToken.PAYLOAD.ordinal()])), JWTPayload.class);
        JWTPayload jwtPayload = ret.getPayload();
        JWTHeader jwtHeader = ret.getHeader();
        if (jwtHeader == null || jwtPayload == null) {
            throw new AccessSecurityException("Invalid JWT");
        }
        jwtPayload.setProperties(nvgmPayload);
        jwtHeader.setProperties(nvgmHeader);

        SUS.checkIfNulls("Null jwt header or parameters", jwtHeader, jwtHeader.getJWTAlgorithm());
        //		JWT ret = new JWT();
        //ret.setHeader(jwtHeader);
        //ret.setPayload(jwtPayload);
        // none is the only algorithm carrying no signature segment, keying off it rather than
        // enumerating the signed algorithms keeps this correct as JWTAlgo grows
        if (jwtHeader.getJWTAlgorithm() == CryptoConst.JWTAlgo.none) {
            if (tokens.length != JWT.JWTField.values().length - 1) {
                throw new IllegalArgumentException("Invalid token JWT token length expected 2");
            }
        } else {
            if (tokens.length != JWT.JWTField.values().length) {
                throw new IllegalArgumentException("Invalid token JWT token length expected 3");
            }
            ret.setHash(tokens[JWT.JWTField.HASH.ordinal()]);
        }

        return ret;
    }

    public static JWT decodeJWT(String key, String token)
            throws IOException,
            AccessSecurityException, NullPointerException, IllegalArgumentException, GeneralSecurityException {
        return decodeJWT(key != null ? SUS.getBytes(key) : null, token);
    }

    public static JWT decodeJWT(byte[] key, String token)
            throws IOException,
            AccessSecurityException, GeneralSecurityException {

        JWT jwt;
        try {
            jwt = parseJWT(token);
        } catch (InstantiationException | IllegalAccessException | ClassNotFoundException e) {
            // TODO Auto-generated catch block
            e.printStackTrace();
            throw new AccessSecurityException();
        }


        String[] tokens = token.trim().split("\\.");
        CryptoConst.JWTAlgo jwtAlgo = jwt.getHeader().getJWTAlgorithm();
        switch (jwtAlgo) {
            case HS256:
            case HS384:
            case HS512:
                SUS.checkIfNull("Null key", key);
                if (tokens.length != JWT.JWTField.values().length) {
                    throw new AccessSecurityException("Invalid token");
                }
                Mac shaHMAC = HashUtil.getMac(jwtAlgo.getSignatureAlgo());
                SecretKeySpec secret_key = new SecretKeySpec(key, jwtAlgo.getSignatureAlgo().getName());
                shaHMAC.init(secret_key);
                shaHMAC.update(SUS.getBytes(tokens[JWT.JWTField.HEADER.ordinal()]));

                shaHMAC.update((byte) '.');
                byte[] b64Hash = shaHMAC.doFinal(SUS.getBytes(tokens[JWT.JWTField.PAYLOAD.ordinal()]));

                if (!SharedBase64.encodeAsString(SharedBase64.Base64Type.URL, b64Hash).equals(jwt.getHash())) {
                    throw new AccessSecurityException("Invalid token");
                }
                break;

            case none:
                // an unsecured token carries no signature, accepting it would let a forged
                // header bypass verification entirely
                throw new AccessSecurityException("none JWT Algo not supported");
            case RS256:
            case RS384:
            case RS512:
            case PS256:
            case PS384:
            case PS512:
            case ES256:
            case ES384:
            case ES512:
                SUS.checkIfNull("Null key", key);
                if (tokens.length != JWT.JWTField.values().length) {
                    throw new AccessSecurityException("Invalid token");
                }
                PublicKey publicKey = CryptoUtil.generatePublicKey(jwtAlgo.getSignatureAlgo().getCryptoAlgo().getName(), key);

                if (!CryptoUtil.verify(jwtAlgo.getSignatureAlgo(), publicKey,
                        SUS.getBytes(
                                tokens[JWT.JWTField.HEADER.ordinal()] + "." + tokens[JWT.JWTField.PAYLOAD.ordinal()]),
                        SharedBase64.decode(SharedBase64.Base64Type.URL, jwt.getHash()))) {
                    throw new AccessSecurityException("Invalid token");
                }
                break;

            default:
                // never fall through to an accept, an algorithm with no verification branch
                // above would otherwise be trusted without any signature check
                throw new AccessSecurityException(jwtAlgo.getName() + " JWT Algo not supported");
        }

        return jwt;
    }


    public static CIPassword fromCanonicalID(String passwordCanID) throws NoSuchAlgorithmException {
        SUS.checkIfNulls("null passwordCanID", passwordCanID);
        CredentialHasher<CIPassword> ch = findCredentialHasherByCanID(passwordCanID);
        if (ch == null)
            throw new NoSuchAlgorithmException("Not found");

        return ch.fromCanonicalID(passwordCanID);
    }

    public static CredentialHasher<CIPassword> findCredentialHasherByCanID(String passwordCanID) {
        SEC_LOCK.lock(true);
        try {

            String[] tokens = SUS.parseString(passwordCanID, "\\$", true);
            if (tokens.length > 1)
                return lookupCredentialHasher(tokens[0]);
            return null;
        } finally {
            SEC_LOCK.unlock(true);
        }
    }


    public static void addCredentialHasher(CredentialHasher<?> credentialHasher) {
        SEC_LOCK.lock(true);
        try {
            credentialHasherMap.put(DataEncoder.StringLower.encode(credentialHasher.getName()), credentialHasher);
            for (String algo : credentialHasher.supportedAlgorithms())
                credentialHasherMap.put(DataEncoder.StringLower.encode(algo), credentialHasher);
        } finally {
            SEC_LOCK.unlock(true);
        }

    }

    public static String[] credentialHasherAlgorithms() {
        return credentialHasherMap.keySet().toArray(new String[0]);
    }

    public static void removeCredentialHasher(CredentialHasher<?> credentialHasher) {
        SEC_LOCK.lock(true);
        try {
            credentialHasherMap.remove(DataEncoder.StringLower.encode(credentialHasher.getName()));
            for (String algo : credentialHasher.supportedAlgorithms())
                credentialHasherMap.remove(DataEncoder.StringLower.encode(algo));
        } finally {
            SEC_LOCK.unlock(true);
        }
    }

    public static <T> CredentialHasher<T> lookupCredentialHasher(String name) {
        SEC_LOCK.lock(true);
        try {
            return (CredentialHasher<T>) credentialHasherMap.get(DataEncoder.StringLower.encode(name));
        } finally {
            SEC_LOCK.unlock(true);
        }
    }

    public synchronized <T> CredentialHasher<T> lookupCredentialHasher(CryptoConst.HashType hashType) {
        return lookupCredentialHasher(hashType.getName());
    }

    /**
     * This method read the assigned SecurityProp of method and if it exists it will apply it to the security profile
     *
     * @param method          to inspect can't be null
     * @param securityProfile if null SecurityProfile will be created
     * @return ResourceSecurity if applicable or null
     */
    public static ResourceSecurity applyAndCacheSecurityProfile(Method method, ResourceSecurityProfile securityProfile) {
        SEC_LOCK.lock(true);
        try {
            SUS.checkIfNulls("Method null", method);
            SecurityProp sp = ReflectionUtil.getAnnotationFromMethod(method, SecurityProp.class);
            if (sp != null) {
                ResourceSecurity ret = applySecurityProp(securityProfile != null ? securityProfile : new ResourceSecurityProfile(), sp);
                methodResourceSecurityMap.put(method, ret);
                return ret;
            }
            return null;
        } finally {
            SEC_LOCK.unlock(true);
        }
    }


    public static boolean isPasswordValid(final CIPassword ciPassword, String password)
            throws NullPointerException, IllegalArgumentException {
        SUS.checkIfNulls("Null values", ciPassword, password);
        return isPasswordValid(ciPassword, SUS.getBytes(password));
    }

    public static boolean isPasswordValid(final CIPassword ciPassword, byte[] password)
            throws NullPointerException, IllegalArgumentException {
        SUS.checkIfNulls("Null values", ciPassword, password);
        CredentialHasher<CIPassword> passwordHasher = lookupCredentialHasher(ciPassword.getAlgorithm());
        if (passwordHasher == null)
            throw new AccessSecurityException("no credential hasher found for: " + ciPassword.getAlgorithm());
        return passwordHasher.validate(ciPassword, password);
    }

    public static boolean isPasswordValid(final CIPassword ciPassword, char[] password)
            throws NullPointerException, IllegalArgumentException {
        SUS.checkIfNulls("Null values", ciPassword, password);
        CredentialHasher<CIPassword> passwordHasher = lookupCredentialHasher(ciPassword.getAlgorithm());
        if (passwordHasher == null)
            throw new AccessSecurityException("no credential hasher found for: " + ciPassword.getAlgorithm());
        return passwordHasher.validate(ciPassword, password);
    }

    public static void validatePassword(final CIPassword ciPassword, final char[] password)
            throws NullPointerException, IllegalArgumentException, AccessSecurityException {

        SUS.checkIfNulls("Null values", ciPassword, password);
        if (isPasswordValid(ciPassword, password))
            return; // we have a valid password
        // password validation failed,
        throw new AccessSecurityException("Invalid Credentials");
    }


    public static void validatePassword(final CIPassword ciPassword, final byte[] password)
            throws NullPointerException, IllegalArgumentException, AccessSecurityException {

        SUS.checkIfNulls("Null values", ciPassword, password);
        if (isPasswordValid(ciPassword, password))
            return; // we have a valid password
        // password validation failed,
        throw new AccessSecurityException("Invalid Credentials");
    }

    public static void validatePassword(final CIPassword ciPassword, String password)
            throws NullPointerException, IllegalArgumentException, AccessSecurityException {
        SUS.checkIfNulls("Null values", ciPassword, password);
        if (isPasswordValid(ciPassword, password))
            return; // we have a valid password
        // password validation failed,
        throw new AccessSecurityException("Invalid Credentials");
    }

    /**
     * Apply the SecurityProp to security profile and return it as ResourceSecurity
     *
     * @param securityProfile to be applied to
     * @param securityProp    to be applied
     * @return ResourceSecurity or null
     */
    public static ResourceSecurity applySecurityProp(ResourceSecurityProfile securityProfile, SecurityProp securityProp) {
        if (securityProfile != null && securityProp != null) {
            String[] roles = SUS.isEmpty(securityProp.roles()) ? null : SUS.parseString(securityProp.roles(), ",", " ", "\t");
            String[] permissions = SUS.isEmpty(securityProp.permissions()) ? null : SUS.parseString(securityProp.permissions(), ",", " ", "\t");
            SecConst.AuthenticationType[] authTypes = securityProp.authentications();
            String[] restrictions = securityProp.restrictions().length > 0 ? securityProp.restrictions() : null;
            securityProfile.setPermissions(permissions);
            securityProfile.setRoles(roles);
            securityProfile.setAuthenticationTypes(authTypes);
            securityProfile.setRestrictions(restrictions);
            securityProfile.setProtocols(securityProp.protocols());
            return securityProfile;
        }
        return null;
    }

    /**
     * Lookup cached ResourceSecurity associated with method
     *
     * @param method to look for
     * @return associated ResourceSecurity if it exists
     */
    public static ResourceSecurity lookupCachedResourceSecurity(Method method) {
        return methodResourceSecurityMap.get(method);
    }

    /**
     * Remove cached resource security from a method
     *
     * @param method that has been cached
     * @return ResourceSecurity if it existed
     */
    public static ResourceSecurity removeCachedResourceSecurity(Method method) {
        SEC_LOCK.lock(true);
        try {
            return methodResourceSecurityMap.remove(method);
        } finally {
            SEC_LOCK.unlock(true);
        }
    }

    /**
     * @return all cached methods
     */
    public static Method[] getAllCachedMethods() {
        return methodResourceSecurityMap.keySet().toArray(new Method[0]);
    }


    public static SSLContext initSSLContext(String keyStoreFilename,
                                            String keyStoreType,
                                            final char[] keyStorePassword,
                                            final char[] crtPassword,
                                            String trustStoreFilename,
                                            final char[] trustStorePassword)
            throws GeneralSecurityException, IOException {

        return initSSLContext("TLS", null, new File(keyStoreFilename),
                keyStoreType,
                keyStorePassword,
                crtPassword,
                trustStoreFilename != null ? new File(trustStoreFilename) : null, trustStorePassword);

    }


    public static SSLContext initSSLContext(String algoProt,
                                            final String provider,
                                            final File keyStoreFilename,
                                            String keyStoreType,
                                            final char[] keyStorePassword,
                                            final char[] crtPassword,
                                            final File trustStoreFilename,
                                            final char[] trustStorePassword)
            throws GeneralSecurityException, IOException {
        FileInputStream ksfis = null;
        FileInputStream tsfis = null;

        try {
            ksfis = new FileInputStream(keyStoreFilename);
            tsfis = trustStoreFilename != null ? new FileInputStream(trustStoreFilename) : null;
            return initSSLContext(algoProt, provider, ksfis, keyStoreType, keyStorePassword, crtPassword, tsfis, trustStorePassword);
        } finally {
            SharedIOUtil.close(ksfis);
            SharedIOUtil.close(tsfis);
        }

    }

    public static SSLContext initSSLContext(String algoProt,
                                            final String provider,
                                            final InputStream keyStoreIS,
                                            String keyStoreType,
                                            final char[] keyStorePassword,
                                            final char[] crtPassword,
                                            final InputStream trustStoreIS,
                                            final char[] trustStorePassword)
            throws GeneralSecurityException, IOException {
        KeyStore ks = CryptoUtil.loadKeyStore(keyStoreIS, keyStoreType, keyStorePassword);
        KeyStore ts = null;
        SecTag secTag509 = SecTag.lookup(provider, "x509");
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(secTag509.getTagValue(), secTag509.getProviderID());
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(secTag509.getTagValue(), secTag509.getProviderID());

        if (trustStoreIS != null) {
            ts = CryptoUtil.loadKeyStore(trustStoreIS, keyStoreType, trustStorePassword);
        }

        if (crtPassword != null) {
            kmf.init(ks, crtPassword);
            tmf.init(ts != null ? ts : ks);
        } else {
            kmf.init(ks, keyStorePassword);
            tmf.init(ts != null ? ts : ks);
        }
        SecTag secTagAlgo = SecTag.lookup(provider, algoProt != null ? algoProt : "TLS");
        SSLContext sslContext = SSLContext.getInstance(secTagAlgo.getTagValue(), secTagAlgo.getProviderID());
        sslContext.init(kmf.getKeyManagers(), null, defaultSecureRandom());
        return sslContext;
    }

    public static SSLContext initSSLContext(final String algoProt,
                                            final String provider,
                                            final KeyStore keyStore,
                                            final char[] keyStorePassword,
                                            final char[] crtPassword,
                                            final KeyStore trustStore)
            throws GeneralSecurityException {


        SecTag secTag = SecTag.lookup(provider, "x509");
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(secTag.getTagValue(), secTag.getProviderID());
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(secTag.getTagValue(), secTag.getProviderID());


        if (crtPassword != null) {
            kmf.init(keyStore, crtPassword);
            tmf.init(keyStore != null ? trustStore : keyStore);
        } else {
            kmf.init(keyStore, keyStorePassword);
            tmf.init(trustStore != null ? trustStore : keyStore);
        }

        SecTag secTagAlgo = SecTag.lookup(provider, algoProt != null ? algoProt : "TLS");
        SSLContext sslContext = SSLContext.getInstance(secTagAlgo.getTagValue(), secTagAlgo.getProviderID());
        sslContext.init(kmf.getKeyManagers(), null, defaultSecureRandom());
        return sslContext;
    }

    public static SecureRandom newSecureRandom(CryptoConst.SecureRandomType srt)
            throws NoSuchAlgorithmException {
        switch (srt) {
            case SECURE_RANDOM_VM_STRONG:
                // very bad and blocking on linux
                // not recommended yet
                return SecureRandom.getInstanceStrong();
            case SECURE_RANDOM_VM_DEFAULT:
                return new SecureRandom();
            case NATIVE:
                return SecureRandom.getInstance(CryptoConst.SecureRandomType.NATIVE.getName());
            case SHA1PRNG:
                return SecureRandom.getInstance(CryptoConst.SecureRandomType.SHA1PRNG.getName());
            default:
                return SecureRandom.getInstance(SECURE_RANDOM_ALGO.getName());
        }
    }

    /**
     * The process-wide SecureRandom behind every nonce, key and KEM key pair. Created on first use:
     * from {@link #SECURE_RANDOM_ALGO} when a caller preset it, otherwise the first
     * {@link CryptoConst.SecureRandomType} the JVM supports. Never returns null.
     * <p>
     * The instance is never replaced, so callers that hold on to it (an {@code SSLContext}, a key
     * generator) keep sharing the one source. Instead it is reseeded in place: once this method has
     * been called more than {@link #RESEED_THRESHOLD} times, 32 bytes from
     * {@link SecureRandom#generateSeed(int)} are mixed into the existing state and the count starts
     * over. The count is of calls to this method, not of bytes drawn, and it is approximate under
     * concurrency.
     * <p>
     * The reseed is defence in depth, not a security guarantee. It matters for a generator that is
     * seeded once and never again ({@code SHA1PRNG}); {@code NativePRNG} and {@code DRBG} already
     * manage their own entropy, and for them it is a harmless extra.
     */
    public static SecureRandom defaultSecureRandom() {
        defaultSecureRandomGetCounter++;
        if (defaultSecureRandom == null || defaultSecureRandomGetCounter > RESEED_THRESHOLD) {

            SEC_LOCK.lock(true);
            try {
                if (defaultSecureRandom == null || defaultSecureRandomGetCounter > RESEED_THRESHOLD) {
                    if (log.isEnabled()) log.getLogger().info("update " + defaultSecureRandomGetCounter);

                    if (defaultSecureRandom != null) {

                        defaultSecureRandom.setSeed(defaultSecureRandom.generateSeed(32));
                        defaultSecureRandomGetCounter = 0;
                        return defaultSecureRandom;

                    } else {
                        CryptoConst.SecureRandomType[] candidates = SECURE_RANDOM_ALGO != null
                                ? new CryptoConst.SecureRandomType[]{SECURE_RANDOM_ALGO}
                                : CryptoConst.SecureRandomType.values();
                        for (CryptoConst.SecureRandomType srt : candidates) {
                            try {
                                defaultSecureRandom = newSecureRandom(srt);
                                SECURE_RANDOM_ALGO = srt;
                                break;
                            } catch (NoSuchAlgorithmException e) {
                                // try the next candidate
                            }
                        }
                        if (defaultSecureRandom == null) {
                            throw new IllegalStateException("No SecureRandom available for " + SECURE_RANDOM_ALGO);
                        }
                    }

                }
            } finally {
                SEC_LOCK.unlock(true);
            }

        }

        return defaultSecureRandom;
    }

    public static byte[] randomBytes(int sizeInBytes)
            throws NullPointerException, IllegalArgumentException {
        return randomBytes(null, sizeInBytes);
    }

    public static byte[] randomBytes(SecureRandom sr, int sizeInBytes)
            throws NullPointerException, IllegalArgumentException {
        if (sizeInBytes < 1) {
            throw new IllegalArgumentException("invalid size " + sizeInBytes + " must be greater than zero.");
        }
        if (sr == null) {
            sr = defaultSecureRandom();
        }

        byte[] ret = new byte[sizeInBytes];
        sr.nextBytes(ret);
        return ret;
    }

    public static String hexRandomBytes(int sizeInBytes) {
        return SUS.fastBytesToHex(SecUtil.randomBytes(null, sizeInBytes));
    }

    public static String hexRandomBytes(SecureRandom sr, int sizeInBytes) {
        return SUS.fastBytesToHex(SecUtil.randomBytes(sr, sizeInBytes));
    }

    public static String secProvidersToString(boolean detailed) {
        StringBuilder sb = new StringBuilder();

        // Loop over each provider and print its details
        for (Provider provider : Security.getProviders()) {
            if (sb.length() > 0)
                sb.append('\n');
            sb.append(secProviderToString(provider, detailed));
        }
        return sb.toString();
    }

    public static String secProviderToString(Provider provider, boolean detailed) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);


        // Loop over each provider and print its details

        pw.println("Provider: " + provider.getName());
        pw.println("Version: " + provider.getVersion());
        pw.println("Info: " + provider.getInfo());

        // Print the services offered by this provider
        if (detailed)
            provider.getServices().forEach(service -> pw.println("\t" + service));


        return sw.toString();
    }

    /**
     * Add a security resource provider
     *
     * @param provider to be added
     * @return the index on the provider in the array of providers
     */
    public static int addProvider(Provider provider) {
        return addProviderAt(provider, 0);
    }

    public static int addProviderAt(Provider provider, int position) {
        SEC_LOCK.lock(true);
        try {
            SUS.checkIfNulls("Null provider", provider);
            Provider[] providers = Security.getProviders();
            for (int i = 0; i < providers.length; i++) {
                if (providers[i].equals(provider)) {
                    return i;
                }
            }
            return Security.insertProviderAt(provider, position);
        } finally {
            SEC_LOCK.unlock(true);
        }
    }

    public static Provider[] getProviders() {
        SEC_LOCK.lock(true);
        try {
            return Security.getProviders();
        } finally {
            SEC_LOCK.unlock(true);
        }
    }

    public static boolean removeProvider(String name) {
        SEC_LOCK.lock(true);
        try {
            Security.removeProvider(name);
            return Security.getProvider(name) == null;
        } finally {
            SEC_LOCK.unlock(true);
        }
    }

    public static Provider getProvider(String name) {
        return Security.getProvider(name);
    }

    public static NVGenericMap certificateToNVGM(X509Certificate cert) throws CertificateEncodingException {
        NVGenericMap nvgm = new NVGenericMap();

        // Basic certificate fields
        nvgm.build(new NVInt("version", cert.getVersion()));
        nvgm.build("serialNumber", cert.getSerialNumber().toString(16));
        nvgm.build("signatureAlgorithm", cert.getSigAlgName());
        nvgm.build(parseDN("issuer", cert.getIssuerX500Principal().getName()));
        nvgm.build(parseDN("subject", cert.getSubjectX500Principal().getName()));

        // Validity
        NVGenericMap validity = new NVGenericMap("validity");
        validity.build("notBefore", cert.getNotBefore().toString());
        validity.build("notAfter", cert.getNotAfter().toString());
        nvgm.build(validity);

        // Public Key
        NVGenericMap publicKey = new NVGenericMap("publicKey");
        publicKey.build("algorithm", cert.getPublicKey().getAlgorithm());
        publicKey.build(new NVBlob("encoded", cert.getPublicKey().getEncoded()));
        nvgm.build(publicKey);

        // Extensions
        NVGenericMapList extensions = new NVGenericMapList("extensions");
        for (String oid : cert.getCriticalExtensionOIDs() != null ? cert.getCriticalExtensionOIDs() : new HashSet<String>()) {
            NVGenericMap ext = new NVGenericMap();
            //ext.build("oid", OID_MAP.get(oid));
            ext.build(new NVBoolean("critical", true));
            ext.build(new NVBlob(OIDCodecs.oidLookup(oid) != null ? OIDCodecs.oidLookup(oid) : oid, cert.getExtensionValue(oid)));
            extensions.add(ext);
        }
        for (String oid : cert.getNonCriticalExtensionOIDs() != null ? cert.getNonCriticalExtensionOIDs() : new HashSet<String>()) {
            NVGenericMap ext = new NVGenericMap();
            //ext.build("oid", OID_MAP.get(oid));
            //ext.build(new NVBoolean("critical", false));
            ext.build(new NVBlob(OIDCodecs.oidLookup(oid) != null ? OIDCodecs.oidLookup(oid) : oid, cert.getExtensionValue(oid)));
            extensions.add(ext);
        }
        nvgm.build(extensions);

        // Signature
        nvgm.build(new NVBlob("signature", cert.getSignature()));

        // Raw certificate data
        nvgm.build(new NVBlob("encoded", cert.getEncoded()));

        return nvgm;
    }

    // Helper method to parse Distinguished Name (DN) into a JSON object
    private static NVGenericMap parseDN(String name, String dn) {
        NVGenericMap dnJson = new NVGenericMap(name);
        String[] parts = dn.split(",\\s*");
        for (String part : parts) {
            String[] keyValue = part.split("=");
            if (keyValue.length == 2) {
                dnJson.build(keyValue[0].trim(), keyValue[1].trim());
            }
        }
        return dnJson;
    }

}
