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
package org.zoxweb.server.security;

import org.junit.jupiter.api.Test;
import org.zoxweb.shared.crypto.CryptoConst;
import org.zoxweb.shared.crypto.EncapsulatedKey;
import org.zoxweb.shared.crypto.KeyLockType;
import org.zoxweb.shared.util.SharedBase64;
import org.zoxweb.shared.util.SUS;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class CryptoTest {

    /**
     * Drives {@link SecUtil#defaultSecureRandom()} past {@link SecUtil#RESEED_THRESHOLD} several times
     * while doing real work with it (AES-GCM round trips, ML-DSA key pairs and signatures, ML-KEM key
     * pairs and key wraps) and checks
     * that the reseeds happen, that the instance is never replaced and that the crypto keeps working
     * across every reseed.
     */
    @Test
    public void secureRandomReseed() throws Exception {
        // the call counter is private, a drop in its value between two reads is a reseed
        Field counter = SecUtil.class.getDeclaredField("defaultSecureRandomGetCounter");
        counter.setAccessible(true);

        SecureRandom sr = SecUtil.defaultSecureRandom();
        byte[] message = "reseed must not disturb the callers".getBytes(StandardCharsets.UTF_8);
        Set<String> ivs = new HashSet<>();
        int iterations = SecUtil.RESEED_THRESHOLD * 3;
        int reseeds = 0;
        int keyPairs = 0;

        for (int i = 0; i < iterations; i++) {
            int before = counter.getInt(null);

            // symmetric: fresh key and nonce, encrypt then decrypt
            SecretKey key = CryptoUtil.generateSecretKey("AES", 256);
            byte[] iv = SecUtil.randomBytes(12);
            assertTrue(ivs.add(SUS.bytesToHex(iv)), "nonce repeated at iteration " + i);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(message);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            assertArrayEquals(message, cipher.doFinal(encrypted));

            if (i % 32 == 0) {
                // ML-DSA: fresh key pair, sign then verify
                KeyPair dsa = CryptoUtil.generateKeyPair(CryptoConst.PKInfo.ML_DSA_65);
                byte[] signature = CryptoUtil.sign(CryptoConst.SignatureAlgo.ML_DSA_65, dsa.getPrivate(), message);
                assertTrue(CryptoUtil.verify(CryptoConst.SignatureAlgo.ML_DSA_65, dsa.getPublic(), message, signature));
                keyPairs++;

                // ML-KEM: fresh key pair, wrap a key to the public half then unwrap it with the private half
                CryptoUtil.MLKEMKeyPair kem = CryptoUtil.generateMLKEMKeyPair(CryptoConst.ML_KEM_768);
                byte[] material = SecUtil.randomBytes(32);
                EncapsulatedKey row = new EncapsulatedKey();
                row.setSubjectGUID(UUID.randomUUID().toString());
                row.setReferenceGUID(UUID.randomUUID().toString());
                row.setReferenceType("org.zoxweb.shared.data.FileInfo");
                row.setKeyLockType(KeyLockType.NVENTITY);
                row.setKeyGUID("pk");
                EncapsulatedKey ek = CryptoUtil.wrapKeyMLKEM(row, CryptoConst.ML_KEM_768, kem.getPublicKey(), material);
                assertArrayEquals(material, CryptoUtil.unwrapKeyMLKEM(ek, kem.getPrivateKey()));
                keyPairs++;
            }

            assertSame(sr, SecUtil.defaultSecureRandom(), "the instance was replaced at iteration " + i);

            if (counter.getInt(null) < before) {
                reseeds++;
            }
        }

        System.out.println(sr.getAlgorithm() + " iterations: " + iterations + " key pairs: " + keyPairs
                + " reseeds: " + reseeds);
        assertTrue(reseeds >= 2, "expected at least 2 reseeds, got " + reseeds);
    }

    @Test
    public void secureRandom() {
        System.out.println(SecUtil.defaultSecureRandom().getAlgorithm());
        byte[] randomBytes = new byte[768 / 8];
        SecUtil.defaultSecureRandom().nextBytes(randomBytes);

        for (int i = 0; i < 20; i++) {
            long ts = System.nanoTime();
            SecUtil.defaultSecureRandom().nextBytes(randomBytes);
            ts = System.nanoTime() - ts;
            System.out.println(
                    ts + "\tnanos\t" + new String(SharedBase64.encode(randomBytes)) + ":" + SUS
                            .bytesToHex(randomBytes));
        }
    }

}