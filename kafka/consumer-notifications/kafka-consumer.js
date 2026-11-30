const { Kafka } = require("kafkajs");
const { DynamoDBClient, PutItemCommand } = require("@aws-sdk/client-dynamodb");

// Desactiva validación TLS por el certificado expirado del servidor Linode
process.env.NODE_TLS_REJECT_UNAUTHORIZED = '0';

const SERVICE_NAME = process.env.SERVICE_NAME || "consumer-notificaciones";
const dynamoDBClient = new DynamoDBClient({
  region: process.env.AWS_REGION || process.env.AWS_DEFAULT_REGION || "us-east-1",
});
const KAFKA_BOOTSTRAP_SERVERS = process.env.KAFKA_BOOTSTRAP_SERVERS || "kafka:9092";
const KAFKA_GROUP_ID = process.env.KAFKA_GROUP_ID || "notificaciones";
const KAFKA_TOPIC = process.env.KAFKA_TOPIC || "payment.initiated";

// Nombre de la tabla en DynamoDB (puede ser el mismo que el GROUP_ID o uno fijo)
const DYNAMO_TABLE_NAME = process.env.DYNAMO_TABLE_NAME || "NotificacionesTable";

function log(msg) {
  console.log(`[${SERVICE_NAME}] ${msg}`);
}

async function connectWithRetry() {
  const maxAttempts = 30;
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    try {
      const kafka = new Kafka({
        clientId: SERVICE_NAME,
        brokers: [KAFKA_BOOTSTRAP_SERVERS],
      });
      const consumer = kafka.consumer({ groupId: KAFKA_GROUP_ID });

      await consumer.connect();
      await consumer.subscribe({ topic: KAFKA_TOPIC, fromBeginning: false });

      await consumer.run({
        eachMessage: async ({ topic, partition, message }) => {
          const rawMessage = message.value.toString();
          log(`kafka <- offset=${message.offset} mensaje=${rawMessage}`);

          let eventData;
          try {
            eventData = JSON.parse(rawMessage);
          } catch (e) {
            log(`Error al parsear JSON: ${e.message}. Ignorando mensaje corrupto.`);
            return; 
          }

          let notificationSuccess = false;

          // ==========================================
          // 1. ENVIAR NOTIFICACIÓN (Llamada HTTP)
          // ==========================================
          try {
            // Usamos los datos enriquecidos del evento
            const text = `💰 Nuevo pago registrado: ${eventData.studentId} compró "${eventData.courseName}" por $${(eventData.amountCents / 100).toFixed(2)} USD.`;
            
            const response = await fetch('https://172-233-15-71.ip.linodeusercontent.com/api/saas/notices', {
                method: 'POST',
                headers: {
                    'Authorization': `ApiKey ${process.env.NOTIFICATION_API_KEY}`,
                    'Content-Type': 'application/json'
                },
                body: JSON.stringify({ text })
            });

            if (!response.ok) {
                throw new Error(`HTTP Error ${response.status}: ${response.statusText}`);
            }
            log(`Notificación enviada exitosamente a Linode para pago ${eventData.paymentId}`);
            notificationSuccess = true;
          } catch (err) {
            log(`ADVERTENCIA: Falló el envío HTTP: ${err.message}`);
            // Al no lanzar el error, evitamos que Kafka bloquee la cola y reintente infinitamente 
            // si el servidor de Linode está caído. Pero guardamos el estado de fallo.
          }

          // ==========================================
          // 2. GUARDAR AUDITORÍA EN DYNAMODB
          // ==========================================
          const pk = `${topic}-${partition}-${message.offset}`;
          const params = {
            TableName: DYNAMO_TABLE_NAME,
            Item: {
              PK: { S: pk },
              paymentId: { S: eventData.paymentId },
              studentId: { S: eventData.studentId },
              courseName: { S: eventData.courseName },
              mensajeCompleto: { S: rawMessage },
              enviadoExitosamente: { BOOL: notificationSuccess }, // <-- Guardamos si se envió o no
              fecha: { S: new Date().toISOString() },
            },
            // Idempotencia: si Kafka reintenta el mensaje (ej. reinicio de pod), no duplicamos la fila
            ConditionExpression: "attribute_not_exists(PK)",
          };

          try {
            await dynamoDBClient.send(new PutItemCommand(params));
            log(`Auditoría guardada en DynamoDB: tabla=${DYNAMO_TABLE_NAME} pk=${pk}`);
          } catch (err) {
            if (err.name === "ConditionalCheckFailedException") {
              log(`Mensaje ya auditado previamente (idempotente): pk=${pk}`);
            } else {
              log(`ERROR guardando en DynamoDB: ${err.message || err}`);
            }
          }
        },
      });

      log(`Consumidor Kafka activo: brokers=${KAFKA_BOOTSTRAP_SERVERS} topic=${KAFKA_TOPIC}`);
      return;
    } catch (err) {
      log(`Kafka no disponible (intento ${attempt}/${maxAttempts}): ${err.message || err}`);
      await new Promise((resolve) => setTimeout(resolve, 5000));
    }
  }
  log("Kafka no disponible tras varios intentos; el health sigue en linea");
}

function startKafkaConsumer() {
  connectWithRetry().catch((err) => log(`Error inesperado en consumidor Kafka: ${err}`));
}

module.exports = { startKafkaConsumer };