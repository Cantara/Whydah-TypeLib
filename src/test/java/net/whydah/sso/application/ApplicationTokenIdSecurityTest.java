package net.whydah.sso.application;

import net.whydah.sso.application.helpers.ApplicationCredentialHelper;
import net.whydah.sso.application.mappers.ApplicationTokenMapper;
import net.whydah.sso.application.types.ApplicationToken;
import net.whydah.sso.ddd.model.application.ApplicationTokenID;
import net.whydah.sso.user.mappers.UserTokenMapper;
import net.whydah.sso.user.types.UserToken;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.*;

public class ApplicationTokenIdSecurityTest {

    @Test
    public void tokenIdIsRandomNotDerivedFromAppIdAndTime() {
        String xml = ApplicationCredentialHelper.getDummyApplicationCredential();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            ApplicationToken t = ApplicationTokenMapper.fromApplicationCredentialXML(xml);
            String id = t.getApplicationTokenId();
            assertTrue("32 lowercase hex chars: " + id, id.matches("[0-9a-f]{32}"));
            assertTrue(ApplicationTokenID.isValid(id));
            // the old scheme: MD5(applicationID + expires)
            assertNotEquals(t.getMD5hash(t.getApplicationID() + t.getExpires()), id);
            ids.add(id);
        }
        assertEquals("every logon gets its own id", 200, ids.size());
    }

    @Test
    public void toStringDoesNotLeakTheApplicationSecret() {
        ApplicationToken t = new ApplicationToken();
        t.setApplicationSecret("very-secret-value-123");
        assertFalse(t.toString().contains("very-secret-value-123"));
    }

    @Test
    public void serialVersionUIDsArePinnedToThe400Values() {
        assertEquals(8628981906645461586L, ObjectStreamClass.lookup(ApplicationToken.class).getSerialVersionUID());
        assertEquals(-3170528027064212033L, ObjectStreamClass.lookup(UserToken.class).getSerialVersionUID());
    }

    @Test
    public void userTokenStillRoundTripsSignatureFieldsAndJavaSerialization() throws Exception {
        UserToken u = new UserToken();
        u.setEncryptedSignature("sig");
        UserToken back = UserTokenMapper.fromUserTokenXml(UserTokenMapper.toXML(u));
        assertEquals("sig", back.getEncryptedSignature());

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        new ObjectOutputStream(bos).writeObject(u);
        UserToken copy = (UserToken) new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray())).readObject();
        assertEquals(u.getUserTokenId(), copy.getUserTokenId());
    }
}
