package alumno.gaboemi.cloudevaluacion.controller;

import alumno.gaboemi.cloudevaluacion.dto.PaymentResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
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
@RequestMapping("/api/student")
public class PaymentController {

    private final JdbcTemplate jdbcTemplate;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DynamoDbClient dynamoDbClient;
    private final String topicName;

    private static final String TABLE_NAME = "PaymentsTable";

    public PaymentController(
            JdbcTemplate jdbcTemplate, 
            KafkaTemplate<String, String> kafkaTemplate,
            @Value("${app.kafka.topic.payments}") String topicName,
            @Value("${aws.region}") String awsRegion) {
        this.jdbcTemplate = jdbcTemplate;
        this.kafkaTemplate = kafkaTemplate;
        this.topicName = topicName;
        this.dynamoDbClient = DynamoDbClient.builder()
                .region(Region.of(awsRegion))
                .build();
    }

    private PaymentResponse mapItemToDto(Map<String, AttributeValue> item) {
        return new PaymentResponse(
                item.get("id").s(),
                Long.parseLong(item.get("course_id").n()),
                item.get("course_name").s(),
                item.get("student_id").s(),
                Integer.parseInt(item.get("amount_cents").n()),
                item.get("currency").s(),
                item.get("status").s(),
                item.containsKey("failure_reason") ? item.get("failure_reason").s() : null,
                Instant.parse(item.get("created_at").s()),
                Instant.parse(item.get("updated_at").s())
        );
    }

    @PostMapping("/courses/{id}/pay")
    public ResponseEntity<PaymentResponse> initiatePayment(@PathVariable Long id,
                                                           @AuthenticationPrincipal Jwt jwt) throws Exception {
        String studentId = jwt.getClaimAsString("email");

        // 1. Obtener datos del curso de Supabase (PostgreSQL)
        Map<String, Object> course = jdbcTemplate.queryForMap(
                "SELECT name, price_cents FROM courses WHERE id = ?", id);
        
        String courseName = (String) course.get("name");
        Integer priceCents = (Integer) course.get("price_cents");

        // 2. Generar UUID y publicar en Kafka (Sin guardar en DynamoDB)
        String paymentId = UUID.randomUUID().toString();
        String now = Instant.now().toString();

        String event = objectMapper.writeValueAsString(Map.of(
                "paymentId", paymentId,
                "courseId", id,
                "courseName", courseName, // Pasamos el nombre para que el consumer no tenga que buscarlo
                "studentId", studentId,
                "amountCents", priceCents,
                "createdAt", now
        ));
        kafkaTemplate.send(topicName, paymentId, event);

        // 3. Devolver un DTO simulado (pending) para que el frontend empiece el polling
        PaymentResponse response = new PaymentResponse(
                paymentId, id, courseName, studentId, priceCents, "USD", "pending", 
                null, Instant.parse(now), Instant.parse(now)
        );
        
        return ResponseEntity.ok(response);
    }

    @GetMapping("/payments/{paymentId}")
    public ResponseEntity<PaymentResponse> getPayment(@PathVariable String paymentId) {
        GetItemResponse response = dynamoDbClient.getItem(GetItemRequest.builder()
                .tableName(TABLE_NAME)
                .key(Map.of("id", AttributeValue.builder().s(paymentId).build()))
                .build());

        // Si el consumer aún no lo ha guardado, devolvemos un "pending" temporal.
        if (!response.hasItem()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(mapItemToDto(response.item()));
    }

    @GetMapping("/payments")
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

    @GetMapping("/admin/payments")
    public ResponseEntity<List<PaymentResponse>> allPayments() {
        ScanResponse response = dynamoDbClient.scan(ScanRequest.builder().tableName(TABLE_NAME).build());
        
        List<PaymentResponse> results = response.items().stream()
                .map(this::mapItemToDto)
                .sorted(Comparator.comparing(PaymentResponse::createdAt).reversed())
                .collect(Collectors.toList());

        return ResponseEntity.ok(results);
    }
}