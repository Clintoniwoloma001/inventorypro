package com.inventrypro.hospital.management;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.security.TenantUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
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
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** The document library and tasks. */
@RestController
@RequestMapping("/api/hospital")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_WORKSPACE)
public class WorkspaceController {
    private final WorkspaceService workspace;

    record Archive(boolean back) {}

    record Status(@NotNull @Pattern(regexp = "TO_DO|DOING|DONE|CANCELLED") String status, @Size(max = 1000) String note) {}

    record Note(@NotBlank @Size(max = 2000) String body) {}

    @GetMapping("/library")
    @TenantUser
    List<Row> documents(@RequestParam(required = false) String q, @RequestParam(defaultValue = "false") boolean archived) {
        return workspace.documents(q, archived);
    }

    @GetMapping("/library/{id}")
    @TenantUser
    Row document(@PathVariable long id) {
        return workspace.details(id);
    }

    @PostMapping(path = "/library", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Can("library.manage")
    long add(@Valid @RequestPart("details") WorkspaceService.DocumentForm f, @RequestPart("file") MultipartFile file) throws IOException {
        return workspace.add(f, file.getOriginalFilename(), file.getBytes());
    }

    @PutMapping("/library/{id}")
    @Can("library.manage")
    void edit(@PathVariable long id, @Valid @RequestBody WorkspaceService.DocumentForm f) {
        workspace.edit(id, f);
    }

    @PostMapping(path = "/library/{id}/version", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Can("library.manage")
    void version(@PathVariable long id, @RequestParam(required = false) @Size(max = 500) String note, @RequestPart("file") MultipartFile file) throws IOException {
        workspace.version(id, note, file.getOriginalFilename(), file.getBytes());
    }

    @PostMapping("/library/{id}/archive")
    @Can("library.manage")
    void archive(@PathVariable long id, @RequestBody Archive a) {
        workspace.archive(id, a.back());
    }

    @PostMapping("/library/{id}/read")
    @TenantUser
    void read(@PathVariable long id) {
        workspace.read(id);
    }

    @GetMapping("/library/{id}/file")
    @TenantUser
    ResponseEntity<byte[]> open(@PathVariable long id, @RequestParam(required = false) Integer version) {
        WorkspaceService.Download d = workspace.open(id, version);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(d.contentType())).header("Content-Disposition", ContentDisposition.attachment().filename(d.name() == null ? "document" : d.name(), java.nio.charset.StandardCharsets.UTF_8).build().toString())
                .header("Cache-Control", "private, no-store").header("X-Content-Type-Options", "nosniff").body(d.bytes());
    }

    @GetMapping("/tasks")
    @TenantUser
    List<Row> tasks(@RequestParam(required = false) @Pattern(regexp = "MINE|GIVEN|ALL") String view, @RequestParam(required = false) String status, @RequestParam(required = false) Long departmentId) {
        return workspace.tasks(view, status, departmentId);
    }

    @GetMapping("/tasks/{id}")
    @TenantUser
    Row task(@PathVariable long id) {
        return workspace.taskDetails(id);
    }

    @PostMapping("/tasks")
    @TenantUser
    long give(@Valid @RequestBody WorkspaceService.TaskForm f) {
        return workspace.give(f);
    }

    @PutMapping("/tasks/{id}")
    @TenantUser
    void change(@PathVariable long id, @Valid @RequestBody WorkspaceService.TaskForm f) {
        workspace.change(id, f);
    }

    @PostMapping("/tasks/{id}/status")
    @TenantUser
    void status(@PathVariable long id, @Valid @RequestBody Status s) {
        workspace.status(id, s.status(), s.note());
    }

    @PostMapping("/tasks/{id}/notes")
    @TenantUser
    void say(@PathVariable long id, @Valid @RequestBody Note n) {
        workspace.say(id, n.body());
    }
}
