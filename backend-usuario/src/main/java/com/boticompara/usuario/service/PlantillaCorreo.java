package com.boticompara.usuario.service;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Versión HTML de los correos, armada desde el mismo texto plano: solo cambia la presentación, no el contenido.
 * Pensada para clientes de correo: tablas y CSS en línea, sin JavaScript, imágenes ni fuentes externas.
 * Todo el texto se escapa antes de insertarlo, porque incluye nombres que escriben los usuarios.
 */
public final class PlantillaCorreo {

    static final String PIE = "Este correo lo envió BotiCompara · boticompara.vercel.app · No respondas a este mensaje.";

    private static final String FUENTE = "font-family:Arial,Helvetica,sans-serif;";
    private static final String VERDE = "#0F766E";
    private static final String TINTA = "#0F2E2B";
    private static final String GRIS = "#46605C";
    private static final String LINEA = "#E2ECE9";

    /** "Etiqueta: valor": etiqueta de 2 a 30 caracteres, que empieza con letra y no tiene dígitos. */
    private static final Pattern DATO = Pattern.compile("^(\\p{L}[^\\d:]{1,29}): (.+)$");
    /** Un número suelto de 6 dígitos (no parte de otro número más largo). */
    private static final Pattern CODIGO = Pattern.compile("(?<!\\d)\\d{6}(?!\\d)");

    private PlantillaCorreo() {
    }

    public static String html(String asunto, String texto) {
        String a = asunto == null ? "" : asunto;
        String[] lineas = (texto == null ? "" : texto).split("\\r?\\n", -1);
        boolean resaltarCodigo = a.toLowerCase(Locale.ROOT).contains("código");

        StringBuilder cuerpo = new StringBuilder();
        StringBuilder filas = new StringBuilder();
        boolean codigoMostrado = false;
        for (String linea : lineas) {
            String l = linea.strip();
            Matcher dato = DATO.matcher(l);
            if (dato.matches()) {
                filas.append(fila(dato.group(1), dato.group(2)));
                continue;
            }
            cerrarTabla(cuerpo, filas);
            if (l.isEmpty()) {
                continue;
            }
            cuerpo.append("<p style=\"margin:0 0 16px 0;color:").append(TINTA)
                    .append(";font-size:16px;line-height:24px;").append(FUENTE).append("\">")
                    .append(escapar(l)).append("</p>");
            if (resaltarCodigo && !codigoMostrado) {
                Matcher codigo = CODIGO.matcher(l);
                if (codigo.find()) {
                    cuerpo.append(cajaCodigo(codigo.group()));
                    codigoMostrado = true;
                }
            }
        }
        cerrarTabla(cuerpo, filas);

        return "<!DOCTYPE html><html lang=\"es\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>" + escapar(a) + "</title></head>"
                + "<body style=\"margin:0;padding:0;background-color:#F2F7F5;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"background-color:#F2F7F5;\"><tr><td align=\"center\" style=\"padding:24px 12px;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"max-width:560px;background-color:#FFFFFF;border-radius:14px;border-collapse:separate;"
                + "overflow:hidden;\">"
                + cabecera()
                + "<tr><td style=\"padding:28px 28px 12px 28px;\">" + cuerpo + "</td></tr>"
                + "<tr><td style=\"padding:16px 28px 24px 28px;border-top:1px solid " + LINEA + ";color:#6B7F7B;"
                + "font-size:12px;line-height:18px;" + FUENTE + "\">" + escapar(PIE) + "</td></tr>"
                + "</table></td></tr></table></body></html>";
    }

    /** Barra verde con el logo hecho con celdas (un cuadro blanco con una cruz verde) y el nombre en blanco. */
    private static String cabecera() {
        String b = "<td width=\"6\" height=\"6\" style=\"width:6px;height:6px;font-size:0;line-height:0;\"></td>";
        String v = "<td width=\"6\" height=\"6\" style=\"width:6px;height:6px;font-size:0;line-height:0;"
                + "background-color:" + VERDE + ";\"></td>";
        String cruz = "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">"
                + "<tr>" + b + v + b + "</tr><tr>" + v + v + v + "</tr><tr>" + b + v + b + "</tr></table>";
        return "<tr><td style=\"background-color:" + VERDE + ";padding:20px 28px;\">"
                + "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>"
                + "<td width=\"36\" height=\"36\" align=\"center\" valign=\"middle\" style=\"width:36px;height:36px;"
                + "background-color:#FFFFFF;border-radius:9px;\">" + cruz + "</td>"
                + "<td style=\"padding-left:12px;color:#FFFFFF;font-size:22px;font-weight:bold;" + FUENTE + "\">"
                + "BotiCompara</td></tr></table></td></tr>";
    }

    private static String fila(String etiqueta, String valor) {
        return "<tr><td valign=\"top\" style=\"padding:8px 12px 8px 0;border-bottom:1px solid " + LINEA + ";color:"
                + GRIS + ";font-size:14px;line-height:22px;white-space:nowrap;" + FUENTE + "\">" + escapar(etiqueta)
                + "</td><td valign=\"top\" style=\"padding:8px 0;border-bottom:1px solid " + LINEA + ";color:" + TINTA
                + ";font-size:16px;line-height:22px;font-weight:bold;" + FUENTE + "\">" + escapar(valor) + "</td></tr>";
    }

    private static void cerrarTabla(StringBuilder cuerpo, StringBuilder filas) {
        if (filas.isEmpty()) {
            return;
        }
        cuerpo.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"")
                .append(" style=\"margin:0 0 20px 0;border-collapse:collapse;\">").append(filas).append("</table>");
        filas.setLength(0);
    }

    private static String cajaCodigo(String codigo) {
        return "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
                + " style=\"margin:0 0 20px 0;\"><tr><td align=\"center\" style=\"background-color:#CCFBF1;"
                + "border:1px solid #5EEAD4;border-radius:12px;padding:18px 12px;color:" + TINTA + ";font-size:32px;"
                + "line-height:40px;font-weight:bold;letter-spacing:8px;" + FUENTE + "\">" + codigo + "</td></tr></table>";
    }

    static String escapar(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
