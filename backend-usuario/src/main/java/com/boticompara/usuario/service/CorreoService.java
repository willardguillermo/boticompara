package com.boticompara.usuario.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

/**
 * Envío de correos en texto y HTML (multipart/alternative) con el mismo contenido: el HTML se arma desde el texto
 * con {@link PlantillaCorreo} y es solo presentación. Si armar el HTML falla, sale solo el texto plano. Si no hay servidor configurado (MAIL_HOST vacío) no envía y lo avisa en el log. */
@Slf4j
@Service
public class CorreoService {

    private final ObjectProvider<JavaMailSender> sender;
    private final String host;
    private final String remitente;

    public CorreoService(ObjectProvider<JavaMailSender> sender,
                         @Value("${spring.mail.host:}") String host,
                         @Value("${app.mail.from:no-reply@boticompara.local}") String remitente) {
        this.sender = sender;
        this.host = host;
        this.remitente = remitente;
    }

    /** @return true si el servidor SMTP aceptó el mensaje; false si no está configurado o falló. */
    public boolean enviar(String para, String asunto, String texto) {
        JavaMailSender s = sender.getIfAvailable();
        if (host.isBlank() || s == null) {
            log.warn("Correo no configurado (MAIL_HOST vacio): no se envio \"{}\"", asunto);
            return false;
        }
        try {
            MimeMessage mensaje = conHtml(s, para, asunto, texto);
            if (mensaje != null) {
                s.send(mensaje);
            } else {
                s.send(soloTexto(para, asunto, texto));
            }
            return true;
        } catch (MailException e) {
            log.error("No se pudo enviar el correo \"{}\" a {}: {}", asunto, para, e.getMessage());
            return false;
        }
    }

    /** El mensaje con la parte de texto y la HTML; null si no se pudo armar (entonces sale solo el texto). */
    private MimeMessage conHtml(JavaMailSender s, String para, String asunto, String texto) {
        try {
            MimeMessage mensaje = s.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mensaje, true, "UTF-8");
            helper.setFrom(remitente);
            helper.setTo(para);
            helper.setSubject(asunto);
            helper.setText(texto, PlantillaCorreo.html(asunto, texto));
            return mensaje;
        } catch (MessagingException | RuntimeException e) {
            log.warn("No se pudo armar el HTML del correo \"{}\"; se envia solo el texto: {}", asunto, e.getMessage());
            return null;
        }
    }

    private SimpleMailMessage soloTexto(String para, String asunto, String texto) {
        SimpleMailMessage mensaje = new SimpleMailMessage();
        mensaje.setFrom(remitente);
        mensaje.setTo(para);
        mensaje.setSubject(asunto);
        mensaje.setText(texto);
        return mensaje;
    }
}
