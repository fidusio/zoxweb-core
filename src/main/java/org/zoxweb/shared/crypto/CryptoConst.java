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
package org.zoxweb.shared.crypto;

import org.zoxweb.shared.filters.FilterType;
import org.zoxweb.shared.util.*;

import java.util.*;

public final class CryptoConst {
    public static final String ALG_A256GCM = "A256GCM";
    public static final String KDF_HKDF_SHA256 = "HKDF-SHA256";
    /** {@code alg} values for a key wrapped with an ML-KEM (FIPS 203) parameter set. */
    public static final String ML_KEM_512 = "ML-KEM-512";
    public static final String ML_KEM_768 = "ML-KEM-768";
    public static final String ML_KEM_1024 = "ML-KEM-1024";
    public static final String ML_DSA_44 = "ML-DSA-44";
    public static final String ML_DSA_65 = "ML-DSA-65";
    public static final String ML_DSA_87 = "ML-DSA-87";

    private CryptoConst() {

    }


    public static final String CERT_TYPE = "cert_type";
    /**
     * AES 256 bits key size in bytes(32)
     */
    public static final int AES_256_KEY_SIZE = 32;
    /**
     * AES block size in bits 128 (16 bytes);
     */
    public static final int AES_BLOCK_SIZE = 16;
    public static final String PEM_KEY_FILTER = "-----BEGIN [^-]+-----|-----END [^-]+-----|\\s+";

    //public static final String PKCS12 = "PKCS12";

    //public static final String JCEKS = "JCEKS";

    public enum KSType
    implements GetName{
        BCFKS("BCFKS"),
        BCFKS_DEF("BCFKS-DEF"),
        JCEKS("JCEKS"),
        PKCS12("PKCS12"),

        ;
        private final String name;
        KSType(String name) {
            this.name = name;
        }

        @Override
        public String toString(){
            return getName();
        }


        @Override
        public String getName() {
            return name;
        }
    }

    public static final String ML_KEM = "ML-KEM";
    public static final String ML_DSA = "ML-DSA";
    /** The Edwards-curve signature family (RFC 8032) and its 255-bit curve. */
    public static final String ED_DSA = "EdDSA";
    public static final String ED_25519 = "Ed25519";


    public enum PKInfo
            implements GetName, CanonicalID {
        EC_224(CryptoAlgo.EC, "secp224r1"),
        EC_256(CryptoAlgo.EC, "secp256r1"),
        EC_384(CryptoAlgo.EC, "secp384r1"),
        EC_521(CryptoAlgo.EC, "secp521r1"),
        EC_256K(CryptoAlgo.EC, "secp256k1"),
        RSA_2048(CryptoAlgo.RSA, "2048"),
        RSA_3072(CryptoAlgo.RSA, "3072"),
        RSA_4096(CryptoAlgo.RSA, "4096"),
        ML_KEM_512(CryptoAlgo.ML_KEM, CryptoConst.ML_KEM_512),
        ML_KEM_768(CryptoAlgo.ML_KEM,  CryptoConst.ML_KEM_768),
        ML_KEM_1024(CryptoAlgo.ML_KEM,  CryptoConst.ML_KEM_1024),
        ML_DSA_44(CryptoAlgo.ML_DSA,  CryptoConst.ML_DSA_44),
        ML_DSA_65(CryptoAlgo.ML_DSA, CryptoConst.ML_DSA_65),
        ML_DSA_87(CryptoAlgo.ML_DSA,  CryptoConst.ML_DSA_87),
        ED_25519(CryptoAlgo.ED_DSA, CryptoConst.ED_25519),

        ;


        private final String type;
        private final String name;

        PKInfo(CryptoAlgo cryptoAlgo, String name) {
            this.type = cryptoAlgo.getName();
            this.name = name;
        }

        PKInfo(String type, String name) {
            this.type = type.toUpperCase();
            this.name = name;
        }

        /**
         * @return the name of the object
         */
        @Override
        public String getName() {
            return name;
        }

        public String getType() {
            return type;
        }

        public String toCanonicalID() {
            return SUS.toCanonicalID(':', type, name);
        }

        public static PKInfo parse(String keyCanonicalID) {
            for (PKInfo pkInfo : PKInfo.values()) {
                if (pkInfo.getName().equalsIgnoreCase(keyCanonicalID) ||
                        pkInfo.name().equalsIgnoreCase(keyCanonicalID) ||
                        pkInfo.toCanonicalID().equalsIgnoreCase(keyCanonicalID))
                    return pkInfo;
            }

            String[] parsed = keyCanonicalID.split("[ ,:]");
            if (parsed.length != 2) {
                throw new IllegalArgumentException("invalid key " + keyCanonicalID + " ie:  rsa 2048 or ec:secp256r1 or use , as separator");
            }
            String keyType = parsed[0];
            String keyName = parsed[1];

            for (PKInfo pkInfo : PKInfo.values()) {
                if (pkInfo.getType().equalsIgnoreCase(keyType) && pkInfo.getName().equalsIgnoreCase(keyName))
                    return pkInfo;
            }

            return null;
        }
    }


