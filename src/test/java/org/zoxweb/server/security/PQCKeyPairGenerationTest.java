package org.zoxweb.server.security;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.zoxweb.shared.crypto.CryptoConst;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * {@link CryptoUtil#generateKeyPair(CryptoConst.PKInfo)} for every {@link CryptoConst.PKInfo}
 * entry, the ML-KEM and ML-DSA parameter sets and Ed25519 included.
 */
public class PQCKeyPairGenerationTest {

    @BeforeAll
    public static void setup() {
        SecUtil.init();
    }

    @ParameterizedTest
    @EnumSource(CryptoConst.PKInfo.class)
    public void everyEntryGeneratesAKeyPair(CryptoConst.PKInfo pkInfo) throws Exception {
        KeyPair kp = CryptoUtil.generateKeyPair(pkInfo);
        Assertions.assertNotNull(kp.getPrivate());
        Assertions.assertNotNull(kp.getPublic());
        Assertions.assertEquals("PKCS#8", kp.getPrivate().getFormat());
        Assertions.assertEquals("X.509", kp.getPublic().getFormat());
    }

    @ParameterizedTest
    @EnumSource(value = CryptoConst.PKInfo.class, names = {"ML_KEM_512", "ML_KEM_768", "ML_KEM_1024", "ML_DSA_44", "ML_DSA_65", "ML_DSA_87", "ED_25519"})
    public void pqcKeyCarriesItsParameterSetAndSurvivesEncoding(CryptoConst.PKInfo pkInfo) throws Exception {
        KeyPair kp = CryptoUtil.generateKeyPair(pkInfo);
        Assertions.assertEquals(pkInfo.getName(), kp.getPrivate().getAlgorithm());
        Assertions.assertEquals(pkInfo.getName(), kp.getPublic().getAlgorithm());

        // the encoded forms are what a store keeps: they must read back to the same keys
        KeyFactory kf = KeyFactory.getInstance(pkInfo.getType(), SecUtil.BC_PROVIDER);
        PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(kp.getPrivate().getEncoded()));
        PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(kp.getPublic().getEncoded()));
        Assertions.assertArrayEquals(kp.getPrivate().getEncoded(), priv.getEncoded());
        Assertions.assertArrayEquals(kp.getPublic().getEncoded(), pub.getEncoded());
    }

    @ParameterizedTest
    @EnumSource(value = CryptoConst.PKInfo.class, names = {"ML_DSA_44", "ML_DSA_65", "ML_DSA_87", "ED_25519"})
    public void signatureKeySignsAndVerifies(CryptoConst.PKInfo pkInfo) throws Exception {
        KeyPair kp = CryptoUtil.generateKeyPair(pkInfo);
        byte[] message = "zoxweb".getBytes("UTF-8");

        Signature signer = Signature.getInstance(pkInfo.getType(), SecUtil.BC_PROVIDER);
        signer.initSign(kp.getPrivate());
        signer.update(message);
        byte[] signature = signer.sign();

        Signature verifier = Signature.getInstance(pkInfo.getType(), SecUtil.BC_PROVIDER);
        verifier.initVerify(kp.getPublic());
        verifier.update(message);
        Assertions.assertTrue(verifier.verify(signature));
    }
}
