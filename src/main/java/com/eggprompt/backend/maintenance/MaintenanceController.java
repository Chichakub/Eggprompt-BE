package com.eggprompt.backend.maintenance;

import com.eggprompt.backend.auth.JwtAuthenticationFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/v1/maintenance")
@RequiredArgsConstructor
public class MaintenanceController {
    private final MaintenanceService service;

    public record Request(@NotNull @Positive Integer houseId, @NotNull LocalDate maintenanceDate,
                          @NotBlank @Size(max=2000) String description,
                          @NotNull @PositiveOrZero @Digits(integer=10, fraction=2) BigDecimal cost) {}

    @GetMapping
    public List<MaintenanceService.Entry> list(Authentication auth, @RequestParam(required=false) String farmId,
            @RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE, required=false) String scope) {
        return service.list(auth.getName(), farmId, scope);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(Authentication auth, @Valid @RequestBody Request request,
            @RequestParam(required=false) String farmId,
            @RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE, required=false) String scope) {
        return new Created(service.create(auth.getName(), farmId, scope, request));
    }

    public record Created(long maintenanceId) {}
}
