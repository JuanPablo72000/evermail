package com.juanpablo.evermail.service;

import org.junit.jupiter.api.Test;
import org.eclipse.angus.mail.iap.ResponseInputStream;
import java.io.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.SSLSocket;
import static org.junit.jupiter.api.Assertions.*;

class BoundedImapInputTest {
    private BoundedImapInput input(String wire) {
        return new BoundedImapInput(new ByteArrayInputStream(wire.getBytes(StandardCharsets.US_ASCII)));
    }
    @Test void rejectsDeepBodystructureBeforeTheAngusParserOrLiteralAllocation() {
        var stream = new ResponseInputStream(input("* 1 FETCH (BODYSTRUCTURE " + "(".repeat(20_000) + ")\r\n"));
        assertThrows(IOException.class, stream::readResponse);
        assertThrows(IOException.class, () -> new ResponseInputStream(input("* 1 FETCH (BODY[] {2147483647}\r\n")).readResponse());
    }
    @Test void rejectsLongResponsesAndExcessiveLists() {
        assertThrows(IOException.class, () -> input("x".repeat(BoundedImapInput.MAX_RESPONSE_BYTES + 1)).readAllBytes());
        assertThrows(IOException.class, () -> input("()".repeat(4097)).readAllBytes());
    }
    @Test void quotesEscapesAndLiteralPayloadsAreOpaqueEvenInSingleByteReads() throws Exception {
        String payload = "(".repeat(500) + "\r\n{9999999999}\r\n";
        String wire = "* 1 FETCH (BODY[] {" + payload.length() + "}\r\n" + payload + ")\r\n"
                + "* OK \"" + "(".repeat(200) + "\\\"still quoted\"\r\n";
        try (var in = input(wire)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int b; (b = in.read()) >= 0;) out.write(b);
            assertEquals(wire, out.toString(StandardCharsets.US_ASCII));
        }
    }
    @Test void limitsResetBetweenResponsesButNotAtLiteralBoundaries() throws Exception {
        String wire = ("* OK " + "x".repeat(1000) + "\r\n").repeat(1100);
        assertEquals(wire.length(), input(wire).readAllBytes().length);
        String first = "x".repeat(600_000);
        assertThrows(IOException.class, () -> new ResponseInputStream(input("* 1 FETCH (BODY[] {600000}\r\n"
                + first + " BODY[] {600000}\r\n")).readResponse());
        assertEquals("* 1 FETCH (BODY[] {0}\r\n)\r\n".length(), input("* 1 FETCH (BODY[] {0}\r\n)\r\n").readAllBytes().length);
    }
    @Test void installsTlsFactoryWithoutDisablingIdentityChecksOrAllowingFallback() throws Exception {
        var properties = MailSessionProvider.imapProperties(1000);
        assertEquals("true", properties.getProperty("mail.imaps.ssl.checkserveridentity"));
        assertEquals("false", properties.getProperty("mail.imaps.socketFactory.fallback"));
        var factory = assertInstanceOf(BoundedImapSocketFactory.class, properties.get("mail.imaps.ssl.socketFactory"));
        try (var socket = (SSLSocket) factory.createSocket()) {
            socket.setSoTimeout(1234);
            assertEquals(1234, socket.getSoTimeout());
            var parameters = socket.getSSLParameters(); parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            assertEquals("HTTPS", socket.getSSLParameters().getEndpointIdentificationAlgorithm());
        }
    }
}
