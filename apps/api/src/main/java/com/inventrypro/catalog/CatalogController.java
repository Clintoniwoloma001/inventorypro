package com.inventrypro.catalog;

import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Can;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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

/** Products, categories, units, barcodes and the tax codes products can carry. */
@RestController
@RequestMapping("/api/catalog")
@RequiredArgsConstructor
public class CatalogController {
    private final ProductService products;
    private final OrgSettings settings;

    record StatusForm(@NotBlank String status) {}

    @GetMapping("/products")
    @Can({"products.view", "sales.create"})
    PageResult list(@RequestParam(required = false) String q, @RequestParam(required = false) Long categoryId, @RequestParam(required = false) String status,
                    @RequestParam(required = false) Long warehouseId, @RequestParam(required = false) String stock,
                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return products.list(q, categoryId, status, warehouseId, stock, page, size);
    }

    @GetMapping("/products/lookup")
    @Can({"products.view", "sales.create"})
    Row lookup(@RequestParam String code, @RequestParam(required = false) Long warehouseId) {
        return products.lookup(code, warehouseId);
    }

    @GetMapping("/products/{id}")
    @Can({"products.view", "sales.create"})
    Row get(@PathVariable long id) {
        return products.get(id);
    }

    @PostMapping("/products")
    @Can("products.manage")
    Row create(@Valid @RequestBody ProductService.ProductForm f) {
        return products.create(f);
    }

    @PutMapping("/products/{id}")
    @Can("products.manage")
    Row update(@PathVariable long id, @Valid @RequestBody ProductService.ProductForm f) {
        return products.update(id, f);
    }

    @PostMapping("/products/{id}/status")
    @Can("products.manage")
    Row status(@PathVariable long id, @Valid @RequestBody StatusForm f) {
        return products.setStatus(id, f.status());
    }

    @PostMapping("/products/{id}/barcode")
    @Can("products.manage")
    Row barcode(@PathVariable long id) {
        return products.generateBarcode(id);
    }

    @PostMapping("/products/barcodes")
    @Can("products.manage")
    Map<String, Integer> barcodes() {
        return Map.of("assigned", products.generateMissingBarcodes());
    }

    @GetMapping("/categories")
    @Can({"products.view", "sales.create"})
    List<Row> categories() {
        return products.categories();
    }

    @PostMapping("/categories")
    @Can("products.manage")
    Row createCategory(@Valid @RequestBody ProductService.CategoryForm f) {
        return products.saveCategory(null, f);
    }

    @PutMapping("/categories/{id}")
    @Can("products.manage")
    Row updateCategory(@PathVariable long id, @Valid @RequestBody ProductService.CategoryForm f) {
        return products.saveCategory(id, f);
    }

    @GetMapping("/units")
    @Can({"products.view", "sales.create"})
    List<Row> units() {
        return products.units();
    }

    @PostMapping("/units")
    @Can("products.manage")
    Row createUnit(@Valid @RequestBody ProductService.UnitForm f) {
        return products.createUnit(f);
    }

    @GetMapping("/tax-codes")
    @Can({"products.view", "purchases.view", "expenses.create", "sales.create"})
    List<Row> taxCodes() {
        return products.taxCodes(settings.today());
    }
}
