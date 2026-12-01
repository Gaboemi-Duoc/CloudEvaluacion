const { Kafka } = require("kafkajs");
const { DynamoDBClient } = require("@aws-sdk/client-dynamodb");
const { DynamoDBDocumentClient, PutCommand, UpdateCommand } = require("@aws-sdk/lib-dynamodb");
const { SNSClient, PublishCommand } = require("@aws-sdk/client-sns"); // <-- Importamos SNS

const SERVICE_NAME = process.env.SERVICE_NAME || "consumer-payments";
const dynamoClient = new DynamoDBClient({ region: process.env.AWS_REGION || "us-east-1" });
const docClient = DynamoDBDocumentClient.from(dynamoClient);
const snsClient = new SNSClient({ region: process.env.AWS_REGION || "us-east-1" }); // <-- Cliente SNS

const KAFKA_BOOTSTRAP_SERVERS = process.env.KAFKA_BOOTSTRAP_SERVERS || "kafka:9092";
const KAFKA_GROUP_ID = process.env.KAFKA_GROUP_ID || "payments";
const KAFKA_TOPIC = process.env.KAFKA_TOPIC || "payment.initiated";
const TABLE_NAME = "PaymentsTable";

function log(msg) {
  console.log(`[${SERVICE_NAME}] ${msg}`);
}

async function connectWithRetry() {
  const maxAttempts = 30;
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    try {
      const kafka = new Kafka({ clientId: SERVICE_NAME, brokers: [KAFKA_BOOTSTRAP_SERVERS] });
      const consumer = kafka.consumer({ groupId: KAFKA_GROUP_ID });

      await consumer.connect();
      await consumer.subscribe({ topic: KAFKA_TOPIC, fromBeginning: false });

      await consumer.run({
        eachMessage: async ({ partition, message }) => {
          const event = JSON.parse(message.value.toString());
          log(`Procesando pago: ${event.paymentId}`);

          try {
            // 1. CREAR EL REGISTRO INICIAL EN DYNAMODB (PENDING)
            await docClient.send(new PutCommand({
              TableName: TABLE_NAME,
              Item: {
                id: event.paymentId,
                course_id: event.courseId,
                course_name: event.courseName,
                student_id: event.studentId,
                amount: event.amount,
                currency: "CLP",
                status: "pending",
                created_at: event.createdAt,
                updated_at: event.createdAt
              }
            }));

            // 2. SIMULAR RETRASO DEL BANCO
            await new Promise(resolve => setTimeout(resolve, 2000));

            // 3. PUBLICAR EN SNS PARA QUE LA LAMBDA INSCRIBA AL ALUMNO
            log(`Publicando evento de inscripción a SNS para ${event.studentId}...`);
            
            await snsClient.send(new PublishCommand({
              TopicArn: process.env.SNS_TOPIC_ARN,
              Message: JSON.stringify({
                action: "STUDENT_ENROLL", // <-- Acción que ya entiende tu lambda-enrollment-service
                data: { 
                  courseId: event.courseId, 
                  studentId: event.studentId 
                }
              }),
              MessageAttributes: { // <-- Vital para el filtro SNS
                "action": {
                  DataType: "String",
                  StringValue: "STUDENT_ENROLL"
                }
              }
            }));

            // 4. ACTUALIZAR A "COMPLETED" EN DYNAMODB
            await docClient.send(new UpdateCommand({
              TableName: TABLE_NAME,
              Key: { id: event.paymentId },
              UpdateExpression: "SET #st = :status, updated_at = :now",
              ExpressionAttributeNames: { "#st": "status" },
              ExpressionAttributeValues: {
                ":status": "completed",
                ":now": new Date().toISOString()
              }
            }));

            log(`Pago ${event.paymentId} completado e inscripción delegada a Lambda.`);

          } catch (err) {
            log(`Error procesando pago ${event.paymentId}: ${err.message}`);
            
            await docClient.send(new UpdateCommand({
              TableName: TABLE_NAME,
              Key: { id: event.paymentId },
              UpdateExpression: "SET #st = :status, failure_reason = :reason, updated_at = :now",
              ExpressionAttributeNames: { "#st": "status" },
              ExpressionAttributeValues: {
                ":status": "failed",
                ":reason": err.message,
                ":now": new Date().toISOString()
              }
            }));
          }
        },
      });

      log(`Consumidor activo en tópico: ${KAFKA_TOPIC}`);
      return;
    } catch (err) {
      log(`Reintentando conexión con Kafka (${attempt}/${maxAttempts})...`);
      await new Promise((resolve) => setTimeout(resolve, 5000));
    }
  }
}

function startKafkaConsumer() {
  connectWithRetry().catch((err) => log(`Error crítico: ${err}`));
}

module.exports = { startKafkaConsumer };