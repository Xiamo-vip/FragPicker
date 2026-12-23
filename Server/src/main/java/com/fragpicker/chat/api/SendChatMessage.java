package com.fragpicker.chat.api;
public record SendChatMessage(String message,com.fragpicker.learning.report.ReportChatService.Input report) {
    public SendChatMessage(String message){this(message,null); }
    @Override public String toString() { return "SendChatMessage[content=REDACTED]"; }
}
