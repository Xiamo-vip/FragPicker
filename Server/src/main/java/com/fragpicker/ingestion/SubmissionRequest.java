package com.fragpicker.ingestion;

import com.fragpicker.knowledge.intent.IntentService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SubmissionRequest(@NotBlank @Size(max = 4096) String shareText, @Size(max = 1000) String note,
                                IntentService.Choice intent) {
    public SubmissionRequest(String shareText, String note) { this(shareText, note, null); }
    @Override public String toString() { return "SubmissionRequest[content=REDACTED]"; }
}
