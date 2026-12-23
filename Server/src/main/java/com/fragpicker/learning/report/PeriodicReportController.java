package com.fragpicker.learning.report;

import com.fragpicker.auth.CurrentUser;
import java.time.LocalDate;
import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/reports")
public class PeriodicReportController {
    private final PeriodicReportService service;private final PeriodicReportSettings settings;
    public PeriodicReportController(PeriodicReportService service,PeriodicReportSettings settings){this.service=service;this.settings=settings;}
    public record Capabilities(String version,String mode,boolean workerEnabled,boolean modelInvoked,boolean confirmationRequired,int maxPending,String businessZone){}
    @GetMapping("/capabilities") public ResponseEntity<Capabilities> capabilities(){return ok(new Capabilities(ReportSnapshot.VERSION,"FACTS_ONLY_NO_MODEL",settings.enabled(),false,true,12,ReportPeriod.ZONE.getId()));}
    @PostMapping public ResponseEntity<PeriodicReportService.Mutation> build(@AuthenticationPrincipal CurrentUser user,@RequestBody PeriodicReportService.Build b){return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(service.build(user.id(),b));}
    @GetMapping public ResponseEntity<PeriodicReportService.Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(required=false)String period,@RequestParam(required=false)Long before,@RequestParam(defaultValue="20")int limit){return ok(service.page(user.id(),period,before,limit));}
    @GetMapping("/lookup") public ResponseEntity<PeriodicReportService.Lookup> lookup(@AuthenticationPrincipal CurrentUser user,@RequestParam(defaultValue="WEEK")String period,@RequestParam(required=false)@DateTimeFormat(iso=DateTimeFormat.ISO.DATE)LocalDate date){return ok(service.lookup(user.id(),period,date));}
    @GetMapping("/{id}") public ResponseEntity<PeriodicReportService.Detail> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(service.get(user.id(),id));}
    @PostMapping("/{id}/cancel") public ResponseEntity<PeriodicReportService.Mutation> cancel(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody PeriodicReportService.Cancel c){return ok(service.cancel(user.id(),id,c));}
    private <T>ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}
