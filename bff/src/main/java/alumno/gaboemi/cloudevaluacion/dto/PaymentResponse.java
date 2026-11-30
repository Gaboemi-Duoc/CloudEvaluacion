package alumno.gaboemi.cloudevaluacion.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record PaymentResponse(
    String id,
    
    @JsonProperty("course_id")
    Long courseId,
    
    @JsonProperty("course_name")
    String courseName,
    
    @JsonProperty("student_id")
    String studentId,
    
    @JsonProperty("amount_cents")
    Integer amountCents,
    
    String currency,
    String status,
    
    @JsonProperty("failure_reason")
    String failureReason,
    
    @JsonProperty("created_at")
    Instant createdAt,
    
    @JsonProperty("updated_at")
    Instant updatedAt
) {}