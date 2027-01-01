package com.inventrypro.hospital.transfer;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Patients and their history from a previous system. */
@RestController
@RequestMapping("/api/hospital/imports")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_CLINICAL)
public class PatientImportController {
    private final PatientImportService imports;

    /** The rows of a CSV or Excel file. Nothing is kept. */
    @PostMapping("/read")
    @Can("patients.import")
    List<List<String>> read(@RequestPart("file") MultipartFile file) throws IOException {
        return SheetReader.read(file.getBytes());
    }

    @PostMapping("/check")
    @Can("patients.import")
    Map<String, Object> check(@Valid @RequestBody PatientImportService.Check c) {
        return imports.check(c);
    }

    @GetMapping
    @Can("patients.import")
    List<Row> list() {
        return imports.list();
    }

    @PostMapping
    @Can("patients.import")
    Row start(@Valid @RequestBody PatientImportService.Start s) {
        return imports.start(s);
    }

    @GetMapping("/{id:\\d+}")
    @Can("patients.import")
    Row get(@PathVariable long id) {
        return imports.get(id);
    }

    @PostMapping("/{id}/parts")
    @Can("patients.import")
    Row add(@PathVariable long id, @Valid @RequestBody PatientImportService.Batch b) {
        return imports.add(id, b);
    }

    @PostMapping("/{id}/finish")
    @Can("patients.import")
    Row finish(@PathVariable long id) {
        return imports.finish(id);
    }

    @GetMapping("/patients/{id}")
    @Can("clinical.chart")
    PageResult previous(@PathVariable long id, @RequestParam(required = false) String kind, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return imports.previous(id, kind, page, size);
    }

    @GetMapping("/patients/{id}/summary")
    @Can("clinical.chart")
    Map<String, Object> summary(@PathVariable long id) {
        return imports.previousSummary(id);
    }

    @GetMapping("/patients/{id}/kinds")
    @Can("clinical.chart")
    List<Row> kinds(@PathVariable long id) {
        return imports.previousKinds(id);
    }
}
