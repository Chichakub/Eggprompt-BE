package com.eggprompt.backend.audit;

import com.eggprompt.backend.auth.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequiredArgsConstructor
public class AuditLogController {
    private final AuditLogService audit;

    @GetMapping("/v1/audit-logs")
    public List<Map<String,Object>> list(Authentication user,
        @RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE,required=false) String farm,
        @RequestParam(name="entity",required=false) String entity,
        @RequestParam(name="action",required=false) String action,
        @RequestParam(name="search",required=false) String search,
        @RequestParam(name="from",required=false) LocalDate from,
        @RequestParam(name="to",required=false) LocalDate to,
        @RequestParam(name="before",required=false) Long before) {
        return audit.find(user.getName(),farm,entity,action,search,from,to,before);
    }
}
