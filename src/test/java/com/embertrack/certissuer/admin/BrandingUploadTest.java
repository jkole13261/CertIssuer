package com.embertrack.certissuer.admin;

import jakarta.servlet.http.Part;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.*;

class BrandingUploadTest {
    @Test void checksBytesRatherThanClientContentTypeAndEnforcesSize() throws Exception {
        byte[] png = image("png");
        byte[] jpeg = image("jpeg");
        assertArrayEquals(png, AdminServlet.image(part(png, png.length), null));
        assertArrayEquals(jpeg, AdminServlet.image(part(jpeg, jpeg.length), null));
        assertThrows(IllegalArgumentException.class, () -> AdminServlet.image(
                part("not an image".getBytes(java.nio.charset.StandardCharsets.UTF_8), 12), null));
        assertThrows(IllegalArgumentException.class, () -> AdminServlet.image(part(png, 2_097_153), null));
        assertThrows(IllegalArgumentException.class, () -> AdminServlet.image(null, null));
        assertArrayEquals(png, AdminServlet.image(null, png));
    }

    private static byte[] image(String type) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), type, bytes);
        return bytes.toByteArray();
    }

    private static Part part(byte[] bytes, long size) {
        return (Part) Proxy.newProxyInstance(BrandingUploadTest.class.getClassLoader(), new Class<?>[]{Part.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSize" -> size;
                    case "getContentType" -> "image/png";
                    case "getInputStream" -> new ByteArrayInputStream(bytes);
                    default -> null;
                });
    }
}
