package org.zoxweb.shared.security;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.zoxweb.server.security.CryptoUtil;
import org.zoxweb.server.security.SecUtil;
import org.zoxweb.server.util.GSONUtil;
import org.zoxweb.shared.crypto.CryptoConst;
import org.zoxweb.shared.filters.FilterType;
import org.zoxweb.shared.util.SUS;

import java.security.KeyPair;

public class SubjectCredentialTest {

    @BeforeAll
    public static void setup() {
        SecUtil.init();
    }

    @Test
    public void passwordCredential() {
        SubjectCredential sc = new SubjectCredential();
        sc.setName("lab router");
        sc.setSubjectID("admin");
        sc.setCredentialType(CredentialInfo.Type.PASSWORD);
        byte[] password = SUS.getBytes("not-a-real-password");
        sc.setSecret(password);

        Assertions.assertEquals("admin", sc.getSubjectID());
        Assertions.assertEquals(CredentialInfo.Type.PASSWORD, sc.getCredentialType());
        Assertions.assertArrayEquals(password, sc.getSecret());
        Assertions.assertNull(sc.getPublicData());
        Assertions.assertNull(sc.getAlgorithm());
    }

    @ParameterizedTest
    @EnumSource(CryptoConst.PKInfo.class)
    public void keyCredentialOfEveryAlgorithm(CryptoConst.PKInfo pkInfo) throws Exception {
        KeyPair kp = CryptoUtil.generateKeyPair(pkInfo);
        SubjectCredential sc = new SubjectCredential();
        sc.setName(pkInfo.name());
        sc.setSubjectID("root");
        sc.setCredentialType(CredentialInfo.Type.PUBLIC_KEY);
        sc.setSecret(kp.getPrivate().getEncoded());
        sc.setPublicData(kp.getPublic().getEncoded());
        sc.setAlgorithm(pkInfo.toCanonicalID());

        Assertions.assertArrayEquals(kp.getPrivate().getEncoded(), sc.getSecret());
        Assertions.assertEquals(pkInfo, CryptoConst.PKInfo.parse(sc.getAlgorithm()));

        // the wire form carries the bytes unchanged
        SubjectCredential back = GSONUtil.fromJSON(GSONUtil.toJSON(sc, false, false, true), SubjectCredential.class);
        Assertions.assertArrayEquals(sc.getSecret(), back.getSecret());
        Assertions.assertArrayEquals(kp.getPublic().getEncoded(), back.getPublicData());
        Assertions.assertEquals(sc.getAlgorithm(), back.getAlgorithm());
        Assertions.assertEquals(CredentialInfo.Type.PUBLIC_KEY, back.getCredentialType());
    }

    @ParameterizedTest
    @EnumSource(value = CredentialInfo.Type.class, names = {"SYMMETRIC_KEY", "API_KEY", "TOKEN"})
    public void otherTypesAreRefused(CredentialInfo.Type type) {
        SubjectCredential sc = new SubjectCredential();
        Assertions.assertThrows(IllegalArgumentException.class, () -> sc.setCredentialType(type));
    }

    @Test
    public void secretIsAnEncryptedByteArray() {
        Assertions.assertEquals(byte[].class, SubjectCredential.Param.SECRET.getNVConfig().getMetaType());
        Assertions.assertSame(FilterType.ENCRYPT, SubjectCredential.Param.SECRET.getNVConfig().getValueFilter());
        Assertions.assertEquals(byte[].class, SubjectCredential.Param.PUBLIC_DATA.getNVConfig().getMetaType());
        Assertions.assertNull(SubjectCredential.Param.PUBLIC_DATA.getNVConfig().getValueFilter());
        Assertions.assertEquals("subject_credential", SubjectCredential.NVC_SUBJECT_CREDENTIAL.getName());
    }
}
