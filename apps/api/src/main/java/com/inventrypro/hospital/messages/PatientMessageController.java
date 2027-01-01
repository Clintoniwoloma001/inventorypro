package com.inventrypro.hospital.messages;

import com.inventrypro.common.Row;
import com.inventrypro.documents.DocumentService;
import com.inventrypro.security.Can;
import com.inventrypro.whatsapp.WhatsAppService;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The front desk sends patients their results, reports, receipts and invoices. */
@RestController
@RequestMapping("/api/hospital/patient-messages")
@RequiredArgsConstructor
public class PatientMessageController {
    private final PatientMessageService messages;
    private final WhatsAppService whatsapp;

    @GetMapping
    @Can("patients.send")
    List<Row> ready(@RequestParam(required = false) String kind, @RequestParam(required = false) String q, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long patientId,
                    @RequestParam(defaultValue = "false") boolean unsent) {
        return messages.ready(kind, q, from, to, patientId, unsent);
    }

    @PostMapping("/send")
    @Can("patients.send")
    List<Map<String, Object>> send(@Valid @RequestBody PatientMessageService.SendForm f) {
        return messages.send(f);
    }

    @PostMapping("/{id}/sent")
    @Can("patients.send")
    void sent(@PathVariable long id) {
        messages.handedOver(id);
    }

    @GetMapping("/{kind}/{id}/pdf")
    @Can("patients.send")
    ResponseEntity<byte[]> pdf(@PathVariable String kind, @PathVariable long id) {
        DocumentService.Pdf p = messages.print(new PatientMessageService.Item(List.of("LAB", "SCAN", "RECEIPT").contains(kind) ? kind : "INVOICE", id));
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore()).header("Content-Disposition", ContentDisposition.inline().filename(p.filename()).build().toString()).body(p.bytes());
    }

    @GetMapping("/whatsapp")
    @Can({"patients.send", "org.manage"})
    Row settings() {
        return whatsapp.settings();
    }

    @PutMapping("/whatsapp")
    @Can("org.manage")
    Row save(@RequestBody WhatsAppService.SettingsForm f) {
        return whatsapp.saveSettings(f);
    }

    @PostMapping("/whatsapp/test")
    @Can("org.manage")
    Row test() {
        return whatsapp.test();
    }
}
