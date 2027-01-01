package com.inventrypro.whatsapp;

import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** WhatsApp messages to customers: settings, single messages, and bulk messages. */
@RestController
@RequestMapping("/api/whatsapp")
@RequiredArgsConstructor
public class WhatsAppController {
    private final WhatsAppService service;
    private final GreetingService greetings;

    record AudienceQuery(String audience, List<Long> customerIds) {}

    @GetMapping("/settings")
    @Can({"whatsapp.send", "whatsapp.bulk", "org.manage"})
    Row settings() {
        return service.settings();
    }

    @PutMapping("/settings")
    @Can("org.manage")
    Row save(@RequestBody WhatsAppService.SettingsForm f) {
        return service.saveSettings(f);
    }

    @PostMapping("/settings/test")
    @Can("org.manage")
    Row test() {
        return service.test();
    }

    @GetMapping("/greetings")
    @Can("whatsapp.bulk")
    Map<String, Object> greetings() {
        return greetings.view();
    }

    @PutMapping("/greetings")
    @Can("whatsapp.bulk")
    Map<String, Object> saveGreetings(@Valid @RequestBody GreetingService.Form f) {
        return greetings.save(f);
    }

    @PostMapping("/messages")
    @Can("whatsapp.send")
    Row send(@RequestBody WhatsAppService.SendForm f) {
        return service.send(f);
    }

    @GetMapping("/messages")
    @Can({"whatsapp.send", "whatsapp.bulk"})
    PageResult messages(@RequestParam(required = false) Long customerId, @RequestParam(defaultValue = "0") int page,
                        @RequestParam(defaultValue = "20") int size) {
        return service.messages(customerId, page, size);
    }

    @PostMapping("/audience")
    @Can("whatsapp.bulk")
    Row audience(@RequestBody AudienceQuery q) {
        return service.audience(q.audience(), q.customerIds());
    }

    @GetMapping("/campaigns")
    @Can("whatsapp.bulk")
    PageResult campaigns(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.campaigns(page, size);
    }

    @PostMapping("/campaigns")
    @Can("whatsapp.bulk")
    Row create(@RequestBody WhatsAppService.CampaignForm f) {
        return service.createCampaign(f);
    }

    @GetMapping("/campaigns/{id}")
    @Can("whatsapp.bulk")
    Row campaign(@PathVariable long id) {
        return service.campaign(id);
    }

    /** Sends the next message if its turn has come; the screen calls this while it is open. */
    @PostMapping("/campaigns/{id}/send-next")
    @Can("whatsapp.bulk")
    Row sendNext(@PathVariable long id) {
        return service.sendNext(id);
    }

    @PostMapping("/campaigns/{id}/messages/{messageId}/opened")
    @Can("whatsapp.bulk")
    Row opened(@PathVariable long id, @PathVariable long messageId) {
        return service.opened(id, messageId);
    }

    @PostMapping("/campaigns/{id}/pause")
    @Can("whatsapp.bulk")
    Row pause(@PathVariable long id) {
        return service.pause(id, true);
    }

    @PostMapping("/campaigns/{id}/resume")
    @Can("whatsapp.bulk")
    Row resume(@PathVariable long id) {
        return service.pause(id, false);
    }

    @PostMapping("/campaigns/{id}/cancel")
    @Can("whatsapp.bulk")
    Row cancel(@PathVariable long id) {
        return service.cancel(id);
    }

    @PostMapping("/campaigns/{id}/retry-failed")
    @Can("whatsapp.bulk")
    Row retry(@PathVariable long id) {
        return service.retryFailed(id);
    }
}
