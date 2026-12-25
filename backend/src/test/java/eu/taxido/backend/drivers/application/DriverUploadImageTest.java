package eu.taxido.backend.drivers.application;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Synthetic hostile images; the decoder must neither inflate nor hold more than an ordinary photo needs. */
class DriverUploadImageTest {
    private static final int EXPANDED=512*1024*1024;

    @Test void compressedTextInAPalettePngIsNeverInflated() throws Exception {
        for(String type:new String[]{"zTXt","iTXt"}) {
            byte[] bomb=withChunk(palettePng(),type,compressedText(type));
            assertThat(bomb.length).isLessThan(1024*1024);
            var threads=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
            long before=threads.getCurrentThreadAllocatedBytes();
            byte[] stored=DriverUploadImage.reencode(bomb,"image/png",2048,false);
            assertThat(threads.getCurrentThreadAllocatedBytes()-before).as(type).isLessThan(EXPANDED/8);
            assertThat(ImageIO.read(new java.io.ByteArrayInputStream(stored)).getWidth()).isEqualTo(400);
        }
    }

    @Test void transparencyAndPaletteSurviveTheRemovalOfOtherChunks() throws Exception {
        var rgba=new BufferedImage(300,300,BufferedImage.TYPE_INT_ARGB);
        rgba.setRGB(150,150,0xFF00FF00);
        byte[] png=withChunk(png(rgba),"tEXt","Comment\0GPS-SECRET".getBytes(StandardCharsets.ISO_8859_1));
        byte[] stored=DriverUploadImage.reencode(png,"image/png",720,true);
        var image=ImageIO.read(new java.io.ByteArrayInputStream(stored));
        assertThat(image.getRGB(0,0)).isEqualTo(0xFFFFFFFF);
        assertThat(image.getRGB(150,150)).isEqualTo(0xFF00FF00);
        assertThat(new String(stored,StandardCharsets.ISO_8859_1)).doesNotContain("GPS-SECRET");
    }

    @Test void deepColourIsLimitedByItsMemoryNotOnlyByItsPixels() throws Exception {
        assertThat(DriverUploadImage.reencode(png(deep(400,400)),"image/png",2048,false)).isNotEmpty();
        assertThatThrownBy(() -> DriverUploadImage.reencode(png(deep(4000,3000)),"image/png",2048,false))
                .isInstanceOf(DriverException.class);
    }

    @Test void damagedFilesAreAlwaysRefusedAsInvalidAndNeverFailInternally() throws Exception {
        var random=new Random(20261225);
        for(String format:new String[]{"png","jpeg","jpeg-profile"}) {
            var output=new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(240,240,BufferedImage.TYPE_INT_RGB),format.substring(0,format.equals("png")?3:4),output);
            byte[] valid=format.equals("jpeg-profile")?withProfile(output.toByteArray()):output.toByteArray();
            for(int round=0;round<400;round++) {
                byte[] damaged=round%4==0?Arrays.copyOf(valid,8+random.nextInt(valid.length-8)):valid.clone();
                for(int i=0;i<1+round%8;i++) damaged[3+random.nextInt(damaged.length-3)]=(byte)random.nextInt(256);
                try { DriverUploadImage.reencode(damaged,format.equals("png")?"image/png":"image/jpeg",720,false); }
                catch(DriverException refused) { assertThat(refused.code()).isEqualTo("INVALID_IMAGE"); }
            }
        }
    }

    /** The same JPEG carrying the JDK's own sRGB colour profile. */
    private static byte[] withProfile(byte[] jpeg) throws IOException {
        byte[] profile=java.awt.color.ICC_Profile.getInstance(java.awt.color.ColorSpace.CS_sRGB).getData();
        byte[] header="ICC_PROFILE\0\1\1".getBytes(StandardCharsets.ISO_8859_1);
        var output=new ByteArrayOutputStream();
        var stream=new DataOutputStream(output);
        stream.write(jpeg,0,2);stream.writeShort(0xFFE2);stream.writeShort(2+header.length+profile.length);
        stream.write(header);stream.write(profile);stream.write(jpeg,2,jpeg.length-2);
        return output.toByteArray();
    }

    private static byte[] compressedText(String type) throws IOException {
        var data=new ByteArrayOutputStream();
        data.write((type.equals("zTXt")?"Comment\0\0":"Comment\0\1\0\0\0").getBytes(StandardCharsets.ISO_8859_1));
        try(var deflate=new DeflaterOutputStream(data,new Deflater(9))) {
            byte[] zeros=new byte[1024*1024];
            for(int i=0;i<EXPANDED/zeros.length;i++) deflate.write(zeros);
        }
        return data.toByteArray();
    }

    private static byte[] palettePng() throws IOException {
        byte[] levels={0,(byte)255};
        return png(new BufferedImage(400,400,BufferedImage.TYPE_BYTE_INDEXED,new IndexColorModel(8,2,levels,levels,levels)));
    }

    private static BufferedImage deep(int width,int height) {
        var model=new java.awt.image.ComponentColorModel(java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_sRGB),
                true,false,java.awt.Transparency.TRANSLUCENT,java.awt.image.DataBuffer.TYPE_USHORT);
        return new BufferedImage(model,model.createCompatibleWritableRaster(width,height),false,null);
    }

    private static byte[] png(BufferedImage image) throws IOException {
        var output=new ByteArrayOutputStream();
        assertThat(ImageIO.write(image,"png",output)).isTrue();
        return output.toByteArray();
    }

    /** Inserts a chunk directly after IHDR. */
    private static byte[] withChunk(byte[] png,String type,byte[] data) throws IOException {
        var output=new ByteArrayOutputStream();
        output.write(png,0,33);
        byte[] body=ByteBuffer.allocate(4+data.length).put(type.getBytes(StandardCharsets.US_ASCII)).put(data).array();
        var crc=new CRC32();crc.update(body);
        var stream=new DataOutputStream(output);
        stream.writeInt(data.length);stream.write(body);stream.writeInt((int)crc.getValue());
        output.write(png,33,png.length-33);
        return output.toByteArray();
    }
}
