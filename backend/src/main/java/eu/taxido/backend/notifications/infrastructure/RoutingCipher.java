package eu.taxido.backend.notifications.infrastructure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import eu.taxido.backend.notifications.application.PushSettings;
import org.springframework.stereotype.Component;

@Component
public class RoutingCipher {
    private final SecretKeySpec key;
    public RoutingCipher(PushSettings settings) {
        byte[] bytes=settings.encryptionKey().isEmpty()?null:Base64.getDecoder().decode(settings.encryptionKey());
        if(bytes!=null && bytes.length!=32) throw new IllegalArgumentException("Push key must contain 32 bytes");
        key=bytes==null?null:new SecretKeySpec(bytes,"AES");
        if(bytes!=null) Arrays.fill(bytes,(byte)0);
    }
    public String hash(String token) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.GeneralSecurityException failure) {throw new IllegalStateException("Routing hash unavailable");}
    }
    public byte[] encrypt(String token,String binding) {
        try {
            byte[] iv=new byte[12];new SecureRandom().nextBytes(iv);var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,iv));cipher.updateAAD(binding.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted=cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
            return java.nio.ByteBuffer.allocate(12+encrypted.length).put(iv).put(encrypted).array();
        } catch(java.security.GeneralSecurityException failure) {throw new IllegalStateException("Routing encryption unavailable");}
    }
    public String decrypt(byte[] value,String binding) {
        try {var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,Arrays.copyOf(value,12)));
            cipher.updateAAD(binding.getBytes(StandardCharsets.UTF_8));return new String(cipher.doFinal(Arrays.copyOfRange(value,12,value.length)),StandardCharsets.UTF_8);
        } catch(java.security.GeneralSecurityException failure) {throw new IllegalStateException("Routing decryption unavailable");}
    }
}
