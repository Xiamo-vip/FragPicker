package com.fragpicker.knowledge.claim.compare;

/** Server-owned durable lease; never taken from model output or client identity fields. */
public record CompareLease(long id,long userId,String token) {}
