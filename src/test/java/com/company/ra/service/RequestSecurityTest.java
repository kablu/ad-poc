package com.company.ra.service;

import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.ExtensionsGenerator;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.security.KeyPair;
import java.security.KeyPairGenerator;

import static org.assertj.core.api.Assertions.assertThat;

class RequestSecurityTest {

    private final CSRValidationService csrValidation = new CSRValidationService();

    @Test
    void authenticate_rejectsEmptyPasswordWithoutAskingAd() {
        ActiveDirectoryService ad = new ActiveDirectoryService();
        assertThat(ad.authenticate("officer1", "")).isFalse();
        assertThat(ad.authenticate("officer1", null)).isFalse();
    }

    @Test
    void csr_withOnlyCheckedNames_isAccepted() throws Exception {
        assertThat(csrValidation.validateNoUncheckedNames(csr("CN=alice,OU=IT,O=Corp", false)).isValid()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"CN=alice,UID=root", "CN=alice,CN=admin", "CN=alice+OU=IT", "CN=alice,DC=corp"})
    void csr_withUncheckedSubject_isRejected(String subject) throws Exception {
        assertThat(csrValidation.validateNoUncheckedNames(csr(subject, false)).isValid()).isFalse();
    }

    @Test
    void csr_withSubjectAlternativeName_isRejected() throws Exception {
        assertThat(csrValidation.validateNoUncheckedNames(csr("CN=alice", true)).isValid()).isFalse();
    }

    private static PKCS10CertificationRequest csr(String subject, boolean withSan) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        KeyPair keys = generator.generateKeyPair();
        var builder = new JcaPKCS10CertificationRequestBuilder(new X500Name(subject), keys.getPublic());
        if (withSan) {
            ExtensionsGenerator extensions = new ExtensionsGenerator();
            extensions.addExtension(Extension.subjectAlternativeName, false,
                new GeneralNames(new GeneralName(GeneralName.rfc822Name, "admin@corp.local")));
            builder.addAttribute(PKCSObjectIdentifiers.pkcs_9_at_extensionRequest, extensions.generate());
        }
        return builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(keys.getPrivate()));
    }
}
