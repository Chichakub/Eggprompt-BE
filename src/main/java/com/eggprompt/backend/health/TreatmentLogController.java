package com.eggprompt.backend.health;

import com.eggprompt.backend.auth.JwtAuthenticationFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;

@RestController
@RequestMapping({"/api/treatment-logs", "/treatment-logs"})
@RequiredArgsConstructor
public class TreatmentLogController {
    private final HealthLogService service;

    public record Request(
            @NotNull @Positive Integer flockId,
            @NotNull LocalDate recordDate,
            @NotNull @Pattern(regexp = "MEDICINE|VACCINE|VITAMIN") String productType,
            @NotBlank @Size(max = 255) String productName,
            @NotNull @Positive @Digits(integer = 9, fraction = 3) BigDecimal quantity,
            @NotBlank @Size(max = 50) String unit,
            @Size(max = 2000) String remark) {}

    public record Result(long treatmentLogId, int flockId, LocalDate recordDate, String productType,
                         String productName, BigDecimal quantity, String unit, String remark, int createdByUserId) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result create(Authentication authentication, @Valid @RequestBody Request request,
                         @RequestAttribute(name = JwtAuthenticationFilter.FARM_SCOPE, required = false) String farmScope) {
        return service.createTreatment(authentication.getName(), request, farmScope);
    }
}
