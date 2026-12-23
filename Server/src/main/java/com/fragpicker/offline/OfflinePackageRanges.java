package com.fragpicker.offline;

import org.springframework.http.*;
import java.util.*;

public final class OfflinePackageRanges {
    public static final class InvalidRange extends RuntimeException {public final int size;InvalidRange(int size){this.size=size;}}
    public static ResponseEntity<byte[]> response(OfflinePackageJobs.File file,String range,String ifMatch,String ifRange,String ifNoneMatch,boolean head){
        String etag="\""+file.sha256()+"\"";var headers=new HttpHeaders();headers.setContentType(MediaType.parseMediaType(file.contentType()));headers.setCacheControl("no-store");headers.setETag(etag);headers.set(HttpHeaders.ACCEPT_RANGES,"bytes");headers.set("X-Content-Type-Options","nosniff");headers.setContentDisposition(ContentDisposition.attachment().filename(file.filename()).build());
        if(ifMatch!=null && !matches(ifMatch,etag,false))throw OfflinePackageProtocol.error(HttpStatus.PRECONDITION_FAILED,"OFFLINE_PRECONDITION");
        if(ifNoneMatch!=null && matches(ifNoneMatch,etag,true))return new ResponseEntity<>(null,headers,HttpStatus.NOT_MODIFIED);
        int size=file.bytes().length,start=0,end=size-1;boolean partial=range!=null && !head && (ifRange==null || ifRange.trim().equals(etag));
        if(partial)try{if(range.length()>256 || range.contains(","))throw new IllegalArgumentException();var ranges=HttpRange.parseRanges(range);if(ranges.size()!=1)throw new IllegalArgumentException();long a=ranges.getFirst().getRangeStart(size),b=ranges.getFirst().getRangeEnd(size);if(a<0 || a>=size || b<a || b>=size)throw new IllegalArgumentException();start=(int)a;end=(int)b;headers.set(HttpHeaders.CONTENT_RANGE,"bytes "+start+"-"+end+"/"+size);}catch(IllegalArgumentException e){throw new InvalidRange(size);}
        headers.setContentLength(end-start+1L);return new ResponseEntity<>(head?null:Arrays.copyOfRange(file.bytes(),start,end+1),headers,partial?HttpStatus.PARTIAL_CONTENT:HttpStatus.OK);
    }
    private static boolean matches(String value,String expected,boolean weak){if(value.length()>4096)return false;String[] tags=value.split(",");if(tags.length>32)return false;for(String item:tags){String v=item.trim();if(v.equals("*") || v.equals(expected) || weak && v.equals("W/"+expected))return true;}return false;}
    private OfflinePackageRanges(){}
}
