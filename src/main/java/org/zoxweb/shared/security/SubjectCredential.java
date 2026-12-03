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
package org.zoxweb.shared.security;

import org.zoxweb.shared.data.PropertyImpl;
import org.zoxweb.shared.filters.FilterType;
import org.zoxweb.shared.util.GetNVConfig;
import org.zoxweb.shared.util.NVConfig;
import org.zoxweb.shared.util.NVConfigEntity;
import org.zoxweb.shared.util.NVConfigEntityPortable;
import org.zoxweb.shared.util.NVConfigManager;
import org.zoxweb.shared.util.SUS;
import org.zoxweb.shared.util.SubjectID;

/**
 * A credential a subject keeps for a system other than this one: an identifier on that system with
 * a password, or with a private key and its public key or certificate.
 * <ul>
 * <li>{@link CredentialInfo.Type#PASSWORD}: {@code subject_id} and the password as the secret
 * (UTF-8 bytes).</li>
 * <li>{@link CredentialInfo.Type#PUBLIC_KEY}: {@code subject_id}, the private key as the secret
 * (its PKCS#8 encoding), the public key or a certificate as {@code public_data} (its X.509
 * encoding) and the key's
 * {@code algorithm} in the canonical form of {@code CryptoConst.PKInfo} (RSA:2048, EC:secp256r1,
 * ML-KEM:ML-KEM-768, ML-DSA:ML-DSA-65, EdDSA:Ed25519).</li>
 * </ul>
 * The secret is a {@code byte[]} sealed at rest by the store ({@link FilterType#ENCRYPT}). It is
 * deliberately not a {@link CredentialInfo}: a realm treats those as logins to the application
 * itself.
 */
@SuppressWarnings("serial")
public class SubjectCredential
        extends PropertyImpl
        implements SubjectID<String>, CredentialInfo {

    public enum Param
            implements GetNVConfig {
        SUBJECT_ID(NVConfigManager.createNVConfig("subject_id", "The identifier on the other system: a username or a subject ID", "SubjectID", true, true, String.class)),
        CREDENTIAL_TYPE(NVConfigManager.createNVConfig("credential_type", "What the secret is: PASSWORD or PUBLIC_KEY (a private key)", "CredentialType", true, true, CredentialInfo.Type.class)),
        CREDENTIAL_STATUS(NVConfigManager.createNVConfig("credential_status", "The status of credential", "CredentialStatus", true, true, SecConst.SecStatus.class)),
        SECRET(NVConfigManager.createNVConfig("secret", "The password (UTF-8) or the private key (PKCS#8), encrypted at rest", "Secret", true, true, false, false, byte[].class, FilterType.ENCRYPT)),
        PUBLIC_DATA(NVConfigManager.createNVConfig("public_data", "The public key or a certificate, in its X.509 encoding", "PublicData", false, true, byte[].class)),
        ALGORITHM(NVConfigManager.createNVConfig("algorithm", "The key's algorithm in canonical form, such as RSA:2048 or ML-KEM:ML-KEM-768", "Algorithm", false, true, String.class)),
        ;

        private final NVConfig nvc;

        Param(NVConfig nvc) {
            this.nvc = nvc;
        }

        @Override
        public NVConfig getNVConfig() {
            return nvc;
        }
    }

    public static final NVConfigEntity NVC_SUBJECT_CREDENTIAL = new NVConfigEntityPortable(
            "subject_credential",
            null,
            SubjectCredential.class.getSimpleName(),
            true,
            false,
            false,
            false,
            SubjectCredential.class,
            SUS.extractNVConfigs(Param.values()),
            null,
            false,
            PropertyImpl.NVC_PROPERTY_IMPL
    );

    public SubjectCredential() {
        super(NVC_SUBJECT_CREDENTIAL);
    }


    /**
     * @return the identifier on the other system: a username or a subject ID
     */
    @Override
    public String getSubjectID() {
        return lookupValue(Param.SUBJECT_ID);
    }

    @Override
    public void setSubjectID(String id) {
        setValue(Param.SUBJECT_ID, id);
    }

    public CredentialInfo.Type getCredentialType() {
        return lookupValue(Param.CREDENTIAL_TYPE);
    }

    @Override
    public SecConst.SecStatus getCredentialStatus() {
        return lookupValue(Param.CREDENTIAL_STATUS);
    }

    @Override
    public void setCredentialStatus(SecConst.SecStatus status) {
        setValue(Param.CREDENTIAL_STATUS, status);
    }

    /**
     * @param type {@link CredentialInfo.Type#PASSWORD} or {@link CredentialInfo.Type#PUBLIC_KEY}
     * @throws IllegalArgumentException for any other type
     */
    public void setCredentialType(CredentialInfo.Type type) {
        if (type != CredentialInfo.Type.PASSWORD && type != CredentialInfo.Type.PUBLIC_KEY) {
            throw new IllegalArgumentException("A SubjectCredential is a PASSWORD or a PUBLIC_KEY, not " + type);
        }
        setValue(Param.CREDENTIAL_TYPE, type);
    }

    /**
     * @return the password (UTF-8) or the private key (PKCS#8); the caller owns the array
     */
    public byte[] getSecret() {
        return lookupValue(Param.SECRET);
    }

    public void setSecret(byte[] secret) {
        setValue(Param.SECRET, secret);
    }

    /**
     * @return the public key or the certificate in its X.509 encoding, null for a password
     */
    public byte[] getPublicData() {
        return lookupValue(Param.PUBLIC_DATA);
    }

    public void setPublicData(byte[] publicData) {
        setValue(Param.PUBLIC_DATA, publicData);
    }

    /**
     * @return the key's algorithm in canonical form, null for a password
     */
    public String getAlgorithm() {
        return lookupValue(Param.ALGORITHM);
    }

    public void setAlgorithm(String algorithm) {
        setValue(Param.ALGORITHM, algorithm);
    }
}
