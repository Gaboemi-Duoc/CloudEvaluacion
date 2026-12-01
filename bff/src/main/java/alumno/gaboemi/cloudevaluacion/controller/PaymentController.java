package alumno.gaboemi.cloudevaluacion.controller;

import alumno.gaboemi.cloudevaluacion.client.AwsLambdaClient;
import alumno.gaboemi.cloudevaluacion.dto.PaymentResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api") // <-- CAMBIADO: Ahora es /api en general
public class PaymentController {

    private final AwsLambdaClient lambda; 
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;
    private final DynamoDbClient dynamoDbClient;
    private final String topicName;

    private static final String TABLE_NAME = "PaymentsTable";

    public PaymentController(
            AwsLambdaClient lambda,
            KafkaTemplate<String, String> kafkaTemplate,
            JsonMapper jsonMapper,
            @Value("${app.kafka.topic.payments}") String topicName,
            @Value("${aws.region}") String awsRegion) {
        this.lambda = lambda;
        this.kafkaTemplate = kafkaTemplate;
        this.jsonMapper = jsonMapper;
        this.topicName = topicName;
        this.dynamoDbClient = DynamoDbClient.builder()
                .region(Region.of(awsRegion))
                .build();
    }

    private PaymentResponse mapItemToDto(Map<String, AttributeValue> item) {
        String id = item.containsKey("id") && item.get("id").s() != null ? item.get("id").s() : "";
        long courseId = 0L;
        AttributeValue cid = item.get("course_id");
        if (cid != null) {
            if (cid.n() != null) courseId = Long.parseLong(cid.n());
            else if (cid.s() != null && !cid.s().isEmpty()) courseId = Long.parseLong(cid.s());
        }
        String courseName = item.containsKey("course_name") && item.get("course_name").s() != null ? item.get("course_name").s() : "Curso Desconocido";
        String studentId = item.containsKey("student_id") && item.get("student_id").s() != null ? item.get("student_id").s() : "";
        int amount = 0;
        AttributeValue amt = item.get("amount");
        if (amt != null) {
            if (amt.n() != null) amount = Integer.parseInt(amt.n());
            else if (amt.s() != null && !amt.s().isEmpty()) amount = Integer.parseInt(amt.s());
        }
        String currency = item.containsKey("currency") && item.get("currency").s() != null ? item.get("currency").s() : "CLP";
        String status = item.containsKey("status") && item.get("status").s() != null ? item.get("status").s() : "pending";
        String failureReason = item.containsKey("failure_reason") && item.get("failure_reason").s() != null ? item.get("failure_reason").s() : null;
        String createdAtStr = item.containsKey("created_at") && item.get("created_at").s() != null ? item.get("created_at").s() : Instant.now().toString();
        String updatedAtStr = item.containsKey("updated_at") && item.get("updated_at").s() != null ? item.get("updated_at").s() : createdAtStr;

        return new PaymentResponse(id, courseId, courseName, studentId, amount, currency, status, failureReason, Instant.parse(createdAtStr), Instant.parse(updatedAtStr));
    }

    // --- ENDPOINTS DE ESTUDIANTE ---

    @PostMapping("/student/courses/{id}/pay")
    @PreAuthorize("hasRole('Student')")
    public ResponseEntity<PaymentResponse> initiatePayment(@PathVariable Long id,
                                                           @AuthenticationPrincipal Jwt jwt) throws Exception {
        String studentId = jwt.getClaimAsString("email");

        ResponseEntity<String> lambdaResponse = lambda.invoke("lambda-course-service", 
                Map.of("action", "ADMIN_GET_COURSE", "courseId", id));
        
        JsonNode courseData = jsonMapper.readTree(lambdaResponse.getBody());
        String courseName = courseData.get("name").asString();
        Integer price = courseData.path("price").asInt(0);

        String paymentId = UUID.randomUUID().toString();
        String now = Instant.now().toString();

        String event = jsonMapper.writeValueAsString(Map.of(
                "paymentId", paymentId,
                "courseId", id,
                "courseName", courseName,
                "studentId", studentId,
                "amount", price,
                "createdAt", now
        ));
        kafkaTemplate.send(topicName, paymentId, event);

        PaymentResponse response = new PaymentResponse(
                paymentId, id, courseName, studentId, price, "CLP", "pending", 
                null, Instant.parse(now), Instant.parse(now)
        );
        
        return ResponseEntity.ok(response);
    }

    @GetMapping("/student/payments/{paymentId}")
    @PreAuthorize("hasRole('Student')")
    public ResponseEntity<PaymentResponse> getPayment(@PathVariable String paymentId) {
        GetItemResponse response = dynamoDbClient.getItem(GetItemRequest.builder()
                .tableName(TABLE_NAME)
                .key(Map.of("id", AttributeValue.builder().s(paymentId).build()))
                .build());

        if (!response.hasItem()) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(mapItemToDto(response.item()));
    }

    @GetMapping("/student/payments")
    @PreAuthorize("hasRole('Student')")
    public ResponseEntity<List<PaymentResponse>> myPayments(@AuthenticationPrincipal Jwt jwt) {
        String studentId = jwt.getClaimAsString("email");
        ScanResponse response = dynamoDbClient.scan(ScanRequest.builder().tableName(TABLE_NAME).build());
        
        List<PaymentResponse> results = response.items().stream()
                .filter(item -> item.get("student_id").s().equals(studentId))
                .map(this::mapItemToDto)
                .sorted(Comparator.comparing(PaymentResponse::createdAt).reversed())
                .collect(Collectors.toList());

        return ResponseEntity.ok(results);
    }

    // --- ENDPOINT DE ADMINISTRADOR ---

    @GetMapping("/admin/payments")
    @PreAuthorize("hasRole('Admin')") // <-- Aseguramos que solo el admin pueda ver todo
    public ResponseEntity<List<PaymentResponse>> allPayments() {
        ScanResponse response = dynamoDbClient.scan(ScanRequest.builder().tableName(TABLE_NAME).build());
        
        List<PaymentResponse> results = response.items().stream()
                .map(this::mapItemToDto)
                .sorted(Comparator.comparing(PaymentResponse::createdAt).reversed())
                .collect(Collectors.toList());

        return ResponseEntity.ok(results);
    }
}