    public static final String AES_ENCRYPTION_CBC_NO_PADDING = "AES/CBC/NoPadding";


    public enum CryptoAlgo
            implements GetName {
        AES("AES"),
        DSA("DSA"),
        EC("EC"),
        RSA("RSA"),
        // NIST-final PQC names (JCA names in the main BC provider; the draft
        // Kyber/Dilithium algorithms are gone from BCPQC as of BC 1.85)
        ML_KEM(CryptoConst.ML_KEM),
        ML_DSA(CryptoConst.ML_DSA),
        ED_DSA(CryptoConst.ED_DSA),
        ;


        private final String javaName;

        CryptoAlgo(String javaName) {
            this.javaName = javaName;
        }

        @Override
        public String getName() {
            return javaName;
        }

        public String toString() {
            return getName();
        }
    }

    public enum HashProperty
            implements GetName {
        LOG("log"),
        MEMORY("memory"),
        PARALLELISM("parallelism"),
        // is also iterations
        ROUNDS("rounds"),
        VERSION("version"),
        SALT("salt"),
        HASH("hash");
        private final String name;

        HashProperty(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }
    }


    public enum HashType
            implements GetName {
        MD5("MD5"),
        SHA_1("SHA_1"),
        SHA_224("SHA-224"),
        SHA_256("SHA-256"),
        SHA_384("SHA-384"),
        SHA_512("SHA-512"),
        SHA3_224("SHA3-224"),
        SHA3_256("SHA3-256"),
        SHA3_384("SHA3-384"),
        SHA3_512("SHA3-512"),

        BCRYPT("BCRYPT", "2a", "2b", "2y", "2z"),
        ARGON2("ARGON2", "argon2id"),

        PBKDF2("PBKDF2"),
        ;

        private static volatile SetStringContainer ssc = null;


        private final String name;
        public final String[] VARIANCES;

        HashType(String name, String... variances) {
            this.name = name;
            this.VARIANCES = variances;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String toString() {
            return getName();
        }

        public static HashType lookup(String mdName) {
            HashType ret = SUS.lookupEnum(mdName, HashType.values());
            if (ret == null) {
                for (HashType ht : values()) {
                    if (ht.VARIANCES != null) {
                        for (String s : ht.VARIANCES) {
                            if (s.equalsIgnoreCase(mdName)) {
                                return ht;
                            }
                        }
                    }
                }
            }
            return ret;
        }

        public static String validate(String mdName) {
            if (ssc == null) {
                synchronized (HashType.class) {
                    if (ssc == null) {
                        ssc = new SetStringContainer(Const.StringType.LOWER);
                        for (HashType ht : values()) {
                            ssc.add(ht.getName());
                            if (ht.VARIANCES != null) {
                                for (String s : ht.VARIANCES) {
                                    ssc.add(s);
                                }
                            }
                        }
                    }
                }
            }
            return ssc.validate(mdName);
        }


    }

    public enum DataMDType
            implements GetName {
        MD5_ENCRYPTED("MD5-ENCRYPTED"),
        MD5_ORIGINAL("MD5-ORIGINAL"),
        SHA_256_ENCRYPTED("SHA-256-ENCRYPTED"),
        SHA_256_ORIGINAL("SHA-256-ORIGINAL");

        private final String name;

        DataMDType(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        public static HashType toMDType(String name) {
            return toMDType(SUS.lookupEnum(name, DataMDType.values()));
        }

        public static HashType toMDType(DataMDType dmdt) {
            HashType ret = null;
            switch (dmdt) {
                case MD5_ENCRYPTED:

                case MD5_ORIGINAL:
                    ret = HashType.MD5;
                    break;
                case SHA_256_ENCRYPTED:

                case SHA_256_ORIGINAL:
                    ret = HashType.SHA_256;
                    break;
            }

            return ret;
        }
    }

    public enum SignatureAlgo
            implements GetName {

        HMAC_SHA_256(CryptoAlgo.AES, "HmacSHA256"),
        HMAC_SHA_384(CryptoAlgo.AES, "HmacSHA384"),
        HMAC_SHA_512(CryptoAlgo.AES, "HmacSHA512"),
        SHA1_DSA(CryptoAlgo.DSA, "SHA1withDSA"),
        SHA1_RSA(CryptoAlgo.RSA, "SHA1withRSA"),
        SHA256_RSA(CryptoAlgo.RSA, "SHA256withRSA"),
        SHA384_RSA(CryptoAlgo.RSA, "SHA384withRSA"),
        SHA512_RSA(CryptoAlgo.RSA, "SHA512withRSA"),
        SHA256_RSA_MGF1(CryptoAlgo.RSA, "SHA256withRSAandMGF1"),
        SHA384_RSA_MGF1(CryptoAlgo.RSA, "SHA384withRSAandMGF1"),
        SHA512_RSA_MGF1(CryptoAlgo.RSA, "SHA512withRSAandMGF1"),
        SHA256_EC(CryptoAlgo.EC, "SHA256withECDSA"),
        SHA384_EC(CryptoAlgo.EC, "SHA384withECDSA"),
        SHA512_EC(CryptoAlgo.EC, "SHA512withECDSA"),
        ML_DSA_44(CryptoAlgo.ML_DSA, CryptoConst.ML_DSA_44),
        ML_DSA_65(CryptoAlgo.ML_DSA, CryptoConst.ML_DSA_65),
        ML_DSA_87(CryptoAlgo.ML_DSA, CryptoConst.ML_DSA_87),
        ;
        private final String name;
        private final CryptoAlgo cryptoAlgo;

        SignatureAlgo(CryptoAlgo cryptoAlgo, String name) {
            this.cryptoAlgo = cryptoAlgo;
            this.name = name;
        }

        public String getName() {
            return name;
        }

        public CryptoAlgo getCryptoAlgo() {
            return cryptoAlgo;
        }
    }

    public enum SecureRandomType
            implements GetName {
        SECURE_RANDOM_VM_DEFAULT("DefaultVM"),
        SECURE_RANDOM_VM_STRONG("DefaultVMStrong"),
        NATIVE("NativePRNG"),
        SHA1PRNG("SHA1PRNG");

        private final String name;

        SecureRandomType(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String toString() {
            return getName();
        }

        public static SecureRandomType lookup(String mdName) {
            return SUS.lookupEnum(mdName, SecureRandomType.values());
        }
    }

    public enum OAuthParam
            implements GetName, GetNVConfig {
        ACCESS_TOKEN(NVConfigManager.createNVConfig("access_token", "Access token", "AccessToken", false, true, false, String.class, FilterType.ENCRYPT)),
        AUTHORIZATION(NVConfigManager.createNVConfig("authorization", "The Authorization", "Authorization", true, true, String.class)),
        AUTHORIZATION_CODE(NVConfigManager.createNVConfig("authorization_code", "The Authorization code", "AuthorizationCode", true, true, String.class)),
        BEARER(NVConfigManager.createNVConfig("bearer", "Bearer", "Bearer", true, true, String.class)),
        CLIENT_ID(NVConfigManager.createNVConfig("client_id", "OAUTH client identifier", "ClientID", true, true, String.class)),
        CLIENT_SECRET(NVConfigManager.createNVConfig("client_secret", "OAUTH client secret", "ClientSecret", true, true, String.class)),
        EXPIRES_IN(NVConfigManager.createNVConfig("expires_in", "Expiration time value", "ExpiresIn", false, true, Integer.class)),
        EXPIRATION_UNIT(NVConfigManager.createNVConfig("expiration_unit", "Expiration time unit", "ExpirationUnit", false, true, Const.TimeInMillis.class)),
        CODE(NVConfigManager.createNVConfig("code", "The code", "Code", true, true, String.class)),
        GRANT_TYPE(NVConfigManager.createNVConfig("grant_type", "The grant type", "GrantType", true, true, String.class)),
        REFRESH_TOKEN(NVConfigManager.createNVConfig("refresh_token", "Refresh token", "RefreshToken", false, true, false, String.class, FilterType.ENCRYPT)),
        TOKEN_TYPE(NVConfigManager.createNVConfig("token_type", "Token type", "TokenType", false, true, String.class));

        final private NVConfig nvConfig;

        OAuthParam(NVConfig config) {
            nvConfig = config;
        }


        /* (non-Javadoc)
         * @see org.zoxweb.shared.util.GetName#getName()
         */
        @Override
        public String getName() {
            return getNVConfig().getName();
        }

        @Override
        public String toString() {
            return getName();
        }

        /* (non-Javadoc)
         * @see org.zoxweb.shared.util.GetNVConfig#getNVConfig()
         */
        @Override
        public NVConfig getNVConfig() {
            return nvConfig;
        }
    }

    public enum JWTAlgo
            implements GetName {

        none(null, null),
        HS256(SignatureAlgo.HMAC_SHA_256, null),
        HS384(SignatureAlgo.HMAC_SHA_384, null),
        HS512(SignatureAlgo.HMAC_SHA_512, null),
        RS256(SignatureAlgo.SHA256_RSA, null),
        RS384(SignatureAlgo.SHA384_RSA, null),
        RS512(SignatureAlgo.SHA512_RSA, null),
        PS256(SignatureAlgo.SHA256_RSA_MGF1, null),
        PS384(SignatureAlgo.SHA384_RSA_MGF1, null),
        PS512(SignatureAlgo.SHA512_RSA_MGF1, null),
        ES256(SignatureAlgo.SHA256_EC, "P-256"),
        ES384(SignatureAlgo.SHA384_EC, "P-384"),
        ES512(SignatureAlgo.SHA512_EC, "P-521"),
        ES256K(SignatureAlgo.SHA256_EC, null),

        ;

        private final SignatureAlgo signatureAlgo;
        //private final String paramSpec;
        private final String altName;

        //JWTAlgo(SignatureAlgo signatureAlgo, String paramSpec) {
        //  this(signatureAlgo, paramSpec, null);
        //}

        JWTAlgo(SignatureAlgo signatureAlgo, String altName) {
            this.signatureAlgo = signatureAlgo;
            //this.paramSpec = paramSpec;
            this.altName = altName;
        }


        public String getName() {
            return name();
        }

        public SignatureAlgo getSignatureAlgo() {
            return signatureAlgo;
        }

        public String getAltName() {
            return altName;
        }

//        public String getParamSpec() {
//            return paramSpec;
//        }


        public static JWTAlgo lookup(String algo) {
            JWTAlgo ret = SUS.lookupEnum(algo, JWTAlgo.values());
            if (ret == null && algo != null) {
                for (JWTAlgo jwta : JWTAlgo.values()) {
                    if (jwta.getAltName() != null && algo.equalsIgnoreCase(jwta.getAltName())) {
                        ret = jwta;
                        break;
                    }
                }
            }
            return ret;
        }

    }

    public static String applyPemFilters(String pemToken) {
        /* Regex pieces the split() will REMOVE:
         *   1)  -----BEGIN …-----      (header)
         *   2)  -----END …-----        (footer)
         *   3)  all whitespace (line breaks, spaces, tabs)
         */
        String[] chunks = pemToken.split(PEM_KEY_FILTER);

        // concatenate the non-empty parts: that’s the pure Base-64 payload
        StringBuilder sb = new StringBuilder();
        for (String c : chunks) {
            if (!c.isEmpty()) sb.append(c);
        }
        pemToken = sb.toString();   // <- final result


        return pemToken;
    }

    /**
     * Certificate validity status values.
     */
    public enum CertStatus implements GetName {


        VALID("VALID"),
        EXPIRED("EXPIRED"),
        NOT_YET_VALID("NOT_YET_VALID"),
        ;

        private final String name;

        CertStatus(String name) {
            this.name = name;
        }

        /**
         * @return the name of the object
         */
        @Override
        public String getName() {
            return name;
        }
    }

    /**
     * X.509 Certificate source, java keystore or pem files
     */
    public enum CertSource implements GetName {
        // the certificate source is a java keystore
        KEYSTORE("ks", "keystore_file", "keystore_type", "keystore_password", "alias", "alias_password"),
        // the certificate source is a set of pem file
        PEM("pem", "key_file", "key_password", "cert_file", "chain_file"),
        ;

        private final String name;
        private final Set<String> paramNames;

        CertSource(String name, String... paramNames) {
            this.name = name;
            this.paramNames = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(paramNames)));
        }

        /**
         * @return the name of the object
         */
        @Override
        public String getName() {
            return name;
        }

        public String[] getParameterNames() {
            return paramNames.toArray(new String[0]);
        }


        public static NVGenericMap[] parseCertConfig(NVGenericMap certConfig) {

            List<NVGenericMap> ret = new ArrayList<>();

            // key words "certs"
            // if it exists  we have an array
            // i not we have one
            NVGenericMapList certs = certConfig.getNV("certs");

            if (certs != null) {
                // have a set of certs
                for (NVGenericMap cert : certs.getValue()) {
                    NVGenericMap toAdd = new NVGenericMap();
                    if (cert != null) {
                        CertSource certType = SUS.lookupEnum(cert.getValue(CERT_TYPE), CertSource.values());
                        if (certType == null)
                            certType = CertSource.KEYSTORE;

                        toAdd.add(new NVEnum(CERT_TYPE, certType));
                        ret.add(NVGenericMap.copy(cert, toAdd, certType.getParameterNames()));
                    }
                }
            } else {
                NVGenericMap toAdd = new NVGenericMap();
                CertSource certType = SUS.lookupEnum(certConfig.getValue(CERT_TYPE), CertSource.values());
                if (certType == null)
                    certType = CertSource.KEYSTORE;

                toAdd.add(new NVEnum(CERT_TYPE, certType));
                ret.add(NVGenericMap.copy(certConfig, toAdd, certType.getParameterNames()));
            }


            return ret.toArray(new NVGenericMap[0]);
        }
    }

    /**
     * Parameter names used in the NVGenericMap output.
     *
     * <p>These tags define the keys used when building NVGenericMap structures
     * from SSL session and certificate information.</p>
     */
    public enum SSLTags implements GetName {
        /** SSL/TLS protocol version (e.g., "TLSv1.3") */
        PROTOCOL("protocol"),
        /** Cipher suite name (e.g., "TLS_AES_256_GCM_SHA384") */
        CIPHER_SUITE("cipher_suite"),
        /** Remote peer hostname */
        PEER_HOST("peer_host"),
        /** Remote peer port number */
        PEER_PORT("peer_port"),
        /** Whether the SSL session is valid */
        IS_VALID("is_valid"),
        /** Whether the connection is considered secure */
        IS_SECURE("is_secure"),
        /** SSL session ID in hexadecimal */
        SESSION_ID("session_id"),
        /** Session creation timestamp */
        CREATION_TIME("creation_time"),
        /** Session last accessed timestamp */
        LAST_ACCESSED_TIME("last_accessed_time"),
        /** Container for cipher suite breakdown */
        CIPHER_INFO("cipher_info"),
        /** Key exchange algorithm */
        KEY_EXCHANGE("key_exchange"),
        /** Bulk encryption algorithm */
        ENCRYPTION("encryption"),
        /** Message authentication code algorithm */
        MAC("mac"),
        /** List of peer (server) certificates */
        PEER_CERTIFICATES("peer_certificates"),
        /** List of local (client) certificates for mutual TLS */
        LOCAL_CERTIFICATES("local_certificates"),
        /** Certificate subject distinguished name */
        SUBJECT("subject"),
        /** Certificate issuer distinguished name */
        ISSUER("issuer"),
        /** Certificate serial number */
        SERIAL_NUMBER("serial_number"),
        /** Certificate validity start date */
        NOT_BEFORE("not_before"),
        /** Certificate validity end date */
        NOT_AFTER("not_after"),
        /** Certificate signature algorithm */
        SIGNATURE_ALGORITHM("signature_algorithm"),
        /** Public key algorithm (e.g., "RSA", "EC") */
        PUBLIC_KEY_ALGORITHM("public_key_algorithm"),
        /** Public key size in bits */
        PUBLIC_KEY_SIZE("public_key_size"),
        /** Certificate validity status */
        CERTIFICATE_STATUS("certificate_status"),
        /** Certificate version (1, 2, or 3) */
        VERSION("version"),
        /** Container for validity period */
        VALIDITY("validity"),
        /** Container for public key information */
        PUBLIC_KEY("public_key"),
        /** Encoded public key bytes (Base64) */
        PUBLIC_KEY_ENCODED("public_key_encoded"),
        /** List of certificate extensions */
        EXTENSIONS("extensions"),
        /** Whether an extension is critical */
        CRITICAL("critical"),
        /** Extension OID */
        OID("oid"),
        /** Extension value (bytes) */
        VALUE("value"),
        /** Certificate signature bytes (Base64) */
        SIGNATURE("signature"),
        /** DER encoded certificate (Base64) */
        ENCODED("encoded"),
        /** Basic constraints extension */
        BASIC_CONSTRAINTS("basic_constraints"),
        /** Whether certificate is a CA */
        IS_CA("is_ca"),
        /** CA path length constraint */
        PATH_LENGTH("path_length"),
        /** Key usage flags */
        KEY_USAGE("key_usage"),
        /** Extended key usage OIDs */
        EXTENDED_KEY_USAGE("extended_key_usage"),
        /** Subject alternative names */
        SUBJECT_ALT_NAMES("subject_alt_names"),
        /** Issuer alternative names */
        ISSUER_ALT_NAMES("issuer_alt_names"),
        /** Signature algorithm OID */
        SIG_ALG_OID("sig_alg_oid"),
        /** TBS (To Be Signed) certificate bytes */
        TBS_CERTIFICATE("tbs_certificate"),
        ;

        private final String name;

        /**
         * Constructs a Tags enum constant with the specified name.
         *
         * @param name the string name used as key in NVGenericMap
         */
        SSLTags(String name) {
            this.name = name;
        }

        /**
         * Returns the string name of this tag.
         *
         * @return the tag name used as key in NVGenericMap
         */
        @Override
        public String getName() {
            return name;
        }
    }

}