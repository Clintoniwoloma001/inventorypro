package com.inventrypro.hospital.care;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Patients' diets and meals. */
@RestController
@RequestMapping("/api/hospital/kitchen")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_CLINICAL)
public class KitchenController {
    private final KitchenService kitchen;

    @GetMapping("/tray")
    @Can("kitchen.view")
    List<Row> tray(@RequestParam(required = false) LocalDate on, @RequestParam @Pattern(regexp = "BREAKFAST|LUNCH|DINNER|SNACK") String meal) {
        return kitchen.tray(on, meal);
    }

    @GetMapping("/menu")
    @Can("kitchen.view")
    List<Row> menu(@RequestParam(defaultValue = "false") boolean all) {
        return kitchen.menu(all);
    }

    @PostMapping("/menu")
    @Can("kitchen.manage")
    long add(@Valid @RequestBody KitchenService.DishForm f) {
        return kitchen.dish(null, f);
    }

    @PutMapping("/menu/{id}")
    @Can("kitchen.manage")
    long save(@PathVariable long id, @Valid @RequestBody KitchenService.DishForm f) {
        return kitchen.dish(id, f);
    }

    @PostMapping("/meals")
    @Can("kitchen.manage")
    int plan(@Valid @RequestBody KitchenService.MealForm f) {
        return kitchen.plan(f);
    }

    @PostMapping("/meals/served")
    @Can({"kitchen.manage", "kitchen.order"})
    void served(@Valid @RequestBody KitchenService.ServedForm f) {
        kitchen.served(f);
    }

    @GetMapping("/patients/{id}")
    @Can("kitchen.order")
    Map<String, Object> diets(@PathVariable long id) {
        return kitchen.diets(id);
    }

    @PostMapping("/diets")
    @Can("kitchen.order")
    long diet(@Valid @RequestBody KitchenService.DietForm f) {
        return kitchen.diet(f);
    }
}
