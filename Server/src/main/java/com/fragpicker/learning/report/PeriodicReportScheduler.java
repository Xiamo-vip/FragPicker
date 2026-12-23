package com.fragpicker.learning.report;

import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Durable per-owner/per-kind catch-up watermarks; one closed window per kind in a bounded account scan. */
@Service
@Profile("database")
public class PeriodicReportScheduler {
    private final PeriodicReportMapper data;private final UserAccountMapper users;private final PeriodicReportSettings settings;private final Clock clock;
    public PeriodicReportScheduler(PeriodicReportMapper data,UserAccountMapper users,PeriodicReportSettings settings,Clock clock){this.data=data;this.users=users;this.settings=settings;this.clock=clock;}
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public boolean discoverOne(){
        var now=LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS),ZoneOffset.UTC);var id=data.nextAccount(now);if(id==null)return false;
        var user=users.lockById(id);if(user==null || !Boolean.TRUE.equals(user.getEnabled()))return false;
        var scanned=data.accountScan(id);if(scanned!=null && scanned.isAfter(now))return false;
        data.scanned(id,now.plus(settings.accountScanDelay()));var first=data.firstCollection(id,now);if(first==null)return true;
        LocalDate firstDate=first.toInstant(ZoneOffset.UTC).atZone(ReportPeriod.ZONE).toLocalDate();if(firstDate.isBefore(LocalDate.of(1970,1,1)))firstDate=LocalDate.of(1970,1,1);
        for(String kind:List.of("WEEK","MONTH","YEAR")){
            var next=data.nextStart(id,kind);var p=ReportPeriod.resolve(kind,ReportSnapshot.anchor(next==null?firstDate:next),clock.instant());
            if(next==null)data.scheduled(id,kind,p.startDate(),now);
            if(p.provisional())continue;
            var existing=data.window(id,kind,p.startDate());
            if(existing==null){if(data.active(id)>=12)continue;data.insert(id,p,"SCHEDULE",now);}
            // Existing/cancelled windows advance discovery, never silently re-enable a cancelled request.
            data.scheduled(id,kind,p.endExclusive(),now);
        }
        return true;
    }
}
