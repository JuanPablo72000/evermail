package com.juanpablo.evermail.service;

import com.juanpablo.evermail.model.OutboxMessage;
import com.juanpablo.evermail.model.Recipient;
import com.juanpablo.evermail.model.RecipientType;
import jakarta.activation.DataHandler;
import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Keeps blind recipients in the SMTP envelope and builds the outgoing MIME body. */
record SmtpMessage(MimeMessage mime, Address[] envelope) {
    static SmtpMessage create(Session session, String sender, OutboxMessage outgoing,
                              List<OutgoingAttachment> attachments) throws MessagingException {
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(sender));
        List<Address> envelope = new ArrayList<>();
        for (Recipient recipient : outgoing.getRecipients()) {
            InternetAddress address = new InternetAddress(recipient.getEmail());
            envelope.add(address);
            if (recipient.getType() != RecipientType.BCC) {
                message.addRecipient(recipient.getType() == RecipientType.TO ? Message.RecipientType.TO : Message.RecipientType.CC, address);
            }
        }
        message.setSubject(outgoing.getSubject(), "UTF-8");
        if (attachments.isEmpty()) {
            message.setText(outgoing.getPlainText(), "UTF-8");
        } else {
            var mixed = new MimeMultipart("mixed");
            var body = new MimeBodyPart();
            body.setText(outgoing.getPlainText(), "UTF-8");
            mixed.addBodyPart(body);
            for (OutgoingAttachment attachment : attachments) {
                var part = new MimeBodyPart();
                part.setDataHandler(new DataHandler(attachment.dataSource()));
                part.setDisposition(Part.ATTACHMENT);
                part.setFileName(attachment.name());
                part.setHeader("Content-Transfer-Encoding", "base64");
                mixed.addBodyPart(part);
            }
            message.setContent(mixed);
        }
        message.setSentDate(new Date());
        message.saveChanges();
        message.setHeader("Message-ID", outgoing.getMessageId());
        return new SmtpMessage(message, envelope.toArray(Address[]::new));
    }
}
