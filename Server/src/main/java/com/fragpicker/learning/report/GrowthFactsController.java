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
public class GrowthFactsController {
    private final GrowthFactsService facts;
    public GrowthFactsController(GrowthFactsService facts){this.facts=facts;}
    @GetMapping("/facts")
    public ResponseEntity<GrowthFactsService.Facts> get(@AuthenticationPrincipal CurrentUser user,
        @RequestParam(defaultValue="WEEK")String period,
        @RequestParam(required=false)@DateTimeFormat(iso=DateTimeFormat.ISO.DATE)LocalDate date){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(facts.get(user.id(),period,date));
    }
}
