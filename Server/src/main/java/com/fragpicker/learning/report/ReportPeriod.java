package com.fragpicker.learning.report;

import com.fragpicker.common.api.ApiException;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import org.springframework.http.HttpStatus;

/** Canonical report calendar; independent of account/device zone and of ISO week-year labels. */
public record ReportPeriod(String kind,LocalDate startDate,LocalDate endExclusive,Instant asOf) {
    public static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    public static ReportPeriod resolve(String kind,LocalDate anchor,Instant now){
        if(now==null)throw invalid();LocalDate today=now.atZone(ZONE).toLocalDate();
        LocalDate day=anchor==null?today:anchor;
        if(day.getYear()<1970 || day.getYear()>9998 || day.isAfter(today))throw invalid();
        if(kind==null)throw invalid();LocalDate start,end;
        switch(kind){
            case "WEEK"->{start=day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));end=start.plusDays(7);}
            case "MONTH"->{start=day.withDayOfMonth(1);end=start.plusMonths(1);}
            case "YEAR"->{start=day.withDayOfYear(1);end=start.plusYears(1);}
            default->throw invalid();
        }
        return new ReportPeriod(kind,start,end,now);
    }
    public LocalDateTime utcStart(){return LocalDateTime.ofInstant(startDate.atStartOfDay(ZONE).toInstant(),ZoneOffset.UTC);}
    public LocalDateTime utcEnd(){return LocalDateTime.ofInstant(endExclusive.atStartOfDay(ZONE).toInstant(),ZoneOffset.UTC);}
    public LocalDateTime utcAsOf(){return LocalDateTime.ofInstant(asOf,ZoneOffset.UTC);}
    public boolean provisional(){return asOf.isBefore(endExclusive.atStartOfDay(ZONE).toInstant());}
    public LocalDate observedLastDate(){return Collections.min(List.of(endExclusive.minusDays(1),asOf.atZone(ZONE).toLocalDate()));}
    static ApiException invalid(){return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REPORT_PERIOD","请选择有效的周、月、年和不晚于今天的日期");}
}
