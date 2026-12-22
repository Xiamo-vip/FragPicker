package com.fragpicker.learning.action;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.review.ReviewCardService.ExactLong;
import com.fragpicker.review.ReviewGenerationJobController.ExactBoolean;
import java.time.LocalDate;

public final class ActionCommands {
    private ActionCommands(){}
    public record Preview(@JsonDeserialize(using=ExactLong.class)Long segmentId){}
    public record Create(String requestKey,@JsonDeserialize(using=ExactLong.class)Long segmentId,String sourceFingerprint,
        String title,String description,LocalDate dueDate,@JsonDeserialize(using=ExactBoolean.class)Boolean confirmed){
        @Override public String toString(){return "ActionCreate[REDACTED]";}
    }
    public record Edit(String eventId,@JsonDeserialize(using=ExactLong.class)Long revision,String title,String description,
        LocalDate dueDate,String resultNote,@JsonDeserialize(using=ExactBoolean.class)Boolean confirmed){
        @Override public String toString(){return "ActionEdit[REDACTED]";}
    }
    public record Completion(String eventId,@JsonDeserialize(using=ExactLong.class)Long revision,
        @JsonDeserialize(using=ExactBoolean.class)Boolean completed,String resultNote,@JsonDeserialize(using=ExactBoolean.class)Boolean confirmed){
        @Override public String toString(){return "ActionCompletion[REDACTED]";}
    }
    public record SourceBinding(String eventId,@JsonDeserialize(using=ExactLong.class)Long revision,String sourceFingerprint,
        @JsonDeserialize(using=ExactBoolean.class)Boolean confirmed){
        @Override public String toString(){return "ActionSourceBinding[REDACTED]";}
    }
}
