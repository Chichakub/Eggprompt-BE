package com.eggprompt.backend.inventory;

import com.eggprompt.backend.auth.JwtAuthenticationFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@RestController @RequiredArgsConstructor @RequestMapping("/v1/inventory")
public class InventoryController {
    private final InventoryService service;
    public record SupplierRequest(@NotBlank @Size(max=255) String name,@NotBlank @Size(max=60) String category,
        @Size(max=255) String contact,@Size(max=40) String phone,@Size(max=100) String line,
        @Size(max=500) String address,@Size(max=30) String taxId,@Size(max=100) String credit,
        @Size(max=100) String payment,@Size(max=100) String leadTime,@NotNull Boolean active) {}
    public record ItemRequest(@NotBlank @Size(max=50) String code,@NotBlank @Size(max=255) String name,
        @NotBlank @Size(max=60) String category,@NotBlank @Size(max=30) String unit,
        @NotNull @DecimalMin("0") @Digits(integer=12,fraction=3) BigDecimal min,
        @PositiveOrZero Integer withdrawal,@Size(max=100) String location,@NotNull Boolean active) {}
    public record MovementRequest(@NotNull @Positive Long itemId,@Positive Long lotId,
        @NotBlank @Pattern(regexp="RECEIPT|ISSUE") String kind,
        @NotNull @DecimalMin(value="0",inclusive=false) @Digits(integer=12,fraction=3) BigDecimal qty,
        @Size(max=50) String lot, LocalDate expiry,
        @DecimalMin("0") @Digits(integer=12,fraction=4) BigDecimal price,@Positive Long supplierId,
        @NotBlank @Size(max=500) String note,@NotNull UUID requestKey) {}
    @GetMapping("/suppliers") public Object suppliers(Authentication a,@RequestParam(defaultValue="") String search,@RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE,required=false) String scope){return service.suppliers(a.getName(),scope,search);}
    @PostMapping("/suppliers") @ResponseStatus(HttpStatus.CREATED)
    public Object createSupplier(Authentication a,@Valid @RequestBody SupplierRequest r,@RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE,required=false) String scope){return service.saveSupplier(a.getName(),scope,null,r);}
    @PutMapping("/suppliers/{id}") public Object updateSupplier(Authentication a,@PathVariable long id,@Valid @RequestBody SupplierRequest r,@RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE,required=false) String scope){return service.saveSupplier(a.getName(),scope,id,r);}
    @GetMapping("/items") public Object items(Authentication a,@RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE,required=false) String scope){return service.items(a.getName(),scope);}
    @PostMapping("/items") @ResponseStatus(HttpStatus.CREATED)
    public Object createItem(Authentication a,@Valid @RequestBody ItemRequest r,@RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE,required=false) String scope){return service.saveItem(a.getName(),scope,null,r);}
    @PutMapping("/items/{id}") public Object updateItem(Authentication a,@PathVariable long id,@Valid @RequestBody ItemRequest r,@RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE,required=false) String scope){return service.saveItem(a.getName(),scope,id,r);}
    @GetMapping("/movements") public Object movements(Authentication a,@RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE,required=false) String scope){return service.movements(a.getName(),scope);}
    @PostMapping("/movements") @ResponseStatus(HttpStatus.CREATED)
    public Object move(Authentication a,@Valid @RequestBody MovementRequest r,@RequestAttribute(name=JwtAuthenticationFilter.FARM_SCOPE,required=false) String scope){return service.move(a.getName(),scope,r);}
}
