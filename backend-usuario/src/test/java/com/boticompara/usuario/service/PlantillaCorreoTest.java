package com.boticompara.usuario.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlantillaCorreoTest {

    @Test
    void escapaElTextoDeLosUsuarios() {
        String html = PlantillaCorreo.html("Asunto <x>", "Hola <script>alert('x')</script> & \"amigos\"");

        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; &quot;amigos&quot;"));
        assertTrue(html.contains("<title>Asunto &lt;x&gt;</title>"));
    }

    @Test
    void convierteEtiquetaValorEnFilaDeTabla() {
        String html = PlantillaCorreo.html("Nueva reserva BC-7K2QXM", "Hola Rosa,\n\nCódigo: BC-7K2QXM\nCantidad: 2\n");

        assertTrue(html.matches("(?s).*<tr><td[^>]*>Código</td><td[^>]*font-weight:bold[^>]*>BC-7K2QXM</td></tr>.*"));
        assertTrue(html.matches("(?s).*<td[^>]*>Cantidad</td><td[^>]*>2</td>.*"));
        assertTrue(html.contains(">Hola Rosa,</p>"));
    }

    @Test
    void noConvierteEnFilaUnaEtiquetaLargaOConDigitos() {
        String html = PlantillaCorreo.html("Aviso", "Tu código para crear tu cuenta en BotiCompara es: 483920\nA las 15: llega");

        assertTrue(html.contains(">Tu código para crear tu cuenta en BotiCompara es: 483920</p>"));
        assertTrue(html.contains(">A las 15: llega</p>"));
    }

    @Test
    void resaltaElCodigoDeSeisDigitosSoloSiElAsuntoDiceCodigo() {
        String texto = "Hola,\n\nTu código para crear tu cuenta en BotiCompara es: 483920\n\nBotiCompara\n";

        String conCodigo = PlantillaCorreo.html("BotiCompara: tu código para crear la cuenta", texto);
        assertTrue(conCodigo.contains("#CCFBF1"));
        assertTrue(conCodigo.matches("(?s).*font-size:32px[^>]*>483920</td>.*"));
        assertTrue(conCodigo.contains("es: 483920</p>"), "el código sigue en su línea");

        String sinCodigo = PlantillaCorreo.html("Nueva reserva BC-7K2QXM", texto);
        assertFalse(sinCodigo.contains("#CCFBF1"));
        assertFalse(sinCodigo.contains("font-size:32px"));
    }

    @Test
    void noResaltaNumerosDeMasDeSeisDigitos() {
        String html = PlantillaCorreo.html("Tu código", "Teléfono 9876543210");

        assertFalse(html.contains("font-size:32px"));
    }

    @Test
    void incluyeLaCabeceraYElPieDePagina() {
        String html = PlantillaCorreo.html("Asunto", "Hola");

        assertTrue(html.contains("#0F766E"));
        assertTrue(html.contains(">BotiCompara</td>"));
        assertTrue(html.contains("Este correo lo envió BotiCompara · boticompara.vercel.app · No respondas a este mensaje."));
        assertFalse(html.contains("<img"));
        assertFalse(html.contains("<script"));
    }

    @Test
    void conTextoVacioONuloNoRevienta() {
        assertDoesNotThrow(() -> PlantillaCorreo.html("Asunto", ""));
        assertDoesNotThrow(() -> PlantillaCorreo.html(null, null));
        assertTrue(PlantillaCorreo.html("", "").contains(PlantillaCorreo.PIE));
    }
}
