package com.fragpicker.usage;

import java.time.LocalDateTime;

/** No provider request has been authorized. This is a wait, not a consumed AI retry. */
public final class UsageAdmissionFailure extends RuntimeException {
    private final String code;
    private final LocalDateTime retryAt;
    public UsageAdmissionFailure(String code,LocalDateTime retryAt){super(code);this.code=code;this.retryAt=retryAt;}
    public String code(){return code;}
    public LocalDateTime retryAt(){return retryAt;}
}
