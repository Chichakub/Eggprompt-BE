package com.eggprompt.backend.history;

import com.eggprompt.backend.auth.JwtAuthenticationFilter;
import com.eggprompt.backend.history.RecordHistoryService.Filters;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/v1/history", "/api/v1/history"})
@RequiredArgsConstructor
public class RecordHistoryController {
    private final RecordHistoryService records;
    private final HealthHistoryService health;

    @GetMapping("/{type:feed|eggs}")
    public RecordHistoryService.Page history(Authentication auth, @PathVariable String type,
            @ModelAttribute Filters filters,
            @RequestAttribute(name = JwtAuthenticationFilter.FARM_SCOPE, required = false) String scope,
            @RequestParam(required = false) String farmId) {
        return records.history(auth, type, filters, scope, farmId);
    }

    @GetMapping("/health")
    public HealthHistoryService.HealthPage health(Authentication auth, @ModelAttribute Filters filters,
            @RequestAttribute(name = JwtAuthenticationFilter.FARM_SCOPE, required = false) String scope,
            @RequestParam(required = false) String farmId) {
        return health.history(auth, filters, scope, farmId);
    }
}
