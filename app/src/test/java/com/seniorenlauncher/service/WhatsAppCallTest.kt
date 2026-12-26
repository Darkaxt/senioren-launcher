package com.seniorenlauncher.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppCallTest {
    private fun question(title: String, button: String = "Videollamada") =
        VideoCallConfirmer.isVideoQuestion(title, button, "Luís Alberto") { number ->
            number.filter { it.isDigit() || it == '+' } == "+34600000001"
        }

    @Test
    fun `the question about this person's video call is recognised`() {
        assertTrue(question("¿Deseas llamar a +34 600 00 00 01?"))
        assertTrue(question("¿Deseas llamar a \u202A+34\u00A0600\u00A000\u00A000\u00A001\u202C?"))
        assertTrue(question("¿Deseas llamar a Luís Alberto?"))
    }

    @Test
    fun `any other question is left alone`() {
        assertFalse("another number", question("¿Deseas llamar a +34 600 00 00 02?"))
        assertFalse("another country", question("¿Deseas llamar a +44 600 00 00 01?"))
        assertFalse("another person", question("¿Deseas llamar a Luís?"))
        assertFalse("a longer name", question("¿Deseas llamar a Ana Luís Alberto?"))
        assertFalse("a video message", question("¿Deseas enviar esto a Luís Alberto?", "Enviar video"))
        assertFalse("a voice call", question("¿Deseas llamar a Luís Alberto?", "Llamar"))
        assertFalse("something else", question("¿Eliminar este chat?", "Eliminar"))
    }

    @Test
    fun `call buttons are matched by their whole label`() {
        for (label in listOf("Contestar", "Responder", "Answer", "Contestar videollamada")) assertTrue(label, WhatsAppCallListener.ANSWER.matches(label))
        for (label in listOf("Responder con mensaje", "Reply")) assertFalse(label, WhatsAppCallListener.ANSWER.matches(label))
        for (label in listOf("Rechazar", "Colgar", "End call", "Decline")) assertTrue(label, WhatsAppCallListener.HANG_UP.matches(label))
        for (label in listOf("Send", "Enviar", "Pendiente", "Mensaje")) assertFalse(label, WhatsAppCallListener.HANG_UP.matches(label))
    }
}
