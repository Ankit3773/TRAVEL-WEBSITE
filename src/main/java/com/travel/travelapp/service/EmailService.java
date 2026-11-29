package com.travel.travelapp.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class EmailService {

    private final JavaMailSender mailSender;

    @Value("${app.mail.enabled:false}")
    private boolean mailEnabled;

    @Value("${app.mail.from:Narayan Travels <noreply@narayantravels.in>}")
    private String mailFrom;

    @Value("${app.site.url:https://narayantravels.duckdns.org}")
    private String siteUrl;

    @Async
    public void sendWelcomeEmail(String toEmail, String recipientName) {
        if (!mailEnabled) {
            log.debug("Mail disabled — skipping welcome email for {}", toEmail);
            return;
        }

        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(mailFrom);
            helper.setTo(toEmail);
            helper.setSubject("Welcome to Narayan Travel");
            helper.setText(buildWelcomeHtml(recipientName), true);
            mailSender.send(message);
            log.info("Welcome email sent to {}", toEmail);
        } catch (MessagingException e) {
            log.error("Failed to send welcome email to {}: {}", toEmail, e.getMessage());
        } catch (Exception e) {
            log.error("Unexpected error sending welcome email to {}: {}", toEmail, e.getMessage());
        }
    }

    private String buildWelcomeHtml(String name) {
        String safeName = name != null && !name.isBlank() ? name : "Traveller";
        String bookingUrl = siteUrl + "/booking.html";

        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                  <title>Welcome to Narayan Travel</title>
                </head>
                <body style="margin:0;padding:0;background-color:#f4f6f9;font-family:'Segoe UI',Arial,sans-serif;">
                  <table width="100%%" cellpadding="0" cellspacing="0" style="background-color:#f4f6f9;padding:40px 0;">
                    <tr>
                      <td align="center">
                        <table width="600" cellpadding="0" cellspacing="0"
                               style="max-width:600px;width:100%%;background:#ffffff;border-radius:12px;
                                      overflow:hidden;box-shadow:0 4px 20px rgba(0,0,0,0.08);">

                          <!-- Header -->
                          <tr>
                            <td style="background:linear-gradient(135deg,#1a3a6b 0%%,#2563eb 100%%);
                                       padding:40px 40px 30px;text-align:center;">
                              <p style="margin:0 0 6px;font-size:13px;letter-spacing:3px;text-transform:uppercase;
                                        color:#93c5fd;font-weight:600;">Welcome aboard</p>
                              <h1 style="margin:0;font-size:32px;font-weight:800;color:#ffffff;letter-spacing:-0.5px;">
                                Narayan Travel
                              </h1>
                              <p style="margin:8px 0 0;font-size:14px;color:#bfdbfe;">
                                Your journey begins here
                              </p>
                            </td>
                          </tr>

                          <!-- Decorative strip -->
                          <tr>
                            <td style="height:4px;background:linear-gradient(90deg,#f59e0b,#ef4444,#2563eb);"></td>
                          </tr>

                          <!-- Body -->
                          <tr>
                            <td style="padding:40px 40px 20px;">
                              <p style="margin:0 0 16px;font-size:22px;font-weight:700;color:#1e293b;">
                                Hello, %s! 👋
                              </p>
                              <p style="margin:0 0 16px;font-size:16px;line-height:1.7;color:#475569;">
                                Thank you for joining <strong>Narayan Travel</strong>.
                              </p>
                              <p style="margin:0 0 16px;font-size:16px;line-height:1.7;color:#475569;">
                                We are excited to have you with us. Your account has been successfully
                                created and now you can start your booking.
                              </p>
                              <p style="margin:0 0 32px;font-size:16px;line-height:1.7;color:#475569;">
                                Have a great travel experience with us.
                              </p>

                              <!-- Feature icons row -->
                              <table width="100%%" cellpadding="0" cellspacing="0"
                                     style="margin-bottom:32px;border-radius:8px;
                                            background:#f8fafc;border:1px solid #e2e8f0;">
                                <tr>
                                  <td style="padding:20px;text-align:center;width:33%%;">
                                    <div style="font-size:28px;margin-bottom:6px;">🚌</div>
                                    <p style="margin:0;font-size:13px;font-weight:600;color:#1e293b;">Easy Booking</p>
                                    <p style="margin:4px 0 0;font-size:12px;color:#64748b;">Book in minutes</p>
                                  </td>
                                  <td style="padding:20px;text-align:center;width:33%%;
                                             border-left:1px solid #e2e8f0;border-right:1px solid #e2e8f0;">
                                    <div style="font-size:28px;margin-bottom:6px;">🗺️</div>
                                    <p style="margin:0;font-size:13px;font-weight:600;color:#1e293b;">100+ Routes</p>
                                    <p style="margin:4px 0 0;font-size:12px;color:#64748b;">Across the region</p>
                                  </td>
                                  <td style="padding:20px;text-align:center;width:33%%;">
                                    <div style="font-size:28px;margin-bottom:6px;">🎫</div>
                                    <p style="margin:0;font-size:13px;font-weight:600;color:#1e293b;">Instant Tickets</p>
                                    <p style="margin:4px 0 0;font-size:12px;color:#64748b;">Download & go</p>
                                  </td>
                                </tr>
                              </table>

                              <!-- CTA Button -->
                              <table width="100%%" cellpadding="0" cellspacing="0">
                                <tr>
                                  <td align="center">
                                    <a href="%s"
                                       style="display:inline-block;padding:16px 48px;
                                              background:linear-gradient(135deg,#2563eb,#1d4ed8);
                                              color:#ffffff;font-size:16px;font-weight:700;
                                              text-decoration:none;border-radius:8px;
                                              letter-spacing:0.3px;
                                              box-shadow:0 4px 12px rgba(37,99,235,0.35);">
                                      Start Booking Now →
                                    </a>
                                  </td>
                                </tr>
                              </table>
                            </td>
                          </tr>

                          <!-- Divider -->
                          <tr>
                            <td style="padding:20px 40px 0;">
                              <hr style="border:none;border-top:1px solid #e2e8f0;margin:0;" />
                            </td>
                          </tr>

                          <!-- Footer -->
                          <tr>
                            <td style="padding:24px 40px 36px;text-align:center;">
                              <p style="margin:0 0 4px;font-size:15px;font-weight:600;color:#1e293b;">
                                Narayan Travel Team
                              </p>
                              <p style="margin:0 0 16px;font-size:13px;color:#94a3b8;">
                                Safe &amp; Comfortable Journeys Since Day One
                              </p>
                              <p style="margin:0;font-size:12px;color:#cbd5e1;line-height:1.6;">
                                You received this email because you created an account at Narayan Travel.<br/>
                                If you did not sign up, please ignore this email.
                              </p>
                            </td>
                          </tr>

                        </table>
                      </td>
                    </tr>
                  </table>
                </body>
                </html>
                """.formatted(safeName, bookingUrl);
    }
}
