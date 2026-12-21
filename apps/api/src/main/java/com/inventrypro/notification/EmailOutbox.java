package com.inventrypro.notification;

import com.inventrypro.common.AppProperties;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.platform.PlatformSettings;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.inventrypro.common.SqlRows.map;

/** Transactional outbox: mail is queued with the business change and sent afterwards with retries. */
@Component
@RequiredArgsConstructor
@Slf4j
public class EmailOutbox {
    private static final int MAX_ATTEMPTS = 6;
    private final NamedParameterJdbcTemplate jdbc;
    private final AppProperties props;
    private final PlatformSettings settings;
    private final ObjectProvider<JavaMailSender> sender;

    /** {@code link} is a path in the web application. */
    public void queue(Long tenantId, String to, String subject, String heading, String body, String linkLabel, String link) {
        jdbc.update("""
                INSERT INTO email_outbox (tenant_id, to_address, subject, html_body, status, next_attempt_at, created_at)
                VALUES (:tenant, :to, :subject, :html, 'PENDING', :now, :now)""",
                SqlRows.bind(map("tenant", tenantId, "to", to, "subject", subject, "html", html(heading, body, linkLabel, link), "now", Clock.now())));
    }

    private String html(String heading, String body, String linkLabel, String link) {
        String button = link == null ? "" : """
                <p style="margin:28px 0"><a href="%s" style="background:#13B981;color:#101C32;font-weight:600;text-decoration:none;padding:12px 20px;border-radius:8px;display:inline-block">%s</a></p>"""
                .formatted(HtmlUtils.htmlEscape(props.webUrl() + link), HtmlUtils.htmlEscape(linkLabel));
        return """
                <!doctype html><html><body style="margin:0;background:#F4F7FA;font-family:Arial,Helvetica,sans-serif;color:#172033">
                <table role="presentation" width="100%%" cellspacing="0" cellpadding="0"><tr><td align="center" style="padding:32px 16px">
                <table role="presentation" width="560" style="max-width:560px;width:100%%;background:#FFFFFF;border-radius:12px;overflow:hidden" cellspacing="0" cellpadding="0">
                <tr><td style="background:#101C32;padding:20px 28px;color:#FFFFFF;font-size:20px;font-weight:700">Inventry<span style="color:#13B981">Pro</span></td></tr>
                <tr><td style="padding:28px"><h1 style="font-size:20px;margin:0 0 12px">%s</h1><p style="font-size:15px;line-height:1.6;margin:0;white-space:pre-line">%s</p>%s</td></tr>
                <tr><td style="padding:16px 28px;border-top:1px solid #E2E8F0;color:#64748B;font-size:12px">InventryPro. Smarter Business. Greater Profit.</td></tr>
                </table></td></tr></table></body></html>""".formatted(HtmlUtils.htmlEscape(heading), HtmlUtils.htmlEscape(body), button);
    }

    /** Sends due messages. Called by a job that holds a cluster-wide lock. */
    public int sendDue() {
        if (!props.mail().enabled()) return 0;
        JavaMailSender mail = sender.getIfAvailable();
        if (mail == null) return 0;
        List<Row> due = jdbc.query("SELECT * FROM email_outbox WHERE status = 'PENDING' AND next_attempt_at <= :now ORDER BY id LIMIT 50",
                SqlRows.bind(map("now", Clock.now())), SqlRows.MAPPER);
        int sent = 0;
        for (Row m : due) {
            try {
                MimeMessage msg = mail.createMimeMessage();
                MimeMessageHelper h = new MimeMessageHelper(msg, "UTF-8");
                h.setFrom(new InternetAddress(props.mail().from(), settings.get("email.sender_name", "InventryPro")));
                h.setTo(m.str("toAddress"));
                h.setSubject(m.str("subject"));
                h.setText(m.str("htmlBody"), true);
                mail.send(msg);
                jdbc.update("UPDATE email_outbox SET status = 'SENT', sent_at = :now, attempts = attempts + 1 WHERE id = :id",
                        SqlRows.bind(map("now", Clock.now(), "id", m.lng("id"))));
                sent++;
            } catch (Exception e) {
                int attempts = m.integer("attempts") + 1;
                Instant next = Clock.now().plus(Duration.ofMinutes((long) Math.pow(3, attempts)));
                String error = String.valueOf(e.getMessage());
                jdbc.update("UPDATE email_outbox SET status = :s, attempts = :a, next_attempt_at = :n, last_error = :e WHERE id = :id",
                        SqlRows.bind(map("s", attempts >= MAX_ATTEMPTS ? "FAILED" : "PENDING", "a", attempts, "n", next,
                                "e", error.length() > 500 ? error.substring(0, 500) : error, "id", m.lng("id"))));
                log.warn("Email {} failed on attempt {}: {}", m.lng("id"), attempts, error);
            }
        }
        return sent;
    }
}
