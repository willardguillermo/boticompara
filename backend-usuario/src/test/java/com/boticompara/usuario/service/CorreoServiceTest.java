package com.boticompara.usuario.service;

import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CorreoServiceTest {

    @Mock
    ObjectProvider<JavaMailSender> proveedor;

    @Mock
    JavaMailSender sender;

    private static MimeMessage nuevoMime() {
        return new MimeMessage(Session.getInstance(new Properties()));
    }

    @Test
    void noEnviaNadaSiNoHayServidorConfigurado() {
        CorreoService service = new CorreoService(proveedor, "", "no-reply@boticompara.local");

        assertFalse(service.enviar("a@x.pe", "Asunto", "Texto"));

        verifyNoInteractions(sender);
    }

    @Test
    void enviaElMensajeConRemitenteDestinoAsuntoTextoYHtml() throws Exception {
        when(proveedor.getIfAvailable()).thenReturn(sender);
        when(sender.createMimeMessage()).thenReturn(nuevoMime());
        CorreoService service = new CorreoService(proveedor, "sandbox.smtp.mailtrap.io", "no-reply@boticompara.local");

        assertTrue(service.enviar("jorge@boticompara.nissidev.dev", "Stock bajo", "Hola Jorge <b>\nCódigo: BC-7K2QXM"));

        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(captor.capture());
        MimeMessage m = releer(captor.getValue());
        assertEquals("no-reply@boticompara.local", ((InternetAddress) m.getFrom()[0]).getAddress());
        assertEquals(1, m.getAllRecipients().length);
        assertEquals("jorge@boticompara.nissidev.dev", ((InternetAddress) m.getAllRecipients()[0]).getAddress());
        assertEquals("Stock bajo", m.getSubject());

        Map<String, String> partes = new HashMap<>();
        juntarPartes(m, partes);
        assertTrue(partes.containsKey("multipart/alternative"), "debe ir como multipart/alternative");
        assertEquals("Hola Jorge <b>\nCódigo: BC-7K2QXM", partes.get("text/plain").replace("\r\n", "\n"));
        String html = partes.get("text/html");
        assertTrue(html.contains("BotiCompara"));
        assertTrue(html.contains("Hola Jorge &lt;b&gt;"));
        assertTrue(html.contains("BC-7K2QXM"));
    }

    @Test
    void siNoSePuedeArmarElHtmlEnviaSoloElTexto() {
        when(proveedor.getIfAvailable()).thenReturn(sender);
        when(sender.createMimeMessage()).thenThrow(new IllegalStateException("sin sesion"));
        CorreoService service = new CorreoService(proveedor, "sandbox.smtp.mailtrap.io", "no-reply@boticompara.local");

        assertTrue(service.enviar("jorge@boticompara.nissidev.dev", "Stock bajo", "Hola"));

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(captor.capture());
        SimpleMailMessage m = captor.getValue();
        assertEquals("no-reply@boticompara.local", m.getFrom());
        assertArrayEquals(new String[]{"jorge@boticompara.nissidev.dev"}, m.getTo());
        assertEquals("Stock bajo", m.getSubject());
        assertEquals("Hola", m.getText());
    }

    @Test
    void devuelveFalseSiElServidorFalla() {
        when(proveedor.getIfAvailable()).thenReturn(sender);
        when(sender.createMimeMessage()).thenReturn(nuevoMime());
        doThrow(new MailSendException("fallo")).when(sender).send(any(MimeMessage.class));
        CorreoService service = new CorreoService(proveedor, "sandbox.smtp.mailtrap.io", "no-reply@boticompara.local");

        assertFalse(service.enviar("a@x.pe", "Asunto", "Texto"));
    }

    /** Serializa y vuelve a leer el mensaje, como lo recibiría el servidor SMTP. */
    private static MimeMessage releer(MimeMessage m) throws Exception {
        m.saveChanges();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        m.writeTo(bytes);
        return new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(bytes.toByteArray()));
    }

    private static void juntarPartes(Part parte, Map<String, String> partes) throws Exception {
        String tipo = parte.getContentType().toLowerCase().split(";")[0].trim();
        Object contenido = parte.getContent();
        if (contenido instanceof Multipart multi) {
            partes.put(tipo, "");
            for (int i = 0; i < multi.getCount(); i++) {
                BodyPart hijo = multi.getBodyPart(i);
                juntarPartes(hijo, partes);
            }
        } else {
            partes.put(tipo, contenido.toString());
        }
    }
}
