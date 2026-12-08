package com.travel.travelapp.service;

import com.travel.travelapp.entity.OtpChannel;
import com.travel.travelapp.exception.OtpDeliveryException;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/** Sends login codes by email over the existing SMTP settings, synchronously so failures reach the caller. */
@Component
@RequiredArgsConstructor
@Slf4j
public class EmailOtpSender implements OtpSender {

    static final String SUBJECT = "Your Narayan Travels login code";

    private final JavaMailSender mailSender;

    @Value("${app.mail.enabled:false}")
    private boolean mailEnabled;

    @Value("${app.mail.from:Narayan Travels <noreply@narayantravels.in>}")
    private String mailFrom;

    @Override
    public void send(OtpChannel channel, String destination, String code, Duration validFor) {
        if (channel != OtpChannel.EMAIL) {
            log.error("EmailOtpSender cannot deliver channel {}", channel);
            throw new OtpDeliveryException();
        }
        if (!mailEnabled) {
            log.error("Login code not sent: mail is disabled (set MAIL_ENABLED=true and the SMTP settings)");
            throw new OtpDeliveryException();
        }

        long minutes = Math.max(1, validFor.toMinutes());
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(mailFrom);
            helper.setTo(destination);
            helper.setSubject(SUBJECT);
            helper.setText(plainText(code, minutes), html(code, minutes));
            mailSender.send(message);
        } catch (MessagingException | MailException ex) {
            // Log the failure type only: never the message body, which holds the code.
            log.error("Login code email failed: {}", ex.getClass().getSimpleName());
            throw new OtpDeliveryException(ex);
        }
    }

    private String plainText(String code, long minutes) {
        return """
                Your Narayan Travels login code is %s

                It expires in %d minutes. Don't share it with anyone.
                If you didn't try to log in, you can ignore this email.
                """.formatted(code, minutes);
    }

    private String html(String code, long minutes) {
        return """
                <!DOCTYPE html>
                <html lang="en">
                <body style="margin:0;padding:0;background:#f4f6f9;font-family:'Segoe UI',Arial,sans-serif;">
                  <table width="100%%" cellpadding="0" cellspacing="0" style="padding:32px 0;">
                    <tr><td align="center">
                      <table width="480" cellpadding="0" cellspacing="0"
                             style="max-width:480px;width:100%%;background:#ffffff;border-radius:12px;
                                    box-shadow:0 4px 20px rgba(0,0,0,0.08);">
                        <tr><td style="padding:32px 32px 8px;">
                          <p style="margin:0 0 4px;font-size:14px;color:#64748b;">Narayan Travels</p>
                          <h1 style="margin:0 0 16px;font-size:22px;color:#1e293b;">Your login code</h1>
                          <p style="margin:0 0 24px;font-size:15px;line-height:1.6;color:#475569;">
                            Enter this code to log in. It expires in %d minutes.
                          </p>
                          <p style="margin:0 0 24px;font-size:34px;font-weight:700;letter-spacing:10px;color:#1a3a6b;">%s</p>
                          <p style="margin:0 0 32px;font-size:13px;line-height:1.6;color:#94a3b8;">
                            Don't share this code with anyone. If you didn't try to log in, you can ignore this email.
                          </p>
                        </td></tr>
                      </table>
                    </td></tr>
                  </table>
                </body>
                </html>
                """.formatted(minutes, code);
    }
}
