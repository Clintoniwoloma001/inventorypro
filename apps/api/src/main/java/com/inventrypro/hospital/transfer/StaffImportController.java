package com.inventrypro.hospital.transfer;

import com.inventrypro.billing.Feature;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Bringing in a list of staff. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/hospital/staff/import")
@RequiresFeature(Feature.HOSPITAL_STAFF)
public class StaffImportController {
    private final StaffImportService imports;

    /** The rows of a CSV, Excel or Word file. Nothing is kept. */
    @PostMapping("/read")
    @Can("hospital.staff.manage")
    List<List<String>> read(@RequestPart("file") MultipartFile file) throws IOException {
        return SheetReader.read(file.getBytes());
    }

    @PostMapping
    @Can("hospital.staff.manage")
    Map<String, Object> bring(@Valid @RequestBody StaffImportService.Sheet s) {
        return imports.bring(s);
    }
}
