package alumno.gaboemi.cloudevaluacion.controller;

import alumno.gaboemi.cloudevaluacion.client.AwsLambdaClient;
import alumno.gaboemi.cloudevaluacion.dto.PaymentResponse;
import tools.jackson.databind.JsonNode;           // <-- Jackson 3
import tools.jackson.databind.json.JsonMapper;    // <-- Jackson 3
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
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

    private final AwsLambdaClient lambda; 
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper; // <-- Inyectamos JsonMapper
    private final DynamoDbClient dynamoDbClient;
    private final String topicName;

    private static final String TABLE_NAME = "PaymentsTable";

    public PaymentController(
            AwsLambdaClient lambda,
            KafkaTemplate<String, String> kafkaTemplate,
            JsonMapper jsonMapper, // <-- Inyectamos JsonMapper por constructor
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

        // 1. Obtener datos del curso llamando a la Lambda
        ResponseEntity<String> lambdaResponse = lambda.invoke("lambda-course-service", 
                Map.of("action", "ADMIN_GET_COURSE", "courseId", id));
        
        // Parsear la respuesta de la Lambda con JsonMapper (Jackson 3)
        JsonNode courseData = jsonMapper.readTree(lambdaResponse.getBody());
        String courseName = courseData.get("name").asString();
        Integer priceCents = courseData.get("price_cents").asInt();

        // 2. Generar UUID y publicar en Kafka
        String paymentId = UUID.randomUUID().toString();
        String now = Instant.now().toString();

        // Convertir a JSON con JsonMapper
        String event = jsonMapper.writeValueAsString(Map.of(
                "paymentId", paymentId,
                "courseId", id,
                "courseName", courseName,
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

        if (!response.hasItem()) return ResponseEntity.notFound().build();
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