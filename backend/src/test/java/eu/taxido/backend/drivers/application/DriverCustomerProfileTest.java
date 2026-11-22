package eu.taxido.backend.drivers.application;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;

class DriverCustomerProfileTest {
    @Test void onlyBoundedDecodedImagesAreAccepted()throws Exception {
        var output=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(10,10,BufferedImage.TYPE_INT_RGB),"png",output);
        byte[] sanitized=DriverCustomerProfile.sanitizeImage(output.toByteArray());assertThat(ImageIO.read(new java.io.ByteArrayInputStream(sanitized)).getWidth()).isEqualTo(10);
        assertThatThrownBy(()->DriverCustomerProfile.sanitizeImage("<svg/>".getBytes())).isInstanceOf(DriverException.class);
        assertThatThrownBy(()->DriverCustomerProfile.sanitizeImage(new byte[524289])).isInstanceOf(DriverException.class);
        output.reset();ImageIO.write(new BufferedImage(1025,1,BufferedImage.TYPE_INT_RGB),"png",output);
        assertThatThrownBy(()->DriverCustomerProfile.sanitizeImage(output.toByteArray())).isInstanceOf(DriverException.class);
    }
}
