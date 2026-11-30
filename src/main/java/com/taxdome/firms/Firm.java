package com.taxdome.firms;

import java.time.LocalDateTime;

import lombok.Builder;
import lombok.Value;

@Value
@Builder(toBuilder = true)
public class Firm {
    Long id;
    String uuid;
    String firmName;
    long balanceCents;
    LocalDateTime createdAt;
}
