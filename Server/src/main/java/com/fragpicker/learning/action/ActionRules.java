package com.fragpicker.learning.action;

import com.fragpicker.common.api.ApiException;
import java.time.*;
import java.util.UUID;
import org.springframework.http.HttpStatus;

final class ActionRules {
    static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private ActionRules(){}
    static String text(String value,int max,boolean required){
        if(value==null){if(required)throw invalid();return "";}
        String s=value.strip();
        if(s.codePointCount(0,s.length())>max || s.codePoints().anyMatch(c->Character.getType(c)==Character.SURROGATE
            || Character.isISOControl(c) && (required || c!='\n' && c!='\r' && c!='\t')) || required && !meaningful(s))throw invalid();
        return s;
    }
    static boolean meaningful(String s){return s!=null && s.codePoints().anyMatch(c->!Character.isWhitespace(c) && !Character.isSpaceChar(c) && Character.getType(c)!=Character.FORMAT);}
    static String key(String value){try{if(value==null || !UUID.fromString(value).toString().equals(value))throw invalid();return value;}catch(IllegalArgumentException e){throw invalid();}}
    static String fingerprint(String value){if(value==null || !value.matches("[a-f0-9]{64}"))throw invalid();return value;}
    static long positive(Long value){if(value==null || value<1)throw invalid();return value;}
    static LocalDate date(LocalDate value){if(value!=null && (value.getYear()<1000 || value.getYear()>9999))throw invalid();return value;}
    static String status(String value){if(value!=null && !value.equals("OPEN") && !value.equals("COMPLETED"))throw invalid();return value;}
    static void confirmed(Boolean value){if(!Boolean.TRUE.equals(value))throw invalid();}
    static ApiException invalid(){return fail(HttpStatus.BAD_REQUEST,"INVALID_ACTION","请核对任务内容、来源、日期、版本及确认状态");}
    static ApiException fail(HttpStatus status,String code,String message){return new ApiException(status,code,message);}
    static ApiException conflict(String code){return fail(HttpStatus.CONFLICT,code,"任务、来源或请求已变化，请刷新核对，不自动覆盖");}
}
