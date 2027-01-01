package com.inventrypro.hospital.recruitment;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.AttachmentService;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Recruitment, for the owner, the administrator and HR. */
@RestController
@RequestMapping("/api/hospital/recruitment")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_STAFF)
public class RecruitmentController {
    private final RecruitmentService recruitment;
    private final Idempotency idempotency;

    @GetMapping("/jobs")
    @Can("recruitment.manage")
    Map<String, Object> jobs() {
        return recruitment.jobs();
    }

    @GetMapping("/jobs/{id}")
    @Can("recruitment.manage")
    Row job(@PathVariable long id) {
        return recruitment.job(id);
    }

    @PostMapping("/jobs")
    @Can("recruitment.manage")
    long add(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody RecruitmentService.JobForm f) {
        return idempotency.run("H_JOB", key, f, Long.class, () -> recruitment.save(null, f));
    }

    @PutMapping("/jobs/{id}")
    @Can("recruitment.manage")
    void change(@PathVariable long id, @Valid @RequestBody RecruitmentService.JobForm f) {
        recruitment.save(id, f);
    }

    record Status(@NotNull @Pattern(regexp = "OPEN|CLOSED") String status) {}

    @PostMapping("/jobs/{id}/status")
    @Can("recruitment.manage")
    void status(@PathVariable long id, @Valid @RequestBody Status s) {
        recruitment.status(id, s.status());
    }

    @PostMapping("/jobs/{id}/cvs")
    @Can("recruitment.manage")
    Row upload(@PathVariable long id, @RequestPart("file") MultipartFile file) throws IOException {
        return recruitment.upload(id, file.getOriginalFilename(), file.getBytes());
    }

    @GetMapping("/applications")
    @Can("recruitment.manage")
    List<Row> applications(@RequestParam(required = false) Long jobId, @RequestParam(required = false) String stage, @RequestParam(required = false) String q) {
        return recruitment.applications(jobId, stage, q);
    }

    @GetMapping("/applications/{id}")
    @Can("recruitment.manage")
    Row application(@PathVariable long id) {
        return recruitment.application(id);
    }

    @GetMapping("/applications/{id}/cv")
    @Can("recruitment.manage")
    ResponseEntity<byte[]> cv(@PathVariable long id) {
        AttachmentService.Download d = recruitment.cv(id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(d.contentType())).header("Content-Disposition", ContentDisposition.attachment().filename(d.name(), StandardCharsets.UTF_8).build().toString()).body(d.bytes());
    }

    @PostMapping("/applications/{id}/stage")
    @Can("recruitment.manage")
    void move(@RequestHeader(value = "Idempotency-Key", required = false) String key, @PathVariable long id, @Valid @RequestBody RecruitmentService.StageForm f) {
        idempotency.run("H_APPLICANT_STAGE", key, Map.of("id", id, "form", f), Boolean.class, () -> {
            recruitment.move(id, f);
            return true;
        });
    }

    record Note(@NotBlank @Size(max = 1000) String text) {}

    @PostMapping("/applications/{id}/notes")
    @Can("recruitment.manage")
    void note(@PathVariable long id, @Valid @RequestBody Note n) {
        recruitment.note(id, n.text());
    }

    @PostMapping("/applications/{id}/hire")
    @Can("recruitment.manage")
    long hire(@PathVariable long id, @Valid @RequestBody RecruitmentService.HireForm f) {
        return recruitment.hire(id, f);
    }

    @PostMapping("/applications/{id}/erase")
    @Can("recruitment.manage")
    void erase(@PathVariable long id) {
        recruitment.erase(id);
    }
}